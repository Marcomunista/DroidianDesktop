package it.droidian.desktop

/**
 * Desktop profiles are deliberately separate from the Android-side Lorie X server.
 * A profile owns only its Debian packages and session command; Lorie owns display,
 * surfaces and input transport.
 */
enum class DesktopEnvironment(
    val id: String,
    val displayName: String,
    val sessionCommand: String,
    val requiredCommands: List<String>,
    val packages: List<String>,
    val profileVersion: Int = 1,
) {
    LXQT(
        id = "lxqt",
        displayName = "LXQt",
        sessionCommand = "startlxqt",
        requiredCommands = listOf("xfwm4"),
        packages = listOf(
            "lxqt-core",
            "xfwm4",
            "dbus-x11",
            "xkb-data",
            "fonts-dejavu-core",
            "qterminal",
        ),
    ),
    XFCE(
        id = "xfce",
        displayName = "XFCE",
        sessionCommand = "startxfce4",
        requiredCommands = listOf("xfwm4"),
        packages = listOf(
            "xfce4",
            "dbus-x11",
            "xkb-data",
            "fonts-dejavu-core",
            "xterm",
        ),
    );

    /** Versioned marker inside Debian; bump when this profile's package set changes. */
    val installationMarker: String
        get() = "/var/lib/droidian-desktop/profiles/$id-v$profileVersion"

    companion object {
        /** Default phone-sized desktop; XFCE remains available as a fallback profile. */
        val DEFAULT: DesktopEnvironment = LXQT
    }
}
