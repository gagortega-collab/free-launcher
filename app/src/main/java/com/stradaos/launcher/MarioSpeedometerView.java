package com.stradaos.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.HashMap;

/**
 * Velocimetro interactivo de Super Mario Bros. 3 (NES) para el tema Cristal.
 * Renderizado pixel-art a escala 4x entero (Nearest Neighbor) sin asignaciones en onDraw().
 */
final class MarioSpeedometerView extends View {
    private int scale = 4;
    private int groundH = 16;          // 4 px NES * scale
    private int blockSize = 64;        // 16 px NES * scale

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w <= 0 || h <= 0) return;
        int ns = Math.max(2, Math.min(4, Math.min(w / 115, h / 72)));
        scale = ns;
        groundH = 4 * scale;
        blockSize = 16 * scale;
    }

    // Estados (tiers) de transformacion
    private static final int TIER_SMALL = 0;
    private static final int TIER_SUPER = 1;
    private static final int TIER_FIRE = 2;
    private static final int TIER_LEAF = 3;
    private static final int TIER_STAR = 4;

    // Fases de la secuencia de Power-Up (identicas al flujo de Gemini: P2_EMERGE sin colision)
    private static final int SEQ_NONE = 0;
    private static final int SEQ_APPROACH = 1;
    private static final int SEQ_JUMP = 2;
    private static final int SEQ_ITEM_EMERGE = 3;
    private static final int SEQ_ITEM_ACTIVE = 4;
    private static final int SEQ_TRANSFORM_FREEZE = 5;

    private static final String[] WALK_SMALL = {"small_walk1", "small_idle", "small_walk2", "small_idle"};
    private static final String[] WALK_SUPER = {"super_walk1", "super_idle", "super_walk2", "super_idle"};
    private static final String[] WALK_FIRE  = {"fire_walk1",  "fire_idle",  "fire_walk2",  "fire_idle"};
    private static final String[] WALK_LEAF  = {"leaf_walk1",  "leaf_idle",  "leaf_walk2",  "leaf_idle"};
    private static final String[] FLY_LEAF   = {"leaf_fly1",   "leaf_fly2",  "leaf_fly3"};

    static final class Frame {
        final int x, y, w, h, pivotX, pivotY;
        Frame(int x, int y, int w, int h, int px, int py) {
            this.x = x; this.y = y; this.w = w; this.h = h; this.pivotX = px; this.pivotY = py;
        }
    }

    private static final class Fireball {
        boolean active;
        float x, y, vx, vy;
        int rot;
    }

    private static final class Sparkle {
        boolean active;
        float x, y, life;
    }

    private final Paint nearestPaint = new Paint();
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HashMap<String, Frame> frames = new HashMap<>();

    // Bitmaps pre-cargados y pre-renderizados en init()
    private Bitmap atlas;
    private Bitmap atlasGreen;
    private Bitmap atlasBlue;
    private Bitmap groundBmp;
    private final Bitmap[] qBlockBmp = new Bitmap[4];
    private Bitmap emptyBlockBmp;
    private Bitmap mushroomBmp;
    private final Bitmap[] flowerBmp = new Bitmap[2];
    private Bitmap leafBmp;
    private Bitmap starBmp;
    private Bitmap starBmpAlt;
    private final Bitmap[] fireballBmp = new Bitmap[4];
    private final Bitmap[] poofBmp = new Bitmap[3];
    private Bitmap sparkleBmp;
    private boolean ready;

    // Estado de animacion y fisica
    private volatile float targetSpeedKmh;
    private float speedKmh;
    private int currentTier = TIER_SMALL;
    private int visualTier = TIER_SMALL;
    private int pendingTier = TIER_SMALL;

    private float marioX = 64f;
    private float marioY;           // 0 = sobre el suelo (positivo = hacia arriba)
    private float marioVy;
    private float groundScroll;
    private float pMeterTimer;
    private float idleSeconds;
    private boolean isStatue;
    private float poofTimer;

    private int walkStep;
    private int flyStep;
    private int starTick;
    private int blockAnimIdx;
    private float animAcc;
    private float blockAnimAcc;
    private float fireThrowTimer;
    private float throwPoseTimer;
    private long lastTickMs;
    private boolean running;

    // Secuencia Power-Up (bloque ? + item + colision AABB)
    private int seqPhase = SEQ_NONE;
    private float seqTimer;
    private int seqItemTier;
    private float blockX, blockY, blockBounceTimer;
    private boolean blockUsed;
    private float itemX, itemY, itemVx, itemVy, itemEmerge;
    private float leafBaseX, leafPhase;

    private final Fireball[] fireballs = { new Fireball(), new Fireball() };
    private final Sparkle[] sparkles = { new Sparkle(), new Sparkle(), new Sparkle(), new Sparkle() };
    private float sparkleAcc;

    MarioSpeedometerView(Context context) {
        super(context);
        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setWillNotDraw(false);
        nearestPaint.setFilterBitmap(false);
        nearestPaint.setAntiAlias(false);
        nearestPaint.setDither(false);
        init(context);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        return false;
    }

    private void init(Context context) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inScaled = false;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            try (InputStream is = context.getAssets().open("mario/mario_smb3_atlas.png")) {
                atlas = BitmapFactory.decodeStream(is, null, opts);
            }
            String jsonStr;
            try (InputStream js = context.getAssets().open("mario/mario_smb3_atlas.json")) {
                byte[] buf = new byte[js.available()];
                int off = 0, n;
                while (off < buf.length && (n = js.read(buf, off, buf.length - off)) > 0) off += n;
                jsonStr = new String(buf, 0, off, "UTF-8");
            }
            JSONArray arr = new JSONObject(jsonStr).getJSONArray("frames");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                frames.put(o.getString("name"), new Frame(
                    o.getInt("x"), o.getInt("y"), o.getInt("w"), o.getInt("h"),
                    o.getInt("pivotX"), o.getInt("pivotY")));
            }
            if (atlas != null) {
                buildStarAtlases();
                buildGroundBitmap();
                buildBlockBitmaps();
                buildItemBitmaps();
                buildFxBitmaps();
                ready = true;
            }
        } catch (Throwable e) {
            Guard.log("MarioSpeedometerView init: " + e);
        }
    }

    private void buildStarAtlases() {
        atlasGreen = atlas.copy(Bitmap.Config.ARGB_8888, true);
        atlasBlue = atlas.copy(Bitmap.Config.ARGB_8888, true);
        int[] greenPals = {0xFF00A800, 0xFFF7D8A5};
        int[] bluePals  = {0xFF0058F8, 0xFFFCA044};
        String[] superKeys = {"super_idle", "super_walk1", "super_walk2", "super_jump"};
        for (String k : superKeys) {
            Frame f = frames.get(k);
            if (f == null) continue;
            for (int py = f.y; py < f.y + f.h; py++) {
                for (int px = f.x; px < f.x + f.w; px++) {
                    int c = atlas.getPixel(px, py);
                    int a = (c >>> 24) & 0xFF;
                    if (a < 16) continue;
                    int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                    if (r < 45 && g < 45 && b < 45) {
                        // Contorno / overol
                        atlasGreen.setPixel(px, py, greenPals[0]);
                        atlasBlue.setPixel(px, py, bluePals[0]);
                    } else if (r > 130 && g < 90 && b < 70) {
                        // Rojo gorra/camisa -> color principal estrella
                        atlasGreen.setPixel(px, py, greenPals[0]);
                        atlasBlue.setPixel(px, py, bluePals[0]);
                    } else {
                        // Piel / crema
                        atlasGreen.setPixel(px, py, greenPals[1]);
                        atlasBlue.setPixel(px, py, bluePals[1]);
                    }
                }
            }
        }
    }

    private static Bitmap scaledCanvasBmp(int wNes, int hNes, int[] pxData) {
        Bitmap raw = Bitmap.createBitmap(wNes, hNes, Bitmap.Config.ARGB_8888);
        raw.setPixels(pxData, 0, wNes, 0, 0, wNes, hNes);
        Bitmap out = Bitmap.createScaledBitmap(raw, wNes * 4, hNes * 4, false);
        if (out != raw) raw.recycle();
        return out;
    }

    private void buildGroundBitmap() {
        int w = 8, h = 4;
        int[] p = new int[w * h];
        int grassTop = 0xFF00A800, grassDk = 0xFF005800, brick = 0xFF983000, hi = 0xFFFCA044, blk = 0xFF000000;
        for (int x = 0; x < w; x++) {
            p[x] = grassTop;
            p[w + x] = (x % 4 == 0) ? hi : grassDk;
            p[2 * w + x] = (x == 7) ? blk : brick;
            p[3 * w + x] = (x == 3 || x == 7) ? blk : brick;
        }
        groundBmp = scaledCanvasBmp(w, h, p);
    }

    private void buildBlockBitmaps() {
        int[] shine = {0xFFFCA044, 0xFFF7D8A5, 0xFFFFFFFF, 0xFFF7D8A5};
        for (int f = 0; f < 4; f++) {
            Bitmap b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Paint pt = new Paint();
            pt.setColor(0xFF000000); c.drawRect(0, 0, 16, 16, pt);
            pt.setColor(shine[f]); c.drawRect(1, 1, 15, 15, pt);
            pt.setColor(0xFFF7D8A5); c.drawRect(1, 1, 15, 3, pt); c.drawRect(1, 1, 3, 15, pt);
            pt.setColor(0xFF000000);
            c.drawRect(5, 3, 11, 5, pt); c.drawRect(9, 5, 11, 8, pt);
            c.drawRect(7, 7, 9, 10, pt); c.drawRect(7, 11, 9, 13, pt);
            qBlockBmp[f] = Bitmap.createScaledBitmap(b, 64, 64, false);
            b.recycle();
        }
        Bitmap eb = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        Canvas ec = new Canvas(eb);
        Paint ep = new Paint();
        ep.setColor(0xFF000000); ec.drawRect(0, 0, 16, 16, ep);
        ep.setColor(0xFF885020); ec.drawRect(1, 1, 15, 15, ep);
        ep.setColor(0xFF502808); ec.drawRect(2, 2, 14, 14, ep);
        emptyBlockBmp = Bitmap.createScaledBitmap(eb, 64, 64, false);
        eb.recycle();
    }

    private void buildItemBitmaps() {
        // Super Champinon (16x16 exacto)
        mushroomBmp = matrixToScaledBmp(new String[]{
            ".....111111.....","...1122332211...","..122233332221..",".12222333322221.",
            ".13322222222331.","1333322222233331","1333322222233331","1222222222222221",
            "1222222222222221",".11111111111111.","..133313313331..","..133313313331..",
            "..133333333331..","...1333333331...","....11111111....","................"
        }, 0xFF000000, 0xFFB53120, 0xFFFFFFFF);

        // Flor de Fuego (2 frames)
        String[] flM = {
            "....11111111....","..112222222211..",".12233333333221.","1233221331223321",
            "1233221331223321",".12233333333221.","..112222222211..","....11111111....",
            ".......11.......",".111...11...111.","13221..11..12231","122221.11.122221",
            ".12222111122221.","..112211112211..","....11111111....","................"
        };
        flowerBmp[0] = matrixToScaledBmp(flM, 0xFF000000, 0xFFD82800, 0xFFFFFFFF);
        flowerBmp[1] = matrixToScaledBmp(flM, 0xFF000000, 0xFFFCA044, 0xFFFFFFFF);

        // Super Hoja (16x16)
        leafBmp = matrixToScaledBmp(new String[]{
            "...........1111.",".........112221.",".......11222211.",".....1122221221.",
            "....1222221221..","...1222212221...","..1222212221....",".1222212221.....",
            ".122212211......",".1221111........",".1111...........","111.............",
            "11..............","................","................","................"
        }, 0xFF000000, 0xFFB53120, 0xFFFCA044);

        // Super Estrella (16x16, 2 paletas)
        String[] stM = {
            ".......11.......","......1221......","......1221......",".....122221.....",
            "1111112222111111",".12222222222221.","..122212212221..","...1221221221...",
            "...1222222221...","..122222222221..","..122221122221..",".122211..112221.",
            ".1211......1121.",".11..........11.","................","................"
        };
        starBmp    = matrixToScaledBmp(stM, 0xFF000000, 0xFFFCA044, 0xFFFFFFFF);
        starBmpAlt = matrixToScaledBmp(stM, 0xFF000000, 0xFF00A800, 0xFFF7D8A5);
    }

    private static Bitmap matrixToScaledBmp(String[] rows, int c1, int c2, int c3) {
        int h = rows.length, w = rows[0].length();
        int[] px = new int[w * h];
        for (int r = 0; r < h; r++) {
            String line = rows[r];
            for (int c = 0; c < w; c++) {
                char ch = line.charAt(c);
                px[r * w + c] = ch == '1' ? c1 : ch == '2' ? c2 : ch == '3' ? c3 : 0;
            }
        }
        return scaledCanvasBmp(w, h, px);
    }

    private void buildFxBitmaps() {
        // Bola de fuego 8x8 -> 32x32 en 4 rotaciones
        Bitmap fb0 = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(fb0); Paint p = new Paint();
        p.setColor(0xFFD82800); c.drawRect(1, 1, 7, 7, p);
        p.setColor(0xFFFCA044); c.drawRect(2, 2, 6, 6, p);
        p.setColor(0xFFFFFFFF); c.drawRect(2, 2, 4, 4, p);
        Bitmap baseFb = Bitmap.createScaledBitmap(fb0, 32, 32, false); fb0.recycle();
        android.graphics.Matrix mx = new android.graphics.Matrix();
        for (int i = 0; i < 4; i++) {
            mx.setRotate(i * 90f, 16f, 16f);
            fireballBmp[i] = Bitmap.createBitmap(baseFb, 0, 0, 32, 32, mx, false);
        }
        baseFb.recycle();

        // Nube Poof SMB3 pixel-art 16x16 -> 64x64 en 3 frames (forma de nube esponjosa, sin cuadrado blanco)
        String[][] poofFrames = {
            {
                "................","................","......1111......",".....122221.....",
                "....12333321....","...1233333321...","...1233333321...","...1233333321...",
                "....12233221....",".....122221.....","......1111......","................",
                "................","................","................","................"
            },
            {
                ".....1111.......","....12332111....","..11233332221...",".1233333333321..",".12333333333321.",
                ".12333333333321.","1233333333333321","1233333333333321",".12233333333221.",".12333333333321.",
                "..123333333321..","...1223333221...","....11222211....","......1111......","................","................"
            },
            {
                "....11....11....","...1221..1221...","..123321123321..","...1221..1221...","....11....11....",
                "..11........11..",".1221......1221.",".12321....12321.","..11........11..","....11....11....",
                "...1221..1221...","..123321123321..","...1221..1221...","....11....11....","................","................"
            }
        };
        for (int i = 0; i < 3; i++) {
            poofBmp[i] = matrixToScaledBmp(poofFrames[i], 0xFF3A3A3A, 0xFFDCDCDC, 0xFFFFFFFF);
        }

        // Chispa estrella 4x4 -> 16x16
        Bitmap sp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        Canvas sc = new Canvas(sp); Paint spt = new Paint();
        spt.setColor(0xFFFCA044); sc.drawRect(1, 0, 3, 4, spt); sc.drawRect(0, 1, 4, 3, spt);
        spt.setColor(0xFFFFFFFF); sc.drawRect(1, 1, 3, 3, spt);
        sparkleBmp = Bitmap.createScaledBitmap(sp, 16, 16, false); sp.recycle();
    }

    /** Actualiza la velocidad actual desde GPS/OBD (seguro desde cualquier hilo). */
    public void setSpeedKmh(float speedKmh) {
        this.targetSpeedKmh = Math.max(0f, speedKmh);
        if (!running && isShown()) {
            handler.post(loop);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startLoop();
    }

    @Override protected void onDetachedFromWindow() {
        stopLoop();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && isAttachedToWindow()) startLoop();
        else stopLoop();
    }

    private void startLoop() {
        if (!ready || running) return;
        running = true;
        lastTickMs = SystemClock.uptimeMillis();
        handler.removeCallbacks(loop);
        handler.post(loop);
    }

    private void stopLoop() {
        running = false;
        handler.removeCallbacks(loop);
    }

    private final Runnable loop = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow() || getVisibility() != VISIBLE || !ready) {
                running = false;
                return;
            }
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(0.1f, Math.max(0.001f, (now - lastTickMs) / 1000f));
            lastTickMs = now;
            long delay = step(dt);
            invalidate();
            if (isStatue && targetSpeedKmh < 0.5f && seqPhase == SEQ_NONE && poofTimer <= 0f) {
                running = false; // Detiene redibujado en semaforo largo (solo tras terminar la nube Poof)
                return;
            }
            handler.postDelayed(this, delay);
        }
    };

    private int tierForSpeed(float spd, int cur) {
        if (spd >= 130f) return TIER_STAR;
        if (spd >= 85f && (cur < TIER_STAR || spd < 126f)) return TIER_LEAF;
        if (spd >= 55f && (cur < TIER_LEAF || spd < 82f))  return TIER_FIRE;
        if (spd >= 30f && (cur < TIER_FIRE || spd < 52f))  return TIER_SUPER;
        if (spd < 27f) return TIER_SMALL;
        return cur;
    }

    private long step(float dt) {
        int w = getWidth() > 0 ? getWidth() : 460;
        speedKmh += (targetSpeedKmh - speedKmh) * Math.min(1f, dt * 6f);
        if (Math.abs(targetSpeedKmh - speedKmh) < 0.1f) speedKmh = targetSpeedKmh;

        int nextTier = tierForSpeed(speedKmh, pendingTier);
        if (nextTier > pendingTier) {
            pendingTier = nextTier;
            if (seqPhase == SEQ_NONE) startPowerUpSeq(nextTier, w);
        } else if (nextTier < pendingTier) {
            pendingTier = nextTier;
            if (seqPhase == SEQ_NONE) {
                currentTier = nextTier;
                visualTier = nextTier;
                if (nextTier == TIER_SMALL) poofTimer = 0.25f;
            }
        }

        if (poofTimer > 0f) poofTimer = Math.max(0f, poofTimer - dt);

        // Deteccion de semaforo (> 8 s en 0 km/h -> Estatua Tanooki)
        if (speedKmh < 0.5f && seqPhase == SEQ_NONE) {
            idleSeconds += dt;
            if (idleSeconds > 8f && !isStatue) {
                isStatue = true;
                poofTimer = 0.25f;
            }
        } else {
            if (isStatue) { isStatue = false; poofTimer = 0.2f; }
            idleSeconds = 0f;
        }

        // Secuencia obligatoria de 3 fases al subir de nivel
        if (seqPhase != SEQ_NONE) {
            stepPowerUpSeq(dt);
        } else if (speedKmh >= 0.5f) {
            float vx = 32f + speedKmh * 1.15f;
            marioX += vx * dt;
            groundScroll += speedKmh * 2.6f * dt;
            if (marioX > w + 48f) marioX = -48f;

            // Vuelo en Mario Hoja (85-129, despega desde 95 km/h)
            if (currentTier == TIER_LEAF) {
                pMeterTimer += dt;
                if (pMeterTimer >= 0.5f && speedKmh >= 95f) {
                    marioY = Math.min(56f, marioY + 46f * dt);
                } else {
                    marioY = Math.max(0f, marioY - 38f * dt);
                }
            } else {
                pMeterTimer = 0f;
                marioY = Math.max(0f, marioY - 120f * dt);
            }

            // Bolas de fuego en Mario Fuego (80-99)
            if (currentTier == TIER_FIRE) {
                fireThrowTimer += dt;
                if (fireThrowTimer >= 0.85f) {
                    fireThrowTimer = 0f;
                    spawnFireball();
                }
            }
            if (throwPoseTimer > 0f) throwPoseTimer = Math.max(0f, throwPoseTimer - dt);

            // Chispas en Mario Estrella (120+)
            if (currentTier == TIER_STAR) {
                sparkleAcc += dt;
                if (sparkleAcc >= 0.08f) {
                    sparkleAcc = 0f;
                    for (Sparkle sp : sparkles) {
                        if (!sp.active) {
                            sp.active = true;
                            sp.x = marioX - 24f;
                            sp.y = marioY + 12f + (starTick % 4) * 18f;
                            sp.life = 0.32f;
                            break;
                        }
                    }
                }
            }
        }

        stepFireballs(dt, w);
        stepSparkles(dt);

        // FPS de animacion del ciclo
        int fps = currentTier >= TIER_LEAF ? 16 : currentTier == TIER_FIRE ? 15 : currentTier == TIER_SUPER ? 11 : 9;
        animAcc += dt;
        float stepDur = 1f / fps;
        if (animAcc >= stepDur) {
            animAcc -= stepDur;
            walkStep = (walkStep + 1) % 4;
            flyStep = (flyStep + 1) % 3;
            starTick++;
        }
        blockAnimAcc += dt;
        if (blockAnimAcc >= 0.14f) {
            blockAnimAcc = 0f;
            blockAnimIdx = (blockAnimIdx + 1) % 4;
        }
        return 1000L / Math.max(12, fps * 2);
    }

    private void startPowerUpSeq(int tier, int w) {
        seqPhase = SEQ_APPROACH;
        seqItemTier = tier;
        seqTimer = 0f;
        blockUsed = false;
        blockY = Math.round(blockSize * 1.94f);
        blockX = Math.max(blockSize, Math.min(w - blockSize * 1.4f, w * 0.59f));
        blockBounceTimer = 0f;
        marioY = 0f;
        marioVy = 0f;
        if (isStatue) { isStatue = false; currentTier = TIER_SMALL; visualTier = TIER_SMALL; }
    }

    private void stepPowerUpSeq(float dt) {
        int w = getWidth() > 0 ? getWidth() : 460;
        if (blockBounceTimer > 0f) blockBounceTimer = Math.max(0f, blockBounceTimer - dt);

        if (seqPhase == SEQ_APPROACH) {
            // Fase 1a: Mario corre a alinearse bajo el bloque '?'
            float dx = blockX - marioX;
            if (Math.abs(dx) > 6f) {
                marioX += Math.signum(dx) * 210f * dt;
            } else {
                marioX = blockX;
                marioVy = 560f;
                seqPhase = SEQ_JUMP;
            }
        } else if (seqPhase == SEQ_JUMP) {
            // Fase 1b: Salto y golpe exacto a la base del bloque
            marioVy -= 1550f * dt;
            marioY += marioVy * dt;
            float mH = (currentTier == TIER_SMALL ? 15 : 27) * scale;
            if (marioVy > 0 && marioY + mH >= blockY) {
                marioY = Math.max(0f, blockY - mH);
                marioVy = -140f;
                blockUsed = true;
                blockBounceTimer = 0.15f;
                seqPhase = SEQ_ITEM_EMERGE;
                seqTimer = 0f;
                itemEmerge = 0f;
                itemX = blockX;
                itemY = blockY;
            }
        } else if (seqPhase == SEQ_ITEM_EMERGE) {
            // Fase 2a: El item emerge recortado 0.4 s SIN colision (para que siempre se vea la Estrella/item)
            if (marioY > 0f || marioVy > 0f) {
                marioVy -= 1550f * dt;
                marioY += marioVy * dt;
                if (marioY < 0f) { marioY = 0f; marioVy = 0f; }
            }
            seqTimer += dt;
            itemEmerge = Math.min(1f, seqTimer / 0.4f);
            itemY = blockY + itemEmerge * blockSize;
            if (itemEmerge >= 1f) {
                seqTimer = 0f;
                if (seqItemTier == TIER_SUPER) { itemVx = 105f; itemVy = 0f; }
                else if (seqItemTier == TIER_FIRE) { itemVx = 0f; itemVy = 0f; }
                else if (seqItemTier == TIER_LEAF) { itemVx = 0f; itemVy = 440f; leafBaseX = blockX; leafPhase = 0f; }
                else { itemVx = 135f; itemVy = 340f; }
                seqPhase = SEQ_ITEM_ACTIVE;
            }
        } else if (seqPhase == SEQ_ITEM_ACTIVE) {
            // Fase 2b: Fisica real del item + colision AABB
            if (marioY > 0f || marioVy > 0f) {
                marioVy -= 1500f * dt;
                marioY += marioVy * dt;
                if (marioY < 0f) { marioY = 0f; marioVy = 0f; }
            }
            if (seqItemTier == TIER_SUPER) {
                itemX += itemVx * dt;
                boolean onBlockTop = Math.abs(itemX - blockX) < blockSize * 0.65f && itemY >= blockY + blockSize - 4f;
                if (!onBlockTop && itemY > 0f) {
                    itemVy -= 1350f * dt;
                    itemY = Math.max(0f, itemY + itemVy * dt);
                }
                if (marioX < itemX - 10f) marioX += 175f * dt;
            } else if (seqItemTier == TIER_FIRE) {
                seqTimer += dt;
                marioX += (itemX - marioX) * Math.min(1f, dt * 6f);
                if (marioY == 0f && seqTimer > 0.15f) marioVy = 760f;
            } else if (seqItemTier == TIER_LEAF) {
                if (itemVy > 0f) {
                    itemVy -= 1050f * dt;
                    itemY += itemVy * dt;
                } else {
                    leafPhase += dt * 3.8f;
                    itemX = leafBaseX + (float) Math.sin(leafPhase) * 58f;
                    itemY = Math.max(0f, itemY - 42f * dt);
                    marioX += (itemX - marioX) * Math.min(1f, dt * 6f);
                    if (marioY == 0f && itemY < 120f) marioVy = 580f;
                }
            } else {
                // Super Estrella: rebota a lo ancho hacia Mario
                itemX += itemVx * dt;
                itemVy -= 1200f * dt;
                itemY += itemVy * dt;
                if (itemY <= 0f) { itemY = 0f; itemVy = 420f; }
                if (itemX > w - 40f) itemVx = -Math.abs(itemVx);
                if (itemX < 40f) itemVx = Math.abs(itemVx);
                marioX += (itemX - marioX) * Math.min(1f, dt * 5f);
            }

            float mH = (currentTier == TIER_SMALL ? 15 : 27) * scale;
            boolean hit = Math.abs(marioX - itemX) < blockSize * 0.88f
                && marioY < itemY + blockSize * 0.88f && (marioY + mH) > itemY;
            seqTimer += dt;
            if (hit || seqTimer > 3.5f) {
                seqPhase = SEQ_TRANSFORM_FREEZE;
                seqTimer = 0f;
                if (seqItemTier == TIER_LEAF) poofTimer = 0.35f;
            }
        } else if (seqPhase == SEQ_TRANSFORM_FREEZE) {
            // Fase 3: Transformacion (0.38s)
            seqTimer += dt;
            visualTier = ((int) (seqTimer * 20f) % 2 == 0) ? seqItemTier : currentTier;
            if (seqTimer >= 0.38f) {
                currentTier = seqItemTier;
                visualTier = seqItemTier;
                seqPhase = SEQ_NONE;
                if (pendingTier != currentTier) {
                    currentTier = pendingTier;
                    visualTier = pendingTier;
                }
            }
        }
    }

    private void spawnFireball() {
        for (Fireball fb : fireballs) {
            if (!fb.active) {
                fb.active = true;
                fb.x = marioX + 24f;
                fb.y = marioY + 48f;
                fb.vx = 240f + speedKmh * 1.4f;
                fb.vy = -120f;
                fb.rot = 0;
                throwPoseTimer = 0.16f;
                return;
            }
        }
    }

    private void stepFireballs(float dt, int w) {
        for (Fireball fb : fireballs) {
            if (!fb.active) continue;
            fb.x += fb.vx * dt;
            fb.vy -= 1400f * dt;
            fb.y += fb.vy * dt;
            if (fb.y <= 0f) { fb.y = 0f; fb.vy = 290f; }
            fb.rot = (fb.rot + 1) & 3;
            if (fb.x > w + 32f) fb.active = false;
        }
    }

    private void stepSparkles(float dt) {
        for (Sparkle sp : sparkles) {
            if (!sp.active) continue;
            sp.life -= dt;
            if (sp.life <= 0f) sp.active = false;
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!ready) return;
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        int groundY = h - groundH;

        // 1. Suelo NES repetible con scroll horizontal
        if (groundBmp != null) {
            int gw = 8 * scale;
            int off = ((int) groundScroll) % gw;
            if (off < 0) off += gw;
            srcRect.set(0, 0, groundBmp.getWidth(), groundBmp.getHeight());
            for (int x = -off; x < w; x += gw) {
                dstRect.set(x, groundY, x + gw, groundY + groundH);
                canvas.drawBitmap(groundBmp, srcRect, dstRect, nearestPaint);
            }
        }

        // 2. Secuencia Bloque '?' y Power-Up
        if (seqPhase != SEQ_NONE) {
            float bounceOff = blockBounceTimer > 0f ? (float) Math.sin((blockBounceTimer / 0.15f) * Math.PI) * (4 * scale) : 0f;
            float byScreen = groundY - blockY - blockSize - bounceOff;
            float bxScreen = blockX - blockSize / 2f;

            if (seqPhase == SEQ_ITEM_EMERGE || seqPhase == SEQ_ITEM_ACTIVE) {
                Bitmap itemBmp = seqItemTier == TIER_SUPER ? mushroomBmp
                    : seqItemTier == TIER_FIRE ? flowerBmp[blockAnimIdx & 1]
                    : seqItemTier == TIER_LEAF ? leafBmp
                    : ((blockAnimIdx & 1) == 0 ? starBmp : starBmpAlt);
                if (itemBmp != null) {
                    float ix = itemX - blockSize / 2f;
                    float iy = groundY - itemY - blockSize;
                    srcRect.set(0, 0, itemBmp.getWidth(), itemBmp.getHeight());
                    dstRect.set(Math.round(ix), Math.round(iy), Math.round(ix + blockSize), Math.round(iy + blockSize));
                    if (seqPhase == SEQ_ITEM_EMERGE) {
                        canvas.save();
                        canvas.clipRect(ix, 0, ix + blockSize, byScreen);
                        canvas.drawBitmap(itemBmp, srcRect, dstRect, nearestPaint);
                        canvas.restore();
                    } else {
                        canvas.drawBitmap(itemBmp, srcRect, dstRect, nearestPaint);
                    }
                }
            }
            if (seqPhase != SEQ_TRANSFORM_FREEZE) {
                Bitmap blk = blockUsed ? emptyBlockBmp : qBlockBmp[blockAnimIdx];
                if (blk != null) {
                    srcRect.set(0, 0, blk.getWidth(), blk.getHeight());
                    dstRect.set(Math.round(bxScreen), Math.round(byScreen), Math.round(bxScreen + blockSize), Math.round(byScreen + blockSize));
                    canvas.drawBitmap(blk, srcRect, dstRect, nearestPaint);
                }
            }
        }

        // 3. Chispas estrella y bolas de fuego
        if (sparkleBmp != null) {
            int ss = 4 * scale;
            srcRect.set(0, 0, sparkleBmp.getWidth(), sparkleBmp.getHeight());
            for (Sparkle sp : sparkles) {
                if (sp.active) {
                    dstRect.set(Math.round(sp.x), Math.round(groundY - sp.y), Math.round(sp.x + ss), Math.round(groundY - sp.y + ss));
                    canvas.drawBitmap(sparkleBmp, srcRect, dstRect, nearestPaint);
                }
            }
        }
        int fs = 8 * scale;
        for (Fireball fb : fireballs) {
            if (fb.active && fireballBmp[fb.rot] != null) {
                srcRect.set(0, 0, fireballBmp[fb.rot].getWidth(), fireballBmp[fb.rot].getHeight());
                dstRect.set(Math.round(fb.x), Math.round(groundY - fb.y - fs), Math.round(fb.x + fs), Math.round(groundY - fb.y));
                canvas.drawBitmap(fireballBmp[fb.rot], srcRect, dstRect, nearestPaint);
            }
        }

        // 4. Mario (espejado horizontalmente hacia la derecha -> alrededor del pivote bottom-center)
        int drawTier = seqPhase == SEQ_TRANSFORM_FREEZE ? visualTier : currentTier;
        Bitmap sheet = atlas;
        String key = resolveFrameKey(drawTier);
        if (drawTier == TIER_STAR && speedKmh >= 0.5f && !isStatue) {
            int palIdx = (starTick / 2) % 3;
            if (palIdx == 1 && atlasGreen != null) { sheet = atlasGreen; key = key.replace("fire_", "super_"); }
            else if (palIdx == 2 && atlasBlue != null) { sheet = atlasBlue; key = key.replace("fire_", "super_"); }
        }
        Frame f = frames.get(key);
        if (f != null && sheet != null) {
            srcRect.set(f.x, f.y, f.x + f.w, f.y + f.h);
            dstRect.set(-f.pivotX * scale, -f.pivotY * scale, (f.w - f.pivotX) * scale, (f.h - f.pivotY) * scale);
            canvas.save();
            canvas.translate(marioX, groundY - marioY);
            canvas.scale(-1f, 1f); // Orienta hacia la derecha (->)
            canvas.drawBitmap(sheet, srcRect, dstRect, nearestPaint);
            canvas.restore();
        }

        // 5. Nube Poof al transformar o volverse Estatua
        if (poofTimer > 0f) {
            int pfIdx = Math.min(2, (int) ((1f - poofTimer / 0.35f) * 3f));
            Bitmap pf = poofBmp[Math.max(0, pfIdx)];
            if (pf != null) {
                int ps = 24 * scale;
                srcRect.set(0, 0, pf.getWidth(), pf.getHeight());
                dstRect.set(Math.round(marioX - ps / 2f), Math.round(groundY - marioY - ps * 0.7f), Math.round(marioX + ps / 2f), Math.round(groundY - marioY + ps * 0.3f));
                canvas.drawBitmap(pf, srcRect, dstRect, nearestPaint);
            }
        }
    }

    private String resolveFrameKey(int tier) {
        if (isStatue) return "tanooki_statue";
        if (seqPhase == SEQ_JUMP || marioY > 2f) {
            if (tier == TIER_SMALL) return "small_jump";
            if (tier == TIER_SUPER) return "super_jump";
            if (tier == TIER_FIRE || tier == TIER_STAR) return "fire_jump";
            return FLY_LEAF[flyStep];
        }
        if (speedKmh < 0.5f && seqPhase == SEQ_NONE) {
            if (tier == TIER_SMALL) return "small_idle";
            if (tier == TIER_SUPER) return "super_idle";
            if (tier == TIER_FIRE || tier == TIER_STAR) return "fire_idle";
            return "leaf_idle";
        }
        if (tier == TIER_FIRE && throwPoseTimer > 0f) return "fire_throw";
        if (tier == TIER_SMALL) return WALK_SMALL[walkStep];
        if (tier == TIER_SUPER) return WALK_SUPER[walkStep];
        if (tier == TIER_FIRE || tier == TIER_STAR) return WALK_FIRE[walkStep];
        return WALK_LEAF[walkStep];
    }
}
