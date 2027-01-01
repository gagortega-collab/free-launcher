package com.stradaos.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/**
 * Clúster 2D plano de alto rendimiento para Moto GP (Edicion TFT).
 * - Renderizado en coordenadas dp (escalado exacto 1:1 en pantallas 1x, 2x y 3x como Lenovo Z5).
 * - Tabla precalculada (LUT de 101 puntos) para la curva tapered: CERO Math.pow/sin/cos y CERO new en onDraw() -> 60 FPS reales.
 * - Acabado metalico hielo en 3 bandas planas, zona 8-9k ambar, 9-10k rojo, Shift-Light e Ignition Sweep.
 * - Zona interior con anti-colision exacta via Paint.measureText() y pulso de limite de velocidad.
 */
final class MotoClusterView extends View {

    private static final float SLOPE_ANGLE = -0.056f;
    private static final float A0 = (float) (Math.PI * 0.69);
    private static final float A1 = (float) (Math.PI * 1.5) + SLOPE_ANGLE;
    private static final float COS_SLOPE = (float) Math.cos(SLOPE_ANGLE);
    private static final float SIN_SLOPE = (float) Math.sin(SLOPE_ANGLE);
    private static final float TAN_NEG_SLOPE = (float) Math.tan(-SLOPE_ANGLE);

    private static final int LUT_N = 100; // indices 0..100 -> u = 0.0..10.0 paso 0.1
    private static final String[] SCALE_NUMS = { "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10" };
    private static final String[] SPEED_STRS = new String[301];
    private static final String[] LIMIT_STRS = new String[201];

    static {
        for (int i = 0; i < SPEED_STRS.length; i++) SPEED_STRS[i] = Integer.toString(i);
        for (int i = 0; i < LIMIT_STRS.length; i++) LIMIT_STRS[i] = Integer.toString(i);
    }

    private final float dp;

    // Objetos graficos pre-asignados (CERO new en onDraw)
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pScale = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pSmall = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pSpeed = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pUnit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGear = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pLimitFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pLimitStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pLimitText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pCog = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path ribbonPath = new Path();
    private final float[] ptsOutX = new float[64];
    private final float[] ptsOutY = new float[64];
    private final float[] ptsInX = new float[64];
    private final float[] ptsInY = new float[64];

    // Tabla precalculada de la curva (recalculada solo si cambia W, H o mapMix)
    private final float[] lutX = new float[LUT_N + 1];
    private final float[] lutY = new float[LUT_N + 1];
    private final float[] lutSx = new float[LUT_N + 1];
    private final float[] lutSy = new float[LUT_N + 1];
    private final float[] lutW = new float[LUT_N + 1];
    private float cachedW = -1f, cachedH = -1f, cachedMix = -1f;
    private float gCx, gR, gRailGap, gRailThick;

    // Buffer de muestra interpolada (primitivos reutilizables)
    private float sX, sY, sSx, sSy, sW;

    // Estado de animacion y telemetria
    private float targetSpeed;
    private float displaySpeed;
    private float targetRpm = 1450f;
    private float displayRpm = 1450f;
    private boolean rpmEstimated = true;
    private String gear = "N";
    private String lastGear = "N";
    private float gearPop;
    private int speedLimit = 50;
    private float limitScale = 1.0f;
    private int shiftLightRpm = 9200;
    private float displayShiftRpm = 9200f;
    private boolean warmingUp;
    private float targetMapMix;
    private float mapMix;
    private boolean dayMode;

    private boolean sweepPending;
    private boolean sweepActive;
    private float sweepTime;
    private long lastFrameMs;
    private boolean animRunning;

