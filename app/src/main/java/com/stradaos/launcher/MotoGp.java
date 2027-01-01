package com.stradaos.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Tema dedicado de motocicleta: Moto GP (Edicion TFT · Suzuki Gixxer 250 / Lenovo Z5 18.7:9).
 * Estetica limpia sin emojis para maxima legibilidad con guantes y 60 FPS fluidos:
 * - Barra superior 38 dp limpia: OBD2/GPS, Clima/P&P compacto, MIL, Proximo giro, MSG, Hora/Bateria,
 *   AUTO/NOCHE/DIA, APPS y AJUSTES.
 * - Transicion fluida GPU del mapa (sin redimensionar SurfaceView en cada frame -> cero tirones).
 * - Solo 2 modos de cluster: TFT (MotoClusterView con LUT 60 FPS) <-> MARIO (MarioSpeedometerView real).
 * - Fila OBD2 (COMBUSTIBLE barra+%, ACEITE °C, BATERIA V) sin desbordes ni recortes en 55/45.
 * - Dock de guantes limpio y espacioso: Musica, SIG., MARIO/TFT, MAPA/OCULTAR.
 */
final class MotoGp {

    static final String ID = "moto_gp";

    private MotoGp() { }

    static int base(boolean light) { return light ? 0xFFFFFFFF : 0xFF000000; }

    interface Host {
        void onOpenSettings();
        void onOpenObdSettings();
        void onOpenApps();
        void onOpenPicoYPlaca();
        void onOpenNavSearch();
        void onOpenMessages();
        void onMediaPlayPause();
        void onMediaNext();
        void onRecenterMap();
        void onCycleAudioMode();
        void onAnswerCall();
        void onEndCall();
        void onMapSlotChanged(boolean visible, FrameLayout mapSlot);
        void onToast(String msg);
    }

    /** Miniatura para Apariencia -> Estilo (dibuja el tablero TFT curvo-conico). */
    static final class Thumb extends View {
        boolean selected;
        private final boolean portrait, light;
        private final float s;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final Path arc = new Path();

        Thumb(Context c, float s, boolean portrait, boolean light) {
            super(c);
            this.s = s;
            this.portrait = portrait;
            this.light = light;
        }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            int h = Math.round(w * (portrait ? 0.72f : 0.48f));
            setMeasuredDimension(w, Math.max(Math.round(72 * s), h));
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float rad = 10 * s;
            rf.set(0, 0, w, h);
            p.setStyle(Paint.Style.FILL);
            p.setColor(light ? 0xFFFFFFFF : 0xFF000000);
            c.drawRoundRect(rf, rad, rad, p);

            p.setColor(light ? 0xFFE4E9F1 : 0xFF0C1017);
            c.drawRect(0, 0, w, h * 0.16f, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setStrokeWidth(Math.max(4f, h * 0.08f));
            arc.rewind();
            arc.moveTo(w * 0.16f, h * 0.62f);
            arc.quadTo(w * 0.12f, h * 0.28f, w * 0.34f, h * 0.28f);
            arc.lineTo(w * 0.74f, h * 0.25f);
            p.setColor(light ? 0xFF1B4F72 : 0xFFB9CAD8);
            c.drawPath(arc, p);

            p.setColor(0xFFF59E0B);
            c.drawLine(w * 0.74f, h * 0.25f, w * 0.83f, h * 0.24f, p);
            p.setColor(0xFFFF2A3C);
            c.drawLine(w * 0.83f, h * 0.24f, w * 0.92f, h * 0.23f, p);

            p.setStyle(Paint.Style.FILL);
            p.setColor(light ? 0xFF000000 : 0xFFFFFFFF);
            p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD_ITALIC));
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(h * 0.28f);
            c.drawText("72", w * 0.50f, h * 0.60f, p);
            p.setColor(0xFF35E26B);
            p.setTextSize(h * 0.20f);
            c.drawText("4", w * 0.78f, h * 0.58f, p);

            p.setColor(light ? 0xFFF1F4F8 : 0xFF121822);
            rf.set(w * 0.06f, h * 0.76f, w * 0.94f, h * 0.92f);
            c.drawRoundRect(rf, 4 * s, 4 * s, p);

