package it.droidian.desktop

import android.net.Uri
import android.os.Bundle
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : ComponentActivity() {
    private var status by mutableStateOf("Pronto. Importa un archivio rootfs Debian ARM64 per iniziare.")
    private var busy by mutableStateOf(false)
    private var importedFile by mutableStateOf<File?>(null)
    private var checksum by mutableStateOf<String?>(null)
    private var extracted by mutableStateOf(false)
    private var showTerminal by mutableStateOf(false)
    private var sharedUri by mutableStateOf<Uri?>(null)
    private lateinit var linuxSession: ProotSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        linuxSession = ProotSession(this)
        importedFile = File(filesDir, "rootfs/debian-rootfs.tar").takeIf { it.isFile }
            ?: File(filesDir, "rootfs/debian-bookworm-arm64.tar.xz").takeIf { it.isFile }
        sharedUri = getSharedPreferences("droidian", MODE_PRIVATE).getString("shared_uri", null)?.let(Uri::parse)
        extracted = false
        setContent {
            MaterialTheme {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) importArchive(uri)
                }
                val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                    if (uri != null) selectSharedFolder(uri)
                }
                Surface(Modifier.fillMaxSize()) {
                    if (showTerminal) {
                        LinuxTerminalPanel(linuxSession, onExit = { showTerminal = false })
                    } else {
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Text("Droidian Desktop", style = MaterialTheme.typography.headlineLarge)
                            Text("Debian ARM64 rootless per Android")
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Ambiente Debian", style = MaterialTheme.typography.titleLarge)
                                    Text(
                                        if (extracted) "Rootfs Debian estratto e verificato"
                                        else if (importedFile?.exists() == true) "Archivio rootfs importato"
                                        else "Nessun rootfs installato"
                                    )
                                    if (importedFile?.exists() == true) {
                                        Text("Archivio: ${importedFile?.name}")
                                        checksum?.let { Text("SHA-256: $it") }
                                    }
                                    Button(enabled = !busy, onClick = { folderPicker.launch(null) }) {
                                        Text(if (sharedUri == null) "Scegli cartella condivisa" else "Cambia cartella condivisa")
                                    }
                                    Text("Cartella Linux: /mnt/shared")
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(enabled = !busy && sharedUri != null, onClick = { syncSharedFromAndroid() }) { Text("Importa file Android") }
                                        OutlinedButton(enabled = !busy && sharedUri != null, onClick = { syncSharedToAndroid() }) { Text("Esporta file Linux") }
                                    }
                                    Button(enabled = !busy, onClick = { downloadAndInstallDebian() }) { Text("Installa Debian Bookworm") }
                                    Button(enabled = !busy, onClick = {
                                        picker.launch(arrayOf("application/x-tar", "application/gzip", "application/x-xz", "application/octet-stream", "*/*"))
                                    }) { Text("Importa archivio Debian") }
                                    Button(enabled = !busy && importedFile?.exists() == true && !extracted, onClick = { extractRootfs() }) {
                                        Text("Estrai rootfs")
                                    }
                                    Button(
                                        enabled = extracted && !busy && File(applicationInfo.nativeLibraryDir, "libproot.so").isFile,
                                        onClick = {
                                            lifecycleScope.launch {
                                                busy = true
                                                try {
                                                    val serviceIntent = Intent(this@MainActivity, LinuxSessionService::class.java)
                                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
                                                    else startService(serviceIntent)
                                                    linuxSession.start()
                                                    val desktop = DesktopEnvironment.DEFAULT
                                                    status = "Debian avviata. Preparazione del profilo ${desktop.displayName}…"
                                                    linuxSession.prepareDesktop(desktop)
                                                    val (tmpDir, xkbRoot) = linuxSession.lorieServerPaths()
                                                    val startupToken = LorieServerReadiness.newStartupToken()
                                                    val lorieService = Intent().setClassName(
                                                        packageName, "com.termux.x11.LorieServerService"
                                                    ).putExtra(com.termux.x11.LorieServerService.EXTRA_TMP_DIR, tmpDir)
                                                        .putExtra(com.termux.x11.LorieServerService.EXTRA_XKB_ROOT, xkbRoot)
                                                        .putExtra(com.termux.x11.LorieServerService.EXTRA_STARTUP_TOKEN, startupToken)
                                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(lorieService)
                                                    else startService(lorieService)
                                                    status = "Attesa del server grafico X11…"
                                                    LorieServerReadiness.await(linuxSession, tmpDir, startupToken)
                                                    showTerminal = true
                                                    startActivity(
                                                        Intent().setClassName(packageName, "com.termux.x11.MainActivity")
                                                    )
                                                    delay(300)
                                                    linuxSession.startDesktopSession(desktop)
                                                    status = "Server X nativo avviato. Avvio di ${desktop.displayName}…"
                                                } catch (e: Exception) {
                                                    stopService(Intent(this@MainActivity, LinuxSessionService::class.java))
                                                    stopService(Intent().setClassName(packageName, "com.termux.x11.LorieServerService"))
                                                    status = "Avvio desktop non riuscito: ${e.message}"
                                                } finally {
                                                    busy = false
                                                }
                                            }
                                        }
                                    ) { Text("Avvia Debian e desktop") }
                                    OutlinedButton(
                                        enabled = !busy && (importedFile?.exists() == true || extracted),
                                        onClick = { removeRootfs() }
                                    ) { Text("Rimuovi rootfs") }
                                }
                            }
                            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Stato", style = MaterialTheme.typography.titleMedium)
                                    Text(status)
                                }
                            }
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Componenti", style = MaterialTheme.typography.titleMedium)
                                    Text("Importazione e controllo SHA-256: disponibili")
                                    Text("Estrazione TAR/TAR.GZ/TAR.XZ e verifica ARM64: disponibili")
                                    Text(if (File(applicationInfo.nativeLibraryDir, "libproot.so").isFile) "PRoot ARM64: presente" else "PRoot ARM64: non incluso in questa installazione")
                                    Text("Bash su PTY nativo: integrato. Emulatore ANSI completo: da completare.")
                                    Text("APT e rete: disponibili nella sessione se il rootfs Debian è completo e la connessione Android è attiva.")
                                    OutlinedButton(onClick = { status = DeviceGraphicsDiagnostics.report(this@MainActivity) }) { Text("Diagnostica grafica dispositivo") }
                                }
                            }
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            val validation = withContext(Dispatchers.IO) {
                RootfsValidator.validate(File(filesDir, "debian-rootfs"))
            }
            extracted = validation.valid
            if (validation.valid) {
                status = "Debian Bookworm pronta: shell ${validation.shellPath}, architettura ${validation.architecture}."
            }
        }
    }



    private fun selectSharedFolder(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            sharedUri = uri
            getSharedPreferences("droidian", MODE_PRIVATE).edit().putString("shared_uri", uri.toString()).apply()
            syncSharedFromAndroid()
        } catch (e: Exception) {
            status = "Cartella non accessibile: ${e.message}"
        }
    }

    private fun syncSharedFromAndroid() {
        val uri = sharedUri ?: return
        lifecycleScope.launch {
            busy = true
            try {
                val count = withContext(Dispatchers.IO) {
                    FileShare.importFromAndroid(this@MainActivity, uri, File(filesDir, "shared"))
                }
                status = "Importati $count elementi Android in /mnt/shared."
            } catch (e: Exception) {
                status = "Importazione cartella non riuscita: ${e.message}"
            } finally { busy = false }
        }
    }

    private fun syncSharedToAndroid() {
        val uri = sharedUri ?: return
        lifecycleScope.launch {
            busy = true
            try {
                val count = withContext(Dispatchers.IO) {
                    FileShare.exportToAndroid(this@MainActivity, File(filesDir, "shared"), uri)
                }
                status = "Esportati $count elementi Linux nella cartella Android."
            } catch (e: Exception) {
                status = "Esportazione cartella non riuscita: ${e.message}"
            } finally { busy = false }
        }
    }

    private fun downloadAndInstallDebian() {
        lifecycleScope.launch {
            busy = true
            status = "Download Debian Bookworm ARM64 e verifica SHA-256…"
            try {
                val result = withContext(Dispatchers.IO) {
                    val dir = File(filesDir, "rootfs").apply { mkdirs() }
                    val temp = File(dir, "debian-bookworm-arm64.tar.xz.part")
                    val target = File(dir, "debian-bookworm-arm64.tar.xz")
                    val connection = (URL(DEBIAN_ROOTFS_URL).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 20_000
                        readTimeout = 120_000
                        instanceFollowRedirects = true
                        requestMethod = "GET"
                    }
                    try {
                        require(connection.responseCode in 200..299) { "Download HTTP ${connection.responseCode}" }
                        connection.inputStream.buffered().use { input ->
                            temp.outputStream().buffered().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                    } finally {
                        connection.disconnect()
                    }
                    val hash = digestFile(temp)
                    require(hash.equals(DEBIAN_ROOTFS_SHA256, ignoreCase = true)) {
                        "SHA-256 non corrispondente: download rifiutato."
                    }
                    if (!temp.renameTo(target)) {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                    }
                    val extraction = RootfsExtractor.extract(target, File(filesDir, "debian-rootfs"), stripComponents = 1)
                    val validation = RootfsValidator.validate(File(filesDir, "debian-rootfs"))
                    require(validation.valid) { validation.message }
                    Triple(target, hash, Pair(extraction, validation))
                }
                importedFile = result.first
                checksum = result.second
                extracted = true
                status = "Debian Bookworm ARM64 installato e verificato. ${result.third.second.message} Ora puoi avviare Debian."
            } catch (e: Exception) {
                extracted = false
                status = "Installazione Debian non riuscita: ${e.message ?: e.javaClass.simpleName}"
            } finally { busy = false }
        }
    }

    private fun digestFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun importArchive(uri: Uri) {
        lifecycleScope.launch {
            busy = true
            status = "Copia e verifica SHA-256 dell'archivio…"
            try {
                val result = withContext(Dispatchers.IO) {
                    val dir = File(filesDir, "rootfs").apply { mkdirs() }
                    val temp = File(dir, "rootfs-import.tmp")
                    contentResolver.openInputStream(uri)?.use { input ->
                        temp.outputStream().buffered().use { output -> input.copyTo(output) }
                    } ?: error("Impossibile aprire il file selezionato.")
                    require(temp.length() > 0) { "L'archivio selezionato è vuoto." }
                    val digest = MessageDigest.getInstance("SHA-256")
                    temp.inputStream().buffered().use { stream ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                    }
                    val hash = digest.digest().joinToString("") { "%02x".format(it) }
                    val target = File(dir, "debian-rootfs.tar")
                    if (!temp.renameTo(target)) {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                    }
                    target to hash
                }
                importedFile = result.first
                checksum = result.second
                extracted = false
                File(filesDir, "debian-rootfs").deleteRecursively()
                status = "Archivio importato e hash calcolato. Ora puoi estrarlo."
            } catch (e: Exception) {
                status = "Importazione non riuscita: ${e.message ?: e.javaClass.simpleName}"
            } finally { busy = false }
        }
    }

    private fun extractRootfs() {
        lifecycleScope.launch {
            busy = true
            status = "Estrazione del rootfs in corso. Archivi grandi possono richiedere diversi minuti…"
            try {
                val result = withContext(Dispatchers.IO) {
                    RootfsExtractor.extract(requireNotNull(importedFile), File(filesDir, "debian-rootfs"))
                }
                val validation = RootfsValidator.validate(File(filesDir, "debian-rootfs"))
                extracted = validation.valid
                status = if (validation.valid) {
                    "Rootfs estratto e verificato: ${result.files} file, ${result.directories} directory, ${result.links} link. Architettura: ${validation.architecture}. Shell: ${validation.shellPath}. Elementi speciali ignorati: ${result.skippedSpecial}."
                } else {
                    "Archivio estratto ma rootfs non valido: ${validation.message} Puoi importare un altro archivio e riprovare."
                }
            } catch (e: Exception) {
                extracted = false
                status = "Estrazione non riuscita: ${e.message ?: e.javaClass.simpleName}"
            } finally { busy = false }
        }
    }

    private fun removeRootfs() {
        File(filesDir, "rootfs").deleteRecursively()
        File(filesDir, "debian-rootfs").deleteRecursively()
        importedFile = null
        checksum = null
        extracted = false
        status = "Archivio e rootfs estratto rimossi dalla memoria privata dell'app."
    }


    companion object {
        private const val DEBIAN_ROOTFS_URL = "https://github.com/termux/proot-distro/releases/download/v4.7.0/debian-bookworm-aarch64-pd-v4.7.0.tar.xz"
        private const val DEBIAN_ROOTFS_SHA256 = "4baa32280cc70b67e2c650777c1d974349f0cdf23afaabc305ad3bc6182b8df8"
    }

    override fun onDestroy() {
        if (isFinishing) {
            linuxSession.stop()
            stopService(Intent(this, LinuxSessionService::class.java))
        }
        super.onDestroy()
    }
}

