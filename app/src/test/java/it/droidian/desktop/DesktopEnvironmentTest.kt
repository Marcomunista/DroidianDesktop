package it.droidian.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopEnvironmentTest {
    @Test
    fun lxqtIsTheDefaultPhoneProfile() {
        assertEquals(DesktopEnvironment.LXQT, DesktopEnvironment.DEFAULT)
        assertEquals("LXQt", DesktopEnvironment.DEFAULT.displayName)
        assertEquals("startlxqt", DesktopEnvironment.DEFAULT.sessionCommand)
    }

    @Test
    fun lxqtProfileContainsItsOwnDesktopAndSharedX11Requirements() {
        val packages = DesktopEnvironment.LXQT.packages
        assertTrue(packages.contains("lxqt-core"))
        assertTrue(packages.contains("xfwm4"))
        assertTrue(packages.contains("dbus-x11"))
        assertTrue(packages.contains("xkb-data"))
        assertFalse(packages.contains("xfce4"))
    }

    @Test
    fun profilesHaveSafeUniqueIdsAndVersionedMarkers() {
        val profiles = DesktopEnvironment.values()
        assertEquals(profiles.size, profiles.map { it.id }.distinct().size)
        profiles.forEach { profile ->
            assertTrue(profile.id.matches(Regex("[a-z0-9-]+")))
            assertTrue(profile.installationMarker.endsWith("${profile.id}-v${profile.profileVersion}"))
            assertTrue(profile.packages.isNotEmpty())
            assertTrue(profile.sessionCommand.matches(Regex("[a-z0-9-]+")))
            assertTrue(profile.requiredCommands.isNotEmpty())
            profile.requiredCommands.forEach { command ->
                assertTrue(command.matches(Regex("[a-z0-9-]+")))
            }
        }
    }

    @Test
    fun xfceRemainsAvailableAsAnAlternativeProfile() {
        assertEquals("startxfce4", DesktopEnvironment.XFCE.sessionCommand)
        assertTrue(DesktopEnvironment.XFCE.packages.contains("xfce4"))
    }
    @Test
    fun lorieStartupTokensAreUniqueAndSafeForPrivateMarkerFiles() {
        val tokens = List(100) { LorieServerReadiness.newStartupToken() }
        assertEquals(100, tokens.distinct().size)
        tokens.forEach { token ->
            assertTrue(token.matches(Regex("[a-f0-9]{32}")))
        }
    }

}
