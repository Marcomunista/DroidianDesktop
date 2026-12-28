package it.droidian.desktop

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Single-purpose launcher: provision Debian once, then enter the native X11 desktop.
 * There is deliberately no installer dashboard or manual rootfs workflow.
 */
class BootActivity : ComponentActivity() {
    private var status by mutableStateOf("Controllo dell'installazione Debian…")
    private var progress by mutableStateOf(0f)
    private var progressIndeterminate by mutableStateOf(true)
    private var showProvisioningDetails by mutableStateOf(false)
    private var showLogs by mutableStateOf(true)
    private var canRetry by mutableStateOf(false)
    private val logLines = mutableStateListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = File(filesDir, "debian-trixie-rootfs")
        val desktopAlreadyReady = isDesktopProfileReady(root, DesktopEnvironment.DEFAULT)
        showProvisioningDetails = !desktopAlreadyReady
        if (desktopAlreadyReady) {
            status = "Debian verificata. Avvio diretto della sessione…"
            progress = 1f
            progressIndeterminate = false
        } else {
            appendLogLine("Prima configurazione: controllo dell'immagine Debian 13 Trixie ARM64.")
            appendLogLine("I log di download, verifica, estrazione e installazione desktop appariranno qui.")
        }

        setContent {
            val logScroll = rememberScrollState()
            LaunchedEffect(logLines.size) { logScroll.animateScrollTo(logScroll.maxValue) }
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.Start
                    ) {
                        Text("Droidian Desktop", style = MaterialTheme.typography.headlineMedium)
                        Text(status, style = MaterialTheme.typography.bodyMedium)
                        if (showProvisioningDetails) {
                            if (canRetry) {
                                Text(
                                    "Procedura interrotta. Consulta il log e riprova.",
                                    color = MaterialTheme.colorScheme.error
                                )
                            } else if (progressIndeterminate) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(
                                    progress = progress.coerceIn(0f, 1f),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    "${(progress.coerceIn(0f, 1f) * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Log installazione", style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { showLogs = !showLogs }) {
                                    Text(if (showLogs) "Nascondi" else "Mostra")
                                }
                            }
                            if (showLogs) {
                                Card(Modifier.fillMaxWidth().weight(1f, fill = true)) {
                                    Column(
                                        Modifier.fillMaxSize().verticalScroll(logScroll).padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        logLines.forEach { line ->
                                            Text(
                                                line,
                                                fontFamily = FontFamily.Monospace,
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                        }
                        if (canRetry) {
                            Button(onClick = { recreate() }, modifier = Modifier.fillMaxWidth()) {
                                Text("Riprova")
                            }
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            var activeSession: ProotSession? = null
            try {
                var validation = withContext(Dispatchers.IO) { RootfsValidator.validate(root) }
                if (!validation.valid) {
                    setProvisioningState(
                        "Preparazione iniziale dell'immagine Debian ARM64…",
                        0f,
                        true,
                        "Rootfs non trovato o non valido: avvio del download."
                    )
                    withContext(Dispatchers.IO) { provisionRootfs(root) }
                    validation = withContext(Dispatchers.IO) { RootfsValidator.validate(root) }
                    check(validation.valid) { validation.message }
                    setProvisioningState(
                        "Immagine Debian estratta e verificata.",
                        1f,
                        false,
                        "Rootfs ARM64 verificato: ${validation.message}"
                    )
                } else if (showProvisioningDetails) {
                    setProvisioningState(
                        "Debian presente. Controllo il profilo desktop…",
                        1f,
                        false,
                        "Archivio rootfs già installato: download ed estrazione saltati."
                    )
                }

                status = "Avvio della sessione Linux…"
                val current = ProotSession(this@BootActivity)
                activeSession = current
                retainedSession = current
                val service = Intent(this@BootActivity, LinuxSessionService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(service) else startService(service)
                current.start()

                val terminalLogJob = launch {
                    var consumed = 0
                    current.output.collect { output ->
                        if (showProvisioningDetails && output.length > consumed) {
                            val fresh = output.substring(consumed)
                            consumed = output.length
                            fresh.lineSequence().map { it.trimEnd() }
                                .filter { it.isNotBlank() }
                                .forEach { appendLog(it.take(500)) }
                        }
                    }
                }
                try {
                    val desktop = DesktopEnvironment.DEFAULT
                    setProvisioningState(
                        "Preparazione del profilo ${desktop.displayName}…",
                        null,
                        true,
                        "Sessione Debian avviata. Verifica/installazione dei pacchetti desktop."
                    )
                    current.prepareDesktop(desktop)
                    val (tmpDir, xkbRoot) = current.lorieServerPaths()
                    val startupToken = LorieServerReadiness.newStartupToken()
                    val xServer = Intent().setClassName(packageName, "com.termux.x11.LorieServerService")
                        .putExtra(com.termux.x11.LorieServerService.EXTRA_TMP_DIR, tmpDir)
                        .putExtra(com.termux.x11.LorieServerService.EXTRA_XKB_ROOT, xkbRoot)
                        .putExtra(com.termux.x11.LorieServerService.EXTRA_STARTUP_TOKEN, startupToken)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(xServer) else startService(xServer)

                    setProvisioningState(
                        "Attesa del server grafico X11…",
                        null,
                        true,
                        "Profilo desktop pronto. Avvio del server grafico Lorie."
                    )
                    LorieServerReadiness.await(current, tmpDir, startupToken)

                    // Connect the Android display client only after the actual X11 socket exists.
                    startActivity(Intent().setClassName(packageName, "com.termux.x11.MainActivity"))
                    delay(300)
                    status = "Avvio di ${desktop.displayName}…"
                    current.startDesktopSession(desktop)
                    finish()
                } finally {
                    terminalLogJob.cancel()
                }
            } catch (error: Exception) {
                status = "Avvio non riuscito: ${error.message ?: error.javaClass.simpleName}"
                showProvisioningDetails = true
                showLogs = true
                progress = 0f
                progressIndeterminate = true
                canRetry = true
                appendLog("ERRORE: ${error.message ?: error.javaClass.simpleName}")
                activeSession?.stop()
                stopService(Intent(this@BootActivity, LinuxSessionService::class.java))
                stopService(Intent().setClassName(packageName, "com.termux.x11.LorieServerService"))
            }
        }
    }

    private fun isDesktopProfileReady(root: File, desktop: DesktopEnvironment): Boolean {
        if (!RootfsValidator.validate(root).valid) return false
        val marker = File(root, desktop.installationMarker.removePrefix("/"))
        val xkb = File(root, "usr/share/X11/xkb")
        if (!marker.isFile || !xkb.isDirectory) return false
        val commands = listOf(desktop.sessionCommand) + desktop.requiredCommands
        return commands.all { command ->
            listOf("usr/bin", "usr/sbin", "bin", "sbin").any { directory ->
                File(root, "$directory/$command").exists()
            }
        }
    }

    private fun setProvisioningState(
        message: String,
        fraction: Float?,
        indeterminate: Boolean,
        logMessage: String? = null
    ) {
        runOnUiThread {
            status = message
            progressIndeterminate = indeterminate
            if (fraction != null) progress = fraction.coerceIn(0f, 1f)
            if (logMessage != null) appendLogLine(logMessage)
        }
    }

    private fun appendLog(message: String) {
        runOnUiThread { appendLogLine(message) }
    }

    private fun appendLogLine(message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logLines.add("$timestamp  $message")
        while (logLines.size > 240) logLines.removeAt(0)
    }

    private fun provisionRootfs(destination: File) {
        val rootDir = File(filesDir, "rootfs").apply { mkdirs() }
        val archive = File(rootDir, "debian-trixie-arm64.tar.xz")
        if (!archive.isFile || digest(archive) != ROOTFS_SHA256) {
            val partial = File(rootDir, "debian-trixie-arm64.tar.xz.part")
            partial.delete()
            setProvisioningState(
                "Download dell'immagine Debian 13 Trixie ARM64…",
                0f,
                false,
                "Download da $ROOTFS_URL"
            )
            val connection = (URL(ROOTFS_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 180_000
                instanceFollowRedirects = true
                requestMethod = "GET"
            }
            try {
                check(connection.responseCode in 200..299) {
                    "Download Debian: HTTP ${connection.responseCode}"
                }
                val totalBytes = connection.contentLengthLong
                var receivedBytes = 0L
                var lastUiUpdate = 0L
                connection.inputStream.buffered().use { input ->
                    partial.outputStream().buffered().use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            receivedBytes += count
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastUiUpdate >= 400L || (totalBytes > 0 && receivedBytes >= totalBytes)) {
                                lastUiUpdate = now
                                val knownLength = totalBytes > 0
                                val fraction = if (knownLength) {
                                    (receivedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                                } else null
                                val receivedMb = receivedBytes / (1024.0 * 1024.0)
                                val totalMb = if (knownLength) totalBytes / (1024.0 * 1024.0) else 0.0
                                val message = if (knownLength) {
                                    "Download Debian: %.1f / %.1f MB".format(Locale.getDefault(), receivedMb, totalMb)
                                } else {
                                    "Download Debian: %.1f MB ricevuti".format(Locale.getDefault(), receivedMb)
                                }
                                setProvisioningState(message, fraction, !knownLength)
                            }
                        }
                    }
                }
                val receivedMb = receivedBytes / (1024.0 * 1024.0)
                appendLog("Download completato: %.1f MB ricevuti.".format(Locale.getDefault(), receivedMb))
            } finally {
                connection.disconnect()
            }

            setProvisioningState(
                "Verifica dell'immagine Debian (SHA-256)…",
                null,
                true,
                "Controllo integrità dell'archivio scaricato."
            )
            check(digest(partial) == ROOTFS_SHA256) { "Verifica SHA-256 del rootfs fallita." }
            if (archive.exists()) archive.delete()
            check(partial.renameTo(archive)) { "Impossibile salvare il rootfs Debian." }
            appendLog("SHA-256 corretto. Archivio Debian verificato.")
        } else {
            setProvisioningState(
                "Archivio Debian già presente. Avvio dell'estrazione…",
                1f,
                false,
                "Archivio già scaricato e SHA-256 verificato: riutilizzo il file locale."
            )
        }

        setProvisioningState(
            "Estrazione dell'immagine Debian…",
            0f,
            false,
            "Estrazione del rootfs Debian 13 Trixie nell'area privata dell'app."
        )
        var lastUiUpdate = 0L
        var lastLoggedEntryBucket = 0
        val extraction = RootfsExtractor.extract(archive, destination, stripComponents = 1) { extractionProgress ->
            val now = SystemClock.elapsedRealtime()
            val bucket = extractionProgress.entriesProcessed / 500
            if (now - lastUiUpdate >= 400L || bucket > lastLoggedEntryBucket) {
                lastUiUpdate = now
                if (bucket > lastLoggedEntryBucket) {
                    lastLoggedEntryBucket = bucket
                    appendLog("${extractionProgress.entriesProcessed} voci estratte…")
                }
                setProvisioningState(
                    "Estrazione Debian: ${extractionProgress.entriesProcessed} voci elaborate",
                    extractionProgress.fraction,
                    false
                )
            }
        }
        setProvisioningState(
            "Verifica del rootfs Debian ARM64…",
            null,
            true,
            "Estrazione completata: ${extraction.files} file, ${extraction.directories} directory, ${extraction.links} link."
        )
        val validation = RootfsValidator.validate(destination)
        check(validation.valid) { validation.message }
        val osRelease = File(destination, "etc/os-release")
        check(osRelease.isFile && osRelease.readText().lineSequence().any { it.trim() == "VERSION_CODENAME=trixie" }) {
            "The extracted rootfs is not Debian 13 Trixie."
        }
        setProvisioningState(
            "Immagine Debian pronta.",
            1f,
            false,
            "Verifica completata: ${validation.message}"
        )
    }

    private fun digest(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                sha.update(buffer, 0, n)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        @Volatile private var retainedSession: ProotSession? = null

        private const val ROOTFS_URL = "https://github.com/termux/proot-distro/releases/download/v4.29.0/debian-trixie-aarch64-pd-v4.29.0.tar.xz"
        private const val ROOTFS_SHA256 = "3834a11cbc6496935760bdc20cca7e2c25724d0cd8f5e4926da8fd5ca1857918"
    }
}
