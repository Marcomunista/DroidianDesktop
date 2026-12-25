package it.droidian.desktop

import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

class MainActivity : ComponentActivity() {
    private var status by mutableStateOf("Pronto. Importa un archivio rootfs Debian ARM64 per iniziare.")
    private var busy by mutableStateOf(false)
    private var importedFile by mutableStateOf<File?>(null)
    private var checksum by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        importedFile = File(filesDir, "rootfs/debian-rootfs.tar").takeIf { it.isFile }
        setContent {
            MaterialTheme {
                val picker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> if (uri != null) importArchive(uri) }
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("Droidian Desktop", style = MaterialTheme.typography.headlineLarge)
                        Text("Ambiente Debian rootless per Android")
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Ambiente Debian", style = MaterialTheme.typography.titleLarge)
                                Text(if (importedFile?.exists() == true) "Archivio rootfs importato" else "Nessun rootfs installato")
                                if (importedFile?.exists() == true) {
                                    Text("File: ${importedFile?.name}")
                                    checksum?.let { Text("SHA-256: $it") }
                                }
                                Button(
                                    enabled = !busy,
                                    onClick = { picker.launch(arrayOf("application/x-tar", "application/gzip", "application/x-xz", "application/octet-stream", "*/*")) }
                                ) { Text("Importa archivio Debian") }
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
                                Text("Importazione archivio e verifica SHA-256: disponibili")
                                Text("Estrazione rootfs: da completare")
                                Text("Runtime PRoot e shell Bash: da integrare")
                                Text("XFCE e display esterno: da integrare e verificare")
                            }
                        }
                        OutlinedButton(
                            enabled = !busy && importedFile?.exists() == true,
                            onClick = { deleteImportedRootfs() }
                        ) { Text("Rimuovi archivio importato") }
                    }
                }
            }
        }
    }

    private fun importArchive(uri: Uri) {
        lifecycleScope.launch {
            busy = true
            status = "Copia e verifica dell'archivio in corso…"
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
                status = "Archivio copiato e SHA-256 calcolato. Non è ancora estratto né avviabile: il runtime PRoot non è incluso in questa build."
            } catch (e: Exception) {
                status = "Importazione non riuscita: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    private fun deleteImportedRootfs() {
        File(filesDir, "rootfs").deleteRecursively()
        importedFile = null
        checksum = null
        status = "Archivio rimosso dalla memoria privata dell'app."
    }
}