            if (selected) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.5f * s);
                p.setColor(0xFF18C8FF);
                rf.set(1.5f * s, 1.5f * s, w - 1.5f * s, h - 1.5f * s);
                c.drawRoundRect(rf, rad, rad, p);
            }
        }
    }

    /** Vista raiz completa del tema Moto GP (Edicion TFT, limpia sin emojis y 60 FPS fluidos). */
    static final class Dashboard extends FrameLayout {

        private final Context ctx;
        private final float dp;
        private final MotoTelemetry tel;
        private final Host host;
        private final Handler h = new Handler(Looper.getMainLooper());
        private final DecelerateInterpolator decel = new DecelerateInterpolator(1.6f);

        private boolean dayMode;
        private boolean mapVisible;
        private int tripCycleIdx;
        private int clusterMode; // 0 = TFT, 1 = Mario SMB3
        private boolean isPlaying;
        private String trackTitle = "Sin música";
        private boolean camDangerPulse;
        private SpeedCameraMonitor.CameraAlert lastCamAlert;

        private LinearLayout rootCol;

        // Barra superior (38 dp)
        private LinearLayout topBar;
        private LinearLayout pillObd;
        private View obdDot;
        private TextView obdText;
        private TextView pillWeather;
        private TextView pillWxAlert;
        private TextView pillService;
        private TextView pillMil;
        private TextView pillNavTop;
        private TextView pillMsg;
        private TextView pillProfile;
        private boolean lastHighwayMode;
        private boolean wxAlertShown;
        private String wxAlertKind = "";
        private boolean serviceShown;
        private LinearLayout pillClockBox;
        private TextView clockTimeTv;
        private View clockSep;
        private TextView clockBatTv;
        private TextView btnDayNight;
        private TextView btnApps;
        private TextView btnSettings;

        // Area principal
        private LinearLayout mainArea;
        private LinearLayout leftCol;
        private LinearLayout rightCol;

        // Cluster box
        private FrameLayout clusterBox;
        private TextView btnTrip;
        private MotoClusterView tftView;
        private FrameLayout marioHolder;
        private MarioSpeedometerView marioView;
        private TextView marioHudSpd;
        private TextView marioHudGear;

        // Banner prioritario de fotomultas
        private LinearLayout camBanner;
        private TextView camLimitBadge;
        private TextView camTitle;
        private TextView camSub;
        private TextView camDist;

        // Fila OBD2 (con modo compacto horizontal en SOLO GPS cuando Aceite y Bateria estan ocultos)
        private LinearLayout obdRow;
        private LinearLayout cardFuel, cardOil, cardBat;
        private LinearLayout fuelTopRow, fuelBotRow;
        private TextView fuelLbl, fuelStatus, fuelPctText, fuelTag;
        private FrameLayout fuelBarTrack;
        private View fuelBarFill;
        private TextView oilLbl, oilStatus, oilVal;
        private TextView batLbl, batStatus, batVal;
        private boolean lastObdCardsShown = true;

        // Dock inferior guantes
        private LinearLayout btnMusicPlay;
        private TextView musicIcon, musicStateTxt, musicTrack;
        private VoiceWaveView voiceWave;
        private TextView btnMusicNext;
        private TextView btnClusterMode;
        private TextView btnToggleMap;

        // Columna derecha (Mapa Hibrido)
        private LinearLayout turnCard;
        private TextView turnArrow, turnDist, turnStreet;
        private FrameLayout mapBox;
        private FrameLayout mapSlot;
        private TextView mapSourceTag;
        private TextView fabAudio, fabSearch, fabCenter, fabObd;

        // Overlay OBD + Banner WhatsApp + Banner Llamada entrante
        private MotoObdOverlay obdOverlay;
        private MsgCenter.BannerView msgBanner;
        private LinearLayout callBanner;
        private TextView callTitleTv, callSubTv, btnCallAnswer, btnCallReject;
        private boolean callBannerShown;

        private final Runnable uiTicker = new Runnable() {
            @Override public void run() {
                updateClockAndBattery();
                if (lastCamAlert != null && lastCamAlert.level == SpeedCameraMonitor.ALERT_RED) {
                    camDangerPulse = !camDangerPulse;
                    styleCamBanner(lastCamAlert);
                }
                if ("auto".equals(tel.getDayModePref())) {
                    boolean wantDay = tel.isDayActive();
                    if (wantDay != dayMode) applyPalette(wantDay);
                }
                if (obdOverlay != null && obdOverlay.isOpen()) obdOverlay.refreshLive();
                h.postDelayed(this, 650L);
            }
        };

        Dashboard(Context c, MotoTelemetry telemetry, Host host, int safeLeftPx, int safeRightPx) {
            super(c);
            this.ctx = c;
            this.dp = c.getResources().getDisplayMetrics().density;
            this.tel = telemetry;
            this.host = host;
            this.clusterMode = tel.getClusterMode();
            this.dayMode = tel.isDayActive();

            rootCol = new LinearLayout(c);
            rootCol.setOrientation(LinearLayout.VERTICAL);
            rootCol.setPadding(Math.max(0, safeLeftPx), 0, Math.max(0, safeRightPx), 0);
            addView(rootCol, new LayoutParams(-1, -1));

            buildTopBar(c);
            buildMainArea(c);

            obdOverlay = new MotoObdOverlay(c, tel, new MotoObdOverlay.Callback() {
                @Override public void onClose() { syncAll(); }
                @Override public void onOpenObdSettings() { if (Dashboard.this.host != null) Dashboard.this.host.onOpenObdSettings(); }
                @Override public void onToast(String msg) { if (Dashboard.this.host != null) Dashboard.this.host.onToast(msg); }
                @Override public void onStateChanged() { syncAll(); }
            });
            addView(obdOverlay, new LayoutParams(-1, -1));

            applyClusterMode();
            applyPalette(dayMode);
            syncAll();
            tftView.startIgnitionSweep();
        }

        private int px(float d) { return Math.round(d * dp); }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            h.removeCallbacks(uiTicker);
            h.post(uiTicker);
        }

        @Override protected void onDetachedFromWindow() {
            h.removeCallbacks(uiTicker);
            rightCol.animate().cancel();
            if (btnTrip != null) btnTrip.animate().cancel();
            if (pillWxAlert != null) pillWxAlert.animate().cancel();
            if (pillService != null) pillService.animate().cancel();
            if (pillProfile != null) pillProfile.animate().cancel();
            if (callBanner != null) callBanner.animate().cancel();
            if (camBanner != null) camBanner.animate().cancel();
            if (turnCard != null) turnCard.animate().cancel();
            super.onDetachedFromWindow();
        }

        private void buildTopBar(Context c) {
            topBar = new LinearLayout(c);
            topBar.setOrientation(LinearLayout.HORIZONTAL);
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            topBar.setPadding(px(8), px(4), px(8), px(4));

            // Grupo Izquierdo
            LinearLayout left = new LinearLayout(c);
            left.setOrientation(LinearLayout.HORIZONTAL);
            left.setGravity(Gravity.CENTER_VERTICAL);

            pillObd = new LinearLayout(c);
            pillObd.setOrientation(LinearLayout.HORIZONTAL);
            pillObd.setGravity(Gravity.CENTER_VERTICAL);
            pillObd.setPadding(px(8), 0, px(8), 0);
            obdDot = new View(c);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(px(7), px(7));
            dlp.rightMargin = px(5);
            pillObd.addView(obdDot, dlp);
            obdText = mkText(c, "GPS", 11f, true);
            obdText.setSingleLine(true);
            pillObd.addView(obdText);
            pillObd.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_MOTO, dayMode); }
            });
            left.addView(pillObd, pillLp(false));

            pillWeather = mkText(c, "Bogotá · Libre", 11f, true);
            pillWeather.setGravity(Gravity.CENTER_VERTICAL);
            pillWeather.setPadding(px(8), 0, px(8), 0);
            pillWeather.setSingleLine(true);
            pillWeather.setEllipsize(TextUtils.TruncateAt.END);
            pillWeather.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenPicoYPlaca(); }
            });
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, px(28), 1f);
            wlp.leftMargin = px(5);
            left.addView(pillWeather, wlp);

            pillWxAlert = mkText(c, "FRÍO", 10f, true);
            pillWxAlert.setGravity(Gravity.CENTER);
            pillWxAlert.setPadding(px(7), 0, px(7), 0);
            pillWxAlert.setSingleLine(true);
            pillWxAlert.setVisibility(GONE);
            pillWxAlert.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenPicoYPlaca(); }
            });
            left.addView(pillWxAlert, pillLp(true));

            pillService = mkText(c, "SERVICIO", 10f, true);
            pillService.setGravity(Gravity.CENTER);
            pillService.setPadding(px(7), 0, px(7), 0);
            pillService.setSingleLine(true);
            pillService.setVisibility(GONE);
            pillService.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_SERVICE, dayMode); }
            });
            left.addView(pillService, pillLp(true));

            pillMil = mkText(c, "MIL", 11f, true);
            pillMil.setGravity(Gravity.CENTER);
            pillMil.setPadding(px(7), 0, px(7), 0);
            pillMil.setSingleLine(true);
            pillMil.setVisibility(GONE);
            pillMil.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_DIAG, dayMode); }
            });
            left.addView(pillMil, pillLp(true));

            topBar.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

            // Grupo Derecho (sin emojis, compacto y sin cortes)
            LinearLayout right = new LinearLayout(c);
            right.setOrientation(LinearLayout.HORIZONTAL);
            right.setGravity(Gravity.CENTER_VERTICAL);

            pillNavTop = mkText(c, "MAPA", 11f, true);
            pillNavTop.setGravity(Gravity.CENTER_VERTICAL);
            pillNavTop.setPadding(px(8), 0, px(8), 0);
            pillNavTop.setSingleLine(true);
            pillNavTop.setMaxWidth(px(155));
            pillNavTop.setEllipsize(TextUtils.TruncateAt.END);
            pillNavTop.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { toggleMap(); }
            });
            right.addView(pillNavTop, pillLp(true));

            pillMsg = mkText(c, "MSG 1", 10.5f, true);
            pillMsg.setGravity(Gravity.CENTER);
            pillMsg.setPadding(px(7), 0, px(7), 0);
            pillMsg.setSingleLine(true);
            pillMsg.setVisibility(GONE);
            pillMsg.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenMessages(); }
            });
            right.addView(pillMsg, pillLp(true));

            // Pildora protagonica de Hora + Bateria del telefono (grande y legible en manubrio)
            pillClockBox = new LinearLayout(c);
            pillClockBox.setOrientation(LinearLayout.HORIZONTAL);
            pillClockBox.setGravity(Gravity.CENTER_VERTICAL);
            pillClockBox.setPadding(px(10), 0, px(10), 0);

            clockTimeTv = mkText(c, "12:00", 16.5f, true);
            clockTimeTv.setSingleLine(true);
            pillClockBox.addView(clockTimeTv);

            clockSep = new View(c);
            LinearLayout.LayoutParams seplp = new LinearLayout.LayoutParams(Math.max(1, px(1.5f)), px(14));
            seplp.leftMargin = px(7);
            seplp.rightMargin = px(7);
            pillClockBox.addView(clockSep, seplp);

            clockBatTv = mkText(c, "92%", 14.5f, true);
            clockBatTv.setSingleLine(true);
            pillClockBox.addView(clockBatTv);

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, px(34));
            clp.leftMargin = px(5);
            right.addView(pillClockBox, clp);

            btnDayNight = mkText(c, "AUTO", 10.5f, true);
            btnDayNight.setGravity(Gravity.CENTER);
            btnDayNight.setPadding(px(8), 0, px(8), 0);
            btnDayNight.setSingleLine(true);
            btnDayNight.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    tel.cycleDayModePref();
                    applyPalette(tel.isDayActive());
                }
            });
            right.addView(btnDayNight, pillLp(true));

            btnApps = mkText(c, "APPS", 10.5f, true);
            btnApps.setGravity(Gravity.CENTER);
            btnApps.setPadding(px(7), 0, px(7), 0);
            btnApps.setSingleLine(true);
            btnApps.setContentDescription("Aplicaciones");
            btnApps.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenApps(); }
            });
            right.addView(btnApps, pillLp(true));

            btnSettings = mkText(c, "AJUSTES", 10.5f, true);
            btnSettings.setGravity(Gravity.CENTER);
            btnSettings.setPadding(px(7), 0, px(7), 0);
            btnSettings.setSingleLine(true);
            btnSettings.setContentDescription("Ajustes");
            btnSettings.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenSettings(); }
            });
            right.addView(btnSettings, pillLp(true));

            topBar.addView(right, new LinearLayout.LayoutParams(-2, -2));
            rootCol.addView(topBar, new LinearLayout.LayoutParams(-1, px(42)));
        }

        private LinearLayout.LayoutParams pillLp(boolean leftGap) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(28));
            if (leftGap) lp.leftMargin = px(5);
            return lp;
        }

        private void buildMainArea(Context c) {
            mainArea = new LinearLayout(c);
            mainArea.setOrientation(LinearLayout.HORIZONTAL);
            mainArea.setPadding(px(8), px(5), px(8), px(6));

            // === COLUMNA IZQUIERDA (Cluster + OBD + Dock guantes) ===
            leftCol = new LinearLayout(c);
            leftCol.setOrientation(LinearLayout.VERTICAL);

            // 1. Contenedor de Cluster
            clusterBox = new FrameLayout(c);
            clusterBox.setClipToPadding(true);

            tftView = new MotoClusterView(c);
            clusterBox.addView(tftView, new LayoutParams(-1, -1));

            // Modo 1: Mario SMB3 real (atlas NES 247x62 + umbrales aprobados 30/55/85/130)
            marioHolder = new FrameLayout(c);
            marioHolder.setVisibility(GONE);
            marioView = new MarioSpeedometerView(c);
            marioHolder.addView(marioView, new LayoutParams(-1, -1));

            LinearLayout marioHud = new LinearLayout(c);
            marioHud.setOrientation(LinearLayout.VERTICAL);
            marioHud.setGravity(Gravity.CENTER_HORIZONTAL);
            marioHud.setPadding(0, px(10), 0, 0);
            marioHudSpd = mkText(c, "0 KM/H", 32f, true);
            marioHudSpd.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            marioHudGear = mkText(c, "MARCHA N", 12.5f, true);
            marioHudGear.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            marioHud.addView(marioHudSpd);
            marioHud.addView(marioHudGear);
            LayoutParams mhlp = new LayoutParams(-2, -2);
            mhlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            marioHolder.addView(marioHud, mhlp);
            clusterBox.addView(marioHolder, new LayoutParams(-1, -1));

            btnTrip = mkText(c, "TRIP 1  0.0 km", 12f, true);
            btnTrip.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            btnTrip.setPadding(px(10), px(5), px(10), px(5));
            btnTrip.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    tripCycleIdx = (tripCycleIdx + 1) % 6;
                    animateTripTransition();
                }
            });
            LayoutParams trlp = new LayoutParams(-2, -2);
            trlp.gravity = Gravity.TOP | Gravity.LEFT;
            trlp.leftMargin = px(6);
            trlp.topMargin = px(3);
            clusterBox.addView(btnTrip, trlp);

            // Perfil automatico URBANO / CARRETERA (tocable para anular 2 min)
            pillProfile = mkText(c, "URBANO", 10.5f, true);
            pillProfile.setGravity(Gravity.CENTER);
            pillProfile.setPadding(px(9), px(4), px(9), px(4));
            pillProfile.setSingleLine(true);
            pillProfile.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    tel.toggleRideProfile();
                    applyRideProfile(tel.highwayMode, true);
                    if (host != null) host.onToast(tel.highwayMode ? "Perfil CARRETERA (2 min)" : "Perfil URBANO (2 min)");
                }
            });
            LayoutParams pflp = new LayoutParams(-2, -2);
            pflp.gravity = Gravity.TOP | Gravity.RIGHT;
            pflp.rightMargin = px(8);
            pflp.topMargin = px(5);
            clusterBox.addView(pillProfile, pflp);

            // Banner prioritario de fotomultas
            buildCamBanner(c);
            LayoutParams cblp = new LayoutParams(-1, -2);
            cblp.gravity = Gravity.BOTTOM;
            cblp.setMargins(px(8), 0, px(8), px(8));
            clusterBox.addView(camBanner, cblp);

            leftCol.addView(clusterBox, new LinearLayout.LayoutParams(-1, 0, 1f));

            // 2. Fila de Telemetria OBD2 (auto-oculta Aceite y Bateria en modo SOLO GPS)
            obdRow = buildObdRow(c);
            LinearLayout.LayoutParams orlp = new LinearLayout.LayoutParams(-1, px(44));
            orlp.topMargin = px(6);
            leftCol.addView(obdRow, orlp);

            // 3. Dock inferior guantes (52 dp, limpio sin emojis)
            LinearLayout dock = buildGloveDock(c);
            LinearLayout.LayoutParams dklp = new LinearLayout.LayoutParams(-1, px(52));
            dklp.topMargin = px(6);
            leftCol.addView(dock, dklp);

            mainArea.addView(leftCol, new LinearLayout.LayoutParams(0, -1, 100f));

            // === COLUMNA DERECHA (Mapa Hibrido colapsable) ===
            rightCol = new LinearLayout(c);
            rightCol.setOrientation(LinearLayout.VERTICAL);
            rightCol.setVisibility(GONE);

            turnCard = new LinearLayout(c);
            turnCard.setOrientation(LinearLayout.HORIZONTAL);
            turnCard.setGravity(Gravity.CENTER_VERTICAL);
            turnCard.setPadding(px(10), px(6), px(10), px(6));
            turnCard.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenNavSearch(); }
            });

            turnArrow = mkText(c, "→", 22f, true);
            turnArrow.setGravity(Gravity.CENTER);
            turnCard.addView(turnArrow, new LinearLayout.LayoutParams(px(38), px(38)));

            LinearLayout tcol = new LinearLayout(c);
            tcol.setOrientation(LinearLayout.VERTICAL);
            tcol.setPadding(px(10), 0, 0, 0);
            turnDist = mkText(c, "IR A...", 16f, true);
            turnDist.setSingleLine(true);
            turnStreet = mkText(c, "Tocar para buscar destino", 11.5f, true);
            turnStreet.setSingleLine(true);
            turnStreet.setEllipsize(TextUtils.TruncateAt.END);
            tcol.addView(turnDist);
            tcol.addView(turnStreet);
            turnCard.addView(tcol, new LinearLayout.LayoutParams(0, -2, 1f));

            rightCol.addView(turnCard, new LinearLayout.LayoutParams(-1, px(58)));

            mapBox = new FrameLayout(c);
            mapBox.setFocusable(false);
            mapBox.setFocusableInTouchMode(false);

            mapSlot = new FrameLayout(c);
            mapSlot.setFocusable(false);
            mapSlot.setFocusableInTouchMode(false);
            mapBox.addView(mapSlot, new LayoutParams(-1, -1));

            mapSourceTag = mkText(c, "GOOGLE MAPS · TRÁFICO", 9.5f, true);
            mapSourceTag.setTextColor(0xFFFFFFFF);
            mapSourceTag.setSingleLine(true);
            mapSourceTag.setPadding(px(8), px(3), px(8), px(3));
            mapSourceTag.setBackground(boxBg(0xCC000000, 0xFF35445A, 6, 1));
            LayoutParams mslp = new LayoutParams(-2, -2);
            mslp.gravity = Gravity.TOP | Gravity.LEFT;
            mslp.setMargins(px(8), px(8), 0, 0);
            mapBox.addView(mapSourceTag, mslp);

            // Botones flotantes limpios (sin emojis): Audio 3 estados, Buscar, Centrar, OBD
            LinearLayout fabs = new LinearLayout(c);
            fabs.setOrientation(LinearLayout.HORIZONTAL);
            fabAudio = mkFab(c, "VOZ", new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onCycleAudioMode(); }
            });
            fabSearch = mkFab(c, "IR A", new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onOpenNavSearch(); }
            });
            fabCenter = mkFab(c, "◎", new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onRecenterMap(); }
            });
            fabObd = mkFab(c, "OBD", new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_DIAG, dayMode); }
            });
            fabs.addView(fabAudio, fabLp(false));
            fabs.addView(fabSearch, fabLp(true));
            fabs.addView(fabCenter, fabLp(true));
            fabs.addView(fabObd, fabLp(true));
            LayoutParams flp = new LayoutParams(-2, -2);
            flp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
            flp.setMargins(0, 0, px(8), px(8));
            mapBox.addView(fabs, flp);

            LinearLayout.LayoutParams mblp = new LinearLayout.LayoutParams(-1, 0, 1f);
            mblp.topMargin = px(6);
            rightCol.addView(mapBox, mblp);

            mainArea.addView(rightCol, new LinearLayout.LayoutParams(0, -1, 0f));
            rootCol.addView(mainArea, new LinearLayout.LayoutParams(-1, 0, 1f));
        }

        private TextView mkFab(Context c, String label, OnClickListener l) {
            TextView b = mkText(c, label, 11.5f, true);
            b.setTextColor(0xFFFFFFFF);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setPadding(px(11), 0, px(11), 0);
            b.setBackground(boxBg(0xEB0C1017, 0xFF39465C, 10, 1.5f));
            b.setOnClickListener(l);
            return b;
        }

        private LinearLayout.LayoutParams fabLp(boolean gap) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(38));
            if (gap) lp.leftMargin = px(6);
            return lp;
        }

        private void buildCamBanner(Context c) {
            camBanner = new LinearLayout(c);
            camBanner.setOrientation(LinearLayout.HORIZONTAL);
            camBanner.setGravity(Gravity.CENTER_VERTICAL);
            camBanner.setPadding(px(12), px(8), px(12), px(8));
            camBanner.setVisibility(GONE);

            camLimitBadge = mkText(c, "50", 17f, true);
            camLimitBadge.setTextColor(0xFF000000);
            camLimitBadge.setGravity(Gravity.CENTER);
            GradientDrawable circ = new GradientDrawable();
            circ.setShape(GradientDrawable.OVAL);
            circ.setColor(0xFFFFFFFF);
            circ.setStroke(px(4), 0xFFD90429);
            camLimitBadge.setBackground(circ);
            camBanner.addView(camLimitBadge, new LinearLayout.LayoutParams(px(40), px(40)));

            LinearLayout info = new LinearLayout(c);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(px(10), 0, px(10), 0);
            camTitle = mkText(c, "FOTOMULTA ADELANTE", 13f, true);
            camTitle.setSingleLine(true);
            camSub = mkText(c, "", 11f, true);
            camSub.setSingleLine(true);
            camSub.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(camTitle);
            info.addView(camSub);
            camBanner.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

            camDist = mkText(c, "180 m", 18f, true);
            camDist.setSingleLine(true);
            camBanner.addView(camDist);
        }

        private LinearLayout buildObdRow(Context c) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);

            // 1. Combustible Virtual (weight 1.45, barra + %, sin emojis ni litros)
            cardFuel = new LinearLayout(c);
            cardFuel.setOrientation(LinearLayout.VERTICAL);
            cardFuel.setGravity(Gravity.CENTER_VERTICAL);
            cardFuel.setPadding(px(9), px(4), px(9), px(4));
            cardFuel.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_MOTO, dayMode); }
            });
            fuelTopRow = new LinearLayout(c);
            fuelTopRow.setOrientation(LinearLayout.HORIZONTAL);
            fuelTopRow.setGravity(Gravity.CENTER_VERTICAL);
            fuelLbl = mkText(c, "COMBUSTIBLE", 9.5f, true);
            fuelLbl.setSingleLine(true);
            fuelStatus = mkText(c, "OK", 9.5f, true);
            fuelStatus.setSingleLine(true);
            fuelTopRow.addView(fuelLbl, new LinearLayout.LayoutParams(0, -2, 1f));
            fuelTopRow.addView(fuelStatus);
            cardFuel.addView(fuelTopRow);

            fuelBarTrack = new FrameLayout(c);
            fuelBarFill = new View(c);
            fuelBarTrack.addView(fuelBarFill, new LayoutParams(px(60), -1));
            fuelBarTrack.addOnLayoutChangeListener(new OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    int nw = r - l;
                    if (nw > 0 && nw != (or - ol)) {
                        LayoutParams lp = (LayoutParams) fuelBarFill.getLayoutParams();
                        lp.width = Math.max(0, Math.round(nw * (Math.round(tel.fuelPct) / 100f)));
                        fuelBarFill.setLayoutParams(lp);
                    }
                }
            });
            LinearLayout.LayoutParams ftlp = new LinearLayout.LayoutParams(-1, px(9));
            ftlp.topMargin = px(4);
            ftlp.bottomMargin = px(4);
            cardFuel.addView(fuelBarTrack, ftlp);

            fuelBotRow = new LinearLayout(c);
            fuelBotRow.setOrientation(LinearLayout.HORIZONTAL);
            fuelBotRow.setGravity(Gravity.CENTER_VERTICAL);
            fuelPctText = mkText(c, "75%", 11.5f, true);
            fuelPctText.setSingleLine(true);
            fuelTag = mkText(c, "VIRTUAL", 9f, true);
            fuelTag.setSingleLine(true);
            fuelBotRow.addView(fuelPctText, new LinearLayout.LayoutParams(0, -2, 1f));
            fuelBotRow.addView(fuelTag);
            cardFuel.addView(fuelBotRow);
            row.addView(cardFuel, new LinearLayout.LayoutParams(0, -1, 1.45f));

            // 2. Aceite SOCS (etiqueta 1 linea -> valor nunca se recorta en 55%)
            cardOil = new LinearLayout(c);
            cardOil.setOrientation(LinearLayout.VERTICAL);
            cardOil.setGravity(Gravity.CENTER_VERTICAL);
            cardOil.setPadding(px(9), px(4), px(9), px(4));
            cardOil.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_MOTO, dayMode); }
            });
            LinearLayout oTop = new LinearLayout(c);
            oTop.setOrientation(LinearLayout.HORIZONTAL);
            oilLbl = mkText(c, "ACEITE", 9.5f, true);
            oilLbl.setSingleLine(true);
            oilStatus = mkText(c, "GPS", 9.5f, true);
            oilStatus.setSingleLine(true);
            oTop.addView(oilLbl, new LinearLayout.LayoutParams(0, -2, 1f));
            oTop.addView(oilStatus);
            cardOil.addView(oTop);
            oilVal = mkText(c, "-- °C", 16.5f, true);
            oilVal.setSingleLine(true);
            oilVal.setPadding(0, px(3), 0, 0);
            cardOil.addView(oilVal);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, -1, 1f);
            olp.leftMargin = px(6);
            row.addView(cardOil, olp);

            // 3. Bateria
            cardBat = new LinearLayout(c);
            cardBat.setOrientation(LinearLayout.VERTICAL);
            cardBat.setGravity(Gravity.CENTER_VERTICAL);
            cardBat.setPadding(px(9), px(4), px(9), px(4));
            cardBat.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { obdOverlay.open(MotoObdOverlay.TAB_MOTO, dayMode); }
            });
            LinearLayout bTop = new LinearLayout(c);
            bTop.setOrientation(LinearLayout.HORIZONTAL);
            batLbl = mkText(c, "BATERÍA", 9.5f, true);
            batLbl.setSingleLine(true);
            batStatus = mkText(c, "GPS", 9.5f, true);
            batStatus.setSingleLine(true);
            bTop.addView(batLbl, new LinearLayout.LayoutParams(0, -2, 1f));
            bTop.addView(batStatus);
            cardBat.addView(bTop);
            batVal = mkText(c, "-- V", 16.5f, true);
            batVal.setSingleLine(true);
            batVal.setPadding(0, px(3), 0, 0);
            cardBat.addView(batVal);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -1, 1f);
            blp.leftMargin = px(6);
            row.addView(cardBat, blp);

            return row;
        }

        private LinearLayout buildGloveDock(Context c) {
            LinearLayout dock = new LinearLayout(c);
            dock.setOrientation(LinearLayout.HORIZONTAL);

            // 1. Musica Play/Pausa (weight 1.45)
            btnMusicPlay = new LinearLayout(c);
            btnMusicPlay.setOrientation(LinearLayout.HORIZONTAL);
            btnMusicPlay.setGravity(Gravity.CENTER_VERTICAL);
            btnMusicPlay.setPadding(px(9), 0, px(8), 0);
            btnMusicPlay.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onMediaPlayPause(); }
            });

            musicIcon = mkText(c, "▶", 15f, true);
            musicIcon.setPadding(0, 0, px(7), 0);
            btnMusicPlay.addView(musicIcon);

            LinearLayout mCol = new LinearLayout(c);
            mCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout mTop = new LinearLayout(c);
            mTop.setOrientation(LinearLayout.HORIZONTAL);
            mTop.setGravity(Gravity.CENTER_VERTICAL);
            musicStateTxt = mkText(c, "PAUSA", 9.5f, true);
            musicStateTxt.setSingleLine(true);
            mTop.addView(musicStateTxt);

            voiceWave = new VoiceWaveView(c);
            LinearLayout.LayoutParams wvlp = new LinearLayout.LayoutParams(0, px(16), 1f);
            wvlp.leftMargin = px(8);
            mTop.addView(voiceWave, wvlp);
            mCol.addView(mTop, new LinearLayout.LayoutParams(-1, -2));

            musicTrack = mkText(c, "Sin música", 11.5f, true);
            musicTrack.setSingleLine(true);
            musicTrack.setEllipsize(TextUtils.TruncateAt.END);
            mCol.addView(musicTrack);
            btnMusicPlay.addView(mCol, new LinearLayout.LayoutParams(0, -2, 1f));
            dock.addView(btnMusicPlay, new LinearLayout.LayoutParams(0, -1, 1.45f));

            // 2. Siguiente pista (weight 0.68, sin emoji)
            btnMusicNext = mkText(c, "SIG.", 12f, true);
            btnMusicNext.setGravity(Gravity.CENTER);
            btnMusicNext.setSingleLine(true);
            btnMusicNext.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (host != null) host.onMediaNext(); }
            });
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, -1, 0.68f);
            nlp.leftMargin = px(6);
            dock.addView(btnMusicNext, nlp);

            // 3. Conmutador de Cluster (weight 0.92, sin emoji, nunca se recorta)
            btnClusterMode = mkText(c, "MARIO", 12f, true);
            btnClusterMode.setGravity(Gravity.CENTER);
            btnClusterMode.setSingleLine(true);
            btnClusterMode.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    clusterMode = (clusterMode == 0) ? 1 : 0;
                    tel.setClusterMode(clusterMode);
                    applyClusterMode();
                }
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -1, 0.92f);
            clp.leftMargin = px(6);
            dock.addView(btnClusterMode, clp);

            // 4. Conmutador de Mapa (weight 0.98, sin emoji, nunca se recorta)
            btnToggleMap = mkText(c, "MAPA", 12f, true);
            btnToggleMap.setGravity(Gravity.CENTER);
            btnToggleMap.setSingleLine(true);
            btnToggleMap.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { toggleMap(); }
            });
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, -1, 0.98f);
            mlp.leftMargin = px(6);
            dock.addView(btnToggleMap, mlp);

            return dock;
        }

        /** Ecualizador estilo Google Voice a 60 FPS, de lado a lado desde "SONANDO" hasta el borde derecho. */
        private static final class VoiceWaveView extends View {
            private final float dp;
            private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF rf = new RectF();
            private boolean playing;
            private float amp; // 0 = pausa, 1 = sonando
            private float phase;
            private long lastMs;
            private boolean running;
            private int baseColor = 0xFF18C8FF;
            private int peakColor = 0xFF7BE8FF;

            VoiceWaveView(Context c) {
                super(c);
                this.dp = c.getResources().getDisplayMetrics().density;
                barPaint.setStyle(Paint.Style.FILL);
                setWillNotDraw(false);
            }

            void setColors(int base, int peak) {
                baseColor = base;
                peakColor = peak;
                invalidate();
            }

            void setPlaying(boolean play) {
                if (playing != play) {
                    playing = play;
                    ensureRun();
                }
            }

            private void ensureRun() {
                if (!running && isAttachedToWindow() && getVisibility() == VISIBLE) {
                    running = true;
                    lastMs = android.os.SystemClock.uptimeMillis();
                    postOnAnimation(loop);
                }
            }

            @Override protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                if (playing || amp > 0.01f) ensureRun();
            }

            @Override protected void onDetachedFromWindow() {
                running = false;
                removeCallbacks(loop);
                super.onDetachedFromWindow();
            }

            @Override protected void onVisibilityChanged(View changedView, int visibility) {
                super.onVisibilityChanged(changedView, visibility);
                if (visibility == VISIBLE && isAttachedToWindow() && (playing || amp > 0.01f)) ensureRun();
                else if (visibility != VISIBLE) { running = false; removeCallbacks(loop); }
            }

            private final Runnable loop = new Runnable() {
                @Override public void run() {
                    if (!running || !isAttachedToWindow() || getVisibility() != VISIBLE) {
                        running = false;
                        return;
                    }
                    long now = android.os.SystemClock.uptimeMillis();
                    float dt = Math.min(0.05f, Math.max(0.001f, (now - lastMs) / 1000f));
                    lastMs = now;
                    float target = playing ? 1f : 0f;
                    amp += (target - amp) * (1f - (float) Math.exp(-(playing ? 10f : 7f) * dt));
                    if (playing || amp > 0.01f) {
                        phase += dt * 7.8f;
                        invalidate();
                        postOnAnimation(this);
                    } else {
                        amp = 0f;
                        running = false;
                        invalidate();
                    }
                }
            };

            @Override protected void onDraw(Canvas c) {
                int w = getWidth(), h = getHeight();
                if (w <= 6 || h <= 4) return;
                float barW = Math.max(2f, 2.8f * dp);
                float gap = Math.max(2f, 3.2f * dp);
                float step = barW + gap;
                int count = Math.max(4, (int) ((w + gap) / step));
                float totalW = count * barW + (count - 1) * gap;
                float x0 = (w - totalW) * 0.5f;
                float cy = h * 0.5f;
                float minH = Math.max(2.2f, 2.8f * dp);
                float maxH = h * 0.94f;
                float rad = barW * 0.5f;

                for (int i = 0; i < count; i++) {
                    float t = count > 1 ? (float) i / (count - 1) : 0.5f;
                    // Envolvente suave tipo Google Voice (mas viva en el centro, mas serena en los bordes)
                    float env = 0.45f + 0.55f * (float) Math.sin(t * Math.PI);
                    float w1 = (float) Math.sin(phase + i * 0.68f);
                    float w2 = (float) Math.sin(phase * 1.45f - i * 0.41f);
                    float norm = 0.5f + 0.5f * (0.65f * w1 + 0.35f * w2);
                    float bh = minH + (maxH - minH) * (norm * env * amp);
                    float left = x0 + i * step;
                    rf.set(left, cy - bh * 0.5f, left + barW, cy + bh * 0.5f);
                    barPaint.setColor((norm * env * amp > 0.62f) ? peakColor : baseColor);
                    c.drawRoundRect(rf, rad, rad, barPaint);
                }
            }
        }

        private void applyClusterMode() {
            boolean isMario = (clusterMode == 1);
            tftView.setVisibility(isMario ? GONE : VISIBLE);
            marioHolder.setVisibility(isMario ? VISIBLE : GONE);
            btnClusterMode.setText(isMario ? "TFT" : "MARIO");
        }

        void toggleMap() {
            setMapVisible(!mapVisible);
        }

        /**
         * Transicion GPU fluida sin redimensionar MapView 60 veces/seg:
         * aplica el split 55/45 una sola vez, desliza rightCol por GPU (translationX + alpha)
         * y deja que MotoClusterView interpole suavemente mapMix en Canvas a 60 FPS.
         */
        void setMapVisible(boolean show) {
            if (mapVisible == show) return;
            mapVisible = show;
            btnToggleMap.setText(mapVisible ? "OCULTAR" : "MAPA");
            rightCol.animate().cancel();

            if (mapVisible) {
                setSplitWeights(55f, 45f, px(8));
                rightCol.setVisibility(VISIBLE);
                int slidePx = Math.max(px(180), Math.round(mainArea.getWidth() * 0.45f));
                rightCol.setTranslationX(slidePx);
                rightCol.setAlpha(0f);
                tftView.setMapMixTarget(1f);
                if (host != null) host.onMapSlotChanged(true, mapSlot);
                rightCol.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setDuration(240L)
                    .setInterpolator(decel)
                    .start();
            } else {
                tftView.setMapMixTarget(0f);
                int slidePx = Math.max(px(180), rightCol.getWidth());
                rightCol.animate()
                    .translationX(slidePx)
                    .alpha(0f)
                    .setDuration(200L)
                    .setInterpolator(decel)
                    .withEndAction(new Runnable() {
                        @Override public void run() {
                            if (!mapVisible) {
                                rightCol.setVisibility(GONE);
                                rightCol.setTranslationX(0f);
                                setSplitWeights(100f, 0f, 0);
                                if (host != null) host.onMapSlotChanged(false, mapSlot);
                            }
                        }
                    })
                    .start();
            }
        }

        private void setSplitWeights(float leftW, float rightW, int marginLeftPx) {
            LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) leftCol.getLayoutParams();
            llp.weight = leftW;
            leftCol.setLayoutParams(llp);

            LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) rightCol.getLayoutParams();
            rlp.weight = rightW;
            rlp.leftMargin = marginLeftPx;
            rightCol.setLayoutParams(rlp);
        }

        FrameLayout getMapSlot() { return mapSlot; }
        boolean isMapVisible() { return mapVisible; }

        void applyPalette(boolean day) {
            dayMode = day;
            int bgScreen = day ? 0xFFFFFFFF : 0xFF000000;
            int bgCard = day ? 0xFFF1F4F8 : 0xFF0C1017;
            int border = day ? 0xFF1D2430 : 0xFF252E3D;
            int txt = day ? 0xFF000000 : 0xFFFFFFFF;
            int dim = day ? 0xFF3D4859 : 0xFF9AA7BC;
            int cyan = day ? 0xFF0077B6 : 0xFF18C8FF;
            int yellow = day ? 0xFFC98A00 : 0xFFF4C430;
            int amber = day ? 0xFFD48200 : 0xFFFFB020;

            setBackgroundColor(bgScreen);
            rootCol.setBackgroundColor(bgScreen);
            topBar.setBackgroundColor(bgScreen);

            pillObd.setBackground(boxBg(bgCard, border, 8, 1));
            obdText.setTextColor(txt);
            pillWeather.setBackground(boxBg(bgCard, border, 8, 1));
            pillWeather.setTextColor(txt);
            pillMil.setBackground(boxBg(day ? 0xFFFFF3CD : 0xFF2B1D00, amber, 8, 1));
            pillMil.setTextColor(day ? 0xFF7A4400 : 0xFFFFCF5C);
            pillNavTop.setBackground(boxBg(bgCard, cyan, 8, 1));
            pillNavTop.setTextColor(txt);
            pillMsg.setBackground(boxBg(bgCard, 0xFF22C55E, 8, 1));
            pillMsg.setTextColor(txt);
            int bgCard2 = day ? 0xFFE4E9F1 : 0xFF121822;
            int borderStrong = day ? 0xFF000000 : 0xFF39465C;
            pillClockBox.setBackground(boxBg(bgCard2, borderStrong, 8, 1.2f));
            clockTimeTv.setTextColor(txt);
            clockSep.setBackgroundColor(borderStrong);
            btnDayNight.setBackground(boxBg(bgCard, border, 8, 1));
            btnDayNight.setTextColor(txt);
            String prefM = tel.getDayModePref();
            btnDayNight.setText("auto".equals(prefM) ? "AUTO" : (day ? "DÍA" : "NOCHE"));

            btnApps.setBackground(boxBg(bgCard, border, 8, 1));
            btnApps.setTextColor(txt);
            btnSettings.setBackground(boxBg(bgCard, border, 8, 1));
            btnSettings.setTextColor(txt);

            clusterBox.setBackground(boxBg(bgScreen, border, 14, 1));
            btnTrip.setTextColor(dim);
            applyRideProfile(tel.highwayMode, false);
            tftView.setDayMode(day);

            marioHolder.setBackgroundColor(day ? 0xFF6CB4FF : 0xFF101B36);
            marioHudSpd.setTextColor(0xFFFFFFFF);
            marioHudGear.setTextColor(0xFFF8D800);

            cardFuel.setBackground(boxBg(bgCard, border, 10, 1));
            fuelLbl.setTextColor(dim);
            fuelPctText.setTextColor(txt);
            fuelTag.setTextColor(dim);
            fuelBarTrack.setBackground(boxBg(day ? 0xFFD4DCE8 : 0xFF1A222F, border, 5, 1));

            cardOil.setBackground(boxBg(bgCard, border, 10, 1));
            oilLbl.setTextColor(dim);
            oilVal.setTextColor(txt);

            cardBat.setBackground(boxBg(bgCard, border, 10, 1));
            batLbl.setTextColor(dim);
            batVal.setTextColor(txt);

            btnMusicPlay.setBackground(boxBg(bgCard, cyan, 11, 2));
            musicIcon.setTextColor(txt);
            musicStateTxt.setTextColor(cyan);
            musicTrack.setTextColor(txt);
            if (voiceWave != null) voiceWave.setColors(cyan, day ? 0xFF38BDF8 : 0xFF8CEEFF);

            btnMusicNext.setBackground(boxBg(bgCard, border, 11, 2));
            btnMusicNext.setTextColor(txt);

            btnClusterMode.setBackground(boxBg(bgCard, yellow, 11, 2));
            btnClusterMode.setTextColor(txt);

            btnToggleMap.setBackground(boxBg(bgCard, cyan, 11, 2));
            btnToggleMap.setTextColor(txt);

            turnCard.setBackground(boxBg(bgCard, cyan, 12, 2));
            turnArrow.setBackground(boxBg(cyan, cyan, 9, 0));
            turnArrow.setTextColor(0xFF000000);
            turnDist.setTextColor(txt);
            turnStreet.setTextColor(dim);

            mapBox.setBackground(boxBg(day ? 0xFFE9EEF5 : 0xFF0D1520, border, 12, 1));
            obdOverlay.applyTheme(day);
            syncAll();
        }

        void syncAll() {
            int green = dayMode ? 0xFF14963F : 0xFF35E26B;
            int amber = dayMode ? 0xFFD48200 : 0xFFFFB020;
            int red = dayMode ? 0xFFD90429 : 0xFFFF2A3C;
            int dim = dayMode ? 0xFF3D4859 : 0xFF9AA7BC;

            int cyan = dayMode ? 0xFF0077B6 : 0xFF18C8FF;
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            if (tel.obdConnected) {
                dotBg.setColor(green);
                obdText.setText("OBD2");
            } else if (tel.gpsFix) {
                dotBg.setColor(cyan);
                obdText.setText("GPS OK");
            } else {
                dotBg.setColor(amber);
                obdText.setText("GPS...");
            }
            obdDot.setBackground(dotBg);
            if (tel.milActive) {
                pillMil.setText("MIL " + tel.dtcCode);
                pillMil.setVisibility(VISIBLE);
            } else {
                pillMil.setVisibility(GONE);
            }

            tftView.setTelemetry(tel.speedKmh, tel.rpm, tel.rpmEstimated, tel.gear, tel.speedLimit,
                tel.effectiveShiftRpm(), tel.isWarmingUp());
            marioView.setSpeedKmh(tel.speedKmh);
            marioHudSpd.setText(Math.round(tel.speedKmh) + " KM/H");
            marioHudGear.setText("MARCHA " + tel.gear);

            updateTripLabel();
            updateServicePill();
            if (tel.highwayMode != lastHighwayMode) applyRideProfile(tel.highwayMode, true);

            // Oculta automaticamente Aceite y Bateria si no hay OBD2 conectado (modo compacto horizontal)
            applyObdCardsVisibility(tel.obdConnected);

            // Combustible Virtual (barra + %, sin litros)
            int f = Math.round(tel.fuelPct);
            fuelPctText.setText(f + "%");
            int trackW = fuelBarTrack.getWidth() > 0 ? fuelBarTrack.getWidth() : px(110);
            LayoutParams flp = (LayoutParams) fuelBarFill.getLayoutParams();
            flp.width = Math.max(0, Math.round(trackW * (f / 100f)));
            fuelBarFill.setLayoutParams(flp);
            if (f <= 18) {
                fuelBarFill.setBackgroundColor(red);
                fuelStatus.setText("RES");
                fuelStatus.setTextColor(red);
            } else if (f <= 32) {
                fuelBarFill.setBackgroundColor(amber);
                fuelStatus.setText("BAJO");
                fuelStatus.setTextColor(amber);
            } else {
                fuelBarFill.setBackgroundColor(green);
                fuelStatus.setText("OK");
                fuelStatus.setTextColor(dim);
            }

            // Aceite SOCS
            if (tel.obdConnected && !Float.isNaN(tel.oilTempC)) {
                int ot = Math.round(tel.oilTempC);
                oilVal.setText(ot + " °C");
                if (ot >= 115) { oilStatus.setText("CRIT"); oilStatus.setTextColor(red); }
                else if (ot >= 104) { oilStatus.setText("ALTO"); oilStatus.setTextColor(amber); }
                else { oilStatus.setText("OK"); oilStatus.setTextColor(dim); }
            } else {
                oilVal.setText("-- °C");
                oilStatus.setText("GPS");
                oilStatus.setTextColor(dim);
            }

            // Bateria
            if (tel.obdConnected && !Float.isNaN(tel.voltage)) {
                batVal.setText(String.format(Locale.US, "%.1f V", tel.voltage));
                if (tel.voltage < 12.4f) { batStatus.setText("BAJA"); batStatus.setTextColor(red); }
                else if (tel.voltage > 14.7f) { batStatus.setText("ALTA"); batStatus.setTextColor(amber); }
                else { batStatus.setText("OK"); batStatus.setTextColor(dim); }
            } else {
                batVal.setText("-- V");
                batStatus.setText("GPS");
                batStatus.setTextColor(dim);
            }

            int un = MsgCenter.unreadCount();
            if (un > 0) {
                pillMsg.setText("MSG " + un);
                pillMsg.setVisibility(VISIBLE);
            } else if (!MsgCenter.snapshot().isEmpty()) {
                pillMsg.setText("MSG");
                pillMsg.setVisibility(VISIBLE);
            } else {
                pillMsg.setVisibility(GONE);
            }

            if (obdOverlay.isOpen()) obdOverlay.refreshLive();
        }

        private void updateTripLabel() {
            if (tripCycleIdx == 0) btnTrip.setText(String.format(Locale.US, "TRIP 1  %.1f km", tel.tripKm));
            else if (tripCycleIdx == 1) btnTrip.setText(String.format(Locale.US, "VEL. MEDIA  %.1f km/h", tel.avgMovingSpeedKmh()));
            else if (tripCycleIdx == 2) btnTrip.setText("MARCHA / PARADA  " + tel.formatMoveStop());
            else if (tripCycleIdx == 3) btnTrip.setText(String.format(Locale.US, "CONSUMO  %.1f km/L", MotoTelemetry.KM_PER_LITER_BASE));
            else if (tripCycleIdx == 4) btnTrip.setText("AUTONOMÍA  " + Math.round(tel.estimatedRangeKm()) + " km");
            else btnTrip.setText("MOTOR  " + tel.formatEngineTime());
        }

        private void animateTripTransition() {
            btnTrip.animate().cancel();
            btnTrip.animate()
                .alpha(0f)
                .translationY(-px(6))
                .setDuration(110L)
                .setInterpolator(decel)
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        updateTripLabel();
                        btnTrip.setTranslationY(px(6));
                        btnTrip.animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setDuration(150L)
                            .setInterpolator(decel)
                            .start();
                    }
                })
                .start();
        }

        private void updateServicePill() {
            if (pillService == null) return;
            boolean want = tel.serviceKm <= 300f;
            if (want) {
                int rem = Math.max(0, Math.round(tel.serviceKm));
                pillService.setText("SERVICIO " + rem + " km");
                pillService.setBackground(boxBg(dayMode ? 0xFFFFF3CD : 0xFF2B1D00,
                    dayMode ? 0xFFD48200 : 0xFFFFB020, 8, 1));
                pillService.setTextColor(dayMode ? 0xFF7A4400 : 0xFFFFCF5C);
            }
            if (want && !serviceShown) {
                serviceShown = true;
                pillService.animate().cancel();
                pillService.setVisibility(VISIBLE);
                pillService.setAlpha(0f);
                pillService.setScaleX(0.85f);
                pillService.setScaleY(0.85f);
                pillService.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(220L).setInterpolator(decel).start();
            } else if (!want && serviceShown) {
                serviceShown = false;
                pillService.animate().cancel();
                pillService.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f)
                    .setDuration(180L).setInterpolator(decel)
                    .withEndAction(new Runnable() {
                        @Override public void run() {
                            if (!serviceShown) pillService.setVisibility(GONE);
                        }
                    }).start();
            }
        }

        void updateWeatherAlert(float tempC, int wmoCode) {
            if (pillWxAlert == null) return;
            boolean rain = (wmoCode >= 51 && wmoCode <= 67)
                || (wmoCode >= 80 && wmoCode <= 82)
                || (wmoCode >= 95 && wmoCode <= 99);
            boolean cold = !Float.isNaN(tempC) && tempC <= 6f;
            String kind = rain ? "LLUVIA" : (cold ? "FRÍO" : "");
            boolean want = kind.length() > 0;

            if (want) {
                pillWxAlert.setText(kind);
                if (rain) {
                    pillWxAlert.setBackground(boxBg(dayMode ? 0xFFDBEAFE : 0xFF0A223D,
                        dayMode ? 0xFF0284C7 : 0xFF38BDF8, 8, 1));
                    pillWxAlert.setTextColor(dayMode ? 0xFF075985 : 0xFF7DD3FC);
                } else {
                    pillWxAlert.setBackground(boxBg(dayMode ? 0xFFE0F2FE : 0xFF0D2A3A,
                        dayMode ? 0xFF0369A1 : 0xFF67E8F9, 8, 1));
                    pillWxAlert.setTextColor(dayMode ? 0xFF0C4A6E : 0xFFA5F3FC);
                }
            }

            if (want && (!wxAlertShown || !kind.equals(wxAlertKind))) {
                wxAlertShown = true;
                wxAlertKind = kind;
                pillWxAlert.animate().cancel();
                pillWxAlert.setVisibility(VISIBLE);
                pillWxAlert.setAlpha(0f);
                pillWxAlert.setScaleX(0.84f);
                pillWxAlert.setScaleY(0.84f);
                pillWxAlert.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(220L).setInterpolator(decel).start();
            } else if (!want && wxAlertShown) {
                wxAlertShown = false;
                wxAlertKind = "";
                pillWxAlert.animate().cancel();
                pillWxAlert.animate().alpha(0f).scaleX(0.84f).scaleY(0.84f)
                    .setDuration(180L).setInterpolator(decel)
                    .withEndAction(new Runnable() {
                        @Override public void run() {
                            if (!wxAlertShown) pillWxAlert.setVisibility(GONE);
                        }
                    }).start();
            }
        }

        private void applyRideProfile(boolean highway, boolean animate) {
            lastHighwayMode = highway;
            if (pillProfile == null) return;
            int cyan = dayMode ? 0xFF0077B6 : 0xFF18C8FF;
            int amber = dayMode ? 0xFFD48200 : 0xFFFFB020;
            int bgCard = dayMode ? 0xFFF1F4F8 : 0xFF0C1017;
            int border = dayMode ? 0xFF1D2430 : 0xFF252E3D;
            int dim = dayMode ? 0xFF3D4859 : 0xFF9AA7BC;

            pillProfile.setText(highway ? "CARRETERA" : "URBANO");
            pillProfile.setBackground(boxBg(highway ? (dayMode ? 0xFFE0F2FE : 0xFF0A2438) : bgCard,
                highway ? cyan : border, 8, highway ? 1.4f : 1f));
            pillProfile.setTextColor(highway ? cyan : dim);

            if (fuelTag != null) {
                fuelTag.setText(highway ? (Math.round(tel.estimatedRangeKm()) + " km") : "VIRTUAL");
                fuelTag.setTextColor(highway ? amber : dim);
            }

            if (animate) {
                pillProfile.animate().cancel();
                pillProfile.setScaleX(0.88f);
                pillProfile.setScaleY(0.88f);
                pillProfile.animate().scaleX(1f).scaleY(1f)
                    .setDuration(180L).setInterpolator(decel).start();

                if (camBanner != null && camBanner.getVisibility() == VISIBLE) {
                    camBanner.animate().cancel();
                    camBanner.animate().scaleX(highway ? 1.03f : 1f).scaleY(highway ? 1.03f : 1f)
                        .setDuration(220L).setInterpolator(decel).start();
                }
                if (turnCard != null) {
                    turnCard.animate().cancel();
                    turnCard.animate().scaleX(highway ? 1.015f : 1f).scaleY(highway ? 1.015f : 1f)
                        .setDuration(220L).setInterpolator(decel).start();
                }
            }
        }

        void updateWeatherAndPico(String cityTemp, PicoYPlaca.Result pp) {
            StringBuilder sb = new StringBuilder();
            if (cityTemp != null && cityTemp.length() > 0) sb.append(cityTemp);
            if (pp != null) {
                String shortPp = pp.state == PicoYPlaca.BAN ? "P&P HOY"
                    : pp.state == PicoYPlaca.WARN ? "P&P PRONTO"
                    : "Libre";
                if (sb.length() > 0) sb.append(" · ");
                sb.append(shortPp);
            }
            if (sb.length() > 0) pillWeather.setText(sb.toString());
        }

        void updateNav(String arrow, String dist, String street, boolean isGoogle) {
            mapSourceTag.setText(isGoogle ? "GOOGLE MAPS · TRÁFICO" : "OSM OFFLINE · FALLBACK");
            if (dist != null && dist.length() > 0) {
                String a = (arrow != null && arrow.length() > 0) ? arrow : "↑";
                turnArrow.setText(a);
                turnDist.setText(dist);
                turnStreet.setText(street != null ? street : "");
                pillNavTop.setText(a + " " + dist + (street != null && street.length() > 0 ? " " + street : ""));
            } else {
                turnArrow.setText("→");
                turnDist.setText("IR A...");
                turnStreet.setText("Tocar para buscar destino");
                pillNavTop.setText(mapVisible ? "OCULTAR" : "MAPA");
            }
        }

        void updateTrack(String title, boolean playing) {
            isPlaying = playing;
            trackTitle = (title != null && title.trim().length() > 0) ? title.trim() : "Sin música";
            musicIcon.setText(playing ? "❚❚" : "▶");
            musicStateTxt.setText(playing ? "SONANDO" : "PAUSA");
            musicTrack.setText(trackTitle);
            if (voiceWave != null) voiceWave.setPlaying(playing);
        }

        void updateCameraAlert(SpeedCameraMonitor.CameraAlert alert) {
            lastCamAlert = alert;
            if (alert == null || alert.level == SpeedCameraMonitor.ALERT_NONE) {
                camBanner.setVisibility(GONE);
                return;
            }
            camBanner.setVisibility(VISIBLE);
            camBanner.bringToFront();
            camLimitBadge.setText(String.valueOf(alert.maxSpeedKmh > 0 ? alert.maxSpeedKmh : 50));
            camDist.setText(Math.max(0, Math.round(alert.distM)) + " m");
            if (alert.level == SpeedCameraMonitor.ALERT_RED) {
                camTitle.setText(alert.overSpeed ? "EXCESO DE VELOCIDAD · FOTOMULTA" : "FOTOMULTA MUY CERCA");
                camSub.setText("Vas a " + Math.round(tel.speedKmh) + " km/h · Límite " + alert.maxSpeedKmh + " km/h");
            } else {
                camTitle.setText("FOTOMULTA ADELANTE · OK");
                camSub.setText((alert.label != null && alert.label.length() > 0 ? alert.label + " · " : "") + "Límite " + alert.maxSpeedKmh + " km/h");
            }
            styleCamBanner(alert);
        }

        private void styleCamBanner(SpeedCameraMonitor.CameraAlert alert) {
            if (alert.level == SpeedCameraMonitor.ALERT_RED) {
                int bg = camDangerPulse ? 0xFFFF2A3C : 0xFFD90429;
                camBanner.setBackground(boxBg(bg, 0xFFFFFFFF, 12, 2));
                camTitle.setTextColor(0xFFFFFFFF);
                camSub.setTextColor(0xF0FFFFFF);
                camDist.setTextColor(0xFFFFFFFF);
            } else {
                camBanner.setBackground(boxBg(0xFFF59E0B, 0xFF000000, 12, 2));
                camTitle.setTextColor(0xFF000000);
                camSub.setTextColor(0xE0000000);
                camDist.setTextColor(0xFF000000);
            }
        }

        void showWhatsAppBanner(MsgCenter.Item item, boolean autoRead) {
            if (item == null) return;
            if (msgBanner == null) {
                msgBanner = new MsgCenter.BannerView(ctx, dp, true);
                LayoutParams lp = new LayoutParams(-1, -2);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.setMargins(px(16), px(42), px(16), 0);
                addView(msgBanner, lp);
            }
            msgBanner.bringToFront();
            msgBanner.show(item, autoRead);
            syncAll();
        }

        private void ensureCallBanner() {
            if (callBanner != null) return;
            callBanner = new LinearLayout(ctx);
            callBanner.setOrientation(LinearLayout.HORIZONTAL);
            callBanner.setGravity(Gravity.CENTER_VERTICAL);
            callBanner.setPadding(px(16), px(12), px(14), px(12));
            callBanner.setBackground(boxBg(0xF20D1420, 0xFF22C55E, 14, 2));
            callBanner.setVisibility(GONE);

            LinearLayout info = new LinearLayout(ctx);
            info.setOrientation(LinearLayout.VERTICAL);
            callTitleTv = mkText(ctx, "LLAMADA ENTRANTE", 11.5f, true);
            callTitleTv.setTextColor(0xFF4ADE80);
            callSubTv = mkText(ctx, "Número desconocido", 22f, true);
            callSubTv.setTextColor(0xFFFFFFFF);
            callSubTv.setSingleLine(true);
            callSubTv.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(callTitleTv);
            info.addView(callSubTv);
            callBanner.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

            btnCallReject = mkText(ctx, "COLGAR", 14f, true);
            btnCallReject.setTextColor(0xFFFFFFFF);
            btnCallReject.setGravity(Gravity.CENTER);
            btnCallReject.setPadding(px(20), px(14), px(20), px(14));
            btnCallReject.setBackground(boxBg(0xFFD90429, 0xFFFF6B7A, 12, 1.5f));
            btnCallReject.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    hideIncomingCall();
                    if (host != null) host.onEndCall();
                }
            });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, px(54));
            rlp.leftMargin = px(12);
            callBanner.addView(btnCallReject, rlp);

            btnCallAnswer = mkText(ctx, "CONTESTAR", 14f, true);
            btnCallAnswer.setTextColor(0xFF000000);
            btnCallAnswer.setGravity(Gravity.CENTER);
            btnCallAnswer.setPadding(px(20), px(14), px(20), px(14));
            btnCallAnswer.setBackground(boxBg(0xFF35E26B, 0xFFFFFFFF, 12, 1.5f));
            btnCallAnswer.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    hideIncomingCall();
                    if (host != null) host.onAnswerCall();
                }
            });
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, px(54));
            alp.leftMargin = px(10);
            callBanner.addView(btnCallAnswer, alp);

            LayoutParams lp = new LayoutParams(-1, -2);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.setMargins(px(16), px(44), px(16), 0);
            addView(callBanner, lp);
        }

        void showIncomingCall(String number) {
            ensureCallBanner();
            String label = (number != null && number.trim().length() > 0) ? number.trim() : "Llamada entrante";
            callSubTv.setText(label);
            callBanner.bringToFront();
            if (!callBannerShown) {
                callBannerShown = true;
                callBanner.animate().cancel();
                callBanner.setVisibility(VISIBLE);
                callBanner.setTranslationY(-px(90));
                callBanner.setAlpha(0f);
                callBanner.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(240L)
                    .setInterpolator(decel)
                    .start();
            }
        }

        void hideIncomingCall() {
            if (callBanner == null || !callBannerShown) return;
            callBannerShown = false;
            callBanner.animate().cancel();
            callBanner.animate()
                .translationY(-px(90))
                .alpha(0f)
                .setDuration(190L)
                .setInterpolator(decel)
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        if (!callBannerShown && callBanner != null) callBanner.setVisibility(GONE);
                    }
                })
                .start();
        }

        void setAudioMode(int mode) {
            if (fabAudio == null) return;
            if (mode == 0) {
                fabAudio.setText("VOZ");
                fabAudio.setTextColor(0xFFFFFFFF);
                fabAudio.setBackground(boxBg(0xEB0C1017, 0xFF39465C, 10, 1.5f));
            } else if (mode == 1) {
                fabAudio.setText("CAM");
                fabAudio.setTextColor(0xFFFFB020);
                fabAudio.setBackground(boxBg(0xEB1F1600, 0xFFFFB020, 10, 1.5f));
            } else {
                fabAudio.setText("MUTE");
                fabAudio.setTextColor(0xFFFF4D5E);
                fabAudio.setBackground(boxBg(0xEB24090E, 0xFFFF2A3C, 10, 1.5f));
            }
        }

        private void updateClockAndBattery() {
            String hhmm = new SimpleDateFormat("HH:mm", Locale.US).format(new Date());
            int pct = -1;
            try {
                Intent bi = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (bi != null) {
                    int lvl = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                    if (lvl >= 0 && sc > 0) pct = Math.round(lvl * 100f / sc);
                }
            } catch (Throwable ignored) { }
            clockTimeTv.setText(hhmm);
            if (pct >= 0) {
                clockSep.setVisibility(VISIBLE);
                clockBatTv.setVisibility(VISIBLE);
                clockBatTv.setText(pct + "%");
                int batCol = pct <= 15 ? (dayMode ? 0xFFD90429 : 0xFFFF2A3C)
                    : pct <= 35 ? (dayMode ? 0xFFD48200 : 0xFFFFB020)
                    : (dayMode ? 0xFF14963F : 0xFF35E26B);
                clockBatTv.setTextColor(batCol);
            } else {
                clockSep.setVisibility(GONE);
                clockBatTv.setVisibility(GONE);
            }
        }

        private void applyObdCardsVisibility(boolean showObdCards) {
            if (showObdCards == lastObdCardsShown && obdRow != null) return;
            lastObdCardsShown = showObdCards;
            cardOil.setVisibility(showObdCards ? VISIBLE : GONE);
            cardBat.setVisibility(showObdCards ? VISIBLE : GONE);

            LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) obdRow.getLayoutParams();
            rlp.height = px(showObdCards ? 56 : 42);
            obdRow.setLayoutParams(rlp);

            if (showObdCards) {
                cardFuel.setOrientation(LinearLayout.VERTICAL);
                cardFuel.setPadding(px(9), px(4), px(9), px(4));
                fuelTopRow.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
                ((LinearLayout.LayoutParams) fuelLbl.getLayoutParams()).weight = 1f;
                ((LinearLayout.LayoutParams) fuelLbl.getLayoutParams()).width = 0;
                ((LinearLayout.LayoutParams) fuelStatus.getLayoutParams()).leftMargin = 0;

                LinearLayout.LayoutParams ftlp = new LinearLayout.LayoutParams(-1, px(9));
                ftlp.topMargin = px(4);
                ftlp.bottomMargin = px(4);
                fuelBarTrack.setLayoutParams(ftlp);

                fuelBotRow.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
                ((LinearLayout.LayoutParams) fuelPctText.getLayoutParams()).weight = 1f;
                ((LinearLayout.LayoutParams) fuelPctText.getLayoutParams()).width = 0;
                fuelPctText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                ((LinearLayout.LayoutParams) fuelTag.getLayoutParams()).leftMargin = 0;
            } else {
                cardFuel.setOrientation(LinearLayout.HORIZONTAL);
                cardFuel.setGravity(Gravity.CENTER_VERTICAL);
                cardFuel.setPadding(px(12), 0, px(12), 0);

                fuelTopRow.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
                ((LinearLayout.LayoutParams) fuelLbl.getLayoutParams()).weight = 0f;
                ((LinearLayout.LayoutParams) fuelLbl.getLayoutParams()).width = -2;
                ((LinearLayout.LayoutParams) fuelStatus.getLayoutParams()).leftMargin = px(6);

                LinearLayout.LayoutParams ftlp = new LinearLayout.LayoutParams(0, px(10), 1f);
                ftlp.leftMargin = px(10);
                ftlp.rightMargin = px(10);
                fuelBarTrack.setLayoutParams(ftlp);

                fuelBotRow.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
                ((LinearLayout.LayoutParams) fuelPctText.getLayoutParams()).weight = 0f;
                ((LinearLayout.LayoutParams) fuelPctText.getLayoutParams()).width = -2;
                fuelPctText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                ((LinearLayout.LayoutParams) fuelTag.getLayoutParams()).leftMargin = px(6);
            }
        }

        private TextView mkText(Context c, String s, float sp, boolean bold) {
            TextView tv = new TextView(c);
            tv.setText(s);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            if (bold) tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            return tv;
        }

        private GradientDrawable boxBg(int fill, int stroke, float radDp, float strokeDp) {
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(fill);
            gd.setCornerRadius(px(radDp));
            if (strokeDp > 0f) gd.setStroke(Math.max(1, px(strokeDp)), stroke);
            return gd;
        }
    }
}
