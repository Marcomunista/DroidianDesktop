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
    public static final String EXTRA_STARTUP_TOKEN = "droidian.lorie.startup_token";
    public static final String ACTION_STOP = "it.droidian.desktop.action.STOP_LORIE";
    private static final String CHANNEL = "droidian-lorie";
    private static final int NOTIFICATION_ID = 43;
    private String tmpDirForDiagnostics;
    private String startupTokenForDiagnostics;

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
            String token = intent == null ? null : intent.getStringExtra(EXTRA_STARTUP_TOKEN);
            if (token == null || !token.matches("[a-f0-9]{32}"))
                throw new IllegalArgumentException("Invalid Lorie startup token.");
            tmpDirForDiagnostics = tmp;
            startupTokenForDiagnostics = token;
            clearStartupState(tmp, token);
            LorieServerStarter.start(this, tmp, xkb);
            // This per-attempt acknowledgement prevents old socket/error files from
            // being mistaken for the result of the current service start request.
            writeStartupState(tmp, ".droidian-lorie-started-", token, "");
        } catch (Throwable error) {
            Log.e("DroidianLorie", "Unable to start embedded X server", error);
            writeStartError(tmpDirForDiagnostics, startupTokenForDiagnostics, error);
            getSharedPreferences("droidian-lorie", MODE_PRIVATE).edit()
                    .putString("last_error", error.toString()).apply();
            stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    private static File startupStateFile(String tmpDir, String prefix, String token) {
        if (tmpDir == null || tmpDir.trim().isEmpty() || token == null) return null;
        return new File(tmpDir, prefix + token);
    }

    private static void clearStartupState(String tmpDir, String token) {
        deleteIfPresent(startupStateFile(tmpDir, ".droidian-lorie-started-", token));
        deleteIfPresent(startupStateFile(tmpDir, ".droidian-lorie-error-", token));
    }

    private static void deleteIfPresent(File file) {
        if (file != null && file.exists() && !file.delete())
            throw new IllegalStateException("Cannot clear Lorie startup state: " + file);
    }

    private static void writeStartupState(String tmpDir, String prefix, String token, String value) {
        File stateFile = startupStateFile(tmpDir, prefix, token);
        if (stateFile == null) throw new IllegalArgumentException("Missing Lorie startup TMPDIR.");
        try {
            File parent = stateFile.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs())
                throw new IllegalStateException("Cannot create Lorie diagnostic directory " + parent);
            try (FileOutputStream output = new FileOutputStream(stateFile, false)) {
                output.write(value.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception error) {
            throw new IllegalStateException("Cannot write Lorie startup state: " + stateFile, error);
        }
    }

    private static void writeStartError(String tmpDir, String token, Throwable error) {
        try {
            writeStartupState(tmpDir, ".droidian-lorie-error-", token, String.valueOf(error));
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
