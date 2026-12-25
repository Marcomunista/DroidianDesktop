package it.droidian.desktop

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RootfsExtractorTest {
    @Test
    fun extractsRegularFileFromTar() {
        val temp = Files.createTempDirectory("droidian-test").toFile()
        try {
            val archive = File(temp, "rootfs.tar")
            TarArchiveOutputStream(archive.outputStream()).use { tar ->
                val data = "debian-rootfs-test".toByteArray()
                val entry = TarArchiveEntry("etc/os-release")
                entry.size = data.size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(data)
                tar.closeArchiveEntry()
                tar.finish()
            }
            val root = File(temp, "rootfs")
            val result = RootfsExtractor.extract(archive, root)
            assertEquals(1, result.files)
            assertEquals("debian-rootfs-test", File(root, "etc/os-release").readText())
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun rejectsPathTraversalAndCleansDestination() {
        val temp = Files.createTempDirectory("droidian-traversal-test").toFile()
        try {
            val archive = File(temp, "malicious.tar")
            TarArchiveOutputStream(archive.outputStream()).use { tar ->
                val data = "escape".toByteArray()
                val entry = TarArchiveEntry("../outside.txt")
                entry.size = data.size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(data)
                tar.closeArchiveEntry()
                tar.finish()
            }
            val root = File(temp, "rootfs")
            val outside = File(temp, "outside.txt")
            runCatching { RootfsExtractor.extract(archive, root) }
            assertFalse(outside.exists())
            assertTrue(!root.exists() || root.list()?.isEmpty() == true)
        } finally {
            temp.deleteRecursively()
        }
    }
    @Test
    fun stripsSingleRootDirectoryWhenRequested() {
        val temp = Files.createTempDirectory("droidian-strip-test").toFile()
        try {
            val archive = File(temp, "wrapped.tar")
            TarArchiveOutputStream(archive.outputStream()).use { tar ->
                val data = "debian".toByteArray()
                val entry = TarArchiveEntry("debian/etc/os-release")
                entry.size = data.size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(data)
                tar.closeArchiveEntry()
                tar.finish()
            }
            val root = File(temp, "rootfs")
            RootfsExtractor.extract(archive, root, stripComponents = 1)
            assertEquals("debian", File(root, "etc/os-release").readText())
            assertFalse(File(root, "debian").exists())
        } finally {
            temp.deleteRecursively()
        }
    }

}
