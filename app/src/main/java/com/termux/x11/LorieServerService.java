package com.termux.x11;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Runs the native X server in an isolated app process, separate from the UI. */
public final class LorieServerService extends Service {
    public static final String EXTRA_TMP_DIR = "droidian.lorie.tmp";
    public static final String EXTRA_XKB_ROOT = "droidian.lorie.xkb";
    public static final String ACTION_STOP = "it.droidian.desktop.action.STOP_LORIE";
    private static final String CHANNEL = "droidian-lorie";
    private static final int NOTIFICATION_ID = 43;
    private String tmpDirForDiagnostics;

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "Desktop grafico Debian", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        startForeground(NOTIFICATION_ID, builder
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle("Droidian Desktop")
                .setContentText("Server grafico Debian attivo")
                .setOngoing(true)
                .build());
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        try {
            String tmp = intent == null ? null : intent.getStringExtra(EXTRA_TMP_DIR);
            String xkb = intent == null ? null : intent.getStringExtra(EXTRA_XKB_ROOT);
            tmpDirForDiagnostics = tmp;
            clearStartError(tmp);
            LorieServerStarter.start(this, tmp, xkb);
        } catch (Throwable error) {
            Log.e("DroidianLorie", "Unable to start embedded X server", error);
            writeStartError(tmpDirForDiagnostics, error);
            getSharedPreferences("droidian-lorie", MODE_PRIVATE).edit()
                    .putString("last_error", error.toString()).apply();
            stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    private static File startErrorFile(String tmpDir) {
        if (tmpDir == null || tmpDir.trim().isEmpty()) return null;
        return new File(tmpDir, ".droidian-lorie-error");
    }

    private static void clearStartError(String tmpDir) {
        File errorFile = startErrorFile(tmpDir);
        if (errorFile != null && errorFile.exists() && !errorFile.delete())
            Log.w("DroidianLorie", "Could not remove stale X11 startup error file");
    }

    private static void writeStartError(String tmpDir, Throwable error) {
        File errorFile = startErrorFile(tmpDir);
        if (errorFile == null) return;
        try {
            File parent = errorFile.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs())
                throw new IllegalStateException("Cannot create Lorie diagnostic directory " + parent);
            try (FileOutputStream output = new FileOutputStream(errorFile, false)) {
                output.write(String.valueOf(error).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception writeError) {
            Log.e("DroidianLorie", "Could not write X11 startup diagnostic", writeError);
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        stopForeground(true);
        super.onDestroy();
        // Lorie's upstream native server owns a process-lifetime X thread and exits
        // the process when dix_main returns. This process is intentionally isolated.
        Process.killProcess(Process.myPid());
    }
}
