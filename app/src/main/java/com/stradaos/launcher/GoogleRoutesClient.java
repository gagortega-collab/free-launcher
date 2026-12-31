package com.stradaos.launcher;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cliente HTTP en Java puro para Google Routes API v2 (computeRoutes) con trafico en vivo.
 * Usa exclusivamente HttpURLConnection, ExecutorService y org.json (sin Retrofit/OkHttp/Gson).
 * FieldMask estricto para mantenerse dentro del SKU Pro (5.000 llamadas/mes gratis).
 */
final class GoogleRoutesClient {

    private static final String ENDPOINT = "https://routes.googleapis.com/directions/v2:computeRoutes";
    private static final String FIELD_MASK =
        "routes.duration,routes.staticDuration,routes.distanceMeters,"
        + "routes.polyline.encodedPolyline,"
        + "routes.legs.steps.distanceMeters,routes.legs.steps.navigationInstruction,routes.legs.steps.endLocation,"
        + "routes.travelAdvisory.speedReadingIntervals";
    private static final int TIMEOUT_MS = 3500;

    interface Callback {
        void onSuccess(HybridRouteManager.RouteResult result);
        void onFailure(String reason);
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile String androidPkg;
    private volatile String androidCertSha1;

    @SuppressWarnings("deprecation")
    void init(Context c) {
        if (c == null) return;
        try {
            androidPkg = c.getPackageName();
            PackageManager pm = c.getPackageManager();
            Signature sig = null;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(androidPkg, PackageManager.GET_SIGNING_CERTIFICATES);
                if (pi.signingInfo != null) {
                    Signature[] arr = pi.signingInfo.getApkContentsSigners();
                    if (arr != null && arr.length > 0) sig = arr[0];
                }
            }
            if (sig == null) {
                PackageInfo pi = pm.getPackageInfo(androidPkg, PackageManager.GET_SIGNATURES);
                if (pi.signatures != null && pi.signatures.length > 0) sig = pi.signatures[0];
            }
            if (sig != null) {
                byte[] dig = MessageDigest.getInstance("SHA-1").digest(sig.toByteArray());
                StringBuilder sb = new StringBuilder(40);
                for (byte b : dig) {
                    int v = b & 0xFF;
                    if (v < 16) sb.append('0');
                    sb.append(Integer.toHexString(v).toUpperCase(java.util.Locale.US));
                }
                androidCertSha1 = sb.toString();
            }
        } catch (Throwable ignored) { }
    }