    MotoClusterView(Context context) {
        super(context);
        this.dp = context.getResources().getDisplayMetrics().density;
        setFocusable(false);
        setFocusableInTouchMode(false);
        setWillNotDraw(false);

        Typeface boldItalic = Typeface.create("sans-serif", Typeface.BOLD_ITALIC);
        Typeface bold = Typeface.create("sans-serif", Typeface.BOLD);

        pFill.setStyle(Paint.Style.FILL);
        pStroke.setStyle(Paint.Style.STROKE);
        pStroke.setStrokeCap(Paint.Cap.BUTT);

        pScale.setTypeface(boldItalic);
        pScale.setTextAlign(Paint.Align.CENTER);

        pSmall.setTypeface(bold);
        pSmall.setTextAlign(Paint.Align.LEFT);

        pSpeed.setTypeface(boldItalic);
        pSpeed.setTextAlign(Paint.Align.LEFT);

        pUnit.setTypeface(boldItalic);
        pUnit.setTextAlign(Paint.Align.LEFT);

        pGear.setTypeface(boldItalic);
        pGear.setTextAlign(Paint.Align.CENTER);

        pLimitFill.setStyle(Paint.Style.FILL);
        pLimitFill.setColor(0xFFFFFFFF);
        pLimitStroke.setStyle(Paint.Style.STROKE);
        pLimitText.setTypeface(bold);
        pLimitText.setColor(0xFF000000);
        pLimitText.setTextAlign(Paint.Align.CENTER);

        pCog.setStyle(Paint.Style.STROKE);
    }

    void setTelemetry(float spdKmh, float rpmVal, boolean estimated, String gearStr, int limitKmh, int shiftRpm) {
        setTelemetry(spdKmh, rpmVal, estimated, gearStr, limitKmh, shiftRpm, false);
    }

    void setTelemetry(float spdKmh, float rpmVal, boolean estimated, String gearStr, int limitKmh, int shiftRpm, boolean isWarmingUp) {
        targetSpeed = spdKmh < 0f ? 0f : (spdKmh > 300f ? 300f : spdKmh);
        if (!sweepActive && !sweepPending) {
            targetRpm = rpmVal < 0f ? 0f : (rpmVal > 10500f ? 10500f : rpmVal);
        }
        rpmEstimated = estimated;
        String ng = (gearStr == null || gearStr.length() == 0) ? "N" : gearStr;
        if (!ng.equals(lastGear)) {
            lastGear = ng;
            gearPop = 1.0f;
        }
        gear = ng;
        speedLimit = limitKmh > 0 ? Math.min(200, limitKmh) : 50;
        shiftLightRpm = shiftRpm >= 5500 ? shiftRpm : 9200;
        warmingUp = isWarmingUp;
        ensureAnimating();
    }

    /** Anima suavemente el factor mapMix (0 = 100% cluster, 1 = split-screen 55/45) dentro del Canvas a 60 FPS. */
    void setMapMixTarget(float mix) {
        targetMapMix = mix < 0f ? 0f : (mix > 1f ? 1f : mix);
        ensureAnimating();
    }

    void setDayMode(boolean day) {
        if (dayMode != day) {
            dayMode = day;
            invalidate();
        }
    }

    void startIgnitionSweep() {
        if (isAttachedToWindow() && getVisibility() == VISIBLE) {
            sweepPending = false;
            sweepActive = true;
            sweepTime = 0f;
            displayRpm = 0f;
            targetRpm = 0f;
            ensureAnimating();
        } else {
            sweepPending = true;
        }
    }

    private void ensureAnimating() {
        if (!animRunning && isAttachedToWindow() && getVisibility() == VISIBLE) {
            animRunning = true;
            lastFrameMs = SystemClock.uptimeMillis();
            postOnAnimation(frameLoop);
        }
    }

    private void stopAnimating() {
        animRunning = false;
        removeCallbacks(frameLoop);
        removeCallbacks(delayedSweep);
    }

