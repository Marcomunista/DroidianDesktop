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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxSize().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator()
                        Text("Droidian Desktop", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 24.dp))
                        Text(status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                    }
                }
            }
        }
        lifecycleScope.launch {
            var activeSession: ProotSession? = null
            try {
                val root = File(filesDir, "debian-rootfs")
                var validation = withContext(Dispatchers.IO) { RootfsValidator.validate(root) }
                if (!validation.valid) {
                    status = "Preparazione iniziale di Debian ARM64…"
                    withContext(Dispatchers.IO) { provisionRootfs(root) }
                    validation = withContext(Dispatchers.IO) { RootfsValidator.validate(root) }
                    check(validation.valid) { validation.message }
                }

                status = "Avvio della sessione Linux…"
                val current = ProotSession(this@BootActivity)
                activeSession = current
                retainedSession = current
                val service = Intent(this@BootActivity, LinuxSessionService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(service) else startService(service)
                current.start()

                val desktop = DesktopEnvironment.DEFAULT
                status = "Preparazione del profilo ${desktop.displayName}…"
                current.prepareDesktop(desktop)
                val (tmpDir, xkbRoot) = current.lorieServerPaths()
                val startupToken = LorieServerReadiness.newStartupToken()
                val xServer = Intent().setClassName(packageName, "com.termux.x11.LorieServerService")
                    .putExtra(com.termux.x11.LorieServerService.EXTRA_TMP_DIR, tmpDir)
                    .putExtra(com.termux.x11.LorieServerService.EXTRA_XKB_ROOT, xkbRoot)
                    .putExtra(com.termux.x11.LorieServerService.EXTRA_STARTUP_TOKEN, startupToken)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(xServer) else startService(xServer)

                status = "Attesa del server grafico X11…"
                LorieServerReadiness.await(current, tmpDir, startupToken)

                // Connect the Android display client only after the actual X11 socket exists.
                startActivity(Intent().setClassName(packageName, "com.termux.x11.MainActivity"))
                delay(300)
                status = "Avvio di ${desktop.displayName}…"
                current.startDesktopSession(desktop)
                finish()
            } catch (error: Exception) {
                status = "Avvio non riuscito: ${error.message ?: error.javaClass.simpleName}"
                activeSession?.stop()
                stopService(Intent(this@BootActivity, LinuxSessionService::class.java))
                stopService(Intent().setClassName(packageName, "com.termux.x11.LorieServerService"))
            }
        }
    }

    private fun provisionRootfs(destination: File) {
        val rootDir = File(filesDir, "rootfs").apply { mkdirs() }
        val archive = File(rootDir, "debian-bookworm-arm64.tar.xz")
        if (!archive.isFile || digest(archive) != ROOTFS_SHA256) {
            val partial = File(rootDir, "debian-bookworm-arm64.tar.xz.part")
            val connection = (URL(ROOTFS_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 180_000
                instanceFollowRedirects = true
                requestMethod = "GET"
            }
            try {
                check(connection.responseCode in 200..299) { "Download Debian: HTTP ${connection.responseCode}" }
                connection.inputStream.buffered().use { input ->
                    partial.outputStream().buffered().use { output -> input.copyTo(output) }
                }
            } finally {
                connection.disconnect()
            }
            check(digest(partial) == ROOTFS_SHA256) { "Verifica SHA-256 del rootfs fallita." }
            if (archive.exists()) archive.delete()
            check(partial.renameTo(archive)) { "Impossibile salvare il rootfs Debian." }
        }
        RootfsExtractor.extract(archive, destination, stripComponents = 1)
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

        private const val ROOTFS_URL = "https://github.com/termux/proot-distro/releases/download/v4.7.0/debian-bookworm-aarch64-pd-v4.7.0.tar.xz"
        private const val ROOTFS_SHA256 = "4baa32280cc70b67e2c650777c1d974349f0cdf23afaabc305ad3bc6182b8df8"
    }
}
