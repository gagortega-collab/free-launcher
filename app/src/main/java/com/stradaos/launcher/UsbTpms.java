package com.stradaos.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lector directo de TPMS USB Android (variante JMCQ / Deelife / V1.1.70M_USB_L10).
 * - Java puro sobre UsbSerial (CH340 / CP210x / PL2303 / FTDI / CDC) sin librerias externas.
 * - Protocolo 19200 baudios 8N1 (configurable a 9600), tramas 0x55 0xAA.
 * - Diagnostico en vivo (VID:PID, bytes recibidos, hex crudo) y modo de prueba UI.
 * - Vista vectorial 2x2 con silueta de carro (CERO new en onDraw) para Cristal.
 */
final class UsbTpms {

    static final int FL = 0, FR = 1, RL = 2, RR = 3;
    static final int STATE_NONE = -1, STATE_OK = 0, STATE_WARN = 1, STATE_ALERT = 2;

    static final String PREF_ON = "tpms_on";
    static final String PREF_ADDR = "tpms_addr";
    static final String PREF_BAUD = "tpms_baud";
    static final String PREF_LOW_PSI = "tpms_low_psi";
    static final String PREF_HIGH_PSI = "tpms_high_psi";
    static final String PREF_HIGH_TEMP = "tpms_high_temp";

    static final float DEFAULT_LOW_PSI = 26.1f;
    static final float DEFAULT_HIGH_PSI = 45.0f;
    static final int DEFAULT_HIGH_TEMP = 75;
    static final int DEFAULT_BAUD = 19200;

    static final String[] SHORT_NAMES = { "FL", "FR", "RL", "RR" };
    static final String[] LONG_NAMES = { "Del. Izq.", "Del. Der.", "Tras. Izq.", "Tras. Der." };

    static final class Tire {
        final int pos;
        volatile float psi = Float.NaN;
        volatile int tempC = Integer.MIN_VALUE;
        volatile boolean lowBat;
        volatile boolean leak;
        volatile boolean noSignal;
        volatile long updatedAt;

        Tire(int pos) { this.pos = pos; }

        boolean hasData() { return !Float.isNaN(psi); }

        void reset() {
            psi = Float.NaN;
            tempC = Integer.MIN_VALUE;
            lowBat = false;
            leak = false;
            noSignal = false;
            updatedAt = 0L;
        }

        int state(float lowPsi, float highPsi, int highTempC) {
            if (!hasData()) return noSignal ? STATE_ALERT : STATE_NONE;
            if (leak || noSignal || psi <= lowPsi || psi >= highPsi
                || (tempC != Integer.MIN_VALUE && tempC >= highTempC)) {
                return STATE_ALERT;
            }
            if (lowBat || psi <= lowPsi + 2.0f || psi >= highPsi - 2.0f
                || (tempC != Integer.MIN_VALUE && tempC >= highTempC - 8)) {
                return STATE_WARN;
            }
            return STATE_OK;
        }

        String issueText(float lowPsi, float highPsi, int highTempC) {
            if (leak) return "Fuga de aire";
            if (noSignal) return "Sin señal";
            if (hasData() && psi <= lowPsi) return "Presión baja";
            if (hasData() && psi >= highPsi) return "Presión alta";
            if (tempC != Integer.MIN_VALUE && tempC >= highTempC) return "Alta temperatura";
            if (lowBat) return "Batería baja";
            if (hasData() && psi <= lowPsi + 2.0f) return "Cerca del límite";
            return "Normal";
        }
    }

    interface Listener {
        void onTpmsChanged();
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Tire[] TIRES = { new Tire(FL), new Tire(FR), new Tire(RL), new Tire(RR) };

    private static volatile boolean running;
    private static volatile boolean connected;
    private static volatile boolean demoMode;
    private static volatile String statusText = "Apagado";
    private static volatile String deviceText = "Sin dispositivo";
    private static volatile long rxBytes;
    private static volatile long rxFrames;
    private static final byte[] RAW_RING = new byte[64];
    private static volatile int rawRingLen;
    private static volatile Thread worker;
    private static volatile UsbSerial activeSerial;
    private static volatile Listener listener;

    private UsbTpms() { }

    static void setListener(Listener l) { listener = l; }

    static Tire tire(int pos) {
        return TIRES[pos >= 0 && pos < 4 ? pos : 0];
    }

