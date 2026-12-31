package com.stradaos.launcher;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;

/**
 * Motor de rutas hibrido (Google Routes API online con trafico + fallback transparente a OSM offline).
 * Incluye proteccion estricta anti-bucle de cuota: solo recalcula si la desviacion perpendicular
 * supera 45 m Y han pasado al menos 20 s desde la ultima peticion.
 */
final class HybridRouteManager {

    static final int NORMAL = 0;
    static final int SLOW = 1;
    static final int TRAFFIC_JAM = 2;

    static final double OFF_ROUTE_M = 45.0;
    static final long MIN_RECALC_MS = 20_000L;

    static final class GeoPoint {
        final double lat;
        final double lng;
        GeoPoint(double lat, double lng) { this.lat = lat; this.lng = lng; }
    }

    static final class RouteStep {
        final String instruction;
        final String maneuver;
        final int distanceMeters;
        final double endLat;
        final double endLng;
        RouteStep(String instruction, String maneuver, int distanceMeters, double endLat, double endLng) {
            this.instruction = instruction;
            this.maneuver = maneuver;
            this.distanceMeters = distanceMeters;
            this.endLat = endLat;
            this.endLng = endLng;
        }
    }

    static final class TrafficSegment {
        final int startIndex;
        final int endIndex;
        final int speedCategory;
        TrafficSegment(int startIndex, int endIndex, int speedCategory) {
            this.startIndex = startIndex;
            this.endIndex = endIndex;
            this.speedCategory = speedCategory;
        }
    }

    static final class RouteResult {
        final List<GeoPoint> path;
        final List<RouteStep> steps;
        final List<TrafficSegment> trafficSegments;
        final int durationSeconds;
        final int staticDurationSeconds;
        final int distanceMeters;
        final boolean isTrafficAware;

        RouteResult(List<GeoPoint> path, List<RouteStep> steps, List<TrafficSegment> trafficSegments,
                    int durationSeconds, int staticDurationSeconds, int distanceMeters, boolean isTrafficAware) {
            this.path = path;
            this.steps = steps;
            this.trafficSegments = trafficSegments;
            this.durationSeconds = durationSeconds;
            this.staticDurationSeconds = staticDurationSeconds;
            this.distanceMeters = distanceMeters;
            this.isTrafficAware = isTrafficAware;
        }
    }

    interface Listener {
        void onGoogleRouteReady(RouteResult route);
        void onFallbackToOsm(String reason);
    }

    private final GoogleRoutesClient googleClient = new GoogleRoutesClient();
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile RouteResult activeRoute;
    private double destLat = Double.NaN, destLng = Double.NaN;
    private long lastApiCallMs;
    private volatile boolean inflight;

    void init(android.content.Context c) {
        googleClient.init(c);
    }

    RouteResult getActiveRoute() { return activeRoute; }

    void clear() {
        activeRoute = null;
        destLat = Double.NaN;
        destLng = Double.NaN;
    }

    void shutdown() {
        googleClient.shutdown();
    }

    /** Solicita ruta a Google Routes API si hay red y modo Google activo; si falla, hace fallback a OSM. */
    void requestRoute(boolean useGoogle, double origLat, double origLng,
                      double dLat, double dLng, final Listener cb) {
        destLat = dLat;
        destLng = dLng;
        if (!useGoogle) {
            if (cb != null) cb.onFallbackToOsm("modo OSM");
            return;
        }
        if (inflight) return;
        inflight = true;
        lastApiCallMs = SystemClock.elapsedRealtime();

        googleClient.computeRoute(origLat, origLng, dLat, dLng, new GoogleRoutesClient.Callback() {
            @Override public void onSuccess(final RouteResult result) {
                inflight = false;
                activeRoute = result;
                main.post(new Runnable() {
                    @Override public void run() { if (cb != null) cb.onGoogleRouteReady(result); }
                });
            }

            @Override public void onFailure(final String reason) {
                inflight = false;
                main.post(new Runnable() {
                    @Override public void run() { if (cb != null) cb.onFallbackToOsm(reason); }
                });
            }
        });
    }

    /**
     * Evalua en cada fix GPS si corresponde recalcular con Google Routes API.
     * Proteccion estricta: desviacion perpendicular > 45 m Y >= 20 s desde la ultima peticion.
     */
    void checkRerouteIfNeeded(boolean useGoogle, double lat, double lng, Listener cb) {
        RouteResult r = activeRoute;
        if (!useGoogle || r == null || Double.isNaN(destLat) || inflight) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastApiCallMs < MIN_RECALC_MS) return;
        double devM = distanceToPolylineM(lat, lng, r.path);
        if (devM > OFF_ROUTE_M) {
            requestRoute(true, lat, lng, destLat, destLng, cb);
        }
    }

    /** Construye un RouteResult basico a partir de una Nav.Route de OSM para dibujarla en GoogleMapHost si cambia de red. */
    static RouteResult fromNavRoute(Nav.Route nr) {
        if (nr == null || nr.pts == null || nr.pts.length < 4) return null;
        int n = nr.pts.length / 2;
        List<GeoPoint> pts = new ArrayList<GeoPoint>(n);
        for (int i = 0; i < nr.pts.length; i += 2) {
            pts.add(new GeoPoint(nr.pts[i], nr.pts[i + 1]));
        }
        return new RouteResult(pts, new ArrayList<RouteStep>(), new ArrayList<TrafficSegment>(),
            (int) Math.round(nr.totalDurS), (int) Math.round(nr.totalDurS), (int) Math.round(nr.totalDistM), false);
    }

    /** Distancia perpendicular minima en metros desde (lat, lng) a la polilinea activa. */
    static double distanceToPolylineM(double lat, double lng, List<GeoPoint> path) {
        if (path == null || path.size() < 2) return 0;
        double cosLat = Math.cos(Math.toRadians(lat));
        double minD = Double.MAX_VALUE;
        for (int i = 0; i < path.size() - 1; i++) {
            GeoPoint a = path.get(i);
            GeoPoint b = path.get(i + 1);
            double ax = (a.lng - lng) * 111320.0 * cosLat;
            double ay = (a.lat - lat) * 111320.0;
            double bx = (b.lng - lng) * 111320.0 * cosLat;
            double by = (b.lat - lat) * 111320.0;
            double dx = bx - ax, dy = by - ay;
            double len2 = dx * dx + dy * dy;
            double t = len2 < 1e-6 ? 0.0 : Math.max(0.0, Math.min(1.0, -(ax * dx + ay * dy) / len2));
            double px = ax + t * dx, py = ay + t * dy;
            double d = Math.hypot(px, py);
            if (d < minD) minD = d;
        }
        return minD;
    }
}
