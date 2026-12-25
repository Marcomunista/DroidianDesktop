package com.termux.x11;

import android.os.ParcelFileDescriptor;
import android.view.Surface;

/**
 * Binder contract kept byte-for-byte compatible in descriptor and transaction order
 * with the pinned Termux:X11 Lorie server protocol.
 */
interface ICmdEntryInterface {
    ParcelFileDescriptor getXConnection();
    ParcelFileDescriptor getLogcatOutput();
    void reportFatalError(String message);
    void windowChanged(in Surface surface);
    void cursorWindowChanged(in Surface surface);
    boolean isProbing();
    void probeDrawn(int pixel);
}