    static boolean isEnabled(SharedPreferences p) {
        return p != null && p.getBoolean(PREF_ON, false);
    }

    static float lowPsi(SharedPreferences p) {
        return p != null ? p.getFloat(PREF_LOW_PSI, DEFAULT_LOW_PSI) : DEFAULT_LOW_PSI;
    }

    static float highPsi(SharedPreferences p) {
        return p != null ? p.getFloat(PREF_HIGH_PSI, DEFAULT_HIGH_PSI) : DEFAULT_HIGH_PSI;
    }

    static int highTemp(SharedPreferences p) {
        return p != null ? p.getInt(PREF_HIGH_TEMP, DEFAULT_HIGH_TEMP) : DEFAULT_HIGH_TEMP;
    }

    static int baud(SharedPreferences p) {
        return p != null ? p.getInt(PREF_BAUD, DEFAULT_BAUD) : DEFAULT_BAUD;
    }

    static boolean isConnected() { return connected || demoMode; }
    static boolean isDemo() { return demoMode; }
    static String status() { return statusText; }
    static String deviceInfo() { return deviceText; }
    static long rxByteCount() { return rxBytes; }
    static long rxFrameCount() { return rxFrames; }

    /** true si el usuario activo TPMS USB o esta en modo prueba, y hay conexion o datos validos. */
    static boolean shouldShowInUi(SharedPreferences p) {
        if (demoMode) return true;
        if (!isEnabled(p)) return false;
        if (connected) return true;
        for (Tire t : TIRES) if (t.hasData()) return true;
        return false;
    }

    /** Presion minima valida (NaN si aun no llegan lecturas). */
    static float minPsi() {
        float min = Float.NaN;
        for (Tire t : TIRES) {
            if (!t.hasData()) continue;
            if (Float.isNaN(min) || t.psi < min) min = t.psi;
        }
        return min;
    }

    /** Estado global peor entre las 4 llantas. */
    static int worstState(SharedPreferences p) {
        float lo = lowPsi(p), hi = highPsi(p);
        int ht = highTemp(p);
        int worst = STATE_NONE;
        for (Tire t : TIRES) {
            int st = t.state(lo, hi, ht);
            if (st > worst) worst = st;
        }
        return worst;
    }

    /** Primera llanta en alerta critica (null si todas estan bien o en aviso suave). */
    static Tire firstAlertTire(SharedPreferences p) {
        float lo = lowPsi(p), hi = highPsi(p);
        int ht = highTemp(p);
        for (Tire t : TIRES) {
            if (t.state(lo, hi, ht) == STATE_ALERT) return t;
        }
        return null;
    }

