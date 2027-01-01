package com.stradaos.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.util.List;

/**
 * Estado de telemetria y logica de motocicleta (Suzuki Gixxer 250 Naked / Vgate iCar Pro 2S)
 * para el tema Moto GP (Edicion TFT). Reutiliza la pila ELM327 existente (Obd / ObdService)
 * sin abrir un segundo socket Bluetooth y persiste Tanque Virtual (12 L), Trip 1 y Servicio.
 */
final class MotoTelemetry {

    static final float TANK_LITERS = 12.0f;
    static final float SERVICE_INTERVAL_KM = 3000.0f;
    static final float KM_PER_LITER_BASE = 34.5f;

    // Relaciones RPM / (km/h) calibradas para Suzuki Gixxer 250 (6 velocidades)
    private static final float[] GEAR_RATIOS = { 0f, 215f, 148f, 112f, 86f, 72f, 62f };

    private static final String PREF_FUEL = "moto_fuel_pct";
    private static final String PREF_TRIP = "moto_trip1_km";
    private static final String PREF_MAX_SPD = "moto_max_spd";
    private static final String PREF_SERVICE = "moto_service_km";
    private static final String PREF_SHIFT = "moto_shift_rpm";
    private static final String PREF_DAY_MODE = "moto_day_mode";       // "auto" | "night" | "day"
    private static final String PREF_CLUSTER_MODE = "moto_cluster_mode"; // 0 = TFT, 1 = Mario SMB3

    // Estado en vivo
    volatile float speedKmh;
    volatile float rpm;
    volatile boolean rpmEstimated = true;
    volatile String gear = "N";
    volatile float fuelPct = 64f;
    volatile float oilTempC = Float.NaN;
    volatile float voltage = Float.NaN;
    volatile int tpsPct;
    volatile int loadPct;
    volatile boolean obdConnected;
    volatile boolean gpsFix;
    volatile boolean milActive;
    volatile String dtcCode = "";
    volatile int speedLimit = 50;

    // Acumuladores persistentes
    volatile float tripKm = 0f;
    volatile int maxSpeedKmh = 0;
    volatile float serviceKm = SERVICE_INTERVAL_KM;
    volatile int shiftLightRpm = 9200;
    volatile long engineSec = 0L;
    volatile float movingSec = 0f;
    volatile float stoppedSec = 0f;

    // Perfil de conduccion automatico URBANO / CARRETERA (con histeresis)
    volatile boolean highwayMode;
    private float highSpdAccSec;
    private float lowSpdAccSec;
    private long manualProfileUntilMs;

    private final SharedPreferences prefs;
    private long lastTickMs;
    private long lastPersistMs;
    private float savedRpmHi1 = Float.NaN, savedRpmHi2 = Float.NaN;
    private float savedCoolHi1 = Float.NaN, savedCoolHi2 = Float.NaN;
    private boolean motoThresholdsApplied;

    MotoTelemetry(Context c) {
        prefs = c.getApplicationContext().getSharedPreferences("launcher", Context.MODE_PRIVATE);
        fuelPct = clamp(prefs.getFloat(PREF_FUEL, 75f), 0f, 100f);
        tripKm = Math.max(0f, prefs.getFloat(PREF_TRIP, 0f));
        maxSpeedKmh = Math.max(0, prefs.getInt(PREF_MAX_SPD, 0));
        serviceKm = clamp(prefs.getFloat(PREF_SERVICE, SERVICE_INTERVAL_KM), 0f, SERVICE_INTERVAL_KM);
        shiftLightRpm = prefs.getInt(PREF_SHIFT, 9200);
        movingSec = Math.max(0f, prefs.getFloat("moto_moving_sec", 0f));
        stoppedSec = Math.max(0f, prefs.getFloat("moto_stopped_sec", 0f));
        lastTickMs = SystemClock.elapsedRealtime();
        lastPersistMs = lastTickMs;
    }

    /** Aplica umbrales seguros para Gixxer 250 SOCS sobre Obd para evitar falsas alertas de carro. */
    void applyMotoObdThresholds(boolean enable) {
        if (enable && !motoThresholdsApplied) {
            savedRpmHi1 = Obd.RPM.hi1;
            savedRpmHi2 = Obd.RPM.hi2;
            savedCoolHi1 = Obd.COOLANT.hi1;
            savedCoolHi2 = Obd.COOLANT.hi2;
            Obd.RPM.hi1 = 9200f;
            Obd.RPM.hi2 = 10000f;
            Obd.COOLANT.hi1 = 104f;
            Obd.COOLANT.hi2 = 115f;
            motoThresholdsApplied = true;
        } else if (!enable && motoThresholdsApplied) {
            Obd.RPM.hi1 = savedRpmHi1;
            Obd.RPM.hi2 = savedRpmHi2;
            Obd.COOLANT.hi1 = savedCoolHi1;
            Obd.COOLANT.hi2 = savedCoolHi2;
            motoThresholdsApplied = false;
        }
    }

