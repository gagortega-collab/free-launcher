package com.stradaos.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.maps.CameraUpdateFactory;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.MapView;
import com.google.android.gms.maps.MapsInitializer;
import com.google.android.gms.maps.OnMapReadyCallback;
import com.google.android.gms.maps.UiSettings;
import com.google.android.gms.maps.model.BitmapDescriptor;
import com.google.android.gms.maps.model.BitmapDescriptorFactory;
import com.google.android.gms.maps.model.CameraPosition;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.gms.maps.model.MapStyleOptions;
import com.google.android.gms.maps.model.Marker;
import com.google.android.gms.maps.model.MarkerOptions;
import com.google.android.gms.maps.model.Polyline;
import com.google.android.gms.maps.model.PolylineOptions;

import java.util.ArrayList;
import java.util.List;

/**
 * Implementacion de MapHostController sobre Google Maps SDK (MapView directo, sin SupportMapFragment).
 * Optimizado para RK3326 / Mali-G31 MP2: estilo oscuro Cristal, trafico en vivo, edificios/interiores
 * desactivados, ciclo de vida estricto, foco HMI Commander desactivado y pool de 5 marcadores de fotomultas.
 */
final class GoogleMapHost implements MapHostController, OnMapReadyCallback {

    private static final int MAX_CAM_MARKERS = 5;

    private final Context ctx;
    private final FrameLayout container;
    private final MapView mapView;
    private final Runnable onFatalError;
    private GoogleMap gMap;
    private boolean created, started, resumed, destroyed;
    private boolean followCar = true;

    private int padL, padT, padR, padB;
    private double lastLat = Double.NaN, lastLon = Double.NaN;
    private float lastBearing = 0f;
    private float currentZoom = 16.5f;

    private Marker carMarker;
    private BitmapDescriptor carIcon;
    private BitmapDescriptor camIconAmber;
    private BitmapDescriptor camIconRed;
    private final List<Marker> camMarkerPool = new ArrayList<Marker>(MAX_CAM_MARKERS);
    private final List<Polyline> routePolylines = new ArrayList<Polyline>();
    private Marker destMarker;
    private HybridRouteManager.RouteResult pendingRoute;
    private List<SpeedCameraMonitor.CameraPoint> pendingCams;