    void computeRoute(final double origLat, final double origLng,
                      final double destLat, final double destLng,
                      final Callback cb) {
        final String apiKey = BuildConfig.MAPS_API_KEY == null ? "" : BuildConfig.MAPS_API_KEY.trim();
        if (apiKey.length() < 10) {
            if (cb != null) cb.onFailure("MAPS_API_KEY no configurada");
            return;
        }
        executor.execute(new Runnable() {
            @Override public void run() {
                HttpURLConnection con = null;
                try {
                    JSONObject body = new JSONObject();
                    body.put("origin", makeWaypoint(origLat, origLng));
                    body.put("destination", makeWaypoint(destLat, destLng));
                    body.put("travelMode", "DRIVE");
                    body.put("routingPreference", "TRAFFIC_AWARE");
                    body.put("languageCode", "es-419");
                    body.put("units", "METRIC");
                    JSONArray extra = new JSONArray();
                    extra.put("TRAFFIC_ON_POLYLINE");
                    body.put("extraComputations", extra);

                    con = (HttpURLConnection) new URL(ENDPOINT).openConnection();
                    con.setRequestMethod("POST");
                    con.setConnectTimeout(TIMEOUT_MS);
                    con.setReadTimeout(TIMEOUT_MS);
                    con.setDoOutput(true);
                    con.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                    con.setRequestProperty("X-Goog-Api-Key", apiKey);
                    con.setRequestProperty("X-Goog-FieldMask", FIELD_MASK);
                    if (androidPkg != null && androidPkg.length() > 0) {
                        con.setRequestProperty("X-Android-Package", androidPkg);
                    }
                    if (androidCertSha1 != null && androidCertSha1.length() == 40) {
                        con.setRequestProperty("X-Android-Cert", androidCertSha1);
                    }

                    byte[] payload = body.toString().getBytes("UTF-8");
                    OutputStream os = con.getOutputStream();
                    os.write(payload);
                    os.close();

                    int code = con.getResponseCode();
                    if (code != 200) {
                        Guard.note("GoogleRoutesClient HTTP " + code);
                        if (cb != null) cb.onFailure("HTTP " + code);
                        return;
                    }
                    String resp = readUtf8(con.getInputStream());
                    HybridRouteManager.RouteResult rr = parseResponse(resp);
                    if (rr == null || rr.path.size() < 2) {
                        if (cb != null) cb.onFailure("Ruta vacia");
                        return;
                    }
                    if (cb != null) cb.onSuccess(rr);
                } catch (Throwable t) {
                    if (cb != null) cb.onFailure(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                } finally {
                    if (con != null) con.disconnect();
                }
            }
        });
    }

    void shutdown() {
        try { executor.shutdownNow(); } catch (Throwable ignored) { }
    }

    private static JSONObject makeWaypoint(double lat, double lng) throws Exception {
        JSONObject ll = new JSONObject();
        ll.put("latitude", lat);
        ll.put("longitude", lng);
        JSONObject loc = new JSONObject();
        loc.put("latLng", ll);
        JSONObject wp = new JSONObject();
        wp.put("location", loc);
        return wp;
    }

    private static HybridRouteManager.RouteResult parseResponse(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONArray routes = root.optJSONArray("routes");
        if (routes == null || routes.length() == 0) return null;
        JSONObject r0 = routes.getJSONObject(0);

        int distM = r0.optInt("distanceMeters", 0);
        int durS = parseSeconds(r0.optString("duration", "0s"));
        int staticDurS = parseSeconds(r0.optString("staticDuration", "0s"));
        if (staticDurS <= 0) staticDurS = durS;

        JSONObject polyObj = r0.optJSONObject("polyline");
        String encoded = polyObj != null ? polyObj.optString("encodedPolyline", "") : "";
        List<HybridRouteManager.GeoPoint> path = decodePolyline(encoded);

        List<HybridRouteManager.RouteStep> steps = new ArrayList<HybridRouteManager.RouteStep>();
        JSONArray legs = r0.optJSONArray("legs");
        if (legs != null && legs.length() > 0) {
            JSONArray jSteps = legs.getJSONObject(0).optJSONArray("steps");
            if (jSteps != null) {
                for (int i = 0; i < jSteps.length(); i++) {
                    JSONObject st = jSteps.getJSONObject(i);
                    int sDist = st.optInt("distanceMeters", 0);
                    String instr = "";
                    String man = "";
                    JSONObject ni = st.optJSONObject("navigationInstruction");
                    if (ni != null) {
                        instr = ni.optString("instructions", "");
                        man = ni.optString("maneuver", "");
                    }
                    double elat = 0, elng = 0;
                    JSONObject endLoc = st.optJSONObject("endLocation");
                    if (endLoc != null) {
                        JSONObject ell = endLoc.optJSONObject("latLng");
                        if (ell != null) {
                            elat = ell.optDouble("latitude", 0);
                            elng = ell.optDouble("longitude", 0);
                        }
                    }
                    steps.add(new HybridRouteManager.RouteStep(instr, man, sDist, elat, elng));
                }
            }
        }

        List<HybridRouteManager.TrafficSegment> segs = new ArrayList<HybridRouteManager.TrafficSegment>();
        JSONObject adv = r0.optJSONObject("travelAdvisory");
        if (adv != null) {
            JSONArray ivs = adv.optJSONArray("speedReadingIntervals");
            if (ivs != null) {
                for (int i = 0; i < ivs.length(); i++) {
                    JSONObject iv = ivs.getJSONObject(i);
                    int startIdx = iv.optInt("startPolylinePointIndex", 0);
                    int endIdx = iv.optInt("endPolylinePointIndex", Math.max(0, path.size() - 1));
                    String sp = iv.optString("speed", "NORMAL");
                    int cat = "TRAFFIC_JAM".equals(sp) ? HybridRouteManager.TRAFFIC_JAM
                        : "SLOW".equals(sp) ? HybridRouteManager.SLOW
                        : HybridRouteManager.NORMAL;
                    segs.add(new HybridRouteManager.TrafficSegment(startIdx, endIdx, cat));
                }
            }
        }

        return new HybridRouteManager.RouteResult(path, steps, segs, durS, staticDurS, distM, true);
    }

    private static int parseSeconds(String s) {
        if (s == null || s.length() == 0) return 0;
        String clean = s.endsWith("s") ? s.substring(0, s.length() - 1) : s;
        try { return (int) Math.round(Double.parseDouble(clean)); }
        catch (Throwable ignored) { return 0; }
    }

    /** Decodificador Polyline5 estandar de Google en Java puro. */
    static List<HybridRouteManager.GeoPoint> decodePolyline(String encoded) {
        List<HybridRouteManager.GeoPoint> poly = new ArrayList<HybridRouteManager.GeoPoint>();
        if (encoded == null || encoded.length() == 0) return poly;
        int index = 0, len = encoded.length();
        int lat = 0, lng = 0;
        while (index < len) {
            int b, shift = 0, result = 0;
            do {
                b = encoded.charAt(index++) - 63;
                result |= (b & 0x1f) << shift;
                shift += 5;
            } while (b >= 0x20 && index < len);
            int dlat = ((result & 1) != 0 ? ~(result >> 1) : (result >> 1));
            lat += dlat;

            shift = 0; result = 0;
            while (index < len) {
                b = encoded.charAt(index++) - 63;
                result |= (b & 0x1f) << shift;
                shift += 5;
                if (b < 0x20) break;
            }
            int dlng = ((result & 1) != 0 ? ~(result >> 1) : (result >> 1));
            lng += dlng;

            poly.add(new HybridRouteManager.GeoPoint(lat / 1e5, lng / 1e5));
        }
        return poly;
    }

    private static String readUtf8(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
        in.close();
        return new String(baos.toByteArray(), "UTF-8");
    }
}
