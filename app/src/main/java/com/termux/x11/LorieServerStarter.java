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

        System.loadLibrary("pty");
        System.loadLibrary("Xlorie");
        if (!setServerEnvironment(tmp.getAbsolutePath(), xkb.getAbsolutePath()))
            throw new IllegalStateException("Cannot configure the native X server environment.");

        CmdEntryPoint.ctx = context.getApplicationContext();
        server = new CmdEntryPoint(new String[0]);
    }
}
