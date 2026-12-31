package com.stradaos.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Base64;
import android.util.DisplayMetrics;

import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Registrador local de telemetria y eventos en formato JSONL para diagnostico y simulaciones.
 * Guarda los archivos en almacenamiento local de la app y, si el usuario configura su token PAT
 * en Ajustes, los sube automaticamente al repositorio privado en GitHub al conectarse a internet.
 */
final class SessionLog {

    static final String DEFAULT_REPO = "gagortega-collab/free-launcher-logs";
    static final String PREF_ENABLED = "log_enabled";
    static final String PREF_AUTO_SYNC = "log_auto_sync";
    static final String PREF_REPO = "log_gh_repo";
    static final String PREF_TOKEN = "log_gh_token";
    private static final String PREF_UPLOADED = "log_uploaded_set";
    private static final int MAX_FILES = 20;

    interface SyncCb {
        void onDone(int uploaded, int pending, String error);
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static volatile File currentFile;
    private static volatile long lastSampleMs;
    private static volatile boolean syncing;
    private static volatile int sampleCount;

    private SessionLog() { }

    static File logDir(Context c) {
        File ext = null;
        try { ext = c.getExternalFilesDir("logs"); } catch (Throwable ignored) { }
        File dir = ext != null ? ext : new File(c.getFilesDir(), "logs");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    static boolean isEnabled(Context c) {
        return c.getSharedPreferences("launcher", Context.MODE_PRIVATE).getBoolean(PREF_ENABLED, true);
    }

    static void startSession(final Context c, final boolean motoScale, final String theme) {
        if (!isEnabled(c)) return;
        final Context app = c.getApplicationContext();
        IO.execute(new Runnable() {
            public void run() {
                try {
                    File dir = logDir(app);
                    pruneOld(dir);
                    String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
                    currentFile = new File(dir, "session-" + stamp + ".jsonl");
                    sampleCount = 0;

                    SharedPreferences sp = app.getSharedPreferences("launcher", Context.MODE_PRIVATE);
                    DisplayMetrics dm = app.getResources().getDisplayMetrics();
                    JSONObject o = new JSONObject();
                    o.put("t", "meta");
                    o.put("ts", System.currentTimeMillis());
                    o.put("ver", Updates.currentVersion(app));
                    o.put("sdk", Build.VERSION.SDK_INT);
                    o.put("dev", (Build.MANUFACTURER + " " + Build.MODEL).trim());
                    o.put("w", dm.widthPixels);
                    o.put("h", dm.heightPixels);
                    o.put("dpi", dm.densityDpi);
                    o.put("motoScale", motoScale);
                    o.put("theme", theme == null ? "" : theme);
                    o.put("speed_unit", sp.getString("speed_unit", "kmh"));
                    o.put("nav_app", sp.getString("nav_app", "internal"));
                    o.put("pp_city", sp.getString("pp_city", "auto"));
                    o.put("pp_vehicle", sp.getString("pp_vehicle", "car"));
                    o.put("pp_digit", sp.getInt("pp_digit", 6));
                    o.put("cr_mario_on", sp.getBoolean("cr_mario_on", true));
                    o.put("cr_pulse_on", sp.getBoolean("cr_pulse_on", true));
                    appendLine(currentFile, o.toString());
                } catch (Throwable ignored) { }
            }
        });
    }

    static void sample(final Context c, final float gpsKmh, final float obdKmh, final float dispSpeed,
                       final boolean mph, final float marioKmh, final double lat, final double lon,
                       final float brg, final int camLevel, final double camDistM, final String camId) {
        if (!isEnabled(c) || currentFile == null) return;
        long now = System.currentTimeMillis();
        long minGap = (gpsKmh >= 2f || camLevel > 0) ? 1500L : 10000L;
        if (now - lastSampleMs < minGap) return;
        lastSampleMs = now;
        sampleCount++;
        final File target = currentFile;
        final long ts = now;
        IO.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject o = new JSONObject();
                    o.put("t", "sample");
                    o.put("ts", ts);
                    o.put("gps", round1(gpsKmh));
                    if (!Float.isNaN(obdKmh)) o.put("obd", round1(obdKmh));
                    o.put("disp", round1(dispSpeed));
                    o.put("mph", mph);
                    o.put("mario", round1(marioKmh));
                    if (!Double.isNaN(lat) && !Double.isNaN(lon)) {
                        o.put("lat", Math.round(lat * 1e6) / 1e6);
                        o.put("lon", Math.round(lon * 1e6) / 1e6);
                    }
                    if (!Float.isNaN(brg)) o.put("brg", Math.round(brg));
                    if (camLevel > 0) {
                        o.put("camLvl", camLevel);
                        o.put("camM", Math.round(camDistM));
                        if (camId != null) o.put("camId", camId);
                    }
                    appendLine(target, o.toString());
                } catch (Throwable ignored) { }
            }
        });
    }

    static void event(final Context c, final String type, final String detail) {
        if (!isEnabled(c) || currentFile == null) return;
        final File target = currentFile;
        final long ts = System.currentTimeMillis();
        IO.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject o = new JSONObject();
                    o.put("t", "event");
                    o.put("ts", ts);
                    o.put("ev", type);
                    if (detail != null) o.put("msg", detail);
                    appendLine(target, o.toString());
                } catch (Throwable ignored) { }
            }
        });
    }

    static String summary(Context c) {
        File dir = logDir(c);
        File[] files = listJsonl(dir);
        long bytes = 0;
        for (File f : files) bytes += f.length();
        SharedPreferences sp = c.getSharedPreferences("launcher", Context.MODE_PRIVATE);
        boolean hasTok = sp.getString(PREF_TOKEN, "").trim().length() > 10;
        return files.length + " archivo(s) (" + Math.max(1, bytes / 1024) + " KB) · muestras hoy: " + sampleCount
            + " · GitHub: " + (hasTok ? "listo" : "sin token");
    }

    static void syncToGitHub(final Context c, final boolean manual, final SyncCb cb) {
        final Context app = c.getApplicationContext();
        final SharedPreferences sp = app.getSharedPreferences("launcher", Context.MODE_PRIVATE);
        final String token = sp.getString(PREF_TOKEN, "").trim();
        final String repo = sp.getString(PREF_REPO, DEFAULT_REPO).trim();
        if (token.length() < 10) {
            if (cb != null) cb.onDone(0, 0, manual ? "Configura tu token de GitHub primero" : null);
            return;
        }
        if (!manual && !sp.getBoolean(PREF_AUTO_SYNC, true)) return;
        if (syncing) {
            if (cb != null) cb.onDone(0, 0, "Subida en curso…");
            return;
        }
        syncing = true;
        new Thread(new Runnable() {
            public void run() {
                int ok = 0, pend = 0;
                String err = null;
                try {
                    File[] files = listJsonl(logDir(app));
                    Set<String> done = new HashSet<String>(sp.getStringSet(PREF_UPLOADED, new HashSet<String>()));
                    String devTag = sanitize((Build.MODEL == null ? "android" : Build.MODEL));

                    // 1. Prioridad: subir registro de errores/crashes (Guard fallos.txt) si cambio
                    File crashFile = new File(app.getFilesDir(), Guard.FILE);
                    if (crashFile.isFile() && crashFile.length() > 0) {
                        String crashKey = Guard.FILE + ":" + crashFile.length() + ":" + crashFile.lastModified();
                        if (manual || !done.contains(crashKey)) {
                            pend++;
                            String crashRemote = "logs/" + devTag + "/" + Guard.FILE;
                            if (putGitHubFile(repo, token, crashRemote, crashFile)) {
                                // Limpiar claves antiguas de fallos.txt para no inflar SharedPreferences
                                java.util.Iterator<String> it = done.iterator();
                                while (it.hasNext()) {
                                    if (it.next().startsWith(Guard.FILE + ":")) it.remove();
                                }
                                done.add(crashKey);
                                ok++;
                                pend--;
                            } else {
                                err = "No se pudo subir " + Guard.FILE + (lastHttpCode > 0 ? " (HTTP " + lastHttpCode + ")" : "");
                            }
                        }
                    }

                    // 2. Subir sesiones de telemetria (.jsonl)
                    for (File f : files) {
                        if (err != null) break;
                        if (f.length() < 30) continue;
                        // En modo automatico solo subir sesiones cerradas (o todas si es manual)
                        if (!manual && f.equals(currentFile)) continue;
                        String key = f.getName() + ":" + f.length();
                        if (done.contains(key)) continue;
                        pend++;
                        String remotePath = "logs/" + devTag + "/" + f.getName();
                        if (putGitHubFile(repo, token, remotePath, f)) {
                            done.add(key);
                            ok++;
                            pend--;
                        } else {
                            err = "No se pudo subir " + f.getName() + (lastHttpCode > 0 ? " (HTTP " + lastHttpCode + ")" : "");
                            break;
                        }
                    }
                    sp.edit().putStringSet(PREF_UPLOADED, done).apply();
                } catch (Throwable e) {
                    err = e.getMessage();
                } finally {
                    syncing = false;
                }
                if (cb != null) cb.onDone(ok, pend, err);
            }
        }, "SessionLogSync").start();
    }

    private static volatile int lastHttpCode;

    private static boolean putGitHubFile(String repo, String token, String remotePath, File file) {
        HttpURLConnection con = null;
        lastHttpCode = 0;
        try {
            byte[] raw = readBytes(file);
            String b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
            String apiUrl = "https://api.github.com/repos/" + repo + "/contents/" + remotePath;

            // Verificar si ya existe para obtener SHA (permite actualizar sesion actual en modo manual)
            String sha = fetchSha(apiUrl, token);

            JSONObject body = new JSONObject();
            body.put("message", "log: " + file.getName());
            body.put("content", b64);
            if (sha != null) body.put("sha", sha);

            con = (HttpURLConnection) new URL(apiUrl).openConnection();
            con.setRequestMethod("PUT");
            con.setConnectTimeout(8000);
            con.setReadTimeout(12000);
            con.setDoOutput(true);
            con.setRequestProperty("Authorization", "Bearer " + token);
            con.setRequestProperty("Accept", "application/vnd.github+json");
            con.setRequestProperty("Content-Type", "application/json");
            con.setRequestProperty("User-Agent", "FreeLauncher");
            byte[] out = body.toString().getBytes("UTF-8");
            OutputStream os = con.getOutputStream();
            os.write(out);
            os.close();
            int code = con.getResponseCode();
            lastHttpCode = code;
            return code == 200 || code == 201;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static String fetchSha(String apiUrl, String token) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(apiUrl).openConnection();
            con.setConnectTimeout(5000);
            con.setReadTimeout(5000);
            con.setRequestProperty("Authorization", "Bearer " + token);
            con.setRequestProperty("Accept", "application/vnd.github+json");
            con.setRequestProperty("User-Agent", "FreeLauncher");
            if (con.getResponseCode() == 200) {
                byte[] b = readStream(con.getInputStream());
                JSONObject o = new JSONObject(new String(b, "UTF-8"));
                String sha = o.optString("sha", "");
                return sha.length() > 0 ? sha : null;
            }
        } catch (Throwable ignored) {
        } finally {
            if (con != null) con.disconnect();
        }
        return null;
    }

    private static void appendLine(File f, String line) throws Exception {
        BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(f, true));
        try {
            bos.write(line.getBytes("UTF-8"));
            bos.write('\n');
            bos.flush();
        } finally {
            bos.close();
        }
    }

    private static File[] listJsonl(File dir) {
        File[] list = dir.listFiles();
        if (list == null) return new File[0];
        java.util.ArrayList<File> out = new java.util.ArrayList<File>();
        for (File f : list) if (f.isFile() && f.getName().endsWith(".jsonl")) out.add(f);
        File[] arr = out.toArray(new File[0]);
        Arrays.sort(arr, new Comparator<File>() {
            public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); }
        });
        return arr;
    }

    private static void pruneOld(File dir) {
        File[] arr = listJsonl(dir);
        for (int i = 0; i < arr.length - MAX_FILES; i++) {
            try { arr[i].delete(); } catch (Throwable ignored) { }
        }
    }

    private static byte[] readBytes(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try { return readStream(in); } finally { in.close(); }
    }

    private static byte[] readStream(java.io.InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
        return baos.toByteArray();
    }

    private static double round1(float v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static String sanitize(String s) {
        String r = s.toLowerCase(Locale.US).replaceAll("[^a-z0-9_-]", "_");
        return r.length() == 0 ? "android" : r;
    }
}
