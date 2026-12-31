package com.stradaos.launcher;

import android.os.Bundle;
import android.view.View;

import java.util.List;

/**
 * Abstraccion comun del mapa base para intercambiar Google Maps SDK (online con trafico)
 * y OpenStreetMap offline (LiveMapView) sin afectar MarioSpeedometerView ni PicoYPlaca.
 */
interface MapHostController {

    View getView();

    boolean isGoogle();

    void onCreate(Bundle savedInstanceState);
    void onStart();
    void onResume();
    void onPause();
    void onStop();
    void onDestroy();
    void onLowMemory();

    void setPadding(int left, int top, int right, int bottom);

    void updateLocation(double lat, double lon, float bearing, float speedKmh);

    void zoomBy(int delta);

    void recenter();

    void setRoute(HybridRouteManager.RouteResult route);

    void clearRoute();

    /** Sincroniza hasta 5 marcadores de fotomultas dentro de 1000 m. */
    void syncCameraMarkers(List<SpeedCameraMonitor.CameraPoint> nearby);
}
