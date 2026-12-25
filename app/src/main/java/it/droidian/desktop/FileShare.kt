package it.droidian.desktop

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.nio.file.Files

/** Copies a SAF-selected Android folder into the private bind directory and back on request. */
object FileShare {
    fun importFromAndroid(context: Context, treeUri: Uri, destination: File): Int {
        destination.deleteRecursively()
        destination.mkdirs()
        val tree = DocumentFile.fromTreeUri(context, treeUri) ?: error("Cartella Android non accessibile.")
        return copyInto(context, tree, destination)
    }

    private fun copyInto(context: Context, source: DocumentFile, target: File): Int {
        var count = 0
        source.listFiles().forEach { child ->
            val safeName = child.name?.replace(Regex("[^A-Za-z0-9._ -]"), "_")?.take(128)?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: return@forEach
            if (Files.isSymbolicLink(child.toPath())) return@forEach
            val canonical = child.canonicalFile
            if (!canonical.toPath().startsWith(source.canonicalFile.toPath())) return@forEach
            if (child.isDirectory) {
                count += copyInto(context, child, File(target, safeName).apply { mkdirs() })
            } else if (child.isFile) {
                val out = File(target, safeName)
                context.contentResolver.openInputStream(child.uri)?.use { input ->
                    out.outputStream().buffered().use { output -> input.copyTo(output) }
                }
                count++
            }
        }
        return count
    }

    fun exportToAndroid(context: Context, source: File, treeUri: Uri): Int {
        val tree = DocumentFile.fromTreeUri(context, treeUri) ?: error("Cartella Android non accessibile.")
        return copyOut(context, source, tree)
    }

    private fun copyOut(context: Context, source: File, target: DocumentFile): Int {
        var count = 0
        source.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                val dir = target.findFile(child.name) ?: target.createDirectory(child.name)
                    ?: error("Impossibile creare la cartella ${child.name}")
                count += copyOut(context, child, dir)
            } else if (child.isFile) {
                target.findFile(child.name)?.delete()
                val out = target.createFile("application/octet-stream", child.name)
                    ?: error("Impossibile creare il file ${child.name}")
                child.inputStream().buffered().use { input ->
                    context.contentResolver.openOutputStream(out.uri, "w")?.buffered()?.use { output ->
                        input.copyTo(output)
                    } ?: error("Impossibile scrivere ${child.name}")
                }
                count++
            }
        }
        return count
    }
}
