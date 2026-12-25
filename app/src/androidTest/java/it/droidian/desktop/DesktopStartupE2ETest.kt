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
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android launcher smoke test runs on the x86_64 CI emulator. The full Debian/PRoot
 * desktop flow is ARM64-only and is kept as a separate test for an ARM64 device.
 */
@RunWith(AndroidJUnit4::class)
class DesktopStartupE2ETest {
    private val timeoutInstallMs = 20 * 60 * 1000L
    private val timeoutDesktopMs = 8 * 60 * 1000L

    @Test
    fun cleanInstall_launchesMainScreenWithoutCrash() {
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
            "Main screen did not appear after a clean install",
            device.wait(Until.findObject(By.text("Droidian Desktop")), 60_000)
        )
        assertNotNull(
            "Debian install action is missing from the launcher",
            device.findObject(By.text("Installa Debian Bookworm"))
        )
        val activities = device.executeShellCommand("dumpsys activity activities")
        assertNotNull("MainActivity is not resumed", activities.takeIf {
            it.contains("it.droidian.desktop.MainActivity") && it.contains("RESUMED")
        })
    }

    @Test
    fun freshInstall_downloadsDebian_andStartsNativeDesktopWithoutCrash() {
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

        assertNotNull(
            "Main screen did not appear after a clean install",
            device.wait(Until.findObject(By.text("Installa Debian Bookworm")), 60_000)
        )

        device.findObject(By.text("Installa Debian Bookworm")).click()
        val installDeadline = SystemClock.uptimeMillis() + timeoutInstallMs
        while (SystemClock.uptimeMillis() < installDeadline) {
            val installed = device.findObject(By.textContains("Debian Bookworm ARM64 installato"))
            if (installed != null) break
            val error = device.findObject(By.textContains("Installazione Debian non riuscita"))
            if (error != null) fail("Debian first-install failed: ${error.text}\n${diagnostics(device, packageName)}")
            SystemClock.sleep(2_000)
        }
        assertNotNull(
            "Debian did not finish downloading, extracting and validating within 20 minutes.\n" +
                diagnostics(device, packageName),
            device.findObject(By.textContains("Debian Bookworm ARM64 installato"))
        )

        val startButton = device.wait(Until.findObject(By.text("Avvia Debian e desktop")), 30_000)
        assertNotNull("Desktop start button did not become available", startButton)
        startButton!!.click()

        val desktopDeadline = SystemClock.uptimeMillis() + timeoutDesktopMs
        var reachedNativeActivity = false
        var reachedXSocket = false
        while (SystemClock.uptimeMillis() < desktopDeadline) {
            val uiError = device.findObject(By.textContains("Avvio desktop non riuscito"))
            if (uiError != null) fail("Desktop launch reported an error: ${uiError.text}\n${diagnostics(device, packageName)}")

            val activityDump = device.executeShellCommand("dumpsys activity activities")
            val processes = device.executeShellCommand("ps -A")
            reachedNativeActivity = activityDump.contains("com.termux.x11.MainActivity")
            val lorieProcess = processes.contains("$packageName:lorie")
            val socketCheck = device.executeShellCommand(
                "run-as $packageName test -S files/debian-rootfs/tmp/.X11-unix/X0 && echo X_SOCKET_OK"
            )
            reachedXSocket = socketCheck.contains("X_SOCKET_OK")

            if (reachedNativeActivity && lorieProcess && reachedXSocket) {
                // Ensure the server and display remain alive beyond the initial hand-off.
                SystemClock.sleep(15_000)
                val finalProcesses = device.executeShellCommand("ps -A")
                val finalSocket = device.executeShellCommand(
                    "run-as $packageName test -S files/debian-rootfs/tmp/.X11-unix/X0 && echo X_SOCKET_OK"
                )
                if (finalProcesses.contains("$packageName:lorie") && finalSocket.contains("X_SOCKET_OK")) return
            }
            SystemClock.sleep(3_000)
        }

        fail(
            "Native desktop did not reach a stable state. Activity=$reachedNativeActivity, " +
                "XSocket=$reachedXSocket.\n${diagnostics(device, packageName)}"
        )
    }

    private fun diagnostics(device: UiDevice, packageName: String): String {
        val activity = runCatching { device.executeShellCommand("dumpsys activity activities") }.getOrDefault("")
        val processes = runCatching { device.executeShellCommand("ps -A") }.getOrDefault("")
        val logs: String = try {
            val logOutput: String = device.executeShellCommand("logcat -d -t 2500 -v brief")
            logOutput.lineSequence()
                .filter { line: String ->
                    line.contains("FATAL EXCEPTION") || line.contains(packageName) ||
                        line.contains("Lorie") || line.contains("AndroidRuntime") ||
                        line.contains("proot") || line.contains("X11")
                }
                .toList().takeLast(250)
                .joinToString("\n")
        } catch (_: Exception) {
            ""
        }
        return "ACTIVITIES:\n$activity\nPROCESSES:\n$processes\nLOGCAT:\n$logs"
    }
}
