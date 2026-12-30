package com.stradaos.launcher;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.speech.tts.TextToSpeech;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * Centro de mensajes estilo Android Auto para Free Launcher:
 * - Captura notificaciones de WhatsApp / WhatsApp Business / Telegram / SMS via MediaListener.
 * - Muestra banner flotante Liquid Glass legible en manubrio de moto y tablero de carro.
 * - Lectura por voz (TTS) y respuestas rapidas nativas via RemoteInput sin abrir WhatsApp.
 * - Mantiene historial persistente en la pestana Mensajes del panel Cristal.
 */
final class MsgCenter {

    static final String[] QUICK_REPLIES = {
        "Voy manejando, te escribo al llegar",
        "Llego en 10 minutos",
        "Te llamo luego",
        "Listo, gracias"
    };

    static final String[] QUICK_LABELS = {
        "Voy manejando",
        "Llego en 10 min",
        "Te llamo luego",
        "Listo"
    };

    static final class Item {
        final long id;
        final String pkg;
        final String appName;
        final String sender;
        final String text;
        final String timeStr;
        final PendingIntent replyIntent;
        final RemoteInput remoteInput;
        final PendingIntent openIntent;
        boolean unread;
        String repliedText;

        Item(long id, String pkg, String appName, String sender, String text, String timeStr,
             PendingIntent replyIntent, RemoteInput remoteInput, PendingIntent openIntent) {
            this.id = id;
            this.pkg = pkg;
            this.appName = appName;
            this.sender = sender;
            this.text = text;
            this.timeStr = timeStr;
            this.replyIntent = replyIntent;
            this.remoteInput = remoteInput;
            this.openIntent = openIntent;
            this.unread = true;
        }
    }

    interface Listener {
        void onNewMessage(Item item);
        void onInboxChanged();
    }

    private static final int MAX_ITEMS = 15;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ArrayList<Item> INBOX = new ArrayList<Item>();
    private static volatile Listener listener;
    private static String lastSig = "";
    private static long lastSigTs = 0;

    // TTS compartido liviano
    private static TextToSpeech tts;
    private static boolean ttsReady;
    private static String pendingSpeak;

    private MsgCenter() { }

    static void setListener(Listener l) {
        listener = l;
    }

