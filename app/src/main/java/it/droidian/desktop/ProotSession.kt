package it.droidian.desktop

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.os.Process
import android.util.Base64
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.Executors

/** Rootless Debian session running under the app-bundled PRoot binary on a real PTY. */
class ProotSession(context: Context) {
    private val app = context.applicationContext
    private val rootfs = File(app.filesDir, "debian-rootfs")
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
            }
        }
    }


    fun installDesktopPackages() {
        send("export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y xfce4 dbus-x11 tigervnc-standalone-server tigervnc-tools novnc websockify")
    }

    fun startDesktop(): Pair<String, String> {
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val random = java.security.SecureRandom()
        val password = (1..8).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        val token = (1..12).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        val script = """
            set -eu
            mkdir -p /root/.vnc
            echo "Droidian: preparo TigerVNC..."
            tigervncserver -kill :1 >/dev/null 2>&1 || true
            if [ -f /tmp/droidian-websockify.pid ]; then
              kill "${'
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
 }(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
 }(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
 }(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
 }(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
 }(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
 }(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
 }(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
 }(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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
}(cat /tmp/droidian-websockify.pid)" >/dev/null 2>&1 || true
              rm -f /tmp/droidian-websockify.pid
            fi
            printf '%s' '$password' | vncpasswd -f > /root/.vnc/passwd
            chmod 600 /root/.vnc/passwd
            printf '%s\\n' '#!/bin/sh' 'unset SESSION_MANAGER' 'unset DBUS_SESSION_BUS_ADDRESS' 'exec dbus-run-session -- startxfce4' > /root/.vnc/xstartup
            chmod +x /root/.vnc/xstartup
            tigervncserver :1 -localhost yes -geometry 1280x800 -depth 24 -SecurityTypes VncAuth -PasswordFile /root/.vnc/passwd
            echo "Droidian: attendo la porta VNC 5901..."
            for i in {1..30}; do
              if ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/5901 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: TigerVNC non apre la porta 5901."
              cat /root/.vnc/*.log 2>/dev/null || true
              exit 1
            fi
            echo "Droidian: avvio noVNC/websockify..."
            (websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/websockify.log 2>&1 & echo $! > /tmp/droidian-websockify.pid)
            for i in {1..20}; do
              if ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then break; fi
              sleep 1
            done
            if ! ( : > /dev/tcp/127.0.0.1/6080 ) 2>/dev/null; then
              echo "DROIDIAN_DESKTOP_ERROR_$token: websockify non apre la porta 6080."
              cat /tmp/websockify.log 2>/dev/null || true
              exit 1
            fi
            echo "DROIDIAN_DESKTOP_READY_$token"
        """.trimIndent()
        val encoded = Base64.encodeToString(script.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("echo '$encoded' | base64 -d > /tmp/droidian-start-desktop.sh && bash /tmp/droidian-start-desktop.sh")
        return password to token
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