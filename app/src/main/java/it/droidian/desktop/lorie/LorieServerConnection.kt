package it.droidian.desktop.lorie

import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import android.view.Surface
import com.termux.x11.ICmdEntryInterface

/**
 * Owns the Android-side half of the Lorie Binder/FD protocol.
 *
 * All public methods must be called on the same (normally main) thread. The X server
 * lifetime is deliberately not tied to this object's lifetime: detach() drops the
 * UI connection without stopping Debian or the server. The native FD callbacks take
 * ownership of every detached descriptor and must close it when the native endpoint
 * is no longer using it.
 */
class LorieServerConnection(private val callbacks: Callbacks) {
    interface Callbacks {
        /** Takes ownership of fd; it must eventually close it. */
        fun onXConnection(fd: Int)

        /** Takes ownership of fd; it must eventually close it. */
        fun onLogcatOutput(fd: Int)

        /** Called when the Binder dies or a remote transaction fails. */
        fun onServerDisconnected()

        fun currentMainSurface(): Surface?
        fun currentCursorSurface(): Surface?
    }

    private var remote: ICmdEntryInterface? = null
    private var binder: IBinder? = null
    private var deathRecipient: IBinder.DeathRecipient? = null

    val isConnected: Boolean
        get() = remote != null && binder?.isBinderAlive == true

    /** Attach to a server Binder delivered by the in-app launcher. */
    fun attach(serverBinder: IBinder): Boolean {
        detach(notify = false)
        val service = ICmdEntryInterface.Stub.asInterface(serverBinder) ?: return false
        val death = IBinder.DeathRecipient { handleDisconnect(serverBinder) }
        try {
            serverBinder.linkToDeath(death, 0)
            binder = serverBinder
            deathRecipient = death
            remote = service

            service.getLogcatOutput()?.let { descriptor ->
                descriptor.use { callbacks.onLogcatOutput(it.detachFd()) }
            }
            val xConnection = service.getXConnection() ?: run {
                detach(notify = false)
                return false
            }
            xConnection.use { callbacks.onXConnection(it.detachFd()) }
            publishSurfaces(service)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Unable to attach to the Lorie server", e)
            handleDisconnect(serverBinder)
            return false
        }
    }

    /** Re-send both surfaces after resize, view recreation, or server reconnection. */
    fun publishSurfaces() {
        val service = remote ?: return
        try {
            publishSurfaces(service)
        } catch (e: RemoteException) {
            Log.w(TAG, "Surface hand-off failed; dropping the stale Binder", e)
            handleDisconnect(binder)
        }
    }

    private fun publishSurfaces(service: ICmdEntryInterface) {
        service.windowChanged(callbacks.currentMainSurface())
        service.cursorWindowChanged(callbacks.currentCursorSurface())
    }

    /** Detach the display client. This intentionally does not stop the X server. */
    fun detach() = detach(notify = false)

    private fun detach(notify: Boolean) {
        val oldBinder = binder
        val oldDeath = deathRecipient
        remote = null
        binder = null
        deathRecipient = null
        if (oldBinder != null && oldDeath != null) {
            try {
                oldBinder.unlinkToDeath(oldDeath, 0)
            } catch (_: NoSuchElementException) {
                // Binder already died.
            }
        }
        if (notify) callbacks.onServerDisconnected()
    }

    private fun handleDisconnect(deadBinder: IBinder?) {
        if (deadBinder != null && binder !== deadBinder) return
        detach(notify = true)
    }

    companion object {
        private const val TAG = "LorieServerConnection"
    }
}
