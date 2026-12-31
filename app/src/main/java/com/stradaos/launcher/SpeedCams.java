package com.stradaos.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.location.Location;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Motor offline + sincronizacion GitHub de camaras de fotodeteccion (fotomultas) en Colombia
 * (inicialmente Bogota - datos abiertos SIMUR Secretaria Distrital de Movilidad),
 * junto con la vista de borde palpitante (amarillo <= 200 m, rojo <= 50 m hasta +10 m despues).
 */
final class SpeedCams {

    static final int NONE = 0;
    static final int YELLOW = 1;
    static final int RED = 2;

    static final double YELLOW_M = 200.0;
    static final double RED_M = 50.0;
    static final double PASS_HOLD_M = 10.0;

    private static final String REMOTE_URL =
        "https://raw.githubusercontent.com/gagortega-collab/free-launcher/main/fotomultas_co.json";
    private static final String ASSET_NAME = "fotomultas_co.json";
    private static final String PREF_JSON = "fc_json";
    private static final String PREF_SYNC = "fc_sync_ts";
    private static final long SYNC_INTERVAL_MS = 30L * 24L * 3600L * 1000L;

    static final class Cam {
        final String id;
        final String city;
        final String name;
        final double lat;
        final double lon;
        final int limitKmh;
        final int bearing; // -1 = cualquiera, 0=N, 90=E, 180=S, 270=O

        Cam(String id, String city, String name, double lat, double lon, int limitKmh, int bearing) {
            this.id = id;
            this.city = city;
            this.name = name;
            this.lat = lat;
            this.lon = lon;
            this.limitKmh = limitKmh;
            this.bearing = bearing;
        }
    }

    static final class Alert {
        final int level;        // NONE, YELLOW, RED
        final Cam cam;
        final double distM;     // distancia radial en metros
        final double aheadM;    // positivo = adelante, negativo = ya pasada

        Alert(int level, Cam cam, double distM, double aheadM) {
            this.level = level;
            this.cam = cam;
            this.distM = distM;
            this.aheadM = aheadM;
        }
    }

    private static volatile List<Cam> cache = Collections.emptyList();
    private static volatile boolean loaded;
    private static volatile boolean syncing;
    private static volatile Alert lastAlert = new Alert(NONE, null, -1, 0);
    private static volatile String trackedId;

    private SpeedCams() { }

    static List<Cam> all() {
        return cache;
    }

    static Alert current() {
        return lastAlert;
    }

    static synchronized void ensureLoaded(Context c) {
        if (loaded) return;
        loaded = true;
        try {
            SharedPreferences sp = c.getSharedPreferences("launcher", Context.MODE_PRIVATE);
            String saved = sp.getString(PREF_JSON, null);
            List<Cam> list = saved != null ? parse(saved) : null;
            if (list == null || list.isEmpty()) {
                list = parse(readAsset(c));
            }
            if (list != null) cache = list;
        } catch (Throwable ignored) { }
    }

    static void syncIfNeeded(final Context c, final boolean force, final Runnable onUpdated) {
        ensureLoaded(c);
        final SharedPreferences sp = c.getSharedPreferences("launcher", Context.MODE_PRIVATE);
        long last = sp.getLong(PREF_SYNC, 0);
        if (!force && System.currentTimeMillis() - last < SYNC_INTERVAL_MS) return;
        if (syncing) return;
        syncing = true;
        new Thread(new Runnable() {
            public void run() {
                try {
                    HttpURLConnection con = (HttpURLConnection) new URL(REMOTE_URL).openConnection();
                    con.setConnectTimeout(6000);
                    con.setReadTimeout(8000);
                    con.setRequestProperty("User-Agent", "FreeLauncher");
                    if (con.getResponseCode() == 200) {
                        String body = readStream(con.getInputStream());
                        List<Cam> parsed = parse(body);
                        if (parsed != null && !parsed.isEmpty()) {
                            cache = parsed;
                            sp.edit().putString(PREF_JSON, body).putLong(PREF_SYNC, System.currentTimeMillis()).apply();
                            if (onUpdated != null) onUpdated.run();
                        }
                    }
                    con.disconnect();
                } catch (Throwable ignored) {
                } finally {
                    syncing = false;
                }
            }
        }, "SpeedCamsSync").start();
    }

