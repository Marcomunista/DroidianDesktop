package it.droidian.desktop

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootfsValidatorTest {
    @Test
    fun acceptsArm64ElfShell() {
        val root = Files.createTempDirectory("debian-rootfs").toFile()
        try {
            val shell = File(root, "bin/bash")
            shell.parentFile.mkdirs()
            shell.writeBytes(elfHeader(183))
            val result = RootfsValidator.validate(root)
            assertTrue(result.valid)
            assertEquals("AArch64", result.architecture)
            assertEquals("bin/bash", result.shellPath)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsX86_64ElfShell() {
        val root = Files.createTempDirectory("debian-rootfs").toFile()
        try {
            val shell = File(root, "bin/bash")
            shell.parentFile.mkdirs()
            shell.writeBytes(elfHeader(62))
            val result = RootfsValidator.validate(root)
            assertFalse(result.valid)
            assertEquals("ELF x86_64", result.architecture)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsShellSymlinkEscapingRootfs() {
        val root = Files.createTempDirectory("debian-rootfs").toFile()
        val outside = Files.createTempFile("host-shell", ".bin")
        try {
            val bin = File(root, "bin")
            bin.mkdirs()
            Files.createSymbolicLink(File(bin, "bash").toPath(), outside)
            val result = RootfsValidator.validate(root)
            assertFalse(result.valid)
        } finally {
            root.deleteRecursively()
            Files.deleteIfExists(outside)
        }
    }

    private fun elfHeader(machine: Int): ByteArray = ByteArray(64).also {
        it[0] = 0x7f
        it[1] = 'E'.code.toByte()
        it[2] = 'L'.code.toByte()
        it[3] = 'F'.code.toByte()
        it[4] = 2
        it[5] = 1
        it[18] = (machine and 0xff).toByte()
        it[19] = ((machine ushr 8) and 0xff).toByte()
    }
}