@Composable
private fun LinuxTerminalPanel(session: ProotSession, onExit: () -> Unit) {
    val output by session.output.collectAsState()
    val running by session.running.collectAsState()
    var command by remember { mutableStateOf("") }
    var desktopStarting by remember { mutableStateOf(false) }
    var desktopError by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(output) { scroll.animateScrollTo(scroll.maxValue) }
    LaunchedEffect(running) { if (!running) context.stopService(Intent(context, LinuxSessionService::class.java)) }
    Column(
        Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Debian ARM64", style = MaterialTheme.typography.headlineSmall)
        Text(if (running) "Sessione attiva · PRoot rootless" else "Sessione terminata")
        Text(
            output,
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(8.dp),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = command,
                onValueChange = { command = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Comando Bash") }
            )
            Button(enabled = running && command.isNotBlank(), onClick = {
                runCatching { session.send(command) }
                command = ""
            }) { Text("Invia") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = running, onClick = { runCatching { session.sendControl(3) } }) { Text("Ctrl+C") }
            OutlinedButton(enabled = running, onClick = { runCatching { session.sendControl(4) } }) { Text("Ctrl+D") }
        }
        Button(
            enabled = running && !desktopStarting,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                desktopStarting = true
                desktopError = null
                scope.launch {
                    try {
                        // Installa i componenti desktop in Debian senza richiedere
                        // all'utente di impartire comandi Bash.
                        val desktop = DesktopEnvironment.DEFAULT
                        session.prepareDesktop(desktop)
                        val (tmpDir, xkbRoot) = session.lorieServerPaths()
                        val startupToken = LorieServerReadiness.newStartupToken()
                        val serverIntent = Intent(context, com.termux.x11.LorieServerService::class.java)
                            .putExtra(com.termux.x11.LorieServerService.EXTRA_TMP_DIR, tmpDir)
                            .putExtra(com.termux.x11.LorieServerService.EXTRA_XKB_ROOT, xkbRoot)
                            .putExtra(com.termux.x11.LorieServerService.EXTRA_STARTUP_TOKEN, startupToken)
                        ContextCompat.startForegroundService(context, serverIntent)
                        LorieServerReadiness.await(session, tmpDir, startupToken)

                        // Apri l'host Android nativo solo quando il server X11 è pronto.
                        context.startActivity(
                            Intent().setClassName(context.packageName, "com.termux.x11.MainActivity")
                        )
                        delay(300)
                        session.startDesktopSession(desktop)
                    } catch (error: Exception) {
                        desktopError = error.message ?: error.javaClass.simpleName
                    } finally {
                        desktopStarting = false
                    }
                }
            }
        ) {
            Text(if (desktopStarting) "Avvio desktop…" else "Avvia desktop nativo")
        }
        desktopError?.let { Text("Avvio desktop non riuscito: $it", color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { session.stop(); onExit() }) { Text("Ferma Debian") }
            OutlinedButton(onClick = onExit) { Text("Torna alla dashboard") }
        }
    }
}
