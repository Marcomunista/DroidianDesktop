package it.droidian.desktop

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Performs a conservative sanity check on an extracted Debian ARM64 rootfs.
 * It does not execute guest binaries and never follows absolute symlinks on the
 * Android host filesystem.
 */
object RootfsValidator {
    data class Result(
        val valid: Boolean,
        val shellPath: String?,
        val architecture: String?,
        val message: String
    )

    fun validate(rootfs: File): Result {
        if (!rootfs.isDirectory) return Result(false, null, null, "Directory rootfs assente.")
        val root = rootfs.canonicalFile.toPath()
        val candidates = listOf("bin/bash", "usr/bin/bash", "bin/sh", "usr/bin/sh")
        for (candidate in candidates) {
            val path = resolveInsideRoot(root, root.resolve(candidate)) ?: continue
            if (!Files.isRegularFile(path)) continue
            val machine = readElfMachine(path.toFile()) ?: continue
            return if (machine == EM_AARCH64) {
                Result(true, candidate, "AArch64", "Eseguibile ELF ARM64 individuato: $candidate.")
            } else {
                Result(false, candidate, elfName(machine), "Il rootfs contiene un eseguibile ${elfName(machine)}, non ARM64.")
            }
        }
        return Result(false, null, null, "Non trovo una shell ELF ARM64 valida (bin/bash o bin/sh). Verifica che l'archivio sia un rootfs Debian arm64 completo.")
    }

    private fun resolveInsideRoot(root: Path, initial: Path): Path? {
        var current = initial.normalize()
        if (!current.startsWith(root)) return null
        repeat(40) {
            if (!Files.isSymbolicLink(current)) return if (current.startsWith(root)) current else null
            val target = Files.readSymbolicLink(current)
            current = (if (target.isAbsolute) root.resolve(target.toString().removePrefix("/")) else current.parent.resolve(target)).normalize()
            if (!current.startsWith(root)) return null
        }
        return null
    }

    private fun readElfMachine(file: File): Int? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 20) return@use null
            val ident = ByteArray(6)
            raf.readFully(ident)
            if (ident[0] != 0x7f.toByte() || ident[1] != 'E'.code.toByte() ||
                ident[2] != 'L'.code.toByte() || ident[3] != 'F'.code.toByte()) return@use null
            if (ident[4] != 2.toByte() || ident[5] != 1.toByte()) return@use null // ELF64, little-endian
            raf.seek(18)
            val lo = raf.read()
            val hi = raf.read()
            if (lo < 0 || hi < 0) null else lo or (hi shl 8)
        }
    }.getOrNull()

    private fun elfName(machine: Int): String = when (machine) {
        3 -> "ELF x86"
        40 -> "ELF ARM 32-bit"
        62 -> "ELF x86_64"
        183 -> "ELF AArch64"
        else -> "ELF machine=$machine"
    }

    private const val EM_AARCH64 = 183
}
