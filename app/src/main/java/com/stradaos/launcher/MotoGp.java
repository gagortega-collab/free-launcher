package com.stradaos.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Tema dedicado de motocicleta: Moto GP (Edicion TFT · Suzuki Gixxer 250 / Lenovo Z5 18.7:9).
 * Totalmente independiente de Cristal y temas de carro:
 * - Barra superior 40 dp con OBD2, Clima/Pico y Placa, MIL, proximo giro, mensajes, reloj/bateria,
 *   Auto/Noche/Dia solar y accesos compactos a Apps y Ajustes.
 * - Area principal con transicion fluida mapMix (100% cluster <-> 55/45 split-screen con Mapa Hibrido).
 * - Solo 2 modos de cluster: TFT (MotoClusterView) <-> Mario SMB3 (MarioSpeedometerView real).
 * - Banner prioritario de fotomultas (SpeedCameraMonitor) + Banner de WhatsApp (MsgCenter).
 * - Fila OBD2 (Combustible Virtual barra+%, Aceite SOCS °C, Bateria V) y Dock de 4 botones para guantes.
 * - Menu OBD con Mini-HUD persistente y bloqueo > 5 km/h.
 */
final class MotoGp {

    static final String ID = "moto_gp";

    private MotoGp() { }

    static int base(boolean light) { return light ? 0xFFFFFFFF : 0xFF000000; }

    interface Host {
        void onOpenSettings();
        void onOpenObdSettings();
        void onOpenApps();
        void onOpenPicoYPlaca();
        void onOpenNavSearch();
        void onOpenMessages();
        void onMediaPlayPause();
        void onMediaNext();
        void onRecenterMap();
        void onMapSlotChanged(boolean visible, FrameLayout mapSlot);
        void onToast(String msg);
    }

    /** Miniatura para Apariencia -> Estilo (dibuja el tablero TFT curvo-conico). */
    static final class Thumb extends View {
        boolean selected;
        private final boolean portrait, light;
        private final float s;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final Path arc = new Path();

        Thumb(Context c, float s, boolean portrait, boolean light) {
            super(c);
            this.s = s;
            this.portrait = portrait;
            this.light = light;
        }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            int h = Math.round(w * (portrait ? 0.72f : 0.48f));
            setMeasuredDimension(w, Math.max(Math.round(72 * s), h));
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float rad = 10 * s;
            rf.set(0, 0, w, h);
            p.setStyle(Paint.Style.FILL);
            p.setColor(light ? 0xFFFFFFFF : 0xFF000000);
            c.drawRoundRect(rf, rad, rad, p);

            // Top bar mini
            p.setColor(light ? 0xFFE4E9F1 : 0xFF0C1017);
            c.drawRect(0, 0, w, h * 0.16f, p);

            // Cinta curvo-conica TFT simplificada
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setStrokeWidth(Math.max(4f, h * 0.08f));
            arc.rewind();
            arc.moveTo(w * 0.16f, h * 0.62f);
            arc.quadTo(w * 0.12f, h * 0.28f, w * 0.34f, h * 0.28f);
            arc.lineTo(w * 0.74f, h * 0.25f);
            p.setColor(light ? 0xFF1B4F72 : 0xFFB9CAD8);
            c.drawPath(arc, p);

            // Zona ambar y roja
            p.setColor(0xFFF59E0B);
            c.drawLine(w * 0.74f, h * 0.25f, w * 0.83f, h * 0.24f, p);
            p.setColor(0xFFFF2A3C);
            c.drawLine(w * 0.83f, h * 0.24f, w * 0.92f, h * 0.23f, p);

