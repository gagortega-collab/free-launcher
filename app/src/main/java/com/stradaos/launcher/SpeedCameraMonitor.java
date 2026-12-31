package com.stradaos.launcher;

import android.content.Context;
import android.location.Location;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Modulo desacoplado de fotomultas que funciona por igual sobre Google Maps y OSM offline.
 * - Arrays primitivos livianos en memoria (alimentados desde fotomultas_co.json / SpeedCams).
 * - Filtro rapido bounding-box (0.012 deg) antes de Location.distanceBetween.
 * - Filtro por rumbo (> 45 deg descartado cuando velocidad > 8 km/h).
 * - Sincronizacion GPU-friendly: maximo 5 marcadores dentro de 1000 m.
 * - Alerta combinada: AMBAR <= 450 m (<= limite + 3 km/h); ROJO PULSANTE + pitido opcional
 *   si velocidad > limite + 3 km/h O distancia <= 50 m, manteniendose hasta pasar +10 m.
 */
final class SpeedCameraMonitor {

    static final int ALERT_NONE = 0;
    static final int ALERT_AMBER = 1;
    static final int ALERT_RED = 2;

    private static final double BBOX_DEG = 0.012;
    private static final double MARKER_RADIUS_M = 1000.0;
    private static final double ALERT_DIST_M = 450.0;
    private static final double RED_DIST_MIN_M = 100.0;
    private static final double PASS_HOLD_M = 18.0;
    private static final int MAX_MARKERS = 5;

    static final class CameraPoint {
        final String id;
        final String label;
        final double lat;
        final double lng;
        final int maxSpeedKmh;
        final double distM;
        final boolean hot;

        CameraPoint(String id, String label, double lat, double lng, int maxSpeedKmh, double distM, boolean hot) {
            this.id = id;
            this.label = label;
            this.lat = lat;
            this.lng = lng;
            this.maxSpeedKmh = maxSpeedKmh;
            this.distM = distM;
            this.hot = hot;
        }
    }

    static final class CameraAlert {
        final int level;        // ALERT_NONE, ALERT_AMBER, ALERT_RED
        final String id;
        final String label;
        final int maxSpeedKmh;
        final double distM;
        final double aheadM;
        final boolean overSpeed;

        CameraAlert(int level, String id, String label, int maxSpeedKmh, double distM, double aheadM, boolean overSpeed) {
            this.level = level;
            this.id = id;
            this.label = label;
            this.maxSpeedKmh = maxSpeedKmh;
            this.distM = distM;
            this.aheadM = aheadM;
            this.overSpeed = overSpeed;
        }
    }

    interface OnCameraAlertListener {
        void onCameraAlert(CameraAlert alert, List<CameraPoint> nearbyMarkers);
    }

    // Arrays primitivos livianos en memoria
    private double[] lats = new double[0];
    private double[] lons = new double[0];
    private int[] maxSpeeds = new int[0];
    private int[] bearings = new int[0];
    private String[] ids = new String[0];
    private String[] labels = new String[0];
    private int count;

    private final float[] distBuf = new float[2];
    private final android.os.Handler beepHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile CameraAlert lastAlert;
    private String trackedId;
    private int trackedLevel;
    private float lastValidHeading = Float.NaN;
    private String lastBeepId;
    private long lastBeepMs;

    CameraAlert lastAlert() { return lastAlert; }

    void init(Context c) {
        SpeedCams.ensureLoaded(c);
        reloadFromCache();
    }

    void reloadFromCache() {
        List<SpeedCams.Cam> src = SpeedCams.all();
        if (src == null || src.isEmpty()) {
            count = 0;
            return;
        }
        int n = src.size();
        double[] la = new double[n];
        double[] lo = new double[n];
        int[] sp = new int[n];
        int[] br = new int[n];
        String[] id = new String[n];
        String[] lb = new String[n];
        for (int i = 0; i < n; i++) {
            SpeedCams.Cam cam = src.get(i);
            la[i] = cam.lat;
            lo[i] = cam.lon;
            sp[i] = cam.limitKmh > 0 ? cam.limitKmh : 50;
            br[i] = cam.bearing;
            id[i] = cam.id;
            lb[i] = cam.name;
        }
        lats = la; lons = lo; maxSpeeds = sp; bearings = br; ids = id; labels = lb;
        count = n;
    }

