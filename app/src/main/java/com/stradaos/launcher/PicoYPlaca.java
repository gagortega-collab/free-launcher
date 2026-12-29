package com.stradaos.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.text.Normalizer;
import java.util.Calendar;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Reglas de Pico y Placa por ciudad (Colombia).
 * Lee el JSON cacheado (o assets/pico_y_placa.json offline) y lo actualiza cada 24 h cuando hay internet.
 */
final class PicoYPlaca {
    private PicoYPlaca() { }

    static final int OK = 0, WARN = 1, BAN = 2;
    private static final String REMOTE_URL =
        "https://raw.githubusercontent.com/gagortega-collab/free-launcher/main/pico_y_placa.json";
    private static final long SYNC_EVERY_MS = 24 * 3600000L;

    static final class Result {
        final int state;
        final String label;
        final String cityName;
        final String detail;
        final String todayDigits;
        final int digit;
        final boolean moto;
        final String digitPos;

        Result(int state, String label, String cityName, String detail, String todayDigits, int digit, boolean moto, String digitPos) {
            this.state = state;
            this.label = label;
            this.cityName = cityName;
            this.detail = detail;
            this.todayDigits = todayDigits;
            this.digit = digit;
            this.moto = moto;
            this.digitPos = digitPos;
        }
    }

    static boolean isMoto(Context c) {
        return "moto".equals(p(c).getString("pp_vehicle", "car"));
    }

    static void setMoto(Context c, boolean moto) {
        p(c).edit().putString("pp_vehicle", moto ? "moto" : "car").apply();
    }

    static String[] cityKeys(Context c) {
        JSONObject root = loadJson(c);
        JSONObject cities = root == null ? null : root.optJSONObject("cities");
        if (cities == null) return new String[]{"bogota"};
        java.util.ArrayList<String> keys = new java.util.ArrayList<>();
        Iterator<String> it = cities.keys();
        while (it.hasNext()) keys.add(it.next());
        return keys.toArray(new String[0]);
    }