    /** Actualiza el estado a partir de velocidad GPS/OBD, limite de via y sensores Obd en vivo. */
    void update(float gpsSpeedKmh, boolean gpsOk, int roadLimitKmh) {
        long now = SystemClock.elapsedRealtime();
        float dtSec = Math.min(2.0f, Math.max(0f, (now - lastTickMs) / 1000f));
        lastTickMs = now;

        boolean live = Obd.status == Obd.LIVE;
        obdConnected = live;
        gpsFix = gpsOk;

        // Velocidad: OBD prioritario si conectado y reportando, si no GPS
        float spd = 0f;
        if (live && Obd.SPEED.has()) {
            spd = Math.max(0f, Obd.SPEED.value);
        } else if (gpsOk && !Float.isNaN(gpsSpeedKmh)) {
            spd = Math.max(0f, gpsSpeedKmh);
        }
        if (spd < 1.5f) spd = 0f;
        speedKmh = spd;

        if (roadLimitKmh > 0) speedLimit = roadLimitKmh;

        // RPM y Marcha
        if (live && Obd.RPM.has()) {
            rpm = clamp(Obd.RPM.value, 0f, 10500f);
            rpmEstimated = false;
            gear = computeGearFromRpmSpeed(rpm, spd);
        } else {
            // Modo SOLO GPS: estima marcha y RPM realistas de Gixxer 250 (etiqueta EST.)
            rpmEstimated = true;
            gear = computeAutoGear(spd);
            rpm = estimateRpmForSpeed(spd, gear);
        }

        // Temperatura de aceite SOCS (0x5C si existe, si no 0x05 que en Suzuki reporta aceite SOCS)
        if (live && Obd.OILT.has()) oilTempC = Obd.OILT.value;
        else if (live && Obd.COOLANT.has()) oilTempC = Obd.COOLANT.value;
        else oilTempC = Float.NaN;

        // Voltaje bateria / estator (ATRV)
        voltage = (live && Obd.VOLT.has()) ? Obd.VOLT.value : Float.NaN;

        // TPS y Carga
        if (live && Obd.THROTTLE.has()) tpsPct = Math.round(clamp(Obd.THROTTLE.value, 0f, 100f));
        else tpsPct = Math.round(clamp((rpm / 10500f) * 80f + (spd > 0f ? 8f : 0f), 4f, 100f));

        if (live && Obd.LOAD.has()) loadPct = Math.round(clamp(Obd.LOAD.value, 0f, 100f));
        else loadPct = Math.round(clamp(tpsPct * 0.85f + 10f, 10f, 100f));

        // MIL / DTCs
        List<String> list = Obd.dtcs;
        if (live && (Obd.mil || (list != null && !list.isEmpty()))) {
            milActive = true;
            dtcCode = (list != null && !list.isEmpty()) ? list.get(0) : "MIL";
        } else {
            milActive = false;
            dtcCode = "";
        }

        // Integracion de distancia, consumo virtual (12 L), servicio, marcha/parada y perfil automatico
        if (dtSec > 0f) {
            if (spd >= 2f || (live && rpm > 900f)) {
                engineSec += Math.round(dtSec);
            }
            if (spd >= 3f) {
                movingSec += dtSec;
            } else if (tripKm > 0.05f || movingSec > 10f) {
                // Solo cuenta tiempo detenido cuando ya inicio un recorrido real
                stoppedSec += dtSec;
            }
            if (spd >= 2f) {
                float dKm = (spd / 3600f) * dtSec;
                tripKm += dKm;
                serviceKm = Math.max(0f, serviceKm - dKm);

                int spInt = Math.round(spd);
                if (spInt > maxSpeedKmh) maxSpeedKmh = spInt;

                // Consumo estimado modulado por carga/TPS (o flujo MAP si existe)
                float loadFactor = 0.78f + (loadPct / 100f) * 0.55f;
                float litersUsed = (dKm / KM_PER_LITER_BASE) * loadFactor;
                float pctUsed = (litersUsed / TANK_LITERS) * 100f;
                fuelPct = clamp(fuelPct - pctUsed, 0f, 100f);
            }

            // Auto URBANO / CARRETERA con histeresis (respetando override manual por 2 min)
            if (now >= manualProfileUntilMs) {
                if (spd >= 68f) {
                    highSpdAccSec += dtSec;
                    lowSpdAccSec = 0f;
                    if (highSpdAccSec >= 6f) highwayMode = true;
                } else if (spd < 50f) {
                    lowSpdAccSec += dtSec;
                    highSpdAccSec = 0f;
                    if (lowSpdAccSec >= 10f) highwayMode = false;
                } else {
                    highSpdAccSec = Math.max(0f, highSpdAccSec - dtSec * 0.5f);
                    lowSpdAccSec = Math.max(0f, lowSpdAccSec - dtSec * 0.5f);
                }
            }
        }

        if (now - lastPersistMs >= 15_000L) {
            persist();
            lastPersistMs = now;
        }
    }