            // Velocidad y marcha
            p.setStyle(Paint.Style.FILL);
            p.setColor(light ? 0xFF000000 : 0xFFFFFFFF);
            p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD_ITALIC));
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(h * 0.28f);
            c.drawText("72", w * 0.50f, h * 0.60f, p);
            p.setColor(0xFF35E26B);
            p.setTextSize(h * 0.20f);
            c.drawText("4", w * 0.78f, h * 0.58f, p);

            // Fila OBD + dock mini
            p.setColor(light ? 0xFFF1F4F8 : 0xFF121822);
            rf.set(w * 0.06f, h * 0.76f, w * 0.94f, h * 0.92f);
            c.drawRoundRect(rf, 4 * s, 4 * s, p);

            if (selected) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.5f * s);
                p.setColor(0xFF18C8FF);
                rf.set(1.5f * s, 1.5f * s, w - 1.5f * s, h - 1.5f * s);
                c.drawRoundRect(rf, rad, rad, p);
            }
        }
    }

    /** Vista raiz completa del tema Moto GP (Edicion TFT). */
    static final class Dashboard extends FrameLayout {

        private final Context ctx;
        private final float dp;
        private final MotoTelemetry tel;
        private final Host host;
        private final Handler h = new Handler(Looper.getMainLooper());

        private boolean dayMode;
        private boolean mapVisible;
        private float mapMix;
        private ValueAnimator mapAnim;
        private int tripCycleIdx;
        private int clusterMode; // 0 = TFT, 1 = Mario SMB3
        private boolean isPlaying;
        private String trackTitle = "Sin música";
        private boolean camDangerPulse;
        private SpeedCameraMonitor.CameraAlert lastCamAlert;

        // Contenedor principal (con padding seguro para notch Lenovo Z5)
        private LinearLayout rootCol;

        // Barra superior (40 dp)
        private LinearLayout topBar;
        private LinearLayout pillObd;
        private View obdDot;
        private TextView obdText;
        private TextView pillWeather;
        private TextView pillMil;
        private TextView pillNavTop;
        private TextView pillMsg;
        private TextView pillClock;
        private TextView btnDayNight;
        private TextView btnApps;
        private TextView btnSettings;

        // Area principal
        private LinearLayout mainArea;
        private LinearLayout leftCol;
        private LinearLayout rightCol;

        // Cluster box
        private FrameLayout clusterBox;
        private TextView btnTrip;
        private MotoClusterView tftView;
        private FrameLayout marioHolder;
        private MarioSpeedometerView marioView;
        private TextView marioHudSpd;
        private TextView marioHudGear;

        // Banner prioritario de fotomultas
        private LinearLayout camBanner;
        private TextView camLimitBadge;
        private TextView camTitle;
        private TextView camSub;
        private TextView camDist;

        // Fila OBD2
        private LinearLayout cardFuel, cardOil, cardBat;
        private TextView fuelLbl, fuelStatus, fuelPctText, fuelTag;
        private FrameLayout fuelBarTrack;
        private View fuelBarFill;
        private TextView oilLbl, oilStatus, oilVal;
        private TextView batLbl, batStatus, batVal;

        // Dock inferior guantes
        private LinearLayout btnMusicPlay;
        private TextView musicIcon, musicStateTxt, musicTrack;
        private final View[] eqBars = new View[3];
        private TextView btnMusicNext;
        private TextView btnClusterMode;
        private TextView btnToggleMap;

        // Columna derecha (Mapa Hibrido)
        private LinearLayout turnCard;
        private TextView turnArrow, turnDist, turnStreet;
        private FrameLayout mapBox;
        private FrameLayout mapSlot;
        private TextView mapSourceTag;
        private TextView fabSearch, fabCenter, fabObd;

        // Overlay OBD + Banner WhatsApp
        private MotoObdOverlay obdOverlay;
        private MsgCenter.BannerView msgBanner;

        // Ticker 1 Hz para reloj/bateria + pulso fotomultas + animacion eq
        private final Runnable uiTicker = new Runnable() {
            int eqStep;
            @Override public void run() {
                updateClockAndBattery();
                if (isPlaying) {
                    eqStep++;
                    int[] h1 = { 4, 10, 6, 9 };
                    int[] h2 = { 9, 5, 10, 4 };
                    int[] h3 = { 6, 9, 4, 10 };
                    setEqBarH(0, h1[eqStep & 3]);
                    setEqBarH(1, h2[eqStep & 3]);
                    setEqBarH(2, h3[eqStep & 3]);
                }
                if (lastCamAlert != null && lastCamAlert.level == SpeedCameraMonitor.ALERT_RED) {
                    camDangerPulse = !camDangerPulse;
                    styleCamBanner(lastCamAlert);
                }
                // Re-evalua modo AUTO por hora solar
                if ("auto".equals(tel.getDayModePref())) {
                    boolean wantDay = tel.isDayActive();
                    if (wantDay != dayMode) applyPalette(wantDay);
                }
                if (obdOverlay != null && obdOverlay.isOpen()) obdOverlay.refreshLive();
                h.postDelayed(this, 650L);
            }
        };

        Dashboard(Context c, MotoTelemetry telemetry, Host host, int safeLeftPx, int safeRightPx) {
            super(c);
            this.ctx = c;
            this.dp = c.getResources().getDisplayMetrics().density;
            this.tel = telemetry;
            this.host = host;
            this.clusterMode = tel.getClusterMode();
            this.dayMode = tel.isDayActive();

            rootCol = new LinearLayout(c);
            rootCol.setOrientation(LinearLayout.VERTICAL);
            rootCol.setPadding(Math.max(0, safeLeftPx), 0, Math.max(0, safeRightPx), 0);
            addView(rootCol, new LayoutParams(-1, -1));

            buildTopBar(c);
            buildMainArea(c);

            obdOverlay = new MotoObdOverlay(c, tel, new MotoObdOverlay.Callback() {
                @Override public void onClose() { syncAll(); }
                @Override public void onOpenObdSettings() { if (Dashboard.this.host != null) Dashboard.this.host.onOpenObdSettings(); }
                @Override public void onToast(String msg) { if (Dashboard.this.host != null) Dashboard.this.host.onToast(msg); }
                @Override public void onStateChanged() { syncAll(); }
            });
            addView(obdOverlay, new LayoutParams(-1, -1));

            applyMapLayout(0f);
            applyClusterMode();
            applyPalette(dayMode);
            syncAll();
            tftView.startIgnitionSweep();
        }

        private int px(float d) { return Math.round(d * dp); }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            h.removeCallbacks(uiTicker);
            h.post(uiTicker);
        }

        @Override protected void onDetachedFromWindow() {
            h.removeCallbacks(uiTicker);
            if (mapAnim != null) { mapAnim.cancel(); mapAnim = null; }
            super.onDetachedFromWindow();
        }

        private void buildTopBar(Context c) {
            topBar = new LinearLayout(c);
            topBar.setOrientation(LinearLayout.HORIZONTAL);
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            topBar.setPadding(px(8), px(4), px(8), px(4));

            // Grupo Izquierdo
            LinearLayout left = new LinearLayout(c);
            left.setOrientation(LinearLayout.HORIZONTAL);
            left.setGravity(Gravity.CENTER_VERTICAL);

            pillObd = new LinearLayout(c);
            pillObd.setOrientation(LinearLayout.HORIZONTAL);
            pillObd.setGravity(Gravity.CENTER_VERTICAL);
            pillObd.setPadding(px(8), 0, px(9), 0);
            obdDot = new View(c);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(px(8), px(8));
            dlp.rightMargin = px(5);
            pillObd.addView(obdDot, dlp);
            obdText = mkText(c, "SOLO GPS", 11.5f, true);
            pillObd.addView(obdText);
            pillObd.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_MOTO, dayMode); }
            });
            left.addView(pillObd, pillLp(false));

            pillWeather = mkText(c, "Bogotá · Sin Pico y Placa", 11.5f, true);
            pillWeather.setGravity(Gravity.CENTER_VERTICAL);
            pillWeather.setPadding(px(9), 0, px(9), 0);
            pillWeather.setSingleLine(true);
            pillWeather.setEllipsize(TextUtils.TruncateAt.END);
            pillWeather.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenPicoYPlaca(); }
            });
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, px(30), 1f);
            wlp.leftMargin = px(6);
            left.addView(pillWeather, wlp);

            pillMil = mkText(c, "⚠ MIL", 11.5f, true);
            pillMil.setGravity(Gravity.CENTER);
            pillMil.setPadding(px(8), 0, px(8), 0);
            pillMil.setVisibility(GONE);
            pillMil.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_DIAG, dayMode); }
            });
            left.addView(pillMil, pillLp(true));

            topBar.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

            // Grupo Derecho
            LinearLayout right = new LinearLayout(c);
            right.setOrientation(LinearLayout.HORIZONTAL);
            right.setGravity(Gravity.CENTER_VERTICAL);

            pillNavTop = mkText(c, "🗺 MAPA", 11.5f, true);
            pillNavTop.setGravity(Gravity.CENTER_VERTICAL);
            pillNavTop.setPadding(px(9), 0, px(9), 0);
            pillNavTop.setSingleLine(true);
            pillNavTop.setMaxWidth(px(185));
            pillNavTop.setEllipsize(TextUtils.TruncateAt.END);
            pillNavTop.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { toggleMap(); }
            });
            right.addView(pillNavTop, pillLp(true));

            pillMsg = mkText(c, "💬", 11.5f, true);
            pillMsg.setGravity(Gravity.CENTER);
            pillMsg.setPadding(px(8), 0, px(8), 0);
            pillMsg.setVisibility(GONE);
            pillMsg.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenMessages(); }
            });
            right.addView(pillMsg, pillLp(true));

            pillClock = mkText(c, "10:40 · 84%", 11.5f, true);
            pillClock.setGravity(Gravity.CENTER);
            pillClock.setPadding(px(8), 0, px(8), 0);
            right.addView(pillClock, pillLp(true));

            btnDayNight = mkText(c, "AUTO", 11f, true);
            btnDayNight.setGravity(Gravity.CENTER);
            btnDayNight.setPadding(px(8), 0, px(8), 0);
            btnDayNight.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    tel.cycleDayModePref();
                    applyPalette(tel.isDayActive());
                }
            });
            right.addView(btnDayNight, pillLp(true));

            // Botones compactos Apps y Ajustes (decision usuario #1)
            btnApps = mkText(c, "⊞", 15f, true);
            btnApps.setGravity(Gravity.CENTER);
            btnApps.setContentDescription("Aplicaciones");
            btnApps.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenApps(); }
            });
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(px(34), px(30));
            alp.leftMargin = px(5);
            right.addView(btnApps, alp);

            btnSettings = mkText(c, "⚙", 15f, true);
            btnSettings.setGravity(Gravity.CENTER);
            btnSettings.setContentDescription("Ajustes");
            btnSettings.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenSettings(); }
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(px(34), px(30));
            slp.leftMargin = px(5);
            right.addView(btnSettings, slp);

            topBar.addView(right, new LinearLayout.LayoutParams(-2, -2));
            rootCol.addView(topBar, new LinearLayout.LayoutParams(-1, px(40)));
        }

        private LinearLayout.LayoutParams pillLp(boolean leftGap) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(30));
            if (leftGap) lp.leftMargin = px(5);
            return lp;
        }

        private void buildMainArea(Context c) {
            mainArea = new LinearLayout(c);
            mainArea.setOrientation(LinearLayout.HORIZONTAL);
            mainArea.setPadding(px(8), px(6), px(8), px(6));

            // === COLUMNA IZQUIERDA (Cluster + OBD + Dock guantes) ===
            leftCol = new LinearLayout(c);
            leftCol.setOrientation(LinearLayout.VERTICAL);

            // 1. Contenedor de Cluster
            clusterBox = new FrameLayout(c);
            clusterBox.setClipToPadding(true);

            tftView = new MotoClusterView(c);
            clusterBox.addView(tftView, new LayoutParams(-1, -1));

            // Modo 1: Mario SMB3 real (atlas NES 247x62 + umbrales aprobados 30/55/85/130)
            marioHolder = new FrameLayout(c);
            marioHolder.setVisibility(GONE);
            marioView = new MarioSpeedometerView(c);
            marioHolder.addView(marioView, new LayoutParams(-1, -1));

            LinearLayout marioHud = new LinearLayout(c);
            marioHud.setOrientation(LinearLayout.VERTICAL);
            marioHud.setGravity(Gravity.CENTER_HORIZONTAL);
            marioHud.setPadding(0, px(12), 0, 0);
            marioHudSpd = mkText(c, "0 KM/H", 34f, true);
            marioHudSpd.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            marioHudGear = mkText(c, "MARCHA N", 13f, true);
            marioHudGear.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            marioHud.addView(marioHudSpd);
            marioHud.addView(marioHudGear);
            LayoutParams mhlp = new LayoutParams(-2, -2);
            mhlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            marioHolder.addView(marioHud, mhlp);
            clusterBox.addView(marioHolder, new LayoutParams(-1, -1));

            // Boton TRIP discreto arriba-izquierda
            btnTrip = mkText(c, "TRIP 1  0.0 km", 12.5f, true);
            btnTrip.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            btnTrip.setPadding(px(10), px(6), px(10), px(6));
            btnTrip.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    tripCycleIdx = (tripCycleIdx + 1) % 4;
                    updateTripLabel();
                }
            });
            LayoutParams trlp = new LayoutParams(-2, -2);
            trlp.gravity = Gravity.TOP | Gravity.LEFT;
            trlp.leftMargin = px(8);
            trlp.topMargin = px(4);
            clusterBox.addView(btnTrip, trlp);

            // Banner prioritario de fotomultas (base del cluster)
            buildCamBanner(c);
            LayoutParams cblp = new LayoutParams(-1, -2);
            cblp.gravity = Gravity.BOTTOM;
            cblp.setMargins(px(8), 0, px(8), px(8));
            clusterBox.addView(camBanner, cblp);

            leftCol.addView(clusterBox, new LinearLayout.LayoutParams(-1, 0, 1f));

            // 2. Fila de Telemetria OBD2 (56 dp)
            LinearLayout obdRow = buildObdRow(c);
            LinearLayout.LayoutParams orlp = new LinearLayout.LayoutParams(-1, px(56));
            orlp.topMargin = px(6);
            leftCol.addView(obdRow, orlp);

            // 3. Dock inferior guantes (54 dp)
            LinearLayout dock = buildGloveDock(c);
            LinearLayout.LayoutParams dklp = new LinearLayout.LayoutParams(-1, px(54));
            dklp.topMargin = px(6);
            leftCol.addView(dock, dklp);

            mainArea.addView(leftCol, new LinearLayout.LayoutParams(0, -1, 100f));

            // === COLUMNA DERECHA (Mapa Hibrido colapsable) ===
            rightCol = new LinearLayout(c);
            rightCol.setOrientation(LinearLayout.VERTICAL);
            rightCol.setVisibility(GONE);

            // Tarjeta de proximo giro (64 dp)
            turnCard = new LinearLayout(c);
            turnCard.setOrientation(LinearLayout.HORIZONTAL);
            turnCard.setGravity(Gravity.CENTER_VERTICAL);
            turnCard.setPadding(px(10), px(6), px(10), px(6));
            turnCard.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenNavSearch(); }
            });

            turnArrow = mkText(c, "🔍", 22f, true);
            turnArrow.setGravity(Gravity.CENTER);
            turnCard.addView(turnArrow, new LinearLayout.LayoutParams(px(40), px(40)));

            LinearLayout tcol = new LinearLayout(c);
            tcol.setOrientation(LinearLayout.VERTICAL);
            tcol.setPadding(px(10), 0, 0, 0);
            turnDist = mkText(c, "Ir a…", 17f, true);
            turnStreet = mkText(c, "Tocar para buscar destino", 12f, true);
            turnStreet.setSingleLine(true);
            turnStreet.setEllipsize(TextUtils.TruncateAt.END);
            tcol.addView(turnDist);
            tcol.addView(turnStreet);
            turnCard.addView(tcol, new LinearLayout.LayoutParams(0, -2, 1f));

            rightCol.addView(turnCard, new LinearLayout.LayoutParams(-1, px(62)));

            // Contenedor Mapa Hibrido (Google Maps SDK / OSM Offline)
            mapBox = new FrameLayout(c);
            mapBox.setFocusable(false);
            mapBox.setFocusableInTouchMode(false);

            mapSlot = new FrameLayout(c);
            mapSlot.setFocusable(false);
            mapSlot.setFocusableInTouchMode(false);
            mapBox.addView(mapSlot, new LayoutParams(-1, -1));

            mapSourceTag = mkText(c, "GOOGLE MAPS · TRÁFICO VIVO", 10f, true);
            mapSourceTag.setTextColor(0xFFFFFFFF);
            mapSourceTag.setPadding(px(8), px(3), px(8), px(3));
            mapSourceTag.setBackground(boxBg(0xCC000000, 0xFF35445A, 6, 1));
            LayoutParams mslp = new LayoutParams(-2, -2);
            mslp.gravity = Gravity.TOP | Gravity.LEFT;
            mslp.setMargins(px(8), px(8), 0, 0);
            mapBox.addView(mapSourceTag, mslp);

            // FABs flotantes para guantes (Buscar, Centrar, OBD)
            LinearLayout fabs = new LinearLayout(c);
            fabs.setOrientation(LinearLayout.HORIZONTAL);
            fabSearch = mkFab(c, "🔍", new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenNavSearch(); }
            });
            fabCenter = mkFab(c, "◎", new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onRecenterMap(); }
            });
            fabObd = mkFab(c, "⚙ OBD", new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_DIAG, dayMode); }
            });
            fabs.addView(fabSearch, fabLp(false));
            fabs.addView(fabCenter, fabLp(true));
            fabs.addView(fabObd, fabLp(true));
            LayoutParams flp = new LayoutParams(-2, -2);
            flp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
            flp.setMargins(0, 0, px(8), px(8));
            mapBox.addView(fabs, flp);

            LinearLayout.LayoutParams mblp = new LinearLayout.LayoutParams(-1, 0, 1f);
            mblp.topMargin = px(6);
            rightCol.addView(mapBox, mblp);

            mainArea.addView(rightCol, new LinearLayout.LayoutParams(0, -1, 0f));
            rootCol.addView(mainArea, new LinearLayout.LayoutParams(-1, 0, 1f));
        }

        private TextView mkFab(Context c, String label, OnClickListener l) {
            TextView b = mkText(c, label, 12.5f, true);
            b.setTextColor(0xFFFFFFFF);
            b.setGravity(Gravity.CENTER);
            b.setPadding(px(12), 0, px(12), 0);
            b.setBackground(boxBg(0xEB0C1017, 0xFF39465C, 10, 2));
            b.setOnClickListener(l);
            return b;
        }

        private LinearLayout.LayoutParams fabLp(boolean gap) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(42));
            if (gap) lp.leftMargin = px(6);
            return lp;
        }

        private void buildCamBanner(Context c) {
            camBanner = new LinearLayout(c);
            camBanner.setOrientation(LinearLayout.HORIZONTAL);
            camBanner.setGravity(Gravity.CENTER_VERTICAL);
            camBanner.setPadding(px(12), px(8), px(12), px(8));
            camBanner.setVisibility(GONE);

            camLimitBadge = mkText(c, "50", 17f, true);
            camLimitBadge.setTextColor(0xFF000000);
            camLimitBadge.setGravity(Gravity.CENTER);
            GradientDrawable circ = new GradientDrawable();
            circ.setShape(GradientDrawable.OVAL);
            circ.setColor(0xFFFFFFFF);
            circ.setStroke(px(4), 0xFFD90429);
            camLimitBadge.setBackground(circ);
            camBanner.addView(camLimitBadge, new LinearLayout.LayoutParams(px(42), px(42)));

            LinearLayout info = new LinearLayout(c);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(px(10), 0, px(10), 0);
            camTitle = mkText(c, "FOTOMULTA ADELANTE", 13.5f, true);
            camSub = mkText(c, "", 11.5f, true);
            camSub.setSingleLine(true);
            camSub.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(camTitle);
            info.addView(camSub);
            camBanner.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

            camDist = mkText(c, "180 m", 19f, true);
            camBanner.addView(camDist);
        }

        private LinearLayout buildObdRow(Context c) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);

            // 1. Combustible Virtual (weight 1.45, barra grafica + % abajo, SIN litros)
            cardFuel = new LinearLayout(c);
            cardFuel.setOrientation(LinearLayout.VERTICAL);
            cardFuel.setPadding(px(10), px(5), px(10), px(5));
            cardFuel.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_MOTO, dayMode); }
            });
            LinearLayout fTop = new LinearLayout(c);
            fTop.setOrientation(LinearLayout.HORIZONTAL);
            fuelLbl = mkText(c, "⛽ COMBUSTIBLE", 10f, true);
            fuelStatus = mkText(c, "OK", 10f, true);
            fTop.addView(fuelLbl, new LinearLayout.LayoutParams(0, -2, 1f));
            fTop.addView(fuelStatus);
            cardFuel.addView(fTop);

            fuelBarTrack = new FrameLayout(c);
            fuelBarFill = new View(c);
            fuelBarTrack.addView(fuelBarFill, new LayoutParams(px(60), -1));
            LinearLayout.LayoutParams ftlp = new LinearLayout.LayoutParams(-1, px(10));
            ftlp.topMargin = px(3);
            ftlp.bottomMargin = px(3);
            cardFuel.addView(fuelBarTrack, ftlp);

            LinearLayout fBot = new LinearLayout(c);
            fBot.setOrientation(LinearLayout.HORIZONTAL);
            fuelPctText = mkText(c, "75%", 11.5f, true);
            fuelTag = mkText(c, "VIRTUAL", 9.5f, true);
            fBot.addView(fuelPctText, new LinearLayout.LayoutParams(0, -2, 1f));
            fBot.addView(fuelTag);
            cardFuel.addView(fBot);
            row.addView(cardFuel, new LinearLayout.LayoutParams(0, -1, 1.45f));

            // 2. Aceite SOCS (weight 1.0)
            cardOil = new LinearLayout(c);
            cardOil.setOrientation(LinearLayout.VERTICAL);
            cardOil.setPadding(px(10), px(5), px(10), px(5));
            cardOil.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_MOTO, dayMode); }
            });
            LinearLayout oTop = new LinearLayout(c);
            oTop.setOrientation(LinearLayout.HORIZONTAL);
            oilLbl = mkText(c, "ACEITE SOCS", 10f, true);
            oilStatus = mkText(c, "OK", 10f, true);
            oTop.addView(oilLbl, new LinearLayout.LayoutParams(0, -2, 1f));
            oTop.addView(oilStatus);
            cardOil.addView(oTop);
            oilVal = mkText(c, "-- °C", 17f, true);
            oilVal.setPadding(0, px(4), 0, 0);
            cardOil.addView(oilVal);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, -1, 1f);
            olp.leftMargin = px(7);
            row.addView(cardOil, olp);

            // 3. Bateria (weight 1.0)
            cardBat = new LinearLayout(c);
            cardBat.setOrientation(LinearLayout.VERTICAL);
            cardBat.setPadding(px(10), px(5), px(10), px(5));
            cardBat.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_MOTO, dayMode); }
            });
            LinearLayout bTop = new LinearLayout(c);
            bTop.setOrientation(LinearLayout.HORIZONTAL);
            batLbl = mkText(c, "BATERÍA", 10f, true);
            batStatus = mkText(c, "OK", 10f, true);
            bTop.addView(batLbl, new LinearLayout.LayoutParams(0, -2, 1f));
            bTop.addView(batStatus);
            cardBat.addView(bTop);
            batVal = mkText(c, "-- V", 17f, true);
            batVal.setPadding(0, px(4), 0, 0);
            cardBat.addView(batVal);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -1, 1f);
            blp.leftMargin = px(7);
            row.addView(cardBat, blp);

            return row;
        }

        private LinearLayout buildGloveDock(Context c) {
            LinearLayout dock = new LinearLayout(c);
            dock.setOrientation(LinearLayout.HORIZONTAL);

            // 1. Musica Play/Pausa (weight 1.55, borde cian)
            btnMusicPlay = new LinearLayout(c);
            btnMusicPlay.setOrientation(LinearLayout.HORIZONTAL);
            btnMusicPlay.setGravity(Gravity.CENTER_VERTICAL);
            btnMusicPlay.setPadding(px(10), 0, px(10), 0);
            btnMusicPlay.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onMediaPlayPause(); }
            });

            musicIcon = mkText(c, "▶", 17f, true);
            musicIcon.setPadding(0, 0, px(8), 0);
            btnMusicPlay.addView(musicIcon);

            LinearLayout mCol = new LinearLayout(c);
            mCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout mTop = new LinearLayout(c);
            mTop.setOrientation(LinearLayout.HORIZONTAL);
            mTop.setGravity(Gravity.CENTER_VERTICAL);
            musicStateTxt = mkText(c, "PAUSA", 10f, true);
            mTop.addView(musicStateTxt);

            LinearLayout eqBox = new LinearLayout(c);
            eqBox.setOrientation(LinearLayout.HORIZONTAL);
            eqBox.setGravity(Gravity.BOTTOM);
            eqBox.setPadding(px(5), 0, 0, 0);
            for (int i = 0; i < 3; i++) {
                View b = new View(c);
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(px(2.5f), px(4));
                if (i > 0) elp.leftMargin = px(2);
                eqBox.addView(b, elp);
                eqBars[i] = b;
            }
            mTop.addView(eqBox, new LinearLayout.LayoutParams(-2, px(11)));
            mCol.addView(mTop);

            musicTrack = mkText(c, "Sin música", 12f, true);
            musicTrack.setSingleLine(true);
            musicTrack.setEllipsize(TextUtils.TruncateAt.END);
            mCol.addView(musicTrack);
            btnMusicPlay.addView(mCol, new LinearLayout.LayoutParams(0, -2, 1f));
            dock.addView(btnMusicPlay, new LinearLayout.LayoutParams(0, -1, 1.55f));

            // 2. Siguiente pista (weight 0.80)
            btnMusicNext = mkText(c, "⏭ SIG.", 13f, true);
            btnMusicNext.setGravity(Gravity.CENTER);
            btnMusicNext.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onMediaNext(); }
            });
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, -1, 0.80f);
            nlp.leftMargin = px(7);
            dock.addView(btnMusicNext, nlp);

            // 3. Conmutador de Cluster (weight 1.15, borde amarillo, logica vista destino)
            btnClusterMode = mkText(c, "🍄 MARIO SMB3", 12.5f, true);
            btnClusterMode.setGravity(Gravity.CENTER);
            btnClusterMode.setSingleLine(true);
            btnClusterMode.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    clusterMode = (clusterMode == 0) ? 1 : 0;
                    tel.setClusterMode(clusterMode);
                    applyClusterMode();
                }
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -1, 1.15f);
            clp.leftMargin = px(7);
            dock.addView(btnClusterMode, clp);

            // 4. Conmutador de Mapa (weight 0.95, borde cian)
            btnToggleMap = mkText(c, "🗺 MAPA", 12.5f, true);
            btnToggleMap.setGravity(Gravity.CENTER);
            btnToggleMap.setSingleLine(true);
            btnToggleMap.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { toggleMap(); }
            });
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, -1, 0.95f);
            mlp.leftMargin = px(7);
            dock.addView(btnToggleMap, mlp);

            return dock;
        }

        private void setEqBarH(int idx, int hDp) {
            View b = eqBars[idx];
            if (b == null) return;
            ViewGroup.LayoutParams lp = b.getLayoutParams();
            lp.height = px(hDp);
            b.setLayoutParams(lp);
        }

        private void applyClusterMode() {
            boolean isMario = (clusterMode == 1);
            tftView.setVisibility(isMario ? GONE : VISIBLE);
            marioHolder.setVisibility(isMario ? VISIBLE : GONE);
            // Boton muestra siempre la vista DESTINO
            btnClusterMode.setText(isMario ? "🏁 TFT" : "🍄 MARIO SMB3");
        }

        void toggleMap() {
            setMapVisible(!mapVisible);
        }

        void setMapVisible(boolean show) {
            if (mapVisible == show) return;
            mapVisible = show;
            btnToggleMap.setText(mapVisible ? "🗺 OCULTAR" : "🗺 MAPA");
            if (mapVisible) {
                rightCol.setVisibility(VISIBLE);
                if (host != null) host.onMapSlotChanged(true, mapSlot);
            }
            if (mapAnim != null) mapAnim.cancel();
            mapAnim = ValueAnimator.ofFloat(mapMix, mapVisible ? 1f : 0f);
            mapAnim.setDuration(320L);
            mapAnim.setInterpolator(new DecelerateInterpolator());
            mapAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    mapMix = (Float) a.getAnimatedValue();
                    applyMapLayout(mapMix);
                    if (!mapVisible && mapMix <= 0.01f) {
                        rightCol.setVisibility(GONE);
                        if (host != null) host.onMapSlotChanged(false, mapSlot);
                    }
                }
            });
            mapAnim.start();
        }

        private void applyMapLayout(float mix) {
            float rightW = mix * 45f;
            float leftW = 100f - rightW;
            LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) leftCol.getLayoutParams();
            llp.weight = leftW;
            leftCol.setLayoutParams(llp);

            LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) rightCol.getLayoutParams();
            rlp.weight = rightW;
            rlp.leftMargin = Math.round(mix * px(8));
            rightCol.setLayoutParams(rlp);
            rightCol.setAlpha(mix > 0.02f ? Math.min(1f, mix * 1.25f) : 0f);

            tftView.setMapMix(mix);
        }

        FrameLayout getMapSlot() { return mapSlot; }
        boolean isMapVisible() { return mapVisible; }

        void applyPalette(boolean day) {
            dayMode = day;
            int bgScreen = day ? 0xFFFFFFFF : 0xFF000000;
            int bgCard = day ? 0xFFF1F4F8 : 0xFF0C1017;
            int border = day ? 0xFF1D2430 : 0xFF252E3D;
            int txt = day ? 0xFF000000 : 0xFFFFFFFF;
            int dim = day ? 0xFF3D4859 : 0xFF9AA7BC;
            int cyan = day ? 0xFF0077B6 : 0xFF18C8FF;
            int yellow = day ? 0xFFC98A00 : 0xFFF4C430;
            int amber = day ? 0xFFD48200 : 0xFFFFB020;

            setBackgroundColor(bgScreen);
            rootCol.setBackgroundColor(bgScreen);
            topBar.setBackgroundColor(bgScreen);

            pillObd.setBackground(boxBg(bgCard, border, 8, 1));
            obdText.setTextColor(txt);
            pillWeather.setBackground(boxBg(bgCard, border, 8, 1));
            pillWeather.setTextColor(txt);
            pillMil.setBackground(boxBg(day ? 0xFFFFF3CD : 0xFF2B1D00, amber, 8, 1));
            pillMil.setTextColor(day ? 0xFF7A4400 : 0xFFFFCF5C);
            pillNavTop.setBackground(boxBg(bgCard, cyan, 8, 1));
            pillNavTop.setTextColor(txt);
            pillMsg.setBackground(boxBg(bgCard, 0xFF22C55E, 8, 1));
            pillMsg.setTextColor(txt);
            pillClock.setBackground(boxBg(bgCard, border, 8, 1));
            pillClock.setTextColor(txt);
            btnDayNight.setBackground(boxBg(bgCard, border, 8, 1));
            btnDayNight.setTextColor(txt);
            String prefM = tel.getDayModePref();
            btnDayNight.setText("auto".equals(prefM) ? (day ? "☀ AUTO" : "🌙 AUTO") : (day ? "☀ DÍA" : "🌙 NOCHE"));

            btnApps.setBackground(boxBg(bgCard, border, 8, 1));
            btnApps.setTextColor(txt);
            btnSettings.setBackground(boxBg(bgCard, border, 8, 1));
            btnSettings.setTextColor(txt);

            clusterBox.setBackground(boxBg(bgScreen, border, 14, 1));
            btnTrip.setTextColor(dim);
            tftView.setDayMode(day);

            marioHolder.setBackgroundColor(day ? 0xFF6CB4FF : 0xFF101B36);
            marioHudSpd.setTextColor(0xFFFFFFFF);
            marioHudGear.setTextColor(0xFFF8D800);

            cardFuel.setBackground(boxBg(bgCard, border, 10, 1));
            fuelLbl.setTextColor(dim);
            fuelPctText.setTextColor(txt);
            fuelTag.setTextColor(dim);
            fuelBarTrack.setBackground(boxBg(day ? 0xFFD4DCE8 : 0xFF1A222F, border, 5, 1));

            cardOil.setBackground(boxBg(bgCard, border, 10, 1));
            oilLbl.setTextColor(dim);
            oilVal.setTextColor(txt);

            cardBat.setBackground(boxBg(bgCard, border, 10, 1));
            batLbl.setTextColor(dim);
            batVal.setTextColor(txt);

            btnMusicPlay.setBackground(boxBg(bgCard, cyan, 11, 2));
            musicIcon.setTextColor(txt);
            musicStateTxt.setTextColor(cyan);
            musicTrack.setTextColor(txt);
            for (View b : eqBars) b.setBackgroundColor(cyan);

            btnMusicNext.setBackground(boxBg(bgCard, border, 11, 2));
            btnMusicNext.setTextColor(txt);

            btnClusterMode.setBackground(boxBg(bgCard, yellow, 11, 2));
            btnClusterMode.setTextColor(txt);

            btnToggleMap.setBackground(boxBg(bgCard, cyan, 11, 2));
            btnToggleMap.setTextColor(txt);

            turnCard.setBackground(boxBg(bgCard, cyan, 12, 2));
            turnArrow.setBackground(boxBg(cyan, cyan, 9, 0));
            turnArrow.setTextColor(0xFF000000);
            turnDist.setTextColor(txt);
            turnStreet.setTextColor(dim);

            mapBox.setBackground(boxBg(day ? 0xFFE9EEF5 : 0xFF0D1520, border, 12, 1));
            obdOverlay.applyTheme(day);
            syncAll();
        }

        /** Actualiza todos los indicadores en vivo desde MotoTelemetry. */
        void syncAll() {
            int green = dayMode ? 0xFF14963F : 0xFF35E26B;
            int amber = dayMode ? 0xFFD48200 : 0xFFFFB020;
            int red = dayMode ? 0xFFD90429 : 0xFFFF2A3C;
            int dim = dayMode ? 0xFF3D4859 : 0xFF9AA7BC;

            // OBD pill & MIL
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(tel.obdConnected ? green : 0xFF738096);
            obdDot.setBackground(dotBg);
            obdText.setText(tel.obdConnected ? "OBD2 2S" : "SOLO GPS");
            if (tel.milActive) {
                pillMil.setText("⚠ MIL " + tel.dtcCode);
                pillMil.setVisibility(VISIBLE);
            } else {
                pillMil.setVisibility(GONE);
            }

            // Cluster TFT + Mario real
            tftView.setTelemetry(tel.speedKmh, tel.rpm, tel.rpmEstimated, tel.gear, tel.speedLimit, tel.shiftLightRpm);
            marioView.setSpeedKmh(tel.speedKmh);
            marioHudSpd.setText(Math.round(tel.speedKmh) + " KM/H");
            marioHudGear.setText("MARCHA " + tel.gear);

            // Trip label
            updateTripLabel();

            // Combustible Virtual (barra + % sin litros)
            int f = Math.round(tel.fuelPct);
            fuelPctText.setText(f + "%");
            int trackW = fuelBarTrack.getWidth() > 0 ? fuelBarTrack.getWidth() : px(120);
            LayoutParams flp = (LayoutParams) fuelBarFill.getLayoutParams();
            flp.width = Math.max(0, Math.round(trackW * (f / 100f)));
            fuelBarFill.setLayoutParams(flp);
            if (f <= 18) {
                fuelBarFill.setBackgroundColor(red);
                fuelStatus.setText("RESERVA");
                fuelStatus.setTextColor(red);
            } else if (f <= 32) {
                fuelBarFill.setBackgroundColor(amber);
                fuelStatus.setText("BAJO");
                fuelStatus.setTextColor(amber);
            } else {
                fuelBarFill.setBackgroundColor(green);
                fuelStatus.setText("OK");
                fuelStatus.setTextColor(dim);
            }

            // Aceite SOCS
            if (tel.obdConnected && !Float.isNaN(tel.oilTempC)) {
                int ot = Math.round(tel.oilTempC);
                oilVal.setText(ot + " °C");
                if (ot >= 115) { oilStatus.setText("CRÍTICO"); oilStatus.setTextColor(red); }
                else if (ot >= 104) { oilStatus.setText("CALIENTE"); oilStatus.setTextColor(amber); }
                else { oilStatus.setText("OK"); oilStatus.setTextColor(dim); }
            } else {
                oilVal.setText("-- °C");
                oilStatus.setText("GPS");
                oilStatus.setTextColor(dim);
            }

            // Bateria
            if (tel.obdConnected && !Float.isNaN(tel.voltage)) {
                batVal.setText(String.format(Locale.US, "%.1f V", tel.voltage));
                if (tel.voltage < 12.4f) { batStatus.setText("BAJA"); batStatus.setTextColor(red); }
                else if (tel.voltage > 14.7f) { batStatus.setText("ALTA"); batStatus.setTextColor(amber); }
                else { batStatus.setText("OK"); batStatus.setTextColor(dim); }
            } else {
                batVal.setText("-- V");
                batStatus.setText("GPS");
                batStatus.setTextColor(dim);
            }

            // Mensajes sin leer
            int un = MsgCenter.unreadCount();
            if (un > 0) {
                pillMsg.setText("💬 " + un);
                pillMsg.setVisibility(VISIBLE);
            } else if (!MsgCenter.snapshot().isEmpty()) {
                pillMsg.setText("💬");
                pillMsg.setVisibility(VISIBLE);
            } else {
                pillMsg.setVisibility(GONE);
            }

            if (obdOverlay.isOpen()) obdOverlay.refreshLive();
        }

        private void updateTripLabel() {
            if (tripCycleIdx == 0) btnTrip.setText(String.format(Locale.US, "TRIP 1  %.1f km", tel.tripKm));
            else if (tripCycleIdx == 1) btnTrip.setText(String.format(Locale.US, "CONSUMO  %.1f km/L", MotoTelemetry.KM_PER_LITER_BASE));
            else if (tripCycleIdx == 2) btnTrip.setText("AUTONOMÍA  " + Math.round(tel.estimatedRangeKm()) + " km");
            else btnTrip.setText("MOTOR  " + tel.formatEngineTime());
        }

        void updateWeatherAndPico(String cityTemp, PicoYPlaca.Result pp) {
            StringBuilder sb = new StringBuilder();
            if (cityTemp != null && cityTemp.length() > 0) sb.append(cityTemp);
            if (pp != null && pp.label != null && pp.label.length() > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(pp.label);
            }
            if (sb.length() > 0) pillWeather.setText(sb.toString());
        }

        void updateNav(String arrow, String dist, String street, boolean isGoogle) {
            mapSourceTag.setText(isGoogle ? "GOOGLE MAPS · TRÁFICO VIVO" : "OSM OFFLINE · FALLBACK");
            if (dist != null && dist.length() > 0) {
                String a = (arrow != null && arrow.length() > 0) ? arrow : "↑";
                turnArrow.setText(a);
                turnDist.setText(dist);
                turnStreet.setText(street != null ? street : "");
                pillNavTop.setText(a + " " + dist + (street != null && street.length() > 0 ? " " + street : ""));
            } else {
                turnArrow.setText("🔍");
                turnDist.setText("Ir a…");
                turnStreet.setText("Tocar para buscar destino");
                pillNavTop.setText(mapVisible ? "🗺 OCULTAR" : "🗺 MAPA");
            }
        }

        void updateTrack(String title, boolean playing) {
            isPlaying = playing;
            trackTitle = (title != null && title.trim().length() > 0) ? title.trim() : "Sin música";
            musicIcon.setText(playing ? "❚❚" : "▶");
            musicStateTxt.setText(playing ? "SONANDO" : "PAUSA");
            musicTrack.setText(trackTitle);
            if (!playing) {
                setEqBarH(0, 4); setEqBarH(1, 4); setEqBarH(2, 4);
            }
        }

        void updateCameraAlert(SpeedCameraMonitor.CameraAlert alert) {
            lastCamAlert = alert;
            if (alert == null || alert.level == SpeedCameraMonitor.ALERT_NONE) {
                camBanner.setVisibility(GONE);
                return;
            }
            camBanner.setVisibility(VISIBLE);
            camBanner.bringToFront();
            camLimitBadge.setText(String.valueOf(alert.maxSpeedKmh > 0 ? alert.maxSpeedKmh : 50));
            camDist.setText(Math.max(0, Math.round(alert.distM)) + " m");
            if (alert.level == SpeedCameraMonitor.ALERT_RED) {
                camTitle.setText(alert.overSpeed ? "¡EXCESO DE VELOCIDAD! FOTOMULTA" : "¡FOTOMULTA MUY CERCA!");
                camSub.setText("Vas a " + Math.round(tel.speedKmh) + " km/h · Límite " + alert.maxSpeedKmh + " km/h");
            } else {
                camTitle.setText("FOTOMULTA ADELANTE · VELOCIDAD OK");
                camSub.setText((alert.label != null && alert.label.length() > 0 ? alert.label + " · " : "") + "Límite " + alert.maxSpeedKmh + " km/h");
            }
            styleCamBanner(alert);
        }

        private void styleCamBanner(SpeedCameraMonitor.CameraAlert alert) {
            if (alert.level == SpeedCameraMonitor.ALERT_RED) {
                int bg = camDangerPulse ? 0xFFFF2A3C : 0xFFD90429;
                camBanner.setBackground(boxBg(bg, 0xFFFFFFFF, 12, 2));
                camTitle.setTextColor(0xFFFFFFFF);
                camSub.setTextColor(0xF0FFFFFF);
                camDist.setTextColor(0xFFFFFFFF);
            } else {
                camBanner.setBackground(boxBg(0xFFF59E0B, 0xFF000000, 12, 2));
                camTitle.setTextColor(0xFF000000);
                camSub.setTextColor(0xE0000000);
                camDist.setTextColor(0xFF000000);
            }
        }

        void showWhatsAppBanner(MsgCenter.Item item, boolean autoRead) {
            if (item == null) return;
            if (msgBanner == null) {
                msgBanner = new MsgCenter.BannerView(ctx, dp, true);
                LayoutParams lp = new LayoutParams(-1, -2);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.setMargins(px(16), px(44), px(16), 0);
                addView(msgBanner, lp);
            }
            msgBanner.bringToFront();
            msgBanner.show(item, autoRead);
            syncAll();
        }

        private void updateClockAndBattery() {
            String hhmm = new SimpleDateFormat("HH:mm", Locale.US).format(new Date());
            int pct = -1;
            try {
                Intent bi = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (bi != null) {
                    int lvl = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                    if (lvl >= 0 && sc > 0) pct = Math.round(lvl * 100f / sc);
                }
            } catch (Throwable ignored) { }
            pillClock.setText(pct >= 0 ? (hhmm + " · 🔋 " + pct + "%") : hhmm);
        }

        private TextView mkText(Context c, String s, float sp, boolean bold) {
            TextView tv = new TextView(c);
            tv.setText(s);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            if (bold) tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            return tv;
        }

        private GradientDrawable boxBg(int fill, int stroke, float radDp, float strokeDp) {
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(fill);
            gd.setCornerRadius(px(radDp));
            if (strokeDp > 0f) gd.setStroke(Math.max(1, px(strokeDp)), stroke);
            return gd;
        }
    }
}