    private final Runnable delayedSweep = new Runnable() {
        @Override public void run() {
            if (isAttachedToWindow() && getVisibility() == VISIBLE) {
                sweepPending = false;
                sweepActive = true;
                sweepTime = 0f;
                displayRpm = 0f;
                targetRpm = 0f;
                ensureAnimating();
            }
        }
    };

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (sweepPending) {
            removeCallbacks(delayedSweep);
            postDelayed(delayedSweep, 140L);
        } else {
            ensureAnimating();
        }
    }

    @Override protected void onDetachedFromWindow() {
        stopAnimating();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && isAttachedToWindow()) ensureAnimating();
        else stopAnimating();
    }

    private final Runnable frameLoop = new Runnable() {
        @Override public void run() {
            if (!animRunning || !isAttachedToWindow() || getVisibility() != VISIBLE) {
                animRunning = false;
                return;
            }
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(0.05f, Math.max(0.001f, (now - lastFrameMs) / 1000f));
            lastFrameMs = now;

            if (sweepActive) {
                sweepTime += dt;
                if (sweepTime < 0.70f) {
                    targetRpm = (sweepTime / 0.70f) * 10500f;
                } else if (sweepTime < 1.35f) {
                    float p = (sweepTime - 0.70f) / 0.65f;
                    targetRpm = 10500f * (1f - p) + 1450f * p;
                } else {
                    sweepActive = false;
                    targetRpm = 1450f;
                }
            }

            // Fisica asimetrica RPM: k=14.0 al subir, k=7.5 al caer
            float rpmDiff = targetRpm - displayRpm;
            float rpmRate = rpmDiff >= 0f ? 14.0f : 7.5f;
            displayRpm += rpmDiff * (1f - (float) Math.exp(-rpmRate * dt));
            if (Math.abs(rpmDiff) < 3f) displayRpm = targetRpm;

            // Velocidad k=10.0
            float spdDiff = targetSpeed - displaySpeed;
            displaySpeed += spdDiff * (1f - (float) Math.exp(-10.0f * dt));
            if (Math.abs(spdDiff) < 0.05f) displaySpeed = targetSpeed;

            // Transicion fluida mapMix en Canvas (k=12.0, sin tocar View layout!)
            float mixDiff = targetMapMix - mapMix;
            if (Math.abs(mixDiff) > 0.002f) {
                mapMix += mixDiff * (1f - (float) Math.exp(-12.0f * dt));
            } else {
                mapMix = targetMapMix;
            }

            if (gearPop > 0f) gearPop = Math.max(0f, gearPop - dt * 3.5f);

            // Transicion suave de la zona roja dinamica en frio (Warm-up Shift-Light)
            float shiftDiff = shiftLightRpm - displayShiftRpm;
            if (Math.abs(shiftDiff) >= 15f) {
                displayShiftRpm += shiftDiff * (1f - (float) Math.exp(-5.0f * dt));
            } else {
                displayShiftRpm = shiftLightRpm;
            }

            boolean overLimit = displaySpeed > speedLimit;
            float targetLim = overLimit ? (1.25f + (float) Math.sin(now * 0.011) * 0.05f) : 1.0f;
            limitScale += (targetLim - limitScale) * (1f - (float) Math.exp(-12.0f * dt));

            invalidate();

            boolean needsMore = sweepActive
                || overLimit
                || displayRpm >= shiftLightRpm
                || gearPop > 0.005f
                || Math.abs(targetMapMix - mapMix) > 0.002f
                || Math.abs(targetRpm - displayRpm) >= 3f
                || Math.abs(targetSpeed - displaySpeed) >= 0.05f
                || Math.abs(shiftLightRpm - displayShiftRpm) >= 15f
                || Math.abs(limitScale - targetLim) >= 0.003f;

            if (needsMore) {
                postOnAnimation(this);
            } else {
                animRunning = false;
            }
        }
    };

    private void ensureCurveLut(float W, float H) {
        if (Math.abs(W - cachedW) < 0.25f && Math.abs(H - cachedH) < 0.25f && Math.abs(mapMix - cachedMix) < 0.002f) {
            return;
        }
        cachedW = W;
        cachedH = H;
        cachedMix = mapMix;

        float padLeft = Math.max(32f, W * 0.082f);
        float padRight = Math.max(18f, W * 0.048f);
        float padTop = Math.max(24f, H * 0.165f);
        float padBottom = Math.max(20f, H * 0.125f);

        float wMin = Math.max(7.5f, Math.min(12.5f, H * 0.052f));
        float wMax = Math.max(18f, Math.min(32f, H * 0.145f));
        gRailGap = Math.max(2.5f, wMin * 0.34f);
        gRailThick = Math.max(2.2f, wMin * 0.30f);

        float x10 = W - padRight;
        float y10 = padTop + wMax * 0.5f + gRailGap + gRailThick;

        float approxLineDx = Math.max(60f, x10 - (padLeft + H * 0.34f));
        float y3Target = y10 + approxLineDx * TAN_NEG_SLOPE;

        float availCurveH = Math.max(48f, (H - padBottom) - y3Target);
        float maxRW = Math.max(36f, (W - padLeft - padRight) * (0.20f + mapMix * 0.04f));
        gR = Math.min(availCurveH / 1.82f, maxRW);

        gCx = padLeft + gR + wMin * 0.5f + gRailGap + gRailThick;
        float gCy = y3Target + gR * COS_SLOPE;

        float lx0 = gCx + (float) Math.cos(A1) * gR;
        float ly0 = gCy + (float) Math.sin(A1) * gR;
        float lineDx = Math.max(60f, x10 - lx0);
        float lineLen = lineDx / COS_SLOPE;

        for (int i = 0; i <= LUT_N; i++) {
            float u = i * (10f / LUT_N);
            float x, y, tx, ty;
            if (u <= 3.0f) {
                float a = A0 + (A1 - A0) * (u / 3.0f);
                float ca = (float) Math.cos(a);
                float sa = (float) Math.sin(a);
                x = gCx + ca * gR;
                y = gCy + sa * gR;
                tx = -sa;
                ty = ca;
            } else {
                float dist = ((u - 3.0f) / 7.0f) * lineLen;
                tx = COS_SLOPE;
                ty = SIN_SLOPE;
                x = lx0 + tx * dist;
                y = ly0 + ty * dist;
            }
            float nx = ty;
            float ny = -tx;
            float width = wMin + (wMax - wMin) * (float) Math.pow(u / 10.0, 1.15);
            float slant = u <= 3.0f ? 0f : ((u - 3.0f) / 7.0f) * 0.34f;

            lutX[i] = x;
            lutY[i] = y;
            lutSx[i] = nx + tx * slant;
            lutSy[i] = ny + ty * slant;
            lutW[i] = width;
        }
    }

    /** Lectura O(1) con interpolacion lineal desde la LUT (CERO trig/pow en onDraw). */
    private void sampleLut(float rpmVal) {
        float pos = rpmVal * (LUT_N / 10f);
        if (pos <= 0f) {
            sX = lutX[0]; sY = lutY[0]; sSx = lutSx[0]; sSy = lutSy[0]; sW = lutW[0];
            return;
        }
        if (pos >= LUT_N) {
            sX = lutX[LUT_N]; sY = lutY[LUT_N]; sSx = lutSx[LUT_N]; sSy = lutSy[LUT_N]; sW = lutW[LUT_N];
            return;
        }
        int i0 = (int) pos;
        int i1 = i0 + 1;
        float f = pos - i0;
        sX = lutX[i0] + (lutX[i1] - lutX[i0]) * f;
        sY = lutY[i0] + (lutY[i1] - lutY[i0]) * f;
        sSx = lutSx[i0] + (lutSx[i1] - lutSx[i0]) * f;
        sSy = lutSy[i0] + (lutSy[i1] - lutSy[i0]) * f;
        sW = lutW[i0] + (lutW[i1] - lutW[i0]) * f;
    }

    private void fillRibbonSpan(Canvas c, float rpmA, float rpmB, int steps,
                                float outWMult, float outAdd, float inWMult, float inAdd, int color) {
        if (rpmB <= rpmA) return;
        int n = Math.min(63, Math.max(2, steps));
        for (int i = 0; i <= n; i++) {
            float u = rpmA + (rpmB - rpmA) * ((float) i / n);
            sampleLut(u);
            float oOut = sW * outWMult + outAdd;
            float oIn = sW * inWMult + inAdd;
            ptsOutX[i] = sX + sSx * oOut;
            ptsOutY[i] = sY + sSy * oOut;
            ptsInX[i] = sX + sSx * oIn;
            ptsInY[i] = sY + sSy * oIn;
        }
        ribbonPath.rewind();
        ribbonPath.moveTo(ptsOutX[0], ptsOutY[0]);
        for (int i = 1; i <= n; i++) ribbonPath.lineTo(ptsOutX[i], ptsOutY[i]);
        for (int i = n; i >= 0; i--) ribbonPath.lineTo(ptsInX[i], ptsInY[i]);
        ribbonPath.close();
        pFill.setColor(color);
        c.drawPath(ribbonPath, pFill);
    }

    @Override protected void onDraw(Canvas canvas) {
        int pw = getWidth(), ph = getHeight();
        if (pw <= 10 || ph <= 10) return;

        // Trabajamos en espacio dp para escala 1:1 en pantallas 1x, 2x y 3x (Lenovo Z5 480dpi)
        float W = pw / dp;
        float H = ph / dp;

        long now = SystemClock.uptimeMillis();
        boolean isDay = dayMode;
        int bg = isDay ? 0xFFFFFFFF : 0xFF000000;
        int fg = isDay ? 0xFF000000 : 0xFFFFFFFF;
        int dim = isDay ? 0xFF3D4859 : 0xFF9AA7BC;

        canvas.drawColor(bg);
        canvas.save();
        canvas.scale(dp, dp);

        ensureCurveLut(W, H);
        float rpmK = displayRpm / 1000f;
        if (rpmK < 0f) rpmK = 0f;
        if (rpmK > 10f) rpmK = 10f;
        boolean shiftFlash = displayRpm >= shiftLightRpm && ((now / 110L) % 2L == 0L);

        // 1) Carril exterior paralelo
        float rOutAdd = gRailGap + gRailThick;
        float rInAdd = gRailGap;
        fillRibbonSpan(canvas, 0f, 8f, 36, 0.5f, rOutAdd, 0.5f, rInAdd, isDay ? 0xFF56657A : 0xFFB8CADB);
        fillRibbonSpan(canvas, 8f, 9f, 6, 0.5f, rOutAdd, 0.5f, rInAdd, 0xFFF7B818);
        fillRibbonSpan(canvas, 9f, 10f, 6, 0.5f, rOutAdd, 0.5f, rInAdd, 0xFFE51E30);

        // 2) Base inactiva de la cinta
        fillRibbonSpan(canvas, 0f, 8f, 40, 0.5f, 0f, -0.5f, 0f, isDay ? 0xFFD8E0EA : 0xFF1B2430);
        fillRibbonSpan(canvas, 8f, 9f, 6, 0.5f, 0f, -0.5f, 0f, isDay ? 0xFFFDE3A7 : 0xFF6E4909);
        fillRibbonSpan(canvas, 9f, 10f, 6, 0.5f, 0f, -0.5f, 0f, isDay ? 0xFFFBC4CC : 0xFF6E111B);

        // 2b) Zona roja dinamica de calentamiento en frio (Warm-up Shift-Light)
        float warmU = displayShiftRpm / 1000f;
        if (warmU < 8.95f) {
            float wStart = Math.max(5.5f, warmU);
            fillRibbonSpan(canvas, wStart, 9f, 10, 0.5f, rOutAdd, 0.5f, rInAdd, 0xFFF59E0B);
            fillRibbonSpan(canvas, wStart, 9f, 10, 0.5f, 0f, -0.5f, 0f, isDay ? 0xFFFDE68A : 0xFF5A3B08);
        }

        // 3) Llenado activo continuo en 3 bandas planas 2D
        if (rpmK > 0.02f) {
            float mainEnd = Math.min(rpmK, 8f);
            if (mainEnd > 0f) {
                int stepsMain = Math.max(8, (int) Math.ceil(mainEnd * 5f));
                int topBand = shiftFlash ? 0xFFFF8590 : (isDay ? 0xFF2E86C1 : 0xFFEEF5FC);
                int midBand = shiftFlash ? 0xFFFF2A3C : (isDay ? 0xFF1B4F72 : 0xFFB9CAD8);
                int botBand = shiftFlash ? 0xFFB80F20 : (isDay ? 0xFF133852 : 0xFF7C91A6);
                fillRibbonSpan(canvas, 0f, mainEnd, stepsMain, 0.5f, 0f, -0.5f, 0f, botBand);
                fillRibbonSpan(canvas, 0f, mainEnd, stepsMain, 0.5f, 0f, -0.14f, 0f, midBand);
                fillRibbonSpan(canvas, 0f, mainEnd, stepsMain, 0.5f, 0f, 0.18f, 0f, topBand);
            }
            if (rpmK > 8f) {
                float yEnd = Math.min(rpmK, 9f);
                fillRibbonSpan(canvas, 8f, yEnd, 6, 0.5f, 0f, -0.5f, 0f, shiftFlash ? 0xFFFF2A3C : 0xFFF59E0B);
                fillRibbonSpan(canvas, 8f, yEnd, 6, 0.5f, 0f, 0.05f, 0f, shiftFlash ? 0xFFFF8590 : 0xFFFFD24C);
            }
            if (rpmK > 9f) {
                fillRibbonSpan(canvas, 9f, rpmK, 6, 0.5f, 0f, -0.5f, 0f, shiftFlash ? 0xFFFFFFFF : 0xFFC8102E);
                fillRibbonSpan(canvas, 9f, rpmK, 6, 0.5f, 0f, 0.05f, 0f, shiftFlash ? 0xFFFFFFFF : 0xFFFF2A3C);
            }

            // Punta luminosa solida 2D (3 dp)
            sampleLut(rpmK);
            pStroke.setColor(shiftFlash ? 0xFFFFFFFF : (rpmK >= 8f ? 0xFFFFF3B0 : 0xFFFFFFFF));
            pStroke.setStrokeWidth(2.6f);
            float hTip = sW * 0.52f;
            canvas.drawLine(
                sX + sSx * hTip, sY + sSy * hTip,
                sX - sSx * hTip, sY - sSy * hTip, pStroke);
        }

        // 4) Divisiones oscuras por entero (1..9)
        pStroke.setColor(bg);
        pStroke.setStrokeWidth(2.2f);
        for (int i = 1; i <= 9; i++) {
            sampleLut(i);
            float outerReach = sW * 0.5f + gRailGap + gRailThick + 1.5f;
            float innerReach = sW * 0.5f + 1.5f;
            canvas.drawLine(
                sX + sSx * outerReach, sY + sSy * outerReach,
                sX - sSx * innerReach, sY - sSy * innerReach, pStroke);
        }

        // Marca dinamica del limite de calentamiento en frio
        if (warmU < 8.95f) {
            sampleLut(warmU);
            pStroke.setColor(0xFFFFB020);
            pStroke.setStrokeWidth(2.8f);
            float outerReach = sW * 0.5f + gRailGap + gRailThick + 3f;
            float innerReach = sW * 0.5f + 2f;
            canvas.drawLine(
                sX + sSx * outerReach, sY + sSy * outerReach,
                sX - sSx * innerReach, sY - sSy * innerReach, pStroke);
        }

        // 5) Numeros 0..10 y etiqueta RPM x1000 (+ EST. en modo SOLO GPS)
        float numFontSize = Math.max(11f, Math.min(16f, H * 0.068f));
        pScale.setTextSize(numFontSize);
        float scaleOffY = -(pScale.descent() + pScale.ascent()) * 0.5f;

        for (int i = 0; i <= 10; i++) {
            sampleLut(i);
            float distOut = sW * 0.5f + gRailGap + gRailThick + numFontSize * 0.82f;
            float lx = sX + sSx * distOut;
            float ly = sY + sSy * distOut;
            if (i == 0) {
                lx = sX - 4f;
                ly = sY + sW * 0.5f + numFontSize * 0.92f;
            }
            if (lx < 11f) lx = 11f;
            if (lx > W - 12f) lx = W - 12f;
            if (ly < 10f) ly = 10f;
            if (ly > H - 10f) ly = H - 10f;
            pScale.setColor(i >= 9 ? 0xFFFF2A3C : fg);
            canvas.drawText(SCALE_NUMS[i], lx, ly + scaleOffY, pScale);
        }

        sampleLut(0f);
        float smallSz = Math.max(9f, Math.min(11.5f, H * 0.044f));
        pSmall.setTextSize(smallSz);
        pSmall.setColor(dim);
        canvas.drawText("RPM", sX + 11f, sY + smallSz * 0.35f, pSmall);
        canvas.drawText(rpmEstimated ? "x1000 EST." : "x1000", sX + 11f, sY + smallSz * 1.45f, pSmall);
        if (warmingUp || warmU < 8.95f) {
            pSmall.setColor(isDay ? 0xFFD48200 : 0xFFFFB020);
            canvas.drawText("WARM", sX + 11f, sY + smallSz * 2.55f, pSmall);
        }

        // 6) ZONA INTERIOR: Limite + Velocidad + Marcha (Anti-colision exacta)
        sampleLut(4.5f);
        float innerTop = sY + sW * 0.5f + 12f;
        float innerBottom = H - 12f;
        float centerY = innerTop + (innerBottom - innerTop) * 0.52f;

        float arcInnerX = gCx - gR * 0.15f;
        float zoneLeft = Math.max(arcInnerX, W * 0.21f);
        float zoneRight = W - Math.max(14f, W * 0.04f);

        // A) Circulo de limite de velocidad
        float baseLimitR = Math.max(15f, Math.min(25f, H * (0.102f - mapMix * 0.018f)));
        float maxLimitR = baseLimitR * 1.32f;
        float drawnLimitR = baseLimitR * limitScale;
        float limitX = zoneLeft + maxLimitR + 4f;
        float limitY = centerY - 2f;
        boolean overLimit = displaySpeed > speedLimit;

        canvas.drawCircle(limitX, limitY, drawnLimitR, pLimitFill);
        pLimitStroke.setColor(overLimit ? 0xFFFF1E34 : 0xFFD90429);
        pLimitStroke.setStrokeWidth(overLimit ? Math.max(4f, drawnLimitR * 0.22f) : Math.max(3.2f, drawnLimitR * 0.17f));
        canvas.drawCircle(limitX, limitY, drawnLimitR, pLimitStroke);

        pLimitText.setTextSize(drawnLimitR * 0.92f);
        float limOffY = -(pLimitText.descent() + pLimitText.ascent()) * 0.5f;
        int limIdx = speedLimit < 0 ? 0 : (speedLimit >= LIMIT_STRS.length ? LIMIT_STRS.length - 1 : speedLimit);
        canvas.drawText(LIMIT_STRS[limIdx], limitX, limitY + limOffY, pLimitText);

        // B) Indicador de marcha (derecha, limpio sin caja)
        float gearScaleBoost = 1f + gearPop * 0.16f;
        float gearFont = Math.max(36f, Math.min(86f, H * (0.36f - mapMix * 0.09f))) * gearScaleBoost;
        float gearBlockW = gearFont * 0.72f + 16f;
        float gearX = zoneRight - gearBlockW * 0.42f;

        float cogR = Math.max(4.5f, gearFont * 0.11f);
        float cogX = gearX - gearFont * 0.46f;
        float cogY = centerY - gearFont * 0.28f;
        pCog.setColor(dim);
        pCog.setStrokeWidth(Math.max(1.5f, cogR * 0.26f));
        canvas.drawCircle(cogX, cogY, cogR, pCog);
        canvas.drawCircle(cogX, cogY, cogR * 0.4f, pCog);

        pGear.setTextSize(gearFont);
        pGear.setColor("N".equals(gear) ? (isDay ? 0xFF14963F : 0xFF35E26B) : fg);
        float gearOffY = -(pGear.descent() + pGear.ascent()) * 0.5f;
        canvas.drawText(gear, gearX, centerY + 2f + gearOffY, pGear);

        // C) Velocidad central con bucle anti-colision exacto (measureText)
        int spdIdx = Math.round(displaySpeed);
        if (spdIdx < 0) spdIdx = 0;
        if (spdIdx >= SPEED_STRS.length) spdIdx = SPEED_STRS.length - 1;
        String spdStr = SPEED_STRS[spdIdx];

        float spdLeftBound = limitX + maxLimitR + 10f;
        float spdRightBound = (gearX - gearFont * 0.52f) - 10f;
        float availSpdW = Math.max(50f, spdRightBound - spdLeftBound);

        float spdFont = Math.max(42f, Math.min(112f, H * (0.45f - mapMix * 0.12f)));
        float kmhFont = Math.max(11f, spdFont * 0.22f);

        float wNum = 0f, wUnit = 0f;
        for (int iter = 0; iter < 12; iter++) {
            pSpeed.setTextSize(spdFont);
            wNum = pSpeed.measureText(spdStr);
            pUnit.setTextSize(kmhFont);
            wUnit = pUnit.measureText("km/h");
            if (wNum + 5f + wUnit <= availSpdW || spdFont <= 30f) break;
            spdFont *= 0.91f;
            kmhFont = Math.max(10f, spdFont * 0.22f);
        }

        float groupW = wNum + 5f + wUnit;
        float startX = spdLeftBound + (availSpdW - groupW) * 0.5f;

        pSpeed.setColor(shiftFlash ? 0xFFFF2A3C : fg);
        float spdOffY = -(pSpeed.descent() + pSpeed.ascent()) * 0.5f;
        canvas.drawText(spdStr, startX, centerY + 2f + spdOffY, pSpeed);

        pUnit.setColor(dim);
        canvas.drawText("km/h", startX + wNum + 5f, centerY + spdFont * 0.30f, pUnit);

        canvas.restore();
    }
}