    static String[] cityNames(Context c) {
        JSONObject root = loadJson(c);
        JSONObject cities = root == null ? null : root.optJSONObject("cities");
        String[] keys = cityKeys(c);
        String[] names = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            JSONObject obj = cities == null ? null : cities.optJSONObject(keys[i]);
            names[i] = obj == null ? keys[i] : obj.optString("name", keys[i]);
        }
        return names;
    }

    private static volatile boolean syncing;
    private static volatile boolean geocoding;
    private static double lastGeoLat = Double.NaN, lastGeoLon = Double.NaN;
    private static long lastGeoAt;

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("launcher", Context.MODE_PRIVATE);
    }

    static int digit(Context c) {
        String key = isMoto(c) ? "pp_moto_digit" : "pp_digit";
        return Math.max(0, Math.min(9, p(c).getInt(key, 6)));
    }

    static void setDigit(Context c, int d) {
        String key = isMoto(c) ? "pp_moto_digit" : "pp_digit";
        p(c).edit().putInt(key, Math.max(0, Math.min(9, d))).apply();
    }

    static String cityKey(Context c) {
        return p(c).getString("pp_city", "bogota");
    }

    static void setCityKey(Context c, String key) {
        p(c).edit().putString("pp_city", key).apply();
    }

    static JSONObject loadJson(Context c) {
        String raw = p(c).getString("pp_json", null);
        if (raw != null && raw.length() > 10) {
            try { return new JSONObject(raw); } catch (Throwable ignored) { }
        }
        try (InputStream is = c.getAssets().open("pico_y_placa.json")) {
            byte[] buf = new byte[is.available()];
            int off = 0, n;
            while (off < buf.length && (n = is.read(buf, off, buf.length - off)) > 0) off += n;
            return new JSONObject(new String(buf, 0, off, "UTF-8"));
        } catch (Throwable e) {
            Guard.log("PicoYPlaca asset: " + e);
            return null;
        }
    }

    /** Sincroniza el JSON desde GitHub una vez cada 24 h cuando hay internet. */
    static void refreshIfNeeded(final Context c, boolean force, final Runnable onDone) {
        final SharedPreferences sp = p(c);
        long last = sp.getLong("pp_sync_at", 0), now = System.currentTimeMillis();
        if (!force && last > 0 && now - last < SYNC_EVERY_MS) return;
        if (syncing) return;
        syncing = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Net.init(c);
                    String url = sp.getString("pp_url", REMOTE_URL) + "?t=" + (System.currentTimeMillis() / 600000);
                    String body = new String(Net.get(url, 10000), "UTF-8");
                    JSONObject obj = new JSONObject(body);
                    if (obj.has("cities")) {
                        sp.edit().putString("pp_json", body).putLong("pp_sync_at", System.currentTimeMillis()).apply();
                        if (onDone != null) onDone.run();
                    }
                } catch (Throwable ignored) {
                } finally {
                    syncing = false;
                }
            }
        }).start();
    }

    /** Detecta la ciudad actual a partir del GPS (Geocoder + fallback OSM Nominatim). */
    static void updateLocation(final Context c, final double lat, final double lon, final Runnable onChanged) {
        long now = System.currentTimeMillis();
        if (!Double.isNaN(lastGeoLat) && now - lastGeoAt < 15 * 60000L) {
            double dLat = Math.abs(lat - lastGeoLat), dLon = Math.abs(lon - lastGeoLon);
            if (dLat < 0.045 && dLon < 0.045) return; // < ~5 km
        }
        if (geocoding) return;
        geocoding = true;
        lastGeoLat = lat;
        lastGeoLon = lon;
        lastGeoAt = now;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String city = null;
                    if (Geocoder.isPresent()) {
                        try {
                            Geocoder g = new Geocoder(c.getApplicationContext(), new Locale("es", "CO"));
                            List<Address> list = g.getFromLocation(lat, lon, 1);
                            if (list != null && !list.isEmpty()) {
                                Address a = list.get(0);
                                city = a.getLocality();
                                if (city == null || city.length() == 0) city = a.getSubAdminArea();
                                if (city == null || city.length() == 0) city = a.getAdminArea();
                            }
                        } catch (Throwable ignored) { }
                    }
                    if (city == null || city.length() == 0) {
                        Net.init(c);
                        String u = String.format(Locale.US,
                            "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%.5f&lon=%.5f&zoom=10", lat, lon);
                        HttpURLConnection h = Net.open(u, 8000);
                        h.setRequestProperty("User-Agent", "free-launcher/1.0");
                        if (h.getResponseCode() == 200) {
                            String body = new String(Backup.readAll(h.getInputStream()), "UTF-8");
                            JSONObject addr = new JSONObject(body).optJSONObject("address");
                            if (addr != null) {
                                city = addr.optString("city", addr.optString("town", addr.optString("municipality", "")));
                            }
                        }
                        h.disconnect();
                    }
                    if (city != null && city.length() > 0) {
                        String matched = matchCity(c, city);
                        if (matched != null && !matched.equals(cityKey(c))) {
                            setCityKey(c, matched);
                            if (onChanged != null) onChanged.run();
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    geocoding = false;
                }
            }
        }).start();
    }

    private static String norm(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFD)
            .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
            .toLowerCase(Locale.US).trim();
    }

    private static String matchCity(Context c, String rawCity) {
        JSONObject root = loadJson(c);
        if (root == null) return null;
        JSONObject cities = root.optJSONObject("cities");
        if (cities == null) return null;
        String target = norm(rawCity);
        Iterator<String> it = cities.keys();
        while (it.hasNext()) {
            String key = it.next();
            JSONObject obj = cities.optJSONObject(key);
            if (obj == null) continue;
            if (target.contains(norm(obj.optString("name", key)))) return key;
            JSONArray aliases = obj.optJSONArray("aliases");
            if (aliases != null) {
                for (int i = 0; i < aliases.length(); i++) {
                    String al = norm(aliases.optString(i, ""));
                    if (al.length() > 0 && (target.contains(al) || al.contains(target))) return key;
                }
            }
        }
        return null;
    }

    static Result evaluate(Context c) {
        boolean moto = isMoto(c);
        int dig = digit(c);
        JSONObject root = loadJson(c);
        if (root == null) return new Result(OK, "Sin pico y placa", "Colombia", "Sin datos locales", "Ninguno", dig, moto, "último");
        JSONObject cities = root.optJSONObject("cities");
        String key = cityKey(c);
        JSONObject city = cities == null ? null : cities.optJSONObject(key);
        if (city == null && cities != null) city = cities.optJSONObject("bogota");
        if (city == null) return new Result(OK, "Sin pico y placa", "Colombia", "", "Ninguno", dig, moto, "último");

        String cityName = city.optString("name", key);
        JSONObject rule = moto && city.has("moto") ? city.optJSONObject("moto") : city;
        if (rule == null) rule = city;
        String digitPos = "first".equals(rule.optString("digitPosition", "last")) ? "primer" : "último";
        String detail = rule.optString("note", city.optString("note", ""));

        Calendar cal = Calendar.getInstance();
        int y = cal.get(Calendar.YEAR), m = cal.get(Calendar.MONTH) + 1, d = cal.get(Calendar.DAY_OF_MONTH);
        int dow = cal.get(Calendar.DAY_OF_WEEK); // 1=Dom .. 7=Sab
        String dateStr = String.format(Locale.US, "%04d-%02d-%02d", y, m, d);
        String timeStr = String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));

        // 1. Pico y Placa Regional (Bogota, solo carros)
        JSONObject reg = moto ? null : city.optJSONObject("regional");
        if (reg != null && containsStr(reg.optJSONArray("dates"), dateStr)) {
            boolean even = (dig % 2) == 0;
            JSONArray win = reg.optJSONArray(even ? "evenWindow" : "oddWindow");
            JSONArray otherWin = reg.optJSONArray(even ? "oddWindow" : "evenWindow");
            String rStart = reg.optString("start", "12:00"), rEnd = reg.optString("end", "20:00");
            String w0 = win != null ? win.optString(0, "12:00") : "12:00";
            String w1 = win != null ? win.optString(1, "16:00") : "16:00";
            String banStart = otherWin != null ? otherWin.optString(0, "16:00") : "16:00";
            String regDetail = "Regional (" + (even ? "par" : "impar") + "): ingreso libre " + w0 + " - " + w1 + ". " + detail;
            String todayInfo = "Regional (" + rStart + " - " + rEnd + ")";
            if (timeStr.compareTo(rStart) >= 0 && timeStr.compareTo(rEnd) <= 0) {
                if (timeStr.compareTo(w0) >= 0 && timeStr.compareTo(w1) <= 0) {
                    return new Result(OK, "Sin pico y placa", cityName, regDetail, todayInfo, dig, moto, digitPos);
                }
                return new Result(BAN, "Con pico y placa", cityName, regDetail, todayInfo, dig, moto, digitPos);
            } else if (timeStr.compareTo(banStart) < 0) {
                return new Result(WARN, "Pico y placa desde las " + banStart + " h", cityName, regDetail, todayInfo, dig, moto, digitPos);
            }
            return new Result(OK, "Sin pico y placa", cityName, regDetail, todayInfo, dig, moto, digitPos);
        }

        // 2. Excepciones, suspensiones, festivos y fines de semana
        String mode = rule.optString("mode", "none");
        String susp = rule.optString("suspendedFrom", "");
        boolean holiday = containsStr(root.optJSONArray("holidays"), dateStr);
        boolean exempt = containsStr(rule.optJSONArray("exemptDates"), dateStr);
        if ("none".equals(mode) || exempt || (susp.length() > 0 && dateStr.compareTo(susp) >= 0)
                || holiday || dow == Calendar.SUNDAY || dow == Calendar.SATURDAY) {
            return new Result(OK, "Sin pico y placa", cityName, detail, "Ninguno hoy", dig, moto, digitPos);
        }

        // 3. Digitos restringidos
        JSONArray todayArr = null;
        if ("parity".equals(mode)) {
            todayArr = rule.optJSONArray((d % 2 == 0) ? "evenRestricted" : "oddRestricted");
        } else if ("weekday".equals(mode)) {
            int wd = dow - 1; // 1=Lun .. 5=Vie
            JSONObject wObj = rule.optJSONObject("weekday");
            if (wObj != null) todayArr = wObj.optJSONArray(String.valueOf(wd));
        }
        String todayStr = joinInts(todayArr);
        boolean restricted = containsInt(todayArr, dig);
        if (!restricted) return new Result(OK, "Sin pico y placa", cityName, detail, todayStr, dig, moto, digitPos);

        // 4. Horarios (o periodo especial 24h)
        JSONArray hours = rule.optJSONArray("hours");
        JSONArray special = rule.optJSONArray("specialPeriods");
        if (special != null) {
            for (int i = 0; i < special.length(); i++) {
                JSONObject sp = special.optJSONObject(i);
                if (sp != null && dateStr.compareTo(sp.optString("from", "")) >= 0
                        && dateStr.compareTo(sp.optString("to", "")) <= 0) {
                    hours = sp.optJSONArray("hours");
                    detail = sp.optString("note", detail);
                    break;
                }
            }
        }
        if (hours == null || hours.length() == 0) return new Result(OK, "Sin pico y placa", cityName, detail, todayStr, dig, moto, digitPos);

        String nextStart = null;
        for (int i = 0; i < hours.length(); i++) {
            JSONArray span = hours.optJSONArray(i);
            if (span == null || span.length() < 2) continue;
            String a = span.optString(0), z = span.optString(1);
            if (timeStr.compareTo(a) >= 0 && timeStr.compareTo(z) <= 0) {
                return new Result(BAN, "Con pico y placa", cityName, detail, todayStr, dig, moto, digitPos);
            }
            if (timeStr.compareTo(a) < 0 && (nextStart == null || a.compareTo(nextStart) < 0)) {
                nextStart = a;
            }
        }
        if (nextStart != null) {
            return new Result(WARN, "Pico y placa desde las " + nextStart + " h", cityName, detail, todayStr, dig, moto, digitPos);
        }
        return new Result(OK, "Sin pico y placa", cityName, detail, todayStr, dig, moto, digitPos);
    }

    private static String joinInts(JSONArray arr) {
        if (arr == null || arr.length() == 0) return "Ninguno hoy";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(arr.optInt(i));
        }
        return sb.toString();
    }

    private static boolean containsStr(JSONArray arr, String val) {
        if (arr == null || val == null) return false;
        for (int i = 0; i < arr.length(); i++) if (val.equals(arr.optString(i))) return true;
        return false;
    }

    private static boolean containsInt(JSONArray arr, int val) {
        if (arr == null) return false;
        for (int i = 0; i < arr.length(); i++) if (arr.optInt(i, -1) == val) return true;
        return false;
    }
}
