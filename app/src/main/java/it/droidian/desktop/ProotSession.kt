package it.droidian.desktop

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.Executors

/**
 * Starts a Debian ARM64 userspace through the app-private, statically linked PRoot runtime.
 * This is userspace emulation only: it does not grant Android root privileges.
 */
class ProotSession(context: Context) {
    private val app = context.applicationContext
    private val rootfs = File(app.filesDir, "debian-rootfs")
    private val nativeDir = File(app.applicationInfo.nativeLibraryDir)
    private val proot = File(nativeDir, "libproot.so")
    private val loader = File(nativeDir, "libproot-loader.so")
    private val io = Executors.newSingleThreadExecutor()
    private var process: Process? = null
    private val inputLock = Any()

    private val _output = MutableStateFlow("Droidian Desktop — terminale Debian\n")
    val output = _output.asStateFlow()
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()

    @Synchronized
    fun start() {
        check(process?.isAlive != true) { "La sessione Debian è già attiva." }
        check(proot.isFile && loader.isFile) {
            "Runtime PRoot ARM64 non presente nell'APK. La build deve includere libproot.so e libproot-loader.so."
        }
        val validation = RootfsValidator.validate(rootfs)
        check(validation.valid) { validation.message }
        writeDns()
        val command = listOf(
            proot.absolutePath,
            "--kill-on-exit",
            "--link2symlink",
            "-0",
            "-r", rootfs.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "/dev/urandom:/dev/random",
            "-w", "/root",
            "/usr/bin/env", "-i",
            "HOME=/root",
            "USER=root",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "TERM=xterm-256color",
            "LANG=C.UTF-8",
            "TMPDIR=/tmp",
            "/bin/bash", "--login", "-i"
        )
        val builder = ProcessBuilder(command)
            .directory(app.filesDir)
            .redirectErrorStream(true)
        builder.environment()["PROOT_LOADER"] = loader.absolutePath
        val loader32 = File(nativeDir, "libproot-loader32.so")
        if (loader32.isFile) builder.environment()["PROOT_LOADER_32"] = loader32.absolutePath
        builder.environment()["PROOT_TMP_DIR"] = File(app.cacheDir, "proot-tmp").apply { mkdirs() }.absolutePath
        val started = builder.start()
        process = started
        _running.value = true
        append("Avviata Debian ARM64 con PRoot. I permessi root sono simulati, non reali.\n")
        io.execute {
            try {
                started.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { append(it + "\n") }
                }
            } catch (e: Exception) {
                append("\nErrore lettura terminale: ${e.message}\n")
            } finally {
                _running.value = false
                append("\n[Sessione terminata: ${started.waitFor()}]\n")
            }
        }
    }

    fun send(command: String) {
        require(command.isNotBlank()) { "Inserisci un comando." }
        synchronized(inputLock) {
            val p = process
            check(p?.isAlive == true) { "Debian non è in esecuzione." }
            p.outputStream.write((command + "\n").toByteArray(Charsets.UTF_8))
            p.outputStream.flush()
        }
    }

    @Synchronized
    fun stop() {
        process?.let {
            runCatching { it.outputStream.write("exit\n".toByteArray()) }
            runCatching { it.outputStream.flush() }
            if (!it.waitFor(700, java.util.concurrent.TimeUnit.MILLISECONDS)) it.destroy()
            if (it.isAlive) it.destroyForcibly()
        }
        process = null
        _running.value = false
    }

    private fun append(text: String) {
        _output.value = (_output.value + text).takeLast(120_000)
    }

    private fun writeDns() {
        val servers = runCatching {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val props: LinkProperties? = cm.getLinkProperties(cm.activeNetwork)
            props?.dnsServers?.map { it.hostAddress }?.filterNotNull().orEmpty()
        }.getOrDefault(emptyList())
        val dns = (servers.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }).distinct()
        val etc = File(rootfs, "etc").apply { mkdirs() }
        File(etc, "resolv.conf").writeText(dns.joinToString("") { "nameserver $it\n" })
    }
}
