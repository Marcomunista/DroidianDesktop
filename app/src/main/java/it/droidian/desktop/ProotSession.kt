package it.droidian.desktop

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.os.Process
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.Executors

/** Rootless Debian session running under the app-bundled PRoot binary on a real PTY. */
class ProotSession(context: Context) {
    private val app = context.applicationContext
    private val rootfs = File(app.filesDir, "debian-trixie-rootfs")
    private val sharedDir = File(app.filesDir, "shared").apply { mkdirs() }
    private val nativeDir = File(app.applicationInfo.nativeLibraryDir)
    private val proot = File(nativeDir, "libproot.so")
    private val loader = File(nativeDir, "libproot-loader.so")
    private val io = Executors.newCachedThreadPool()
    private var pid = 0
    private var masterFd = -1
    private var terminalInput: FileOutputStream? = null
    private var terminalPfd: ParcelFileDescriptor? = null
    private val inputLock = Any()

    private val _output = MutableStateFlow("Droidian Desktop — terminale Debian\n")
    val output = _output.asStateFlow()
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()

    @Synchronized
    fun start() {
        check(pid == 0) { "La sessione Debian è già attiva." }
        check(proot.isFile && loader.isFile) {
            "Runtime PRoot ARM64 non presente nell'APK. La build deve includere libproot.so e libproot-loader.so."
        }
        val validation = RootfsValidator.validate(rootfs)
        check(validation.valid) { validation.message }
        writeDns()
        File(rootfs, "mnt/shared").mkdirs()

        val argv = arrayOf(
            proot.absolutePath,
            "--kill-on-exit", "--link2symlink", "--sysvipc", "-0",
            "-r", rootfs.absolutePath,
            "-b", "/dev", "-b", "/proc", "-b", "/sys",
            "-b", "/dev/urandom:/dev/random",
            "-b", "${sharedDir.absolutePath}:/mnt/shared",
            "-w", "/root",
            "/usr/bin/env", "-i",
            "HOME=/root", "USER=root",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "TERM=xterm-256color", "LANG=C.UTF-8", "TMPDIR=/tmp",
            "/bin/bash", "--login", "-i"
        )
        val env = mutableListOf(
            "PROOT_LOADER=${loader.absolutePath}",
            "PROOT_TMP_DIR=${File(app.cacheDir, "proot-tmp").apply { mkdirs() }.absolutePath}",
            "HOME=${app.filesDir.absolutePath}",
            "TMPDIR=${app.cacheDir.absolutePath}",
            "PATH=/system/bin:/system/xbin"
        )
        File(nativeDir, "libproot-loader32.so").takeIf { it.isFile }?.let {
            env += "PROOT_LOADER_32=${it.absolutePath}"
        }

        val child = intArrayOf(0)
        val fd = Pty.spawn(
            proot.absolutePath, argv, env.toTypedArray(),
            app.filesDir.absolutePath, 32, 100, child, intArrayOf()
        )
        check(fd >= 0 && child[0] > 0) { "Impossibile creare il terminale PTY." }
        pid = child[0]
        masterFd = fd
        val pfd = ParcelFileDescriptor.fromFd(fd)
        terminalPfd = pfd
        terminalInput = FileOutputStream(pfd.fileDescriptor)
        _running.value = true
        append("Avviata Debian ARM64 con PRoot. Root è simulato: non sono concessi privilegi Android.\n")

        io.execute {
            val stream = FileInputStream(pfd.fileDescriptor)
            val buffer = ByteArray(4096)
            try {
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (count > 0) append(String(buffer, 0, count, Charsets.UTF_8))
                }
            } catch (e: Exception) {
                append("\nErrore terminale: ${e.message}\n")
            } finally {
                val exit = runCatching { Pty.waitFor(child[0]) }.getOrDefault(-1)
                runCatching { pfd.close() }
                runCatching { Pty.close(fd) }
                synchronized(this) {
                    if (masterFd == fd) {
                        masterFd = -1
                        terminalInput = null
                        terminalPfd = null
                        pid = 0
                    }
                    _running.value = false
                }
                append("\n[Sessione terminata: $exit]\n")
                app.stopService(Intent(app, LinuxSessionService::class.java))
                app.stopService(Intent().setClassName(app.packageName, "com.termux.x11.LorieServerService"))
            }
        }
    }


    /**
     * Install a versioned Debian desktop profile. Its package set is independent
     * from the Android-side Lorie server and is installed only once per profile version.
     */
    suspend fun prepareDesktop(environment: DesktopEnvironment = DesktopEnvironment.DEFAULT) {
        val markerPrefix = "DROIDIAN_PROFILE_READY_"
        val markerSuffix = java.util.UUID.randomUUID().toString().replace("-", "")
        val marker = markerPrefix + markerSuffix
        val packages = environment.packages.joinToString(" ")
        val profileMarker = environment.installationMarker
        val commandChecks = (listOf(environment.sessionCommand) + environment.requiredCommands)
            .joinToString(" && ") { "command -v $it >/dev/null 2>&1" }

        // The PTY echoes commands. Keep the complete random marker out of the
        // submitted command; only the shell's printf result can satisfy this wait.
        send(
            "export DEBIAN_FRONTEND=noninteractive; " +
                "tag='$markerPrefix'; suffix='$markerSuffix'; profile='$profileMarker'; " +
                "if [ -f \"\$profile\" ] && $commandChecks && [ -d /usr/share/X11/xkb ]; then " +
                "result=0; " +
                "else if apt-get update && apt-get install -y --no-install-recommends $packages && " +
                "$commandChecks && [ -d /usr/share/X11/xkb ] && " +
                "mkdir -p /var/lib/droidian-desktop/profiles && touch \"\$profile\"; then " +
                "result=0; else result=\$?; fi; fi; " +
                "printf '\\n%s%s:%s\\n' \$tag \$suffix \$result"
        )
        val outputAtCompletion = withTimeout(20 * 60 * 1000L) {
            output.first { text ->
                text.lineSequence().any { it.trim().startsWith("$marker:") }
            }
        }
        val resultLine = outputAtCompletion.lineSequence()
            .lastOrNull { it.trim().startsWith("$marker:") }
        val result = resultLine?.substringAfter("$marker:")?.trim()?.toIntOrNull()
        check(result == 0) {
            "Preparazione " + environment.displayName + "/XKB non riuscita (codice " +
                (result ?: "sconosciuto") + ")."
        }
    }

    /** Paths as seen by Android and by Debian through PRoot's rootfs mapping. */
    fun lorieServerPaths(): Pair<String, String> {
        val tmp = File(rootfs, "tmp").apply { mkdirs() }
        val xkb = File(rootfs, "usr/share/X11/xkb")
        check(xkb.isDirectory) { "Debian non contiene /usr/share/X11/xkb (pacchetto xkb-data mancante)." }
        return tmp.absolutePath to xkb.absolutePath
    }

    /** Start the selected desktop profile on the embedded X server's local display socket. */
    fun startDesktopSession(environment: DesktopEnvironment = DesktopEnvironment.DEFAULT) {
        send(
            "for i in {1..90}; do [ -S /tmp/.X11-unix/X0 ] && break; sleep 1; done; " +
                "if [ ! -S /tmp/.X11-unix/X0 ]; then echo 'Droidian: server X11 non disponibile.'; exit 1; fi; " +
                "umask 077; mkdir -p /tmp/runtime-droidian; chmod 700 /tmp/runtime-droidian; " +
                "export XDG_RUNTIME_DIR=/tmp/runtime-droidian XDG_SESSION_TYPE=x11 DISPLAY=:0; " +
                "exec dbus-run-session -- ${environment.sessionCommand}"
        )
    }

    fun send(command: String) {
        require(command.isNotBlank()) { "Inserisci un comando." }
        synchronized(inputLock) {
            check(_running.value && masterFd >= 0) { "Debian non è in esecuzione." }
            terminalInput?.write((command + "\n").toByteArray(Charsets.UTF_8))
            terminalInput?.flush()
        }
    }

    fun sendControl(asciiCode: Int) {
        require(asciiCode in 1..31) { "Codice di controllo non valido." }
        synchronized(inputLock) {
            check(_running.value && masterFd >= 0) { "Debian non è in esecuzione." }
            terminalInput?.write(byteArrayOf(asciiCode.toByte()))
            terminalInput?.flush()
        }
    }

    @Synchronized
    fun stop() {
        val currentPid = pid
        if (currentPid == 0) return
        runCatching {
            synchronized(inputLock) {
                terminalInput?.write("exit\n".toByteArray(Charsets.UTF_8))
                terminalInput?.flush()
            }
        }
        io.execute {
            Thread.sleep(800)
            if (pid == currentPid) Process.killProcess(currentPid)
        }
    }

    private fun append(text: String) {
        val clean = text.replace(Regex("\u001B\\[[0-?]*[ -/]*[@-~]"), "")
        _output.value = (_output.value + clean).takeLast(120_000)
    }

    private fun writeDns() {
        val servers = runCatching {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val props: LinkProperties? = cm.getLinkProperties(cm.activeNetwork)
            props?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
        }.getOrDefault(emptyList())
        val dns = servers.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }.distinct()
        val etc = File(rootfs, "etc").apply { mkdirs() }
        val resolv = File(etc, "resolv.conf")
        if (Files.isSymbolicLink(resolv.toPath())) resolv.delete()
        resolv.writeText(dns.joinToString("") { "nameserver $it\n" })
    }
}
