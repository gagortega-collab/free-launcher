package com.stradaos.launcher;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * Menu OBD de pantalla completa para Moto GP con Mini-HUD persistente (54 dp),
 * 4 pestanas grandes para guantes (MI MOTO / VIAJE / SERVICIO / DIAGNOSTICO)
 * y bloqueo de seguridad automatico para acciones destructivas a > 5 km/h.
 */
final class MotoObdOverlay extends LinearLayout {

    static final int TAB_MOTO = 0;
    static final int TAB_TRIP = 1;
    static final int TAB_SERVICE = 2;
    static final int TAB_DIAG = 3;

    interface Callback {
        void onClose();
        void onOpenObdSettings();
        void onToast(String msg);
        void onStateChanged();
    }

    private final float dp;
    private final MotoTelemetry tel;
    private final Callback cb;

    private boolean dayMode;
    private int currentTab = TAB_MOTO;
    private boolean lastLocked;

    // Mini-HUD persistente
    private LinearLayout miniHud;
    private TextView hudSpeedTv;
    private TextView hudUnitTv;
    private TextView hudGearTv;
    private FrameLayout hudRpmTrack;
    private View hudRpmFill;
    private TextView closeBtn;

    // Pestanas y cuerpo
    private final TextView[] tabBtns = new TextView[4];
    private LinearLayout bodyBox;
    private TextView lockBanner;

    MotoObdOverlay(Context c, MotoTelemetry telemetry, Callback callback) {
        super(c);
        this.dp = c.getResources().getDisplayMetrics().density;
        this.tel = telemetry;
        this.cb = callback;

        setOrientation(VERTICAL);
        setClickable(true);
        setFocusable(true);
        setVisibility(GONE);

        buildMiniHud(c);
        buildTabs(c);

        ScrollView sv = new ScrollView(c);
        sv.setFillViewport(true);
        bodyBox = new LinearLayout(c);
        bodyBox.setOrientation(VERTICAL);
        int p = px(12);
        bodyBox.setPadding(p, px(10), p, p);
        sv.addView(bodyBox, new FrameLayout.LayoutParams(-1, -2));
        addView(sv, new LayoutParams(-1, 0, 1f));

        applyTheme(false);
    }

    private int px(float d) { return Math.round(d * dp); }

