package app.dezoomify.mobile

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File

/**
 * The destination is a "Dezoomify" subfolder inside the folder the user picked.
 * Clearing only ever touches that subfolder, never the folder the user chose.
 */
object Storage {
    const val SUBFOLDER = "Dezoomify"

    fun targetDir(context: Context, tree: Uri): DocumentFile? {
        val root = DocumentFile.fromTreeUri(context, tree) ?: return null
        if (!root.exists() || !root.canWrite()) return null
        return root.findFile(SUBFOLDER)?.takeIf { it.isDirectory } ?: root.createDirectory(SUBFOLDER)
    }

    /** Human readable location, such as "Pictures/Dezoomify". */
    fun describe(tree: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return SUBFOLDER
        val path = id.substringAfter(':', "").trim('/')
        return if (path.isEmpty()) SUBFOLDER else "$path/$SUBFOLDER"
    }

    data class Stats(val files: Int, val bytes: Long)

    fun stats(dir: DocumentFile): Stats {
        var files = 0
        var bytes = 0L
        for (child in dir.listFiles()) {
            if (child.isFile) {
                files++
                bytes += child.length()
            }
        }
        return Stats(files, bytes)
    }

    /** Deletes everything inside [dir]; returns how many entries could not be deleted. */
    fun clear(dir: DocumentFile): Int {
        var failed = 0
        for (child in dir.listFiles()) {
            if (!deleteTree(child)) failed++
        }
        return failed
    }

    private fun deleteTree(file: DocumentFile): Boolean {
        if (file.isDirectory) file.listFiles().forEach { deleteTree(it) }
        return file.delete()
    }

    /** Streams [source] into a new file inside [dir]; returns its final name. */
    fun importFile(
        context: Context,
        source: File,
        dir: DocumentFile,
        name: String,
        mime: String,
        onProgress: (copied: Long, total: Long) -> Unit,
    ): String {
        val target = dir.createFile(mime, name) ?: error("Não foi possível criar o arquivo na pasta escolhida")
        try {
            val total = source.length()
            var copied = 0L
            var lastReport = 0L
            context.contentResolver.openOutputStream(target.uri, "w")!!.use { out ->
                source.inputStream().buffered(1 shl 20).use { input ->
                    val buffer = ByteArray(1 shl 20)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        copied += read
                        if (copied - lastReport >= (8 shl 20)) {
                            lastReport = copied
                            onProgress(copied, total)
                        }
                    }
                    out.flush()
                }
            }
            onProgress(total, total)
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
        return target.name ?: name
    }
}