    static Alert evaluate(Context c, Location loc, float speedKmh) {
        ensureLoaded(c);
        if (loc == null || cache.isEmpty()) {
            lastAlert = new Alert(NONE, null, -1, 0);
            trackedId = null;
            return lastAlert;
        }
        double lat = loc.getLatitude();
        double lon = loc.getLongitude();
        boolean hasBrg = loc.hasBearing() && speedKmh >= 4f;
        float heading = hasBrg ? loc.getBearing() : -1f;

        Cam bestCam = null;
        int bestLevel = NONE;
        double bestDist = Double.MAX_VALUE;
        double bestAhead = 0;

        double cosLat = Math.cos(Math.toRadians(lat));
        List<Cam> list = cache;
        for (int i = 0; i < list.size(); i++) {
            Cam cam = list.get(i);
            // Filtro rapido por bounding box (~260 m)
            double dLatM = (cam.lat - lat) * 111320.0;
            if (Math.abs(dLatM) > 260.0) continue;
            double dLonM = (cam.lon - lon) * 111320.0 * cosLat;
            if (Math.abs(dLonM) > 260.0) continue;

            double dist = Math.hypot(dLatM, dLonM);
            if (dist > YELLOW_M + 15.0) continue;

            int level = NONE;
            double ahead = dist;

            if (hasBrg) {
                // Si la camara tiene sentido conocido, ignorar sentido opuesto (> 80 grados)
                if (cam.bearing >= 0 && angleDiff(heading, cam.bearing) > 80.0) continue;

                double brgToCam = Math.toDegrees(Math.atan2(dLonM, dLatM));
                if (brgToCam < 0) brgToCam += 360.0;
                double relRad = Math.toRadians(angleDiffSigned(heading, brgToCam));
                ahead = dist * Math.cos(relRad);
                double cross = Math.abs(dist * Math.sin(relRad));

                // Corredor lateral de 45 m para evitar calles paralelas
                if (cross > 45.0) continue;

                if (ahead >= 0) {
                    if (ahead <= RED_M) level = RED;
                    else if (ahead <= YELLOW_M) level = YELLOW;
                } else if (ahead >= -PASS_HOLD_M && (cam.id.equals(trackedId) || dist <= PASS_HOLD_M + 4.0)) {
                    // Mantener alerta roja hasta pasar +10 m despues de la camara
                    level = RED;
                }
            } else {
                // Sin rumbo fiable (detenido en semaforo): usar distancia radial
                if (dist <= RED_M) level = RED;
                else if (dist <= YELLOW_M) level = YELLOW;
            }

            if (level > bestLevel || (level == bestLevel && level != NONE && dist < bestDist)) {
                bestLevel = level;
                bestCam = cam;
                bestDist = dist;
                bestAhead = ahead;
            }
        }

        if (bestCam != null && bestLevel != NONE) {
            if (bestAhead >= -PASS_HOLD_M) trackedId = bestCam.id;
            lastAlert = new Alert(bestLevel, bestCam, bestDist, bestAhead);
        } else {
            trackedId = null;
            lastAlert = new Alert(NONE, null, -1, 0);
        }
        return lastAlert;
    }

    private static double angleDiff(double a, double b) {
        double d = Math.abs(a - b) % 360.0;
        return d > 180.0 ? 360.0 - d : d;
    }

    private static double angleDiffSigned(double from, double to) {
        double d = ((to - from + 540.0) % 360.0) - 180.0;
        return d;
    }

    private static List<Cam> parse(String json) {
        if (json == null || json.length() < 10) return Collections.emptyList();
        try {
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("cameras");
            if (arr == null) return Collections.emptyList();
            ArrayList<Cam> out = new ArrayList<Cam>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                double lat = o.optDouble("lat", Double.NaN);
                double lon = o.optDouble("lon", Double.NaN);
                if (Double.isNaN(lat) || Double.isNaN(lon)) continue;
                out.add(new Cam(
                    o.optString("id", "cam" + i),
                    o.optString("city", "bogota"),
                    o.optString("name", "Fotomulta"),
                    lat, lon,
                    o.optInt("limit", 50),
                    o.optInt("bearing", -1)
                ));
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static String readAsset(Context c) throws Exception {
        InputStream in = c.getAssets().open(ASSET_NAME);
        try { return readStream(in); } finally { in.close(); }
    }

    private static String readStream(InputStream in) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        return sb.toString();
    }

    /**
     * Marco luminoso palpitante en el borde de la pantalla + etiqueta superior compacta
     * cuando se aproxima a una fotomulta (amarillo <= 200 m, rojo <= 50 m hasta +10 m).
     */
    static final class EdgeAlertView extends View {
        private int level = NONE;
        private String banner = "";
        private float pulse = 1f;
        private ValueAnimator anim;
        private final Paint edgeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBd = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF pillRect = new RectF();
        private LinearGradient gTop, gBot, gLeft, gRight;
        private int gradColor;
        private int gradW, gradH;

        EdgeAlertView(Context c) {
            super(c);
            setClickable(false);
            setFocusable(false);
            setFocusableInTouchMode(false);
            setVisibility(GONE);
            strokeP.setStyle(Paint.Style.STROKE);
            pillBg.setStyle(Paint.Style.FILL);
            pillBd.setStyle(Paint.Style.STROKE);
            textP.setColor(Color.WHITE);
            textP.setTextAlign(Paint.Align.CENTER);
            textP.setFakeBoldText(true);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            return false;
        }

        void update(SpeedCameraMonitor.CameraAlert a, boolean pulseEnabled) {
            if (a == null || a.level == SpeedCameraMonitor.ALERT_NONE) {
                update((Alert) null, pulseEnabled);
                return;
            }
            Cam tmp = new Cam(a.id != null ? a.id : "", "", a.label != null ? a.label : "Fotomulta", 0, 0, a.maxSpeedKmh, -1);
            int lvl = (a.level == SpeedCameraMonitor.ALERT_RED) ? RED : YELLOW;
            update(new Alert(lvl, tmp, a.distM, a.aheadM), pulseEnabled);
        }

        void update(Alert a, boolean pulseEnabled) {
            int nl = a == null ? NONE : a.level;
            if (nl == NONE) {
                if (level != NONE) {
                    level = NONE;
                    stopAnim();
                    setVisibility(GONE);
                }
                return;
            }
            int dm = (int) Math.max(0, Math.round(a.distM));
            String lim = a.cam != null && a.cam.limitKmh > 0 ? (" · " + a.cam.limitKmh + " km/h") : "";
            banner = a.aheadM < 0
                ? ("PASANDO FOTOMULTA" + lim)
                : ("FOTOMULTA A " + dm + " m" + lim);

            boolean changed = nl != level;
            level = nl;
            if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
            if (changed || (pulseEnabled && anim == null) || (!pulseEnabled && anim != null)) {
                stopAnim();
                if (pulseEnabled) {
                    long half = (level == RED) ? 320L : 700L;
                    anim = ValueAnimator.ofFloat(0.28f, 1f);
                    anim.setDuration(half);
                    anim.setRepeatCount(ValueAnimator.INFINITE);
                    anim.setRepeatMode(ValueAnimator.REVERSE);
                    anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                        public void onAnimationUpdate(ValueAnimator va) {
                            pulse = (Float) va.getAnimatedValue();
                            invalidate();
                        }
                    });
                    anim.start();
                } else {
                    pulse = 0.85f;
                }
            }
            invalidate();
        }

