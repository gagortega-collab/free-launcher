package com.stradaos.launcher;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;

/**
 * Instalador OTA nativo usando android.content.pm.PackageInstaller.Session (Android 5.0+ / API 21+).
 * Evita los bloqueos silenciosos de ACTION_VIEW / content:// en capas como Lenovo ZUI (Android 9) y Android 14/15.
 */
public final class ApkInstaller {

    static final String ACTION_RESULT = "com.stradaos.launcher.APK_INSTALL_RESULT";

    private ApkInstaller() { }

    static void install(final Context c, final File apk, final String label) {
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                PackageInstaller.Session session = null;
                try {
                    PackageInstaller pi = app.getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    params.setAppPackageName(app.getPackageName());
                    params.setSize(apk.length());

                    int sessionId = pi.createSession(params);
                    session = pi.openSession(sessionId);

                    OutputStream out = session.openWrite("free-launcher.apk", 0, apk.length());
                    FileInputStream in = new FileInputStream(apk);
                    try {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        session.fsync(out);
                    } finally {
                        try { in.close(); } catch (Throwable ignored) { }
                        try { out.close(); } catch (Throwable ignored) { }
                    }

                    Intent cb = new Intent(app, Receiver.class);
                    cb.setAction(ACTION_RESULT);
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
                    PendingIntent piCb = PendingIntent.getBroadcast(app, sessionId, cb, flags);
                    session.commit(piCb.getIntentSender());
                    session.close();
                    session = null;
                } catch (final Throwable e) {
                    if (session != null) {
                        try { session.abandon(); } catch (Throwable ignored) { }
                    }
                    Guard.log("OTA install error: " + e);
                    toastMain(app, "No se pudo iniciar la instalación de " + label + ": " + e.getMessage());
                }
            }
        }, "ApkInstaller").start();
    }

    public static final class Receiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        context.startActivity(confirm);
                    } catch (Throwable e) {
                        Guard.log("OTA confirm error: " + e);
                        toastMain(context, "No se pudo abrir la confirmación del instalador");
                    }
                }
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                toastMain(context, "Free Launcher actualizado");
            } else if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                Guard.log("OTA fallo (" + status + "): " + msg);
                toastMain(context, "Error al instalar actualización" + (msg != null ? ": " + msg : ""));
            }
        }
    }

    private static void toastMain(final Context c, final String text) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                try { Toast.makeText(c.getApplicationContext(), text, Toast.LENGTH_LONG).show(); }
                catch (Throwable ignored) { }
            }
        });
    }
}
