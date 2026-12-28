package it.droidian.desktop

import android.os.SystemClock
import kotlinx.coroutines.delay
import java.io.File

/**
 * Waits for the real X11 Unix socket rather than sleeping for an assumed startup time.
 * Lorie runs in :lorie, so startup failures are reported through a file in its shared
 * app-private TMPDIR instead of relying on cross-process SharedPreferences.
 */
object LorieServerReadiness {
    suspend fun await(
        session: ProotSession,
        tmpDir: String,
        timeoutMillis: Long = 45_000L,
    ) {
        require(timeoutMillis > 0) { "Il timeout X11 deve essere positivo." }
        val tmp = File(tmpDir)
        val socket = File(tmp, ".X11-unix/X0")
        val errorFile = File(tmp, ".droidian-lorie-error")
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis

        while (SystemClock.elapsedRealtime() < deadline) {
            if (errorFile.isFile) {
                val detail = runCatching { errorFile.readText().trim() }
                    .getOrDefault("errore non leggibile")
                throw IllegalStateException("Avvio del server X11 Lorie non riuscito: $detail")
            }
            if (socket.exists()) return
            check(session.running.value) {
                "La sessione Debian è terminata prima che Lorie creasse il socket X11."
            }
            delay(250)
        }

        throw IllegalStateException(
            "Timeout: Lorie non ha creato il socket X11 in ${timeoutMillis / 1000} secondi."
        )
    }
}