        private void stopAnim() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
        }

        @Override protected void onDetachedFromWindow() {
            stopAnim();
            super.onDetachedFromWindow();
        }

        @Override protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility != VISIBLE) stopAnim();
        }

        private void ensureGradients(int w, int h, int rgb) {
            if (gTop != null && gradW == w && gradH == h && gradColor == rgb) return;
            gradW = w; gradH = h; gradColor = rgb;
            float band = Math.max(26f, Math.min(w, h) * 0.055f);
            int c0 = 0xAA000000 | (rgb & 0x00FFFFFF);
            int c1 = 0x00000000 | (rgb & 0x00FFFFFF);
            gTop = new LinearGradient(0, 0, 0, band, c0, c1, Shader.TileMode.CLAMP);
            gBot = new LinearGradient(0, h, 0, h - band, c0, c1, Shader.TileMode.CLAMP);
            gLeft = new LinearGradient(0, 0, band, 0, c0, c1, Shader.TileMode.CLAMP);
            gRight = new LinearGradient(w, 0, w - band, 0, c0, c1, Shader.TileMode.CLAMP);
        }

        @Override protected void onDraw(Canvas c) {
            if (level == NONE) return;
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            int rgb = (level == RED) ? 0xEF4444 : 0xF59E0B;
            ensureGradients(w, h, rgb);
            float band = Math.max(26f, Math.min(w, h) * 0.055f);
            int alpha = Math.max(40, Math.min(255, Math.round(255 * pulse)));

            edgeP.setAlpha(alpha);
            edgeP.setShader(gTop);   c.drawRect(0, 0, w, band, edgeP);
            edgeP.setShader(gBot);   c.drawRect(0, h - band, w, h, edgeP);
            edgeP.setShader(gLeft);  c.drawRect(0, 0, band, h, edgeP);
            edgeP.setShader(gRight); c.drawRect(w - band, 0, w, h, edgeP);
            edgeP.setShader(null);

            float sw = Math.max(4f, Math.min(w, h) * 0.009f);
            strokeP.setStrokeWidth(sw);
            strokeP.setColor((alpha << 24) | (rgb & 0x00FFFFFF));
            c.drawRect(sw / 2f, sw / 2f, w - sw / 2f, h - sw / 2f, strokeP);

            // Etiqueta superior compacta
            float ts = Math.max(18f, Math.min(w, h) * 0.032f);
            textP.setTextSize(ts);
            float tw = textP.measureText(banner);
            float ph = ts * 2.0f;
            float pw = tw + ts * 2.2f;
            float left = (w - pw) / 2f;
            float top = Math.max(14f, h * 0.024f);
            pillRect.set(left, top, left + pw, top + ph);
            pillBg.setColor(0xD811161E);
            c.drawRoundRect(pillRect, ph / 2f, ph / 2f, pillBg);
            pillBd.setStrokeWidth(Math.max(2f, sw * 0.5f));
            pillBd.setColor((alpha << 24) | (rgb & 0x00FFFFFF));
            c.drawRoundRect(pillRect, ph / 2f, ph / 2f, pillBd);
            Paint.FontMetrics fm = textP.getFontMetrics();
            float ty = pillRect.centerY() - (fm.ascent + fm.descent) / 2f;
            c.drawText(banner, pillRect.centerX(), ty, textP);
        }
    }
}