    static boolean isAvailable(Context c) {
        try {
            if (BuildConfig.MAPS_API_KEY == null || BuildConfig.MAPS_API_KEY.trim().length() < 10) return false;
            int code = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c);
            return code == ConnectionResult.SUCCESS;
        } catch (Throwable ignored) {
            return false;
        }
    }

    GoogleMapHost(Context c, Runnable onFatalError) {
        this.ctx = c;
        this.onFatalError = onFatalError;
        this.container = new FrameLayout(c);
        this.container.setFocusable(false);
        this.container.setFocusableInTouchMode(false);
        this.container.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);

        try { MapsInitializer.initialize(c.getApplicationContext()); } catch (Throwable ignored) { }

        this.mapView = new MapView(c);
        this.mapView.setFocusable(false);
        this.mapView.setFocusableInTouchMode(false);
        this.mapView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) applySafePadding();
            }
        });
        this.container.addView(mapView, new FrameLayout.LayoutParams(-1, -1));
    }

    private void failSafe(String where, Throwable t) {
        Guard.log("GoogleMapHost " + where + ": " + t);
        if (onFatalError != null) {
            try { onFatalError.run(); } catch (Throwable ignored) { }
        }
    }

    @Override public View getView() { return container; }

    @Override public boolean isGoogle() { return true; }

    @Override public void onCreate(Bundle savedInstanceState) {
        if (created || destroyed) return;
        created = true;
        try {
            mapView.onCreate(savedInstanceState);
            mapView.getMapAsync(this);
        } catch (Throwable ignored) { }
    }

    @Override public void onStart() {
        if (!created || started || destroyed) return;
        started = true;
        try { mapView.onStart(); } catch (Throwable ignored) { }
    }

    @Override public void onResume() {
        if (!created || resumed || destroyed) return;
        resumed = true;
        try { mapView.onResume(); } catch (Throwable ignored) { }
    }

    @Override public void onPause() {
        if (!resumed || destroyed) return;
        resumed = false;
        try { mapView.onPause(); } catch (Throwable ignored) { }
    }

    @Override public void onStop() {
        if (!started || destroyed) return;
        started = false;
        try { mapView.onStop(); } catch (Throwable ignored) { }
    }

    @Override public void onDestroy() {
        if (destroyed) return;
        destroyed = true;
        try {
            if (resumed) { mapView.onPause(); resumed = false; }
            if (started) { mapView.onStop(); started = false; }
            if (created) mapView.onDestroy();
        } catch (Throwable ignored) { }
        gMap = null;
        camMarkerPool.clear();
        routePolylines.clear();
    }

    @Override public void onLowMemory() {
        if (!created || destroyed) return;
        try { mapView.onLowMemory(); } catch (Throwable ignored) { }
    }

    @Override public void onMapReady(GoogleMap map) {
        if (destroyed || map == null) return;
        gMap = map;
        try {
            try {
                gMap.setMapStyle(MapStyleOptions.loadRawResourceStyle(ctx, R.raw.map_style_cristal_dark));
            } catch (Throwable ignored) { }

            gMap.setTrafficEnabled(true);
            gMap.setBuildingsEnabled(false);
            gMap.setIndoorEnabled(false);

            UiSettings ui = gMap.getUiSettings();
            ui.setCompassEnabled(false);
            ui.setMapToolbarEnabled(false);
            ui.setZoomControlsEnabled(false);
            ui.setMyLocationButtonEnabled(false);
            ui.setTiltGesturesEnabled(true);
            ui.setRotateGesturesEnabled(true);

            applySafePadding();
            gMap.setOnCameraMoveStartedListener(new GoogleMap.OnCameraMoveStartedListener() {
                @Override public void onCameraMoveStarted(int reason) {
                    if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) {
                        followCar = false;
                    }
                }
            });

            ensureIcons();

            if (!Double.isNaN(lastLat) && !Double.isNaN(lastLon)) {
                applyLocation(lastLat, lastLon, lastBearing, true);
            } else {
                // Centro inicial Bogota hasta recibir primer fix GPS
                gMap.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(4.6533, -74.0836), 13.5f));
            }
            if (pendingRoute != null) {
                renderRoute(pendingRoute);
                pendingRoute = null;
            }
            if (pendingCams != null) {
                syncCameraMarkers(pendingCams);
                pendingCams = null;
            }
        } catch (Throwable t) {
            failSafe("onMapReady", t);
        }
    }

    private void applySafePadding() {
        if (gMap == null) return;
        int mw = mapView.getWidth();
        int mh = mapView.getHeight();
        if (mw <= 0 || mh <= 0) return; // Esperar a que MapView tenga tamano valido
        int maxH = (int) (mw * 0.55f);
        int maxV = (int) (mh * 0.45f);
        int l = Math.min(padL, maxH);
        int r = Math.min(padR, Math.max(0, maxH - l));
        int t = Math.min(padT, maxV);
        int b = Math.min(padB, Math.max(0, maxV - t));
        try { gMap.setPadding(l, t, r, b); } catch (Throwable ignored) { }
    }

    @Override public void setPadding(int left, int top, int right, int bottom) {
        padL = Math.max(0, left);
        padT = Math.max(0, top);
        padR = Math.max(0, right);
        padB = Math.max(0, bottom);
        applySafePadding();
    }

    @Override public void updateLocation(double lat, double lon, float bearing, float speedKmh) {
        boolean first = Double.isNaN(lastLat) || Double.isNaN(lastLon);
        if (!first && speedKmh < 3f) {
            // Detenido: ignora micro-deriva GPS para que la flecha y la camara queden fijas
            double dLat = Math.abs(lat - lastLat) * 111320.0;
            double dLon = Math.abs(lon - lastLon) * 111320.0 * Math.cos(Math.toRadians(lat));
            if (Math.hypot(dLat, dLon) < 8.0) return;
        }
        lastLat = lat;
        lastLon = lon;
        if (!Float.isNaN(bearing) && speedKmh >= 8f) lastBearing = bearing;
        if (gMap != null) {
            try { applyLocation(lat, lon, lastBearing, first); }
            catch (Throwable t) { Guard.log("GoogleMapHost updateLocation: " + t); }
        }
    }

    private void applyLocation(double lat, double lon, float bearing, boolean instant) {
        if (gMap == null) return;
        applySafePadding();
        LatLng pos = new LatLng(lat, lon);
        if (carMarker == null) {
            MarkerOptions mo = new MarkerOptions().position(pos).flat(true).anchor(0.5f, 0.5f).rotation(bearing);
            if (carIcon != null) mo.icon(carIcon);
            carMarker = gMap.addMarker(mo);
        } else {
            carMarker.setPosition(pos);
            carMarker.setRotation(bearing);
        }
        if (followCar) {
            CameraPosition cp = new CameraPosition.Builder()
                .target(pos)
                .zoom(currentZoom)
                .tilt(35f)
                .bearing(bearing)
                .build();
            if (instant) gMap.moveCamera(CameraUpdateFactory.newCameraPosition(cp));
            else gMap.animateCamera(CameraUpdateFactory.newCameraPosition(cp), 450, null);
        }
    }

    @Override public void zoomBy(int delta) {
        currentZoom = Math.max(10f, Math.min(19.5f, currentZoom + delta));
        if (gMap != null) {
            try { gMap.animateCamera(CameraUpdateFactory.zoomTo(currentZoom), 250, null); } catch (Throwable ignored) { }
        }
    }

    @Override public void recenter() {
        followCar = true;
        if (gMap != null && !Double.isNaN(lastLat) && !Double.isNaN(lastLon)) {
            applyLocation(lastLat, lastLon, lastBearing, false);
        }
    }

    @Override public void setRoute(HybridRouteManager.RouteResult route) {
        if (gMap == null) {
            pendingRoute = route;
            return;
        }
        renderRoute(route);
    }

    @Override public void clearRoute() {
        pendingRoute = null;
        for (int i = 0; i < routePolylines.size(); i++) {
            try { routePolylines.get(i).remove(); } catch (Throwable ignored) { }
        }
        routePolylines.clear();
        if (destMarker != null) {
            try { destMarker.remove(); } catch (Throwable ignored) { }
            destMarker = null;
        }
        // Sin ruta activa: mostrar trafico global de la ciudad
        if (gMap != null) {
            try { gMap.setTrafficEnabled(true); } catch (Throwable ignored) { }
        }
    }

    private void renderRoute(HybridRouteManager.RouteResult r) {
        clearRoute();
        if (gMap == null || r == null || r.path == null || r.path.size() < 2) return;
        // Con ruta activa: ocultar trafico global para evitar congestion visual; solo nuestra ruta muestra colores de trafico
        try { gMap.setTrafficEnabled(false); } catch (Throwable ignored) { }

        List<LatLng> pts = new ArrayList<LatLng>(r.path.size());
        for (int i = 0; i < r.path.size(); i++) {
            HybridRouteManager.GeoPoint gp = r.path.get(i);
            pts.add(new LatLng(gp.lat, gp.lng));
        }

        // Fondo oscuro suave debajo de la ruta para contraste
        routePolylines.add(gMap.addPolyline(new PolylineOptions()
            .addAll(pts)
            .width(16f)
            .color(0xCC0A111D)
            .geodesic(true)
            .zIndex(1f)));

        if (r.trafficSegments != null && !r.trafficSegments.isEmpty()) {
            for (int i = 0; i < r.trafficSegments.size(); i++) {
                HybridRouteManager.TrafficSegment seg = r.trafficSegments.get(i);
                int sIdx = Math.max(0, Math.min(pts.size() - 2, seg.startIndex));
                int eIdx = Math.max(sIdx + 1, Math.min(pts.size() - 1, seg.endIndex));
                int col = seg.speedCategory == HybridRouteManager.TRAFFIC_JAM ? 0xFFEF4444
                    : seg.speedCategory == HybridRouteManager.SLOW ? 0xFFF59E0B : 0xFF22C55E;
                routePolylines.add(gMap.addPolyline(new PolylineOptions()
                    .addAll(pts.subList(sIdx, eIdx + 1))
                    .width(10f)
                    .color(col)
                    .geodesic(true)
                    .zIndex(2f)));
            }
        } else {
            routePolylines.add(gMap.addPolyline(new PolylineOptions()
                .addAll(pts)
                .width(10f)
                .color(0xFF38BDF8)
                .geodesic(true)
                .zIndex(2f)));
        }

        LatLng end = pts.get(pts.size() - 1);
        destMarker = gMap.addMarker(new MarkerOptions().position(end));
    }

    @Override public void syncCameraMarkers(List<SpeedCameraMonitor.CameraPoint> nearby) {
        if (gMap == null) {
            pendingCams = nearby;
            return;
        }
        ensureIcons();
        int count = nearby == null ? 0 : Math.min(MAX_CAM_MARKERS, nearby.size());
        for (int i = 0; i < count; i++) {
            SpeedCameraMonitor.CameraPoint cp = nearby.get(i);
            LatLng pos = new LatLng(cp.lat, cp.lng);
            BitmapDescriptor ic = cp.hot ? camIconRed : camIconAmber;
            if (i < camMarkerPool.size()) {
                Marker m = camMarkerPool.get(i);
                m.setPosition(pos);
                m.setTitle(cp.label + " (" + cp.maxSpeedKmh + " km/h)");
                m.setIcon(ic);
                m.setVisible(true);
            } else {
                Marker m = gMap.addMarker(new MarkerOptions()
                    .position(pos)
                    .title(cp.label + " (" + cp.maxSpeedKmh + " km/h)")
                    .anchor(0.5f, 0.5f)
                    .icon(ic));
                if (m != null) camMarkerPool.add(m);
            }
        }
        for (int i = count; i < camMarkerPool.size(); i++) {
            camMarkerPool.get(i).setVisible(false);
        }
    }

    private void ensureIcons() {
        try {
            if (carIcon == null) carIcon = makeNavArrowIcon();
            if (camIconAmber == null) camIconAmber = makeCamDotIcon(0xFFF59E0B);
            if (camIconRed == null) camIconRed = makeCamDotIcon(0xFFEF4444);
        } catch (Throwable t) {
            Guard.log("GoogleMapHost ensureIcons: " + t);
        }
    }

    private BitmapDescriptor makeNavArrowIcon() {
        int sz = 56;
        Bitmap b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x44EF4444);
        c.drawCircle(sz / 2f, sz / 2f, sz * 0.44f, p);
        android.graphics.Path arrow = new android.graphics.Path();
        arrow.moveTo(sz * 0.50f, sz * 0.12f);
        arrow.lineTo(sz * 0.78f, sz * 0.80f);
        arrow.lineTo(sz * 0.50f, sz * 0.65f);
        arrow.lineTo(sz * 0.22f, sz * 0.80f);
        arrow.close();
        p.setColor(0xFFEF4444);
        c.drawPath(arrow, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f);
        p.setColor(0xFFFFFFFF);
        c.drawPath(arrow, p);
        return BitmapDescriptorFactory.fromBitmap(b);
    }

    private BitmapDescriptor makeCamDotIcon(int innerColor) {
        int sz = 36;
        Bitmap b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFFFFF);
        c.drawCircle(sz / 2f, sz / 2f, sz * 0.42f, p);
        p.setColor(innerColor);
        c.drawCircle(sz / 2f, sz / 2f, sz * 0.29f, p);
        return BitmapDescriptorFactory.fromBitmap(b);
    }
}