    static void pushDemo(String sender, String text) {
        long now = System.currentTimeMillis();
        String hh = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(now));
        final Item item = new Item(now, "com.whatsapp", "WhatsApp", sender, text, hh, null, null, null);
        synchronized (MsgCenter.class) {
            INBOX.add(0, item);
            while (INBOX.size() > MAX_ITEMS) INBOX.remove(INBOX.size() - 1);
        }
        MAIN.post(new Runnable() {
            public void run() {
                Listener l = listener;
                if (l != null) { l.onNewMessage(item); l.onInboxChanged(); }
            }
        });
    }

    static synchronized List<Item> snapshot() {
        return new ArrayList<Item>(INBOX);
    }

    static synchronized int unreadCount() {
        int n = 0;
        for (int i = 0; i < INBOX.size(); i++) if (INBOX.get(i).unread) n++;
        return n;
    }

    static synchronized void markAllRead() {
        boolean changed = false;
        for (int i = 0; i < INBOX.size(); i++) {
            if (INBOX.get(i).unread) { INBOX.get(i).unread = false; changed = true; }
        }
        if (changed) notifyInbox();
    }

    static String appLabelFor(String pkg) {
        if ("com.whatsapp".equals(pkg)) return "WhatsApp";
        if ("com.whatsapp.w4b".equals(pkg)) return "WhatsApp Business";
        if ("org.telegram.messenger".equals(pkg) || "org.telegram.messenger.web".equals(pkg)) return "Telegram";
        if ("com.google.android.apps.messaging".equals(pkg) || "com.android.mms".equals(pkg)
                || "com.samsung.android.messaging".equals(pkg)) return "SMS";
        return null;
    }

    /** Llamado desde MediaListener.onNotificationPosted(). */
    static void onNotification(StatusBarNotification sbn) {
        if (sbn == null || Build.VERSION.SDK_INT < 19) return;
        String pkg = sbn.getPackageName();
        String appName = appLabelFor(pkg);
        if (appName == null) return;
        Notification n = sbn.getNotification();
        if (n == null) return;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        if ((n.flags & Notification.FLAG_ONGOING_EVENT) != 0) return;

        Bundle ex = n.extras;
        if (ex == null) return;
        CharSequence csTitle = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence csBig = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        CharSequence csText = csBig != null && csBig.length() > 0 ? csBig : ex.getCharSequence(Notification.EXTRA_TEXT);
        String sender = csTitle == null ? "" : csTitle.toString().trim();
        String text = csText == null ? "" : csText.toString().trim();
        if (sender.length() == 0 || text.length() == 0) return;

        // Filtrar notificaciones de estado del sistema de WhatsApp
        String low = text.toLowerCase(Locale.ROOT);
        if (low.contains("buscando mensajes") || low.contains("checking for new messages")
                || low.contains("whatsapp web") || low.contains("mensajes nuevos")
                || low.contains("new messages") || low.contains("copia de seguridad")) return;

        long now = System.currentTimeMillis();
        String sig = pkg + "|" + sender + "|" + text;
        if (sig.equals(lastSig) && now - lastSigTs < 5000L) return;
        lastSig = sig;
        lastSigTs = now;

        PendingIntent replyPi = null;
        RemoteInput ri = null;
        if (Build.VERSION.SDK_INT >= 20 && n.actions != null) {
            for (Notification.Action a : n.actions) {
                if (a == null || a.actionIntent == null) continue;
                RemoteInput[] ris = a.getRemoteInputs();
                if (ris != null && ris.length > 0 && ris[0] != null) {
                    replyPi = a.actionIntent;
                    ri = ris[0];
                    break;
                }
            }
        }

        String hh = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(now));
        final Item item = new Item(now, pkg, appName, sender, text, hh, replyPi, ri, n.contentIntent);
        synchronized (MsgCenter.class) {
            INBOX.add(0, item);
            while (INBOX.size() > MAX_ITEMS) INBOX.remove(INBOX.size() - 1);
        }
        MAIN.post(new Runnable() {
            public void run() {
                Listener l = listener;
                if (l != null) {
                    l.onNewMessage(item);
                    l.onInboxChanged();
                }
            }
        });
    }

    static boolean sendQuickReply(Context c, Item item, String replyText) {
        if (item == null || replyText == null || replyText.length() == 0) return false;
        if (Build.VERSION.SDK_INT >= 20 && item.replyIntent != null && item.remoteInput != null) {
            try {
                Intent fill = new Intent();
                Bundle b = new Bundle();
                b.putCharSequence(item.remoteInput.getResultKey(), replyText);
                RemoteInput.addResultsToIntent(new RemoteInput[]{item.remoteInput}, fill, b);
                item.replyIntent.send(c, 0, fill);
                item.repliedText = replyText;
                item.unread = false;
                notifyInbox();
                return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    static void speak(Context c, Item item) {
        if (item == null) return;
        final String phrase = "Mensaje de " + item.sender + ". " + item.text;
        final Context app = c.getApplicationContext();
        if (tts == null) {
            pendingSpeak = phrase;
            try {
                tts = new TextToSpeech(app, new TextToSpeech.OnInitListener() {
                    public void onInit(int status) {
                        if (status == TextToSpeech.SUCCESS && tts != null) {
                            try {
                                Locale co = new Locale("es", "CO");
                                if (tts.isLanguageAvailable(co) >= TextToSpeech.LANG_AVAILABLE) tts.setLanguage(co);
                                else tts.setLanguage(new Locale("es"));
                            } catch (Throwable ignored) { }
                            ttsReady = true;
                            if (pendingSpeak != null) {
                                String p = pendingSpeak;
                                pendingSpeak = null;
                                doSpeak(p);
                            }
                        }
                    }
                });
            } catch (Throwable ignored) { tts = null; }
        } else if (ttsReady) {
            doSpeak(phrase);
        } else {
            pendingSpeak = phrase;
        }
    }

    @SuppressWarnings("deprecation")
    private static void doSpeak(String phrase) {
        if (tts == null) return;
        try {
            HashMap<String, String> p = new HashMap<String, String>();
            p.put(TextToSpeech.Engine.KEY_PARAM_STREAM, String.valueOf(AudioManager.STREAM_MUSIC));
            tts.speak(phrase, TextToSpeech.QUEUE_FLUSH, p);
        } catch (Throwable ignored) { }
    }

    static void shutdownTts() {
        try { if (tts != null) tts.shutdown(); } catch (Throwable ignored) { }
        tts = null;
        ttsReady = false;
        pendingSpeak = null;
    }

    private static void notifyInbox() {
        MAIN.post(new Runnable() {
            public void run() {
                Listener l = listener;
                if (l != null) l.onInboxChanged();
            }
        });
    }

    private static GradientDrawable pill(int fill, int stroke, float radPx, int swPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(radPx);
        if (swPx > 0) gd.setStroke(swPx, stroke);
        return gd;
    }

    /** Construye la vista scrollable de la pestana Mensajes dentro del panel Cristal. */
    static View buildInboxView(final Context c, float s, boolean moto, boolean light, final Runnable onOpenNotifAccess) {
        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(true);
        sv.setFillViewport(true);

        LinearLayout list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(6 * s);
        list.setPadding(0, pad, pad, pad);
        sv.addView(list, new ScrollView.LayoutParams(-1, -2));

        List<Item> items = snapshot();
        int textCol = light ? 0xFF0F172A : 0xFFFFFFFF;
        int subCol = light ? 0xFF475569 : 0xFFCBD5E1;
        int cardBg = light ? 0x1A0F172A : 0x1AFFFFFF;
        int cardBd = light ? 0x2E0F172A : 0x33FFFFFF;
        float k = moto ? 1.32f : 1.0f;

        if (items.isEmpty()) {
            TextView empty = new TextView(c);
            empty.setText(I18n.t("Sin mensajes recientes.\nLos mensajes de WhatsApp aparecerán aquí."));
            empty.setTextColor(subCol);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f * s * k);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(Math.round(12 * s), Math.round(28 * s), Math.round(12 * s), Math.round(16 * s));
            list.addView(empty, new LinearLayout.LayoutParams(-1, -2));

            if (!MediaListener.connected && onOpenNotifAccess != null) {
                TextView perm = new TextView(c);
                perm.setText(I18n.t("Activar acceso a notificaciones"));
                perm.setTextColor(Color.WHITE);
                perm.setTypeface(Typeface.DEFAULT_BOLD);
                perm.setTextSize(TypedValue.COMPLEX_UNIT_PX, 14f * s * k);
                perm.setGravity(Gravity.CENTER);
                perm.setBackground(pill(0xFF16A34A, 0xFF4ADE80, 14 * s, Math.max(1, Math.round(1.5f * s))));
                perm.setPadding(Math.round(16 * s), Math.round(12 * s), Math.round(16 * s), Math.round(12 * s));
                perm.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { onOpenNotifAccess.run(); } });
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
                plp.gravity = Gravity.CENTER_HORIZONTAL;
                list.addView(perm, plp);
            }
            return sv;
        }

        for (int i = 0; i < items.size(); i++) {
            final Item it = items.get(i);
            LinearLayout card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            int bg = it.unread ? (light ? 0x2622C55E : 0x2422C55E) : cardBg;
            int bd = it.unread ? 0xBB4ADE80 : cardBd;
            card.setBackground(pill(bg, bd, 18 * s, Math.max(1, Math.round(1.5f * s))));
            int cp = Math.round((moto ? 14 : 11) * s);
            card.setPadding(cp, cp, cp, cp);

            // Cabecera: remitente + hora
            LinearLayout hd = new LinearLayout(c);
            hd.setOrientation(LinearLayout.HORIZONTAL);
            hd.setGravity(Gravity.CENTER_VERTICAL);

            TextView snd = new TextView(c);
            snd.setText(it.sender);
            snd.setTextColor(textCol);
            snd.setTypeface(Typeface.DEFAULT_BOLD);
            snd.setTextSize(TypedValue.COMPLEX_UNIT_PX, (moto ? 22f : 15f) * s);
            snd.setSingleLine(true);
            snd.setEllipsize(TextUtils.TruncateAt.END);
            hd.addView(snd, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView tm = new TextView(c);
            tm.setText(it.timeStr);
            tm.setTextColor(subCol);
            tm.setTextSize(TypedValue.COMPLEX_UNIT_PX, (moto ? 14f : 11.5f) * s);
            tm.setPadding(Math.round(8 * s), 0, 0, 0);
            hd.addView(tm, new LinearLayout.LayoutParams(-2, -2));
            card.addView(hd, new LinearLayout.LayoutParams(-1, -2));

            // Texto del mensaje
            TextView msg = new TextView(c);
            msg.setText(it.text);
            msg.setTextColor(textCol);
            msg.setTextSize(TypedValue.COMPLEX_UNIT_PX, (moto ? 20f : 14f) * s);
            msg.setMaxLines(3);
            msg.setEllipsize(TextUtils.TruncateAt.END);
            msg.setPadding(0, Math.round(5 * s), 0, Math.round(8 * s));
            card.addView(msg, new LinearLayout.LayoutParams(-1, -2));

            if (it.repliedText != null && it.repliedText.length() > 0) {
                TextView rep = new TextView(c);
                rep.setText("✓ " + it.repliedText);
                rep.setTextColor(0xFF4ADE80);
                rep.setTypeface(Typeface.DEFAULT_BOLD);
                rep.setTextSize(TypedValue.COMPLEX_UNIT_PX, (moto ? 14f : 11.5f) * s);
                rep.setPadding(0, 0, 0, Math.round(6 * s));
                card.addView(rep, new LinearLayout.LayoutParams(-1, -2));
            }

            // Botones: Escuchar + Respuestas rapidas
            LinearLayout acts = new LinearLayout(c);
            acts.setOrientation(LinearLayout.HORIZONTAL);
            acts.setGravity(Gravity.CENTER_VERTICAL);

            TextView bSpeak = chipBtn(c, "Escuchar", 0x3D38BDF8, 0x887DD3FC, textCol, s, moto);
            bSpeak.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { speak(c, it); } });
            acts.addView(bSpeak, new LinearLayout.LayoutParams(-2, -2));

            if (it.replyIntent != null && it.remoteInput != null) {
                TextView bR1 = chipBtn(c, QUICK_LABELS[0], 0x3D22C55E, 0x884ADE80, textCol, s, moto);
                bR1.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { sendQuickReply(c, it, QUICK_REPLIES[0]); }
                });
                LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(-2, -2);
                r1lp.leftMargin = Math.round(6 * s);
                acts.addView(bR1, r1lp);
            }
            card.addView(acts, new LinearLayout.LayoutParams(-1, -2));

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.bottomMargin = Math.round(10 * s);
            list.addView(card, clp);
        }
        return sv;
    }

    private static TextView chipBtn(Context c, String label, int bg, int bd, int tc, float s, boolean moto) {
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextColor(tc);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, (moto ? 15f : 12f) * s);
        tv.setBackground(pill(bg, bd, 12 * s, Math.max(1, Math.round(1.2f * s))));
        int ph = Math.round((moto ? 12 : 9) * s), pv = Math.round((moto ? 8 : 6) * s);
        tv.setPadding(ph, pv, ph, pv);
        return tv;
    }

    /** Banner flotante estilo Android Auto arriba al centro. */
    static final class BannerView extends FrameLayout {
        private final LinearLayout card;
        private final TextView senderTv, appTv, textTv, sentTv;
        private final LinearLayout repliesRow;
        private final View btnReply;
        private final Handler h = new Handler(Looper.getMainLooper());
        private Item current;
        private boolean replying;

        private final Runnable autoHide = new Runnable() {
            public void run() { hide(); }
        };

        BannerView(final Context c, float s, boolean moto) {
            super(c);
            setVisibility(GONE);
            setClickable(false);

            card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setClickable(true);
            card.setBackground(pill(0xEC101620, 0x55FFFFFF, (moto ? 26 : 20) * s, Math.max(2, Math.round(2 * s))));
            int p = Math.round((moto ? 18 : 14) * s);
            card.setPadding(p, p, p, p);

            LinearLayout top = new LinearLayout(c);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout body = new LinearLayout(c);
            body.setOrientation(LinearLayout.VERTICAL);

            LinearLayout head = new LinearLayout(c);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);

            senderTv = new TextView(c);
            senderTv.setTextColor(Color.WHITE);
            senderTv.setTypeface(Typeface.DEFAULT_BOLD);
            senderTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, (moto ? 24f : 18f) * s);
            senderTv.setSingleLine(true);
            senderTv.setEllipsize(TextUtils.TruncateAt.END);
            head.addView(senderTv, new LinearLayout.LayoutParams(0, -2, 1f));

            appTv = new TextView(c);
            appTv.setTextColor(0xFF4ADE80);
            appTv.setTypeface(Typeface.DEFAULT_BOLD);
            appTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, (moto ? 14f : 11.5f) * s);
            appTv.setPadding(Math.round(8 * s), 0, 0, 0);
            head.addView(appTv, new LinearLayout.LayoutParams(-2, -2));
            body.addView(head, new LinearLayout.LayoutParams(-1, -2));

            textTv = new TextView(c);
            textTv.setTextColor(0xFFF8FAFC);
            textTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, (moto ? 22f : 16f) * s);
            textTv.setMaxLines(2);
            textTv.setEllipsize(TextUtils.TruncateAt.END);
            textTv.setPadding(0, Math.round(4 * s), 0, 0);
            body.addView(textTv, new LinearLayout.LayoutParams(-1, -2));

            top.addView(body, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView bSpeak = chipBtn(c, "Escuchar", 0x4438BDF8, 0x997DD3FC, Color.WHITE, s, moto);
            bSpeak.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (current != null) speak(c, current);
                    reschedule(9000);
                }
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
            slp.leftMargin = Math.round(10 * s);
            top.addView(bSpeak, slp);

            TextView bReply = chipBtn(c, "Responder", 0x4422C55E, 0x994ADE80, Color.WHITE, s, moto);
            bReply.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    replying = !replying;
                    repliesRow.setVisibility(replying ? VISIBLE : GONE);
                    sentTv.setVisibility(GONE);
                    if (replying) h.removeCallbacks(autoHide);
                    else reschedule(6000);
                }
            });
            btnReply = bReply;
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, -2);
            rlp.leftMargin = Math.round(8 * s);
            top.addView(bReply, rlp);

            TextView bClose = chipBtn(c, "✕", 0x28FFFFFF, 0x55FFFFFF, Color.WHITE, s, moto);
            bClose.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { hide(); } });
            LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(-2, -2);
            xlp.leftMargin = Math.round(8 * s);
            top.addView(bClose, xlp);

            card.addView(top, new LinearLayout.LayoutParams(-1, -2));

            repliesRow = new LinearLayout(c);
            repliesRow.setOrientation(LinearLayout.HORIZONTAL);
            repliesRow.setVisibility(GONE);
            repliesRow.setPadding(0, Math.round(10 * s), 0, 0);
            for (int i = 0; i < QUICK_REPLIES.length; i++) {
                final String full = QUICK_REPLIES[i];
                TextView ch = chipBtn(c, QUICK_LABELS[i], 0x26FFFFFF, 0x55FFFFFF, Color.WHITE, s, moto);
                ch.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        boolean ok = sendQuickReply(c, current, full);
                        replying = false;
                        repliesRow.setVisibility(GONE);
                        sentTv.setText(ok ? ("✓ Enviado: " + full) : "No se pudo responder directo");
                        sentTv.setVisibility(VISIBLE);
                        reschedule(2200);
                    }
                });
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
                if (i > 0) clp.leftMargin = Math.round(8 * s);
                repliesRow.addView(ch, clp);
            }
            card.addView(repliesRow, new LinearLayout.LayoutParams(-1, -2));

            sentTv = new TextView(c);
            sentTv.setTextColor(0xFF4ADE80);
            sentTv.setTypeface(Typeface.DEFAULT_BOLD);
            sentTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, (moto ? 16f : 13f) * s);
            sentTv.setPadding(0, Math.round(8 * s), 0, 0);
            sentTv.setVisibility(GONE);
            card.addView(sentTv, new LinearLayout.LayoutParams(-1, -2));

            LayoutParams lp = new LayoutParams(Math.round((moto ? 640 : 540) * s), -2);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.topMargin = Math.round((moto ? 16 : 52) * s);
            addView(card, lp);
        }

        void show(Item item, boolean autoRead) {
            current = item;
            replying = false;
            senderTv.setText(item.sender);
            appTv.setText(item.appName + " · " + item.timeStr);
            textTv.setText(item.text);
            btnReply.setVisibility((item.replyIntent != null && item.remoteInput != null) ? VISIBLE : GONE);
            repliesRow.setVisibility(GONE);
            sentTv.setVisibility(GONE);
            setVisibility(VISIBLE);
            bringToFront();
            card.animate().cancel();
            card.setAlpha(0f);
            card.setTranslationY(-40f);
            card.animate().alpha(1f).translationY(0f).setDuration(260).start();
            reschedule(8500);
            if (autoRead) speak(getContext(), item);
        }

        void hide() {
            h.removeCallbacks(autoHide);
            replying = false;
            if (getVisibility() != VISIBLE) return;
            card.animate().cancel();
            card.animate().alpha(0f).translationY(-30f).setDuration(200).withEndAction(new Runnable() {
                public void run() { setVisibility(GONE); }
            }).start();
        }

        private void reschedule(long ms) {
            h.removeCallbacks(autoHide);
            h.postDelayed(autoHide, ms);
        }

        @Override protected void onDetachedFromWindow() {
            h.removeCallbacks(autoHide);
            super.onDetachedFromWindow();
        }
    }
}