    void persist() {
        prefs.edit()
            .putFloat(PREF_FUEL, fuelPct)
            .putFloat(PREF_TRIP, tripKm)
            .putInt(PREF_MAX_SPD, maxSpeedKmh)
            .putFloat(PREF_SERVICE, serviceKm)
            .putInt(PREF_SHIFT, shiftLightRpm)
            .putFloat("moto_moving_sec", movingSec)
            .putFloat("moto_stopped_sec", stoppedSec)
            .apply();
    }

    void resetFuelFull() {
        fuelPct = 100f;
        persist();
    }

    void resetTrip1() {
        tripKm = 0f;
        maxSpeedKmh = 0;
        engineSec = 0L;
        movingSec = 0f;
        stoppedSec = 0f;
        persist();
    }

    /** Zona roja dinamica en frio (BMW TFT Warm-up Shift-Light): 6000 RPM frio -> shiftLightRpm a >= 65 °C. */
    int effectiveShiftRpm() {
        if (!obdConnected || Float.isNaN(oilTempC)) return shiftLightRpm;
        if (oilTempC <= 45f) return Math.min(shiftLightRpm, 6000);
        if (oilTempC >= 65f) return shiftLightRpm;
        float t = (oilTempC - 45f) / 20f;
        return Math.round(6000f + (shiftLightRpm - 6000f) * t);
    }

    boolean isWarmingUp() {
        return obdConnected && !Float.isNaN(oilTempC) && oilTempC < 65f;
    }

    void toggleRideProfile() {
        highwayMode = !highwayMode;
        highSpdAccSec = 0f;
        lowSpdAccSec = 0f;
        manualProfileUntilMs = SystemClock.elapsedRealtime() + 120_000L;
    }

    float avgMovingSpeedKmh() {
        if (movingSec < 5f) return 0f;
        return tripKm / (movingSec / 3600f);
    }

    String formatMoveStop() {
        int m = Math.round(movingSec / 60f);
        int p = Math.round(stoppedSec / 60f);
        return m + "m / " + p + "m";
    }

    void resetOilService() {
        serviceKm = SERVICE_INTERVAL_KM;
        persist();
    }

    int cycleShiftLightRpm() {
        int[] opts = { 8500, 9000, 9200, 9600 };
        int idx = 0;
        for (int i = 0; i < opts.length; i++) {
            if (opts[i] == shiftLightRpm) { idx = (i + 1) % opts.length; break; }
        }
        shiftLightRpm = opts[idx];
        persist();
        return shiftLightRpm;
    }

    float estimatedRangeKm() {
        return (fuelPct / 100f) * TANK_LITERS * KM_PER_LITER_BASE;
    }

    String formatEngineTime() {
        long m = engineSec / 60L;
        long h = m / 60L;
        long remM = m % 60L;
        return String.format(java.util.Locale.US, "%02d:%02d h", h, remM);
    }

    String getDayModePref() {
        return prefs.getString(PREF_DAY_MODE, "auto");
    }

    String cycleDayModePref() {
        String cur = getDayModePref();
        String next = "auto".equals(cur) ? "night" : "night".equals(cur) ? "day" : "auto";
        prefs.edit().putString(PREF_DAY_MODE, next).apply();
        return next;
    }

    boolean isDayActive() {
        String m = getDayModePref();
        if ("day".equals(m)) return true;
        if ("night".equals(m)) return false;
        int hr = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        return hr >= 6 && hr < 18;
    }

    int getClusterMode() {
        return prefs.getInt(PREF_CLUSTER_MODE, 0);
    }

    void setClusterMode(int mode) {
        prefs.edit().putInt(PREF_CLUSTER_MODE, mode == 1 ? 1 : 0).apply();
    }

    static String computeAutoGear(float spd) {
        if (spd <= 1.5f) return "N";
        if (spd < 28f) return "1";
        if (spd < 50f) return "2";
        if (spd < 72f) return "3";
        if (spd < 98f) return "4";
        if (spd < 126f) return "5";
        return "6";
    }

    static float estimateRpmForSpeed(float spd, String g) {
        if (spd <= 1.5f || "N".equals(g)) return 1450f;
        int gn = 1;
        try { gn = Integer.parseInt(g); } catch (Throwable ignored) { }
        if (gn < 1 || gn > 6) gn = 1;
        return clamp(spd * GEAR_RATIOS[gn], 1500f, 10400f);
    }

    static String computeGearFromRpmSpeed(float rpm, float spd) {
        if (spd <= 1.5f) return "N";
        float ratio = rpm / spd;
        int bestG = 1;
        float bestErr = Float.MAX_VALUE;
        for (int g = 1; g <= 6; g++) {
            float err = Math.abs(ratio - GEAR_RATIOS[g]);
            if (err < bestErr) {
                bestErr = err;
                bestG = g;
            }
        }
        return String.valueOf(bestG);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
