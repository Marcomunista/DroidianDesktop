package com.termux.x11;

import android.content.Context;
import java.io.File;

/**
 * Starts the upstream X server directly from the embedded Lorie library.
 * The owning Android service runs in :lorie so the native server's process
 * exit cannot terminate the Droidian UI process.
 */
public final class LorieServerStarter {
    private static CmdEntryPoint server;

    private LorieServerStarter() {}

    private static native boolean setServerEnvironment(String tmpDir, String xkbConfigRoot);

    public static synchronized void start(Context context, String tmpDir, String xkbConfigRoot) {
        if (server != null)
            return;

        if (tmpDir == null || xkbConfigRoot == null)
            throw new IllegalArgumentException("Lorie requires TMPDIR and XKB_CONFIG_ROOT.");
        File tmp = new File(tmpDir);
        File xkb = new File(xkbConfigRoot);
        if (!tmp.isDirectory() && !tmp.mkdirs())
            throw new IllegalStateException("Cannot create X11 temporary directory: " + tmp);
        if (!xkb.isDirectory())
            throw new IllegalStateException("Debian XKB data is missing: " + xkb);

        // A previous Android/Lorie process may have died without cleaning up
        // its Unix socket. This process has no server yet (checked above), so
        // stale endpoint files must not be mistaken for a ready server.
        File socketDir = new File(tmp, ".X11-unix");
        File staleSocket = new File(socketDir, "X0");
        File staleLock = new File(tmp, ".X0-lock");
        if (staleSocket.exists() && !staleSocket.delete())
            throw new IllegalStateException("Cannot remove stale X11 socket: " + staleSocket);
        if (staleLock.exists() && !staleLock.delete())
            throw new IllegalStateException("Cannot remove stale X11 lock: " + staleLock);

        System.loadLibrary("pty");
        System.loadLibrary("Xlorie");
        if (!setServerEnvironment(tmp.getAbsolutePath(), xkb.getAbsolutePath()))
            throw new IllegalStateException("Cannot configure the native X server environment.");

        CmdEntryPoint.ctx = context.getApplicationContext();
        server = new CmdEntryPoint(new String[0]);
    }
}