    int count() { return count; }

    void onLocation(Location loc, float speedKmh, boolean soundEnabled, OnCameraAlertListener cb) {
        onLocation(loc, speedKmh, Float.NaN, null, soundEnabled, cb);
    }

    void onLocation(Location loc, float speedKmh, float fallbackHeading,
                    List<HybridRouteManager.GeoPoint> activeRoutePath,
                    boolean soundEnabled, OnCameraAlertListener cb) {
        if (loc == null || count == 0) {
            trackedId = null;
            if (cb != null) cb.onCameraAlert(new CameraAlert(ALERT_NONE, null, "", 0, -1, 0, false), Collections.<CameraPoint>emptyList());
            return;
        }

        double lat = loc.getLatitude();
        double lng = loc.getLongitude();
        if (loc.hasBearing() && speedKmh > 6f) {
            lastValidHeading = loc.getBearing();
        } else if (!Float.isNaN(fallbackHeading) && fallbackHeading >= 0f) {
            lastValidHeading = fallbackHeading;
        }
        boolean hasBrg = !Float.isNaN(lastValidHeading) && lastValidHeading >= 0f;
        float heading = hasBrg ? lastValidHeading : -1f;
        boolean hasRoute = activeRoutePath != null && activeRoutePath.size() >= 2;

        List<CameraPoint> nearby = new ArrayList<CameraPoint>(8);
        int bestLevel = ALERT_NONE;
        int bestIdx = -1;
        double bestDist = Double.MAX_VALUE;
        double bestAhead = 0;
        boolean bestOver = false;

        for (int i = 0; i < count; i++) {
            double cLat = lats[i], cLon = lons[i];
            if (Math.abs(lat - cLat) >= BBOX_DEG || Math.abs(lng - cLon) >= BBOX_DEG) continue;

            Location.distanceBetween(lat, lng, cLat, cLon, distBuf);
            double dist = distBuf[0];
            if (dist > MARKER_RADIUS_M) continue;

            double brgToCam = distBuf[1];
            if (brgToCam < 0) brgToCam += 360.0;

            boolean isTracked = ids[i].equals(trackedId);
            boolean opposite = hasBrg && bearings[i] >= 0 && angleDiff(heading, bearings[i]) > 45.0;
            boolean isHot = false;

            if (!opposite && dist <= ALERT_DIST_M + 20.0) {
                double ahead = dist;
                boolean inCorridor = false;

                // Con ruta activa: solo alertar camaras que realmente esten sobre la via de nuestra ruta (<= 38 m)
                if (hasRoute) {
                    double routeDist = HybridRouteManager.distanceToPolylineM(cLat, cLon, activeRoutePath);
                    if (routeDist <= 38.0) {
                        inCorridor = true;
                        if (hasBrg) {
                            double relRad = Math.toRadians(angleDiffSigned(heading, brgToCam));
                            ahead = dist * Math.cos(relRad);
                            if (ahead < -PASS_HOLD_M) inCorridor = false;
                        }
                    }
                } else if (hasBrg) {
                    // Sin ruta activa: NUNCA alertar en 360°! Exigir rumbo valido y corredor estrecho sobre nuestra calzada
                    double signedDeg = angleDiffSigned(heading, brgToCam);
                    double relDeg = Math.abs(signedDeg);
                    double relRad = Math.toRadians(signedDeg);
                    ahead = dist * Math.cos(relRad);
                    double cross = Math.abs(dist * Math.sin(relRad));
                    // Corredor lateral urbano: min 32 m, max 60 m (evita falsas alertas de avenidas paralelas a ~90 m)
                    double maxCross = Math.min(60.0, Math.max(32.0, dist * 0.16));
                    if (ahead >= 0) {
                        if (isTracked) {
                            inCorridor = (relDeg <= 30.0 && cross <= maxCross + 18.0);
                        } else if (speedKmh >= 5f) {
                            inCorridor = (relDeg <= 22.0 && cross <= maxCross);
                        }
                    } else if (isTracked && ahead >= -PASS_HOLD_M) {
                        inCorridor = true;
                    }
                }

                if (inCorridor) {
                    boolean over = speedKmh > (maxSpeeds[i] + 3f);
                    // Alerta roja anticipada (~4.5 s antes de la camara, minimo 100 m) para compensar lag GPS y dar tiempo de frenado
                    double redDistM = Math.max(RED_DIST_MIN_M, (speedKmh / 3.6) * 4.5);
                    int lvl = ALERT_NONE;
                    if (ahead >= 0 && ahead <= ALERT_DIST_M) {
                        if (over || ahead <= redDistM) lvl = ALERT_RED;
                        else lvl = ALERT_AMBER;
                    } else if (ahead < 0 && ahead >= -PASS_HOLD_M
                            && (ids[i].equals(trackedId) || dist <= PASS_HOLD_M + 4.0)) {
                        // Al pasar la camara conserva el color que traia (no salta a rojo de golpe si ibas bien)
                        lvl = (over || trackedLevel == ALERT_RED) ? ALERT_RED : ALERT_AMBER;
                    }

                    if (lvl != ALERT_NONE) {
                        isHot = (lvl == ALERT_RED);
                        if (lvl > bestLevel || (lvl == bestLevel && dist < bestDist)) {
                            bestLevel = lvl;
                            bestIdx = i;
                            bestDist = dist;
                            bestAhead = ahead;
                            bestOver = over;
                        }
                    }
                }
            }

            nearby.add(new CameraPoint(ids[i], labels[i], cLat, cLon, maxSpeeds[i], dist, isHot));
        }

        if (nearby.size() > 1) {
            Collections.sort(nearby, new Comparator<CameraPoint>() {
                @Override public int compare(CameraPoint a, CameraPoint b) {
                    return Double.compare(a.distM, b.distM);
                }
            });
        }
        if (nearby.size() > MAX_MARKERS) {
            nearby = new ArrayList<CameraPoint>(nearby.subList(0, MAX_MARKERS));
        }

        CameraAlert alert;
        if (bestIdx >= 0 && bestLevel != ALERT_NONE) {
            if (bestAhead >= -PASS_HOLD_M) {
                trackedId = ids[bestIdx];
                trackedLevel = bestLevel;
            }
            alert = new CameraAlert(bestLevel, ids[bestIdx], labels[bestIdx], maxSpeeds[bestIdx], bestDist, bestAhead, bestOver);
            if (bestLevel == ALERT_RED && bestOver && soundEnabled) {
                maybeBeep(ids[bestIdx]);
            }
        } else {
            trackedId = null;
            trackedLevel = ALERT_NONE;
            alert = new CameraAlert(ALERT_NONE, null, "", 0, -1, 0, false);
        }

        lastAlert = alert;
        if (cb != null) cb.onCameraAlert(alert, nearby);
    }

    private void maybeBeep(String camId) {
        long now = SystemClock.elapsedRealtime();
        if (camId != null && camId.equals(lastBeepId) && now - lastBeepMs < 15_000L) return;
        lastBeepId = camId;
        lastBeepMs = now;
        try {
            final ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85);
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 220);
            beepHandler.postDelayed(new Runnable() {
                @Override public void run() {
                    try { tg.release(); } catch (Throwable ignored) { }
                }
            }, 350L);
        } catch (Throwable ignored) { }
    }

    private static double angleDiff(double a, double b) {
        double d = Math.abs(a - b) % 360.0;
        return d > 180.0 ? 360.0 - d : d;
    }

    private static double angleDiffSigned(double from, double to) {
        return ((to - from + 540.0) % 360.0) - 180.0;
    }
}
