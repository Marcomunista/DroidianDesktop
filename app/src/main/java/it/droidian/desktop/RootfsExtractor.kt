package it.droidian.desktop

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Extracts ordinary files, directories and links from tar, tar.gz and tar.xz.
 * Device nodes and FIFOs are deliberately omitted: PRoot environments should
 * bind Android's /dev instead of creating device nodes in app storage.
 */
object RootfsExtractor {
    data class Result(val files: Int, val directories: Int, val links: Int, val skippedSpecial: Int)

    fun extract(archive: File, destination: File, stripComponents: Int = 0): Result {
        require(stripComponents >= 0) { "stripComponents non può essere negativo." }
        require(archive.isFile && archive.length() > 0) { "Archivio non valido." }
        if (destination.exists()) destination.deleteRecursively()
        require(destination.mkdirs()) { "Impossibile creare la directory rootfs." }

        val root = destination.canonicalFile.toPath()
        val pendingHardLinks = mutableListOf<Pair<Path, Path>>()
        val pendingDirectoryModes = mutableListOf<Pair<Path, Int>>()
        val pendingSymbolicLinks = mutableListOf<Triple<Path, Path, String>>()
        var files = 0
        var directories = 0
        var links = 0
        var skipped = 0

        try {
            openTar(archive).use { tar ->
                while (true) {
                    val entry = tar.nextTarEntry ?: break
                    val output = safePath(root, entry.name, stripComponents) ?: continue
                    if (output == root && !entry.isDirectory) error("Voce root non valida nell'archivio: ${entry.name}")
                    when {
                        entry.isDirectory -> {
                            Files.createDirectories(output)
                            pendingDirectoryModes += output to (entry.mode and 0xfff)
                            directories++
                        }
                        entry.isSymbolicLink -> {
                            // Create links only after all regular entries have been extracted.
                            // This prevents a malicious link from redirecting later file writes.
                            val rawTarget = Paths.get(entry.linkName)
                            val resolved = if (rawTarget.isAbsolute) {
                                root.resolve(rawTarget.toString().removePrefix("/")).normalize()
                            } else {
                                output.parent.resolve(rawTarget).normalize()
                            }
                            require(resolved.startsWith(root)) { "Link simbolico fuori dal rootfs: ${entry.name}" }
                            pendingSymbolicLinks += Triple(output, resolved, entry.name)
                            links++
                        }
                        entry.isLink -> {
                            val target = safePath(root, entry.linkName, stripComponents)
                                ?: error("Destinazione hardlink non valida dopo stripComponents: ${entry.linkName}")
                            Files.createDirectories(output.parent)
                            pendingHardLinks += output to target
                            links++
                        }
                        entry.isFile -> {
                            Files.createDirectories(output.parent)
                            Files.newOutputStream(output).use { out ->
                                val buffer = ByteArray(64 * 1024)
                                var remaining = entry.size
                                while (remaining > 0) {
                                    val read = tar.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                    if (read < 0) error("Archivio troncato durante ${entry.name}")
                                    out.write(buffer, 0, read)
                                    remaining -= read
                                }
                            }
                            runCatching { Os.chmod(output.toString(), entry.mode and 0xfff) }
                            files++
                        }
                        else -> skipped++
                    }
                }
            }

            pendingHardLinks.forEach { (link, target) ->
                require(target.startsWith(root)) { "Destinazione hardlink fuori dal rootfs: $target" }
                require(Files.exists(target)) { "Destinazione hardlink mancante: $target" }
                Files.createDirectories(link.parent)
                Files.createLink(link, target)
            }
            pendingSymbolicLinks.forEach { (link, target, entryName) ->
                require(!Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    "Percorso link già esistente: $entryName"
                }
                Files.createDirectories(link.parent)
                val relativeTarget = link.parent.relativize(target).toString()
                Os.symlink(relativeTarget, link.toString())
            }
            pendingDirectoryModes.sortedByDescending { it.first.nameCount }.forEach { (path, mode) ->
                runCatching { Os.chmod(path.toString(), mode) }
            }
            return Result(files, directories, links, skipped)
        } catch (e: Exception) {
            destination.deleteRecursively()
            throw e
        }
    }

    private fun safePath(root: Path, name: String, stripComponents: Int): Path? {
        val relative = Paths.get(name)
        require(!relative.isAbsolute) { "Percorso assoluto non consentito nell'archivio: $name" }
        require(relative.none { it.toString() == ".." }) { "Percorso con '..' non consentito nell'archivio: $name" }
        val parts = relative.normalize().map { it.toString() }.filter { it.isNotEmpty() && it != "." }
        if (parts.size <= stripComponents) return null
        var result = root
        parts.drop(stripComponents).forEach { result = result.resolve(it) }
        result = result.normalize()
        require(result.startsWith(root)) { "Percorso non valido nell'archivio: $name" }
        return result
    }

    private fun openTar(file: File): TarArchiveInputStream {
        val buffered = BufferedInputStream(FileInputStream(file))
        buffered.mark(8)
        val magic = ByteArray(6)
        val count = buffered.read(magic)
        buffered.reset()
        val decoded: InputStream = when {
            count >= 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte() ->
                GzipCompressorInputStream(buffered)
            count >= 6 && magic.contentEquals(byteArrayOf(0xfd.toByte(), 0x37, 0x7a, 0x58, 0x5a, 0x00)) ->
                XZCompressorInputStream(buffered)
            else -> buffered
        }
        return TarArchiveInputStream(decoded)
    }
}
