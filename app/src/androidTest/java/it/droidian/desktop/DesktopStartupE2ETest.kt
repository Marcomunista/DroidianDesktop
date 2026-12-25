package it.droidian.desktop

import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DesktopStartupE2ETest {
    @Test
    fun cleanInstall_opensAutomaticDebianLauncherWithoutInstallerDashboard() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val packageName = context.packageName
        val device = UiDevice.getInstance(instrumentation)

        device.executeShellCommand("pm clear $packageName")
        device.pressHome()
        val launch = context.packageManager.getLaunchIntentForPackage(packageName)
        assertNotNull("Launcher Activity is missing", launch)
        launch!!.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)

        assertNotNull(
            "Automatic launcher did not appear",
            device.wait(Until.findObject(By.text("Droidian Desktop")), 60_000)
        )
        assertNull(
            "The old manual Debian installer dashboard is still exposed",
            device.findObject(By.text("Installa Debian Bookworm"))
        )
        assertNull(
            "The old manual desktop start action is still exposed",
            device.findObject(By.text("Avvia Debian e desktop"))
        )
        val processes = device.executeShellCommand("ps -A")
        assertNotNull("Application process exited during automatic startup", processes.takeIf {
            it.contains(packageName)
        })
    }

    @Test
    fun arm64Install_automaticallyStartsNativeDesktop() {
        assumeTrue(
            "Full Debian ARM64 runtime test requires an ARM64 Android device",
            Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }
        )
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val packageName = context.packageName
        val device = UiDevice.getInstance(instrumentation)

        device.executeShellCommand("pm clear $packageName")
        device.pressHome()
        val launch = context.packageManager.getLaunchIntentForPackage(packageName)
        assertNotNull("Launcher Activity is missing", launch)
        launch!!.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)

        val deadline = SystemClock.uptimeMillis() + 30 * 60 * 1000L
        while (SystemClock.uptimeMillis() < deadline) {
            val error = device.findObject(By.textContains("Avvio non riuscito"))
            if (error != null) fail("Automatic Debian startup failed: ${error.text}\n${diagnostics(device, packageName)}")

            val activityDump = device.executeShellCommand("dumpsys activity activities")
            val processes = device.executeShellCommand("ps -A")
            val nativeActivity = activityDump.contains("com.termux.x11.MainActivity")
            val lorieProcess = processes.contains("$packageName:lorie")
            val socket = device.executeShellCommand(
                "run-as $packageName test -S files/debian-rootfs/tmp/.X11-unix/X0 && echo X_SOCKET_OK"
            )
            if (nativeActivity && lorieProcess && socket.contains("X_SOCKET_OK")) {
                SystemClock.sleep(15_000)
                val finalProcesses = device.executeShellCommand("ps -A")
                val finalSocket = device.executeShellCommand(
                    "run-as $packageName test -S files/debian-rootfs/tmp/.X11-unix/X0 && echo X_SOCKET_OK"
                )
                if (finalProcesses.contains("$packageName:lorie") && finalSocket.contains("X_SOCKET_OK")) return
            }
            SystemClock.sleep(3_000)
        }
        fail("Automatic startup did not reach a stable native X11 desktop.\n${diagnostics(device, packageName)}")
    }

    private fun diagnostics(device: UiDevice, packageName: String): String {
        val activity = runCatching { device.executeShellCommand("dumpsys activity activities") }.getOrDefault("")
        val processes = runCatching { device.executeShellCommand("ps -A") }.getOrDefault("")
        val logs = runCatching {
            device.executeShellCommand("logcat -d -t 2500 -v brief").lineSequence()
                .filter { line ->
                    line.contains("FATAL EXCEPTION") || line.contains(packageName) ||
                        line.contains("Lorie") || line.contains("AndroidRuntime") ||
                        line.contains("proot") || line.contains("X11")
                }
                .toList().takeLast(250).joinToString("\n")
        }.getOrDefault("")
        return "ACTIVITIES:\n$activity\nPROCESSES:\n$processes\nLOGCAT:\n$logs"
    }
}
