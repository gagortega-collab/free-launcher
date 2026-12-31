package com.stradaos.launcher;

import android.os.Bundle;
import android.view.View;

import java.util.List;

/**
 * Adaptador de MapHostController que envuelve la vista OpenStreetMap offline actual (LiveMapView)
 * preservando intacta toda su funcionalidad offline y de navegacion local.
 */
final class OsmMapHost implements MapHostController {

    private final LiveMapView liveMap;

    OsmMapHost(LiveMapView liveMap) {
        this.liveMap = liveMap;
        this.liveMap.setFocusable(false);
        this.liveMap.setFocusableInTouchMode(false);
    }

    @Override public View getView() { return liveMap; }

    @Override public boolean isGoogle() { return false; }

    @Override public void onCreate(Bundle savedInstanceState) { }
    @Override public void onStart() { }
    @Override public void onResume() { }
    @Override public void onPause() { }
    @Override public void onStop() { }
    @Override public void onDestroy() { }
    @Override public void onLowMemory() { }

    @Override public void setPadding(int left, int top, int right, int bottom) {
        // LiveMapView gestiona sus margenes via setLeftInset / offsets en Main
    }

    @Override public void updateLocation(double lat, double lon, float bearing, float speedKmh) {
        liveMap.setPosition(lat, lon, bearing, speedKmh);
    }

    @Override public void zoomBy(int delta) {
        liveMap.zoomBy(delta);
    }

    @Override public void recenter() {
        liveMap.follow();
    }

    @Override public void setRoute(HybridRouteManager.RouteResult route) {
        liveMap.invalidate();
    }

    @Override public void clearRoute() {
        liveMap.invalidate();
    }

    @Override public void syncCameraMarkers(List<SpeedCameraMonitor.CameraPoint> nearby) {
        // LiveMapView dibuja las camaras visibles directamente en drawSpeedCams()
        liveMap.invalidate();
    }
}