    static void start(final Context ctx, final SharedPreferences prefs) {
        if (!isEnabled(prefs)) {
            stop();
            return;
        }
        if (running) return;
        demoMode = false;
        running = true;
        statusText = "Buscando receptor USB…";
        notifyUi();
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                loop(app, prefs);
            }
        }, "UsbTpms");
        worker = t;
        t.start();
    }

    static void stop() {
        running = false;
        connected = false;
        UsbSerial s = activeSerial;
        activeSerial = null;
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) { }
        }
        Thread t = worker;
        worker = null;
        if (t != null) t.interrupt();
        if (!demoMode) statusText = "Apagado";
        notifyUi();
    }

    /** Activa/desactiva datos de prueba (valores reales del Mazda + FL baja) para probar UI y alerta. */
    static void toggleDemo(boolean on) {
        demoMode = on;
        if (on) {
            long now = SystemClock.elapsedRealtime();
            setTire(FL, 25.4f, 39, false, false, false, now); // dispara alerta baja presion (<= 26.1)
            setTire(FR, 31.2f, 39, false, false, false, now);
            setTire(RL, 29.2f, 31, false, false, false, now);
            setTire(RR, 27.1f, 29, false, false, false, now); // cerca del limite (ambar)
            statusText = "Modo prueba activo";
            deviceText = "Simulación Mazda 3 (V1.1.70M_USB_L10)";
        } else {
            for (Tire t : TIRES) t.reset();
            statusText = running ? "Buscando receptor USB…" : "Apagado";
        }
        notifyUi();
    }

    private static void setTire(int pos, float psi, int tempC, boolean lowBat, boolean leak, boolean noSig, long now) {
        if (pos < 0 || pos >= 4) return;
        Tire t = TIRES[pos];
        t.psi = psi;
        t.tempC = tempC;
        t.lowBat = lowBat;
        t.leak = leak;
        t.noSignal = noSig;
        t.updatedAt = now;
    }

    private static void loop(Context ctx, SharedPreferences prefs) {
        byte[] tmp = new byte[128];
        byte[] frame = new byte[32];
        int fLen = 0;

        while (running) {
            UsbDevice dev = pickDevice(ctx, prefs);
            if (dev == null) {
                connected = false;
                statusText = "Sin receptor TPMS USB";
                deviceText = "Ningún USB serie disponible";
                notifyUi();
                sleepQuiet(3000L);
                continue;
            }
            deviceText = UsbSerial.label(dev);
            if (!UsbSerial.waitPermission(ctx, dev)) {
                connected = false;
                statusText = "Esperando permiso USB";
                notifyUi();
                sleepQuiet(4000L);
                continue;
            }

            UsbSerial ser = null;
            try {
                ser = UsbSerial.open(ctx, dev);
                activeSerial = ser;
                int b = baud(prefs);
                ser.setBaud(b);
                ser.drain();
                connected = true;
                statusText = "Conectado · " + ser.chipName + " (" + b + ")";
                notifyUi();

                // Consulta inicial de estado (protocolo Deelife / JMCQ: 55 AA 06 07 00 FE)
                sendQuery(ser);
                long lastQueryAt = SystemClock.elapsedRealtime();

                while (running) {
                    int n = ser.readBytes(tmp, 400);
                    if (n < 0) break;
                    if (n > 0) {
                        rxBytes += n;
                        appendRaw(tmp, n);
                        for (int i = 0; i < n; i++) {
                            byte cur = tmp[i];
                            if (fLen == 0) {
                                if ((cur & 0xFF) == 0x55) frame[fLen++] = cur;
                            } else if (fLen == 1) {
                                if ((cur & 0xFF) == 0xAA) frame[fLen++] = cur;
                                else if ((cur & 0xFF) == 0x55) fLen = 1;
                                else fLen = 0;
                            } else {
                                if (fLen < frame.length) frame[fLen++] = cur;
                                int expected = frame[2] & 0xFF;
                                if (expected < 5 || expected > 16) {
                                    fLen = 0;
                                } else if (fLen >= expected) {
                                    if (parseFrame(frame, expected)) {
                                        rxFrames++;
                                        statusText = "En línea (" + rxFrames + " tramas)";
                                        notifyUi();
                                    }
                                    fLen = 0;
                                }
                            }
                        }
                    } else if (rxFrames == 0 && SystemClock.elapsedRealtime() - lastQueryAt > 5000L) {
                        sendQuery(ser);
                        lastQueryAt = SystemClock.elapsedRealtime();
                    }
                }
            } catch (IOException e) {
                connected = false;
                statusText = e.getMessage() != null ? e.getMessage() : "Error USB TPMS";
                notifyUi();
            } catch (Throwable e) {
                connected = false;
                statusText = "Error TPMS: " + e.getClass().getSimpleName();
                Guard.log("TPMS: " + e);
                notifyUi();
            } finally {
                connected = false;
                if (ser != null) {
                    try { ser.close(); } catch (Throwable ignored) { }
                }
                if (activeSerial == ser) activeSerial = null;
            }
            sleepQuiet(2500L);
        }
    }

    private static void sendQuery(UsbSerial ser) {
        try {
            // Query standard Deelife/JMCQ: 55 AA 06 07 00 XOR
            byte[] q = new byte[]{ 0x55, (byte) 0xAA, 0x06, 0x07, 0x00, (byte) (0x55 ^ 0xAA ^ 0x06 ^ 0x07) };
            ser.out.write(q, 0, q.length);
        } catch (Throwable ignored) { }
    }

    /**
     * Decodifica tramas 0x55 0xAA de TPMS USB (Deelife / JMCQ / V1.1.70M_USB_L10):
     * - Formato A (8 bytes): 55 AA 08 <pos> <pressRaw> <tempRaw> <flags> <xor>
     * - Formato B (9 bytes): 55 AA 09 <cmd=08> <pos> <pressRaw> <tempRaw> <flags> <xor>
     */
    private static boolean parseFrame(byte[] f, int len) {
        if (len < 7) return false;
        int chk = f[len - 1] & 0xFF;
        int xorAll = 0;
        for (int i = 0; i < len - 1; i++) xorAll ^= (f[i] & 0xFF);
        int xorPay = 0;
        for (int i = 2; i < len - 1; i++) xorPay ^= (f[i] & 0xFF);
        if (chk != xorAll && chk != xorPay) return false;

        int posByte, pressRaw, tempRaw, flags;
        if (len == 8) {
            posByte = f[3] & 0xFF;
            pressRaw = f[4] & 0xFF;
            tempRaw = f[5] & 0xFF;
            flags = f[6] & 0xFF;
        } else if (len == 9 && (f[3] & 0xFF) == 0x08) {
            posByte = f[4] & 0xFF;
            pressRaw = f[5] & 0xFF;
            tempRaw = f[6] & 0xFF;
            flags = f[7] & 0xFF;
        } else {
            return false;
        }

        int pos = mapTirePos(posByte);
        if (pos < 0) return false;

        // 1 unidad = 3.44 kPa (~0.49893 PSI); temperatura = raw - 50 °C
        float psi = pressRaw * 3.44f * 0.1450377f;
        int tempC = tempRaw - 50;
        boolean leak = (flags & 0x08) != 0;
        boolean lowBat = (flags & 0x10) != 0;
        boolean noSig = (flags & 0x20) != 0;
        if (psi < 0f || psi > 150f) return false;

        setTire(pos, psi, tempC, lowBat, leak, noSig, SystemClock.elapsedRealtime());
        return true;
    }

    private static int mapTirePos(int b) {
        if (b == 0x00) return FL;
        if (b == 0x01) return FR;
        if (b == 0x10 || b == 0x02) return RL;
        if (b == 0x11 || b == 0x03) return RR;
        return -1;
    }

    private static UsbDevice pickDevice(Context ctx, SharedPreferences prefs) {
        String wanted = prefs != null ? prefs.getString(PREF_ADDR, "") : "";
        if (wanted != null && wanted.length() > 0) {
            return UsbSerial.byAddr(ctx, wanted);
        }
        String obdAddr = prefs != null ? prefs.getString("obd_addr", "") : "";
        List<UsbDevice> list = UsbSerial.find(ctx);
        for (UsbDevice d : list) {
            String a = UsbSerial.addr(d);
            if (obdAddr != null && obdAddr.equalsIgnoreCase(a)) continue;
            return d;
        }
        return null;
    }

    private static synchronized void appendRaw(byte[] src, int n) {
        for (int i = 0; i < n; i++) {
            if (rawRingLen < RAW_RING.length) {
                RAW_RING[rawRingLen++] = src[i];
            } else {
                System.arraycopy(RAW_RING, 1, RAW_RING, 0, RAW_RING.length - 1);
                RAW_RING[RAW_RING.length - 1] = src[i];
            }
        }
    }

    static synchronized String lastRawHex() {
        if (rawRingLen == 0) return "(sin bytes aún)";
        StringBuilder sb = new StringBuilder(rawRingLen * 3);
        for (int i = 0; i < rawRingLen; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.US, "%02X", RAW_RING[i] & 0xFF));
        }
        return sb.toString();
    }

    /** Lista todos los dispositivos USB conectados en el sistema para diagnostico rapido. */
    static String listAllUsb(Context ctx) {
        try {
            UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
            if (um == null || um.getDeviceList() == null || um.getDeviceList().isEmpty()) {
                return "Ningún dispositivo USB conectado";
            }
            StringBuilder sb = new StringBuilder();
            for (UsbDevice d : um.getDeviceList().values()) {
                if (sb.length() > 0) sb.append('\n');
                int ch = UsbSerial.chip(d);
                sb.append("• ").append(UsbSerial.label(d))
                    .append(ch != 0 ? " [serie OK]" : " [clase " + d.getDeviceClass() + "]");
            }
            return sb.toString();
        } catch (Throwable e) {
            return "Error listando USB: " + e.getMessage();
        }
    }

    static String diagnosticReport(Context ctx, SharedPreferences p) {
        StringBuilder sb = new StringBuilder();
        sb.append("Estado: ").append(statusText).append('\n');
        sb.append("Dispositivo: ").append(deviceText).append('\n');
        sb.append("Baudios: ").append(baud(p))
            .append(" · Bytes: ").append(rxBytes)
            .append(" · Tramas OK: ").append(rxFrames).append('\n');
        sb.append("Umbrales: ").append(String.format(Locale.US, "%.1f–%.1f PSI · %d °C", lowPsi(p), highPsi(p), highTemp(p))).append("\n\n");
        sb.append("Llantas:\n");
        float lo = lowPsi(p), hi = highPsi(p);
        int ht = highTemp(p);
        for (int i = 0; i < 4; i++) {
            Tire t = TIRES[i];
            sb.append("  ").append(SHORT_NAMES[i]).append(": ");
            if (t.hasData()) {
                sb.append(String.format(Locale.US, "%.1f PSI · %d °C (%s)", t.psi,
                    t.tempC == Integer.MIN_VALUE ? 0 : t.tempC, t.issueText(lo, hi, ht)));
            } else {
                sb.append("--");
            }
            sb.append('\n');
        }
        sb.append("\nÚltimos bytes (HEX):\n").append(lastRawHex());
        sb.append("\n\nUSB conectados:\n").append(listAllUsb(ctx));
        return sb.toString();
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    private static void notifyUi() {
        final Listener l = listener;
        if (l == null) return;
        MAIN.post(new Runnable() {
            @Override public void run() { l.onTpmsChanged(); }
        });
    }

    // ── Vista vectorial 2x2 con silueta de carro para el panel de Cristal (CERO new en onDraw) ──

    static final class CarView extends View {
        private final float s;
        private final boolean light;
        private final SharedPreferences prefs;

        private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pBig = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pSub = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pTag = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final Path carPath = new Path();
        private float cachedW = -1f, cachedH = -1f;

        CarView(Context c, float s, boolean light, SharedPreferences prefs) {
            super(c);
            this.s = s;
            this.light = light;
            this.prefs = prefs;
            Typeface bold = Typeface.create("sans-serif", Typeface.BOLD);
            pBig.setTypeface(bold);
            pBig.setTextAlign(Paint.Align.CENTER);
            pSub.setTypeface(bold);
            pSub.setTextAlign(Paint.Align.CENTER);
            pTag.setTypeface(bold);
            pTag.setTextAlign(Paint.Align.CENTER);
            pStroke.setStyle(Paint.Style.STROKE);
        }

        private void buildCarPath(float cx, float cy, float cw, float ch) {
            carPath.rewind();
            float l = cx - cw * 0.5f, r = cx + cw * 0.5f;
            float t = cy - ch * 0.5f, b = cy + ch * 0.5f;
            rf.set(l, t, r, b);
            carPath.addRoundRect(rf, cw * 0.42f, cw * 0.42f, Path.Direction.CW);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 10 || h <= 10) return;

            float lo = lowPsi(prefs), hi = highPsi(prefs);
            int ht = highTemp(prefs);

            float cx = w * 0.5f, cy = h * 0.5f;
            float carW = Math.min(w * 0.22f, h * 0.34f);
            float carH = Math.min(h * 0.72f, carW * 2.15f);
            if (cachedW != w || cachedH != h) {
                cachedW = w;
                cachedH = h;
                buildCarPath(cx, cy, carW, carH);
            }

            // Silueta limpia del carro al centro
            pFill.setStyle(Paint.Style.FILL);
            pFill.setColor(light ? 0x260C1118 : 0x26FFFFFF);
            c.drawPath(carPath, pFill);
            pStroke.setColor(light ? 0x660C1118 : 0x70FFFFFF);
            pStroke.setStrokeWidth(Math.max(1.2f, 1.5f * s));
            c.drawPath(carPath, pStroke);

            // Parabrisas y vidrio trasero
            pFill.setColor(light ? 0x330C1118 : 0x33A5C8FF);
            rf.set(cx - carW * 0.34f, cy - carH * 0.24f, cx + carW * 0.34f, cy - carH * 0.05f);
            c.drawRoundRect(rf, carW * 0.12f, carW * 0.12f, pFill);
            rf.set(cx - carW * 0.30f, cy + carH * 0.12f, cx + carW * 0.30f, cy + carH * 0.27f);
            c.drawRoundRect(rf, carW * 0.10f, carW * 0.10f, pFill);

            // 4 llantas y 4 tarjetas de presion
            float gapX = Math.max(8f * s, carW * 0.30f);
            float cardW = Math.max(60f * s, (w - carW - gapX * 2f) * 0.48f);
            float cardH = Math.max(54f * s, (h - 12f * s) * 0.46f);
            float rad = 14f * s;

            float leftX = Math.max(2f * s, cx - carW * 0.5f - gapX - cardW);
            float rightX = Math.min(w - cardW - 2f * s, cx + carW * 0.5f + gapX);
            float topY = Math.max(2f * s, cy - cardH - 5f * s);
            float botY = Math.min(h - cardH - 2f * s, cy + 5f * s);

            drawWheelBox(c, FL, leftX, topY, cardW, cardH, rad, cx - carW * 0.52f, cy - carH * 0.28f, lo, hi, ht);
            drawWheelBox(c, FR, rightX, topY, cardW, cardH, rad, cx + carW * 0.52f, cy - carH * 0.28f, lo, hi, ht);
            drawWheelBox(c, RL, leftX, botY, cardW, cardH, rad, cx - carW * 0.52f, cy + carH * 0.28f, lo, hi, ht);
            drawWheelBox(c, RR, rightX, botY, cardW, cardH, rad, cx + carW * 0.52f, cy + carH * 0.28f, lo, hi, ht);
        }

        private void drawWheelBox(Canvas c, int pos, float x, float y, float w, float h, float rad,
                                  float wx, float wy, float lo, float hi, int ht) {
            Tire t = TIRES[pos];
            int st = t.state(lo, hi, ht);
            int accent = st == STATE_ALERT ? 0xFFEF4444
                : st == STATE_WARN ? 0xFFF59E0B
                : st == STATE_OK ? (light ? 0xFF15803D : 0xFF22C55E)
                : (light ? 0xFF64748B : 0xFF94A3B8);

            // Rueda pintada al costado de la silueta
            float rw = Math.max(4f * s, 5.5f * s), rh = Math.max(12f * s, 16f * s);
            pFill.setColor(accent);
            rf.set(wx - rw * 0.5f, wy - rh * 0.5f, wx + rw * 0.5f, wy + rh * 0.5f);
            c.drawRoundRect(rf, rw * 0.4f, rw * 0.4f, pFill);

            // Tarjeta vidrio
            int fillCol = st == STATE_ALERT ? (light ? 0x38EF4444 : 0x45EF4444)
                : st == STATE_WARN ? (light ? 0x30F59E0B : 0x38F59E0B)
                : (light ? 0x66FFFFFF : 0x22FFFFFF);
            pFill.setColor(fillCol);
            rf.set(x, y, x + w, y + h);
            c.drawRoundRect(rf, rad, rad, pFill);

            pStroke.setColor(st == STATE_ALERT || st == STATE_WARN ? accent : (light ? 0x99FFFFFF : 0x44FFFFFF));
            pStroke.setStrokeWidth(Math.max(1.2f, (st == STATE_ALERT ? 2.2f : 1.2f) * s));
            c.drawRoundRect(rf, rad, rad, pStroke);

            float midX = x + w * 0.5f;
            pTag.setTextSize(Math.min(11f * s, h * 0.18f));
            pTag.setColor(accent);
            c.drawText(SHORT_NAMES[pos], midX, y + h * 0.24f, pTag);

            pBig.setTextSize(Math.min(20f * s, Math.min(h * 0.34f, w * 0.24f)));
            pBig.setColor(Cristal.text(light));
            String pStr = t.hasData() ? String.format(Locale.US, "%.1f", t.psi) : "--";
            c.drawText(pStr, midX, y + h * 0.62f, pBig);

            pSub.setTextSize(Math.min(11.5f * s, h * 0.19f));
            pSub.setColor(st == STATE_ALERT ? accent : Cristal.muted(light));
            String sub;
            if (st == STATE_ALERT) {
                sub = t.issueText(lo, hi, ht);
            } else if (t.hasData() && t.tempC != Integer.MIN_VALUE) {
                sub = "PSI · " + t.tempC + "°C";
            } else {
                sub = "PSI";
            }
            c.drawText(sub, midX, y + h * 0.87f, pSub);
        }
    }
}
