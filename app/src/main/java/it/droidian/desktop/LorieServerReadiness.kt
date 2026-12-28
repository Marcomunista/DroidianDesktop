package it.droidian.desktop

import android.os.SystemClock
import kotlinx.coroutines.delay
import java.io.File

/**
 * Waits for both the current Lorie service-start acknowledgement and the real X11 socket.
 * The unique token prevents stale files from a previous service/process from looking ready.
 */
object LorieServerReadiness {
    fun newStartupToken(): String = java.util.UUID.randomUUID().toString().replace("-", "")

    suspend fun await(
        session: ProotSession,
        tmpDir: String,
        startupToken: String,
        timeoutMillis: Long = 45_000L,
    ) {
        require(timeoutMillis > 0) { "Il timeout X11 deve essere positivo." }
        require(startupToken.matches(Regex("[a-f0-9]{32}"))) { "Token di avvio Lorie non valido." }

        val tmp = File(tmpDir)
        val socket = File(tmp, ".X11-unix/X0")
        val startedFile = File(tmp, ".droidian-lorie-started-$startupToken")
        val errorFile = File(tmp, ".droidian-lorie-error-$startupToken")
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis

        while (SystemClock.elapsedRealtime() < deadline) {
            if (errorFile.isFile) {
                val detail = runCatching { errorFile.readText().trim() }
                    .getOrDefault("errore non leggibile")
                throw IllegalStateException("Avvio del server X11 Lorie non riuscito: $detail")
            }
            if (startedFile.isFile && socket.exists()) return
            check(session.running.value) {
                "La sessione Debian è terminata prima che Lorie creasse il socket X11."
            }
            delay(250)
        }

        throw IllegalStateException(
            "Timeout: Lorie non ha confermato l'avvio e creato il socket X11 in ${timeoutMillis / 1000} secondi."
        )
    }
}
