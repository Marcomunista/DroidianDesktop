package it.droidian.desktop.lorie;

import android.os.ParcelFileDescriptor;
import android.view.Surface;

/** App-internal control channel implemented by the embedded X-server launcher. */
interface ILorieServer {
    ParcelFileDescriptor getXConnection();
    ParcelFileDescriptor getLogcatOutput();
    void reportFatalError(String message);
    void windowChanged(in Surface surface);
    void cursorWindowChanged(in Surface surface);
}
