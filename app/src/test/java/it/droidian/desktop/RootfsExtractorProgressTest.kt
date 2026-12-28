package it.droidian.desktop

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootfsExtractorProgressTest {
    @Test
    fun reportsMonotonicProgressAndCompletesAtOneHundredPercent() {
        val temp = Files.createTempDirectory("rootfs-progress").toFile()
        val archive = File(temp, "rootfs.tar")
        val destination = File(temp, "rootfs")
        val payload = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val events = mutableListOf<RootfsExtractor.Progress>()

        try {
            TarArchiveOutputStream(FileOutputStream(archive)).use { tar ->
                val entry = TarArchiveEntry("root/usr/share/droidian-progress-test")
                entry.size = payload.size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(payload)
                tar.closeArchiveEntry()
            }

            val result = RootfsExtractor.extract(
                archive,
                destination,
                stripComponents = 1,
                onProgress = { events += it }
            )

            assertEquals(1, result.files)
            assertTrue(events.isNotEmpty())
            assertEquals(1f, events.last().fraction, 0.001f)
            assertTrue(events.zipWithNext().all { (before, after) ->
                after.bytesRead >= before.bytesRead &&
                    after.entriesProcessed >= before.entriesProcessed
            })
            assertTrue(File(destination, "usr/share/droidian-progress-test").isFile)
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun failedExtractionRemovesPartialRootfs() {
        val temp = Files.createTempDirectory("rootfs-progress-failure").toFile()
        val archive = File(temp, "invalid.tar")
        val destination = File(temp, "rootfs")
        try {
            TarArchiveOutputStream(FileOutputStream(archive)).use { tar ->
                val entry = TarArchiveEntry("../escape")
                entry.size = 0
                tar.putArchiveEntry(entry)
                tar.closeArchiveEntry()
            }
            val result = runCatching {
                RootfsExtractor.extract(archive, destination, onProgress = {})
            }
            assertFalse(result.isSuccess)
            assertFalse(destination.exists())
        } finally {
            temp.deleteRecursively()
        }
    }
}