    private void buildMiniHud(Context c) {
        miniHud = new LinearLayout(c);
        miniHud.setOrientation(HORIZONTAL);
        miniHud.setGravity(Gravity.CENTER_VERTICAL);
        miniHud.setPadding(px(14), px(6), px(14), px(6));

        LinearLayout left = new LinearLayout(c);
        left.setOrientation(HORIZONTAL);
        left.setGravity(Gravity.CENTER_VERTICAL);

        hudSpeedTv = new TextView(c);
        hudSpeedTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 25);
        hudSpeedTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD_ITALIC));
        hudSpeedTv.setText("0");
        left.addView(hudSpeedTv);

        hudUnitTv = new TextView(c);
        hudUnitTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hudUnitTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        hudUnitTv.setText(" km/h");
        hudUnitTv.setPadding(px(2), px(6), px(14), 0);
        left.addView(hudUnitTv);

        hudGearTv = new TextView(c);
        hudGearTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        hudGearTv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        hudGearTv.setGravity(Gravity.CENTER);
        hudGearTv.setPadding(px(12), px(2), px(12), px(2));
        hudGearTv.setText("N");
        LayoutParams glp = new LayoutParams(-2, -2);
        glp.rightMargin = px(14);
        left.addView(hudGearTv, glp);

        hudRpmTrack = new FrameLayout(c);
        hudRpmFill = new View(c);
        hudRpmTrack.addView(hudRpmFill, new FrameLayout.LayoutParams(px(40), -1));
        left.addView(hudRpmTrack, new LayoutParams(px(160), px(10)));

        miniHud.addView(left, new LayoutParams(0, -2, 1f));

        closeBtn = new TextView(c);
        closeBtn.setText("✕ VOLVER AL CLÚSTER");
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        closeBtn.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(px(16), 0, px(16), 0);
        closeBtn.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                close();
                if (cb != null) cb.onClose();
            }
        });
        miniHud.addView(closeBtn, new LayoutParams(-2, px(40)));

        addView(miniHud, new LayoutParams(-1, px(54)));
    }

    private void buildTabs(Context c) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(HORIZONTAL);
        row.setPadding(px(12), px(8), px(12), 0);
        String[] titles = { "MI MOTO", "VIAJE", "SERVICIO", "DIAGNÓSTICO" };
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView tv = new TextView(c);
            tv.setText(titles[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            tv.setGravity(Gravity.CENTER);
            tv.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    currentTab = idx;
                    styleTabs();
                    rebuildBody();
                }
            });
            LayoutParams lp = new LayoutParams(0, px(44), 1f);
            if (i > 0) lp.leftMargin = px(8);
            row.addView(tv, lp);
            tabBtns[i] = tv;
        }
        addView(row, new LayoutParams(-1, px(52)));
    }

    void open(int tab, boolean day) {
        currentTab = tab;
        applyTheme(day);
        setVisibility(VISIBLE);
        bringToFront();
        refreshLive();
        rebuildBody();
    }

    void close() {
        setVisibility(GONE);
    }

    boolean isOpen() { return getVisibility() == VISIBLE; }

    void applyTheme(boolean day) {
        dayMode = day;
        int bgScreen = day ? 0xFFFFFFFF : 0xFF000000;
        int bgCard = day ? 0xFFF1F4F8 : 0xFF0C1017;
        int bgCard2 = day ? 0xFFE4E9F1 : 0xFF121822;
        int border = day ? 0xFF1D2430 : 0xFF252E3D;
        int txt = day ? 0xFF000000 : 0xFFFFFFFF;
        int dim = day ? 0xFF3D4859 : 0xFF9AA7BC;
        int cyan = day ? 0xFF0077B6 : 0xFF18C8FF;
        int red = day ? 0xFFD90429 : 0xFFFF2A3C;

        setBackgroundColor(bgScreen);
        miniHud.setBackground(bottomBorderRect(bgCard, cyan, px(2)));
        hudSpeedTv.setTextColor(txt);
        hudUnitTv.setTextColor(dim);
        hudGearTv.setBackground(boxBg(bgCard2, border, 7, 1));
        hudRpmTrack.setBackground(boxBg(day ? 0xFFD4DCE8 : 0xFF1A222F, border, 5, 1));
        closeBtn.setBackground(boxBg(bgCard2, red, 9, 2));
        closeBtn.setTextColor(txt);

        styleTabs();
        if (isOpen()) rebuildBody();
    }

    private void styleTabs() {
        int bgCard = dayMode ? 0xFFF1F4F8 : 0xFF0C1017;
        int bgCard2 = dayMode ? 0xFFE4E9F1 : 0xFF121822;
        int border = dayMode ? 0xFF1D2430 : 0xFF252E3D;
        int txt = dayMode ? 0xFF000000 : 0xFFFFFFFF;
        int dim = dayMode ? 0xFF3D4859 : 0xFF9AA7BC;
        int cyan = dayMode ? 0xFF0077B6 : 0xFF18C8FF;

        for (int i = 0; i < 4; i++) {
            boolean act = (i == currentTab);
            tabBtns[i].setBackground(boxBg(act ? bgCard2 : bgCard, act ? cyan : border, 9, 2));
            tabBtns[i].setTextColor(act ? txt : dim);
        }
    }

    void refreshLive() {
        if (!isOpen()) return;
        int spd = Math.round(tel.speedKmh);
        hudSpeedTv.setText(String.valueOf(spd));
        hudGearTv.setText(tel.gear);
        hudGearTv.setTextColor("N".equals(tel.gear)
            ? (dayMode ? 0xFF14963F : 0xFF35E26B)
            : (dayMode ? 0xFF000000 : 0xFFFFFFFF));

        float frac = Math.min(1f, Math.max(0f, tel.rpm / 10500f));
        int trackW = hudRpmTrack.getWidth() > 0 ? hudRpmTrack.getWidth() : px(160);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) hudRpmFill.getLayoutParams();
        lp.width = Math.max(px(4), Math.round(trackW * frac));
        hudRpmFill.setLayoutParams(lp);
        int barCol = tel.rpm >= tel.shiftLightRpm ? (dayMode ? 0xFFD90429 : 0xFFFF2A3C)
            : tel.rpm >= 8000f ? (dayMode ? 0xFFD48200 : 0xFFFFB020)
            : (dayMode ? 0xFF0077B6 : 0xFF18C8FF);
        hudRpmFill.setBackgroundColor(barCol);

        boolean locked = tel.speedKmh > 5f;
        if (locked != lastLocked) {
            lastLocked = locked;
            rebuildBody();
        }
    }

    private void rebuildBody() {
        Context c = getContext();
        bodyBox.removeAllViews();
        boolean locked = tel.speedKmh > 5f;
        lastLocked = locked;

        if (locked) {
            lockBanner = new TextView(c);
            lockBanner.setText("🔒 Bloqueo de seguridad activo (> 5 km/h): resets y borrado de DTC deshabilitados en marcha.");
            lockBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            lockBanner.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            lockBanner.setTextColor(dayMode ? 0xFF7A4400 : 0xFFFFD166);
            lockBanner.setBackground(boxBg(dayMode ? 0xFFFFF3CD : 0xFF2C1A00, dayMode ? 0xFFD48200 : 0xFFFFB020, 9, 1));
            lockBanner.setPadding(px(12), px(8), px(12), px(8));
            LayoutParams blp = new LayoutParams(-1, -2);
            blp.bottomMargin = px(10);
            bodyBox.addView(lockBanner, blp);
        }

        LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(HORIZONTAL);

        if (currentTab == TAB_MOTO) {
            grid.addView(card(c, "TANQUE VIRTUAL (12 L)", Math.round(tel.fuelPct) + "%",
                "Consumo estimado · sin sensor físico", "⛽ RESET TANQUE LLENO (100%)", !locked, new OnClickListener() {
                    @Override public void onClick(View v) {
                        tel.resetFuelFull();
                        if (cb != null) { cb.onToast("Tanque virtual restablecido al 100%"); cb.onStateChanged(); }
                        rebuildBody();
                    }
                }), cardLp(false));

            String oilStr = Float.isNaN(tel.oilTempC) ? "-- °C" : Math.round(tel.oilTempC) + " °C";
            grid.addView(card(c, "ACEITE MOTOR SOCS (0x05)", oilStr,
                "Óptimo: 80–102 °C · Crítico ≥ 115 °C", null, false, null), cardLp(true));

            String batStr = Float.isNaN(tel.voltage) ? "-- V" : String.format(Locale.US, "%.1f V", tel.voltage);
            grid.addView(card(c, "VOLTAJE ESTATOR (ATRV)", batStr,
                "Regulador normal: 13.8–14.5 V", null, false, null), cardLp(true));
        } else if (currentTab == TAB_TRIP) {
            grid.addView(card(c, "ODÓMETRO TRIP 1", String.format(Locale.US, "%.1f km", tel.tripKm),
                "Motor activo: " + tel.formatEngineTime(), "↺ REINICIAR TRIP 1", !locked, new OnClickListener() {
                    @Override public void onClick(View v) {
                        tel.resetTrip1();
                        if (cb != null) { cb.onToast("Trip 1 reiniciado"); cb.onStateChanged(); }
                        rebuildBody();
                    }
                }), cardLp(false));

            grid.addView(card(c, "VELOCIDAD MÁXIMA", tel.maxSpeedKmh + " km/h",
                "Registrada en Trip 1 actual", null, false, null), cardLp(true));

            grid.addView(card(c, "AUTONOMÍA ESTIMADA", Math.round(tel.estimatedRangeKm()) + " km",
                "Base " + String.format(Locale.US, "%.1f", MotoTelemetry.KM_PER_LITER_BASE) + " km/L · Gixxer 250", null, false, null), cardLp(true));
        } else if (currentTab == TAB_SERVICE) {
            grid.addView(card(c, "PRÓXIMO CAMBIO ACEITE", Math.round(tel.serviceKm) + " km",
                "Intervalo Suzuki 10W-40: 3.000 km", "✓ REGISTRAR CAMBIO ACEITE", !locked, new OnClickListener() {
                    @Override public void onClick(View v) {
                        tel.resetOilService();
                        if (cb != null) { cb.onToast("Cambio de aceite registrado (3.000 km)"); cb.onStateChanged(); }
                        rebuildBody();
                    }
                }), cardLp(false));

            String st = tel.obdConnected ? "Conectado" : "Solo GPS (sin escáner)";
            grid.addView(card(c, "ESCÁNER OBD2", "Vgate iCar Pro 2S",
                st + (Obd.adapterInfo != null && Obd.adapterInfo.length() > 0 ? " · " + Obd.adapterInfo : ""),
                "⚙ CONFIGURAR OBD2", !locked, new OnClickListener() {
                    @Override public void onClick(View v) {
                        close();
                        if (cb != null) cb.onOpenObdSettings();
                    }
                }), cardLp(true));

            grid.addView(card(c, "PERFIL MOTO", "Gixxer 250 Naked",
                "Umbrales SOCS 104/115 °C · Corte " + tel.shiftLightRpm + " rpm", null, false, null), cardLp(true));
        } else {
            grid.addView(card(c, "ACELERADOR TPS (0x11)", tel.tpsPct + "%",
                "Carga motor (0x04): " + tel.loadPct + "%", null, false, null), cardLp(false));

            grid.addView(card(c, "SHIFT-LIGHT CORTE", tel.shiftLightRpm + " rpm",
                "Parpadeo rojo/blanco al superar umbral", "⚡ CAMBIAR UMBRAL", !locked, new OnClickListener() {
                    @Override public void onClick(View v) {
                        int nr = tel.cycleShiftLightRpm();
                        if (cb != null) { cb.onToast("Shift-Light: " + nr + " RPM"); cb.onStateChanged(); }
                        rebuildBody();
                    }
                }), cardLp(true));

            String dtcText = tel.milActive ? (tel.dtcCode.length() > 0 ? tel.dtcCode : "FALLA MIL") : "0 FALLAS";
            int dtcCol = tel.milActive ? (dayMode ? 0xFFD90429 : 0xFFFF2A3C) : (dayMode ? 0xFF14963F : 0xFF35E26B);
            LinearLayout dc = card(c, "CÓDIGOS DTC (MODO 03)", dtcText,
                tel.milActive ? "Luz MIL activa en ECU" : "Sin códigos activos", "🧹 BORRAR DTC (MODO 04)",
                !locked && tel.milActive && tel.obdConnected, new OnClickListener() {
                    @Override public void onClick(View v) {
                        Obd.requestClear();
                        if (cb != null) { cb.onToast("Solicitando borrado de DTC (Modo 04)…"); cb.onStateChanged(); }
                        rebuildBody();
                    }
                });
            if (dc.getChildCount() > 1 && dc.getChildAt(1) instanceof TextView) {
                ((TextView) dc.getChildAt(1)).setTextColor(dtcCol);
            }
            grid.addView(dc, cardLp(true));
        }

        bodyBox.addView(grid, new LayoutParams(-1, -2));
    }

    private LayoutParams cardLp(boolean leftGap) {
        LayoutParams lp = new LayoutParams(0, -1, 1f);
        if (leftGap) lp.leftMargin = px(10);
        return lp;
    }

    private LinearLayout card(Context c, String label, String value, String sub,
                              String actionLabel, boolean actionEnabled, OnClickListener onAction) {
        int bgCard = dayMode ? 0xFFF1F4F8 : 0xFF0C1017;
        int bgCard2 = dayMode ? 0xFFE4E9F1 : 0xFF121822;
        int border = dayMode ? 0xFF1D2430 : 0xFF252E3D;
        int txt = dayMode ? 0xFF000000 : 0xFFFFFFFF;
        int dim = dayMode ? 0xFF3D4859 : 0xFF9AA7BC;
        int green = dayMode ? 0xFF14963F : 0xFF35E26B;

        LinearLayout box = new LinearLayout(c);
        box.setOrientation(VERTICAL);
        box.setBackground(boxBg(bgCard, border, 11, 1));
        box.setPadding(px(12), px(12), px(12), px(12));

        TextView lb = new TextView(c);
        lb.setText(label);
        lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lb.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        lb.setTextColor(dim);
        box.addView(lb);

        TextView vl = new TextView(c);
        vl.setText(value);
        vl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        vl.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        vl.setTextColor(txt);
        vl.setPadding(0, px(4), 0, px(4));
        box.addView(vl);

        if (sub != null && sub.length() > 0) {
            TextView sb = new TextView(c);
            sb.setText(sub);
            sb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            sb.setTextColor(dim);
            box.addView(sb);
        }

        if (actionLabel != null) {
            TextView btn = new TextView(c);
            btn.setText(actionLabel);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            btn.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            btn.setGravity(Gravity.CENTER);
            btn.setTextColor(txt);
            btn.setBackground(boxBg(bgCard2, actionEnabled ? green : border, 9, 2));
            btn.setEnabled(actionEnabled);
            btn.setAlpha(actionEnabled ? 1.0f : 0.4f);
            if (actionEnabled && onAction != null) btn.setOnClickListener(onAction);
            LayoutParams blp = new LayoutParams(-1, px(44));
            blp.topMargin = px(10);
            box.addView(btn, blp);
        }
        return box;
    }

    private GradientDrawable boxBg(int fill, int stroke, float radDp, float strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(px(radDp));
        gd.setStroke(Math.max(1, px(strokeDp)), stroke);
        return gd;
    }

    private GradientDrawable bottomBorderRect(int fill, int stroke, int strokePx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setStroke(strokePx, stroke);
        return gd;
    }
}
