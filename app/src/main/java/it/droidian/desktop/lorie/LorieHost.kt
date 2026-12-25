package it.droidian.desktop.lorie

import android.os.Handler
import android.view.KeyEvent
import android.view.Surface

/**
 * Android/session boundary required by the embedded LorieView.
 *
 * This is deliberately independent of Termux:X11's MainActivity. The upstream view
 * has not been vendored into the app yet; the adapter will implement this contract
 * when the view and its JNI/native module are integrated.
 */
interface LorieHost {
    val mainThread: Handler

    fun onMainSurfaceChanged(surface: Surface?)
    fun onCursorSurfaceChanged(surface: Surface?)
    fun dispatchKeyEvent(event: KeyEvent): Boolean
    fun refreshInputDevices()

    /** Optional Termux-style extra-key bar behavior; no-op when Droidian has no bar. */
    fun runWithoutCtrlAlt(action: Runnable)
    fun clearSpecialKeys()

    /** False on devices without Samsung DeX. */
    fun isDesktopModeEnabled(): Boolean

    fun displaySettings(): LorieDisplaySettings
    fun rendererSettings(): LorieRendererSettings
}

/** Display preferences consumed by LorieView when calculating the X screen size. */
data class LorieDisplaySettings(
    val resolutionMode: String = "scaled",
    val scalePercent: Int = 100,
    val exactResolution: String = "1280x720",
    val customResolution: String = "1280x720",
    val adjustResolution: Boolean = true,
    val stretch: Boolean = false,
) {
    /**
     * Resolve the requested X dimensions from the available Android surface.
     * Mirrors LorieView's scaled/exact/custom policy and its safe custom fallback.
     */
    fun resolve(availableWidth: Int, availableHeight: Int): ResolvedDisplaySize {
        require(availableWidth > 0 && availableHeight > 0) {
            "Available display dimensions must be positive"
        }

        var width = availableWidth
        var height = availableHeight
        when (resolutionMode) {
            "scaled" -> {
                val scale = scalePercent.coerceAtLeast(1)
                width = availableWidth * 100 / scale
                height = availableHeight * 100 / scale
            }
            "exact" -> parseResolution(exactResolution)?.let {
                width = it.width
                height = it.height
            }
            "custom" -> {
                val parsed = parseResolution(customResolution)
                width = parsed?.width ?: 1280
                height = parsed?.height ?: 1024
            }
        }

        if (adjustResolution &&
            ((availableWidth < availableHeight && width > height) ||
             (availableWidth > availableHeight && width < height))
        ) {
            val swap = width
            width = height
            height = swap
        }

        // libxcvt's horizontal mode width is rounded down to an 8-pixel boundary.
        val roundedWidth = (width - width % 8).coerceAtLeast(8)
        return ResolvedDisplaySize(
            width = if (roundedWidth == 1360 && height == 768) 1366 else roundedWidth,
            height = height.coerceAtLeast(1),
            stretch = stretch && (resolutionMode == "exact" || resolutionMode == "custom"),
        )
    }

    private fun parseResolution(value: String): ResolvedDisplaySize? {
        val parts = value.split('x')
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        if (width <= 0 || height <= 0) return null
        return ResolvedDisplaySize(width, height)
    }
}

data class ResolvedDisplaySize(
    val width: Int,
    val height: Int,
    val stretch: Boolean = false,
)

/** Renderer and input preferences read by LorieView and its Android host. */
data class LorieRendererSettings(
    val filteringMode: String = "linear",
    val zoomFollowsCursor: Boolean = false,
    val hardwareKeyScancodeWorkaround: Boolean = false,
    val clipboardSyncEnabled: Boolean = true,
    val enforceCharacterBasedInput: Boolean = false,
)
