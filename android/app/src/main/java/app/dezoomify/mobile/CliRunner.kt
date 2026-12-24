package app.dezoomify.mobile

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Progress reported by the Rust CLI's `--json` events. */
data class CliProgress(val message: String, val percent: Int)

sealed interface CliResult {
    data object Success : CliResult
    data object Cancelled : CliResult
    data class Failure(val message: String) : CliResult
}

/**
 * Runs the dezoomify CLI (shipped as libdezoomify.so so Android lets us execute it).
 * One instance runs one download; [cancel] may be called from any thread.
 */
class CliRunner(private val context: Context) {
    private val process = AtomicReference<Process?>()

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
        process.get()?.destroyForcibly()
    }

    fun run(
        url: String,
        output: File,
        tileCache: File,
        quality: Quality,
        resolution: Resolution,
        onProgress: (CliProgress) -> Unit,
    ): CliResult {
        val binary = File(context.applicationInfo.nativeLibraryDir, "libdezoomify.so")
        if (!binary.canExecute()) return CliResult.Failure("Motor do dezoomify não encontrado no app")

        tileCache.mkdirs()
        val command = buildList {
            add(binary.absolutePath)
            add("--json")
            addAll(resolution.args)
            add("--compression"); add(quality.compression.toString())
            add("--retries"); add("5")
            // Few parallel tiles: measured peak RAM stays under 0.1 GB even for gigapixel images.
            add("-n"); add("4")
            add("--tile-cache"); add(tileCache.absolutePath)
            add("-H"); add("Referer: $url")
            add(url)
            add(output.absolutePath)
        }
        val builder = ProcessBuilder(command).directory(context.cacheDir)
        builder.environment().apply {
            put("SSL_CERT_FILE", CliEnvironment.caBundle(context).absolutePath)
            put("TMPDIR", CliEnvironment.tmpDir(context).absolutePath)
            put("HOME", context.filesDir.absolutePath)
            // Canvases bigger than ~400 MB are kept on disk instead of RAM (see imaging.rs).
            put("DEZOOMIFY_MAX_RAM_MB", MAX_RAM_MB.toString())
        }
        val started = try {
            builder.start()
        } catch (error: Exception) {
            return CliResult.Failure("Não foi possível iniciar o motor: ${error.message}")
        }
        process.set(started)

        val errorTail = ArrayDeque<String>()
        val errorReader = Thread {
            started.errorStream.bufferedReader().forEachLine { line ->
                synchronized(errorTail) {
                    errorTail.addLast(line)
                    if (errorTail.size > 12) errorTail.removeFirst()
                }
            }
        }.apply { isDaemon = true; start() }

        var failure: String? = null
        var completed = false
        var lastPercent = -1
        var lastMessage = ""
        started.inputStream.bufferedReader().forEachLine { line ->
            val event = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
            when (event.optString("kind")) {
                "completed" -> completed = true
                "failed" -> failure = describeError(event.optJSONObject("error"))
                else -> {
                    val progress = progressOf(event) ?: return@forEachLine
                    // Events are very chatty; only report visible changes.
                    if (progress.percent != lastPercent || progress.message != lastMessage) {
                        lastPercent = progress.percent
                        lastMessage = progress.message
                        onProgress(progress)
                    }
                }
            }
        }
        val exit = started.waitFor()
        errorReader.join(1000)
        process.set(null)

        return when {
            cancelled -> CliResult.Cancelled
            exit == 0 && completed && output.exists() -> CliResult.Success
            exit == 137 || exit == 9 -> CliResult.Failure(
                "O Android encerrou o download por falta de memória. Feche outros apps e tente de novo (ou escolha uma resolução menor)."
            )
            else -> CliResult.Failure(
                failure ?: synchronized(errorTail) { errorTail.lastOrNull { it.isNotBlank() } } ?: "O download falhou (código $exit)"
            )
        }
    }

    private fun progressOf(event: JSONObject): CliProgress? {
        val detail = event.optJSONObject("detail") ?: return null
        fun number(key: String) = detail.optString(key).toLongOrNull() ?: 0L
        return when (event.optString("kind")) {
            "started", "discovery" -> CliProgress("Procurando a imagem…", -1)
            "downloading" -> {
                val total = number("total")
                val done = number("acquired")
                if (total > 0) {
                    CliProgress("Baixando blocos $done/$total", (done * 100 / total).toInt().coerceIn(0, 99))
                } else {
                    CliProgress("Baixando blocos…", -1)
                }
            }
            "encoding" -> {
                val total = number("total_pixels")
                val done = number("prepared_pixels")
                if (total > 0) {
                    CliProgress("Montando e comprimindo a imagem", (done * 100 / total).toInt().coerceIn(0, 99))
                } else {
                    CliProgress("Montando e comprimindo a imagem…", -1)
                }
            }
            else -> null
        }
    }

    private fun describeError(error: JSONObject?): String {
        if (error == null) return "O download falhou"
        val cause = error.optJSONObject("cause")
        val kind = error.optString("kind").ifEmpty { cause?.optString("kind").orEmpty() }
        return when (kind) {
            "discovery-failed" -> "Não encontrei uma imagem com zoom nesse link. Abra a página da imagem e copie o endereço dela."
            "tile-failed", "resource" -> "Falha ao baixar os blocos da imagem (o site recusou ou a conexão caiu). Tente de novo: o que já baixou é reaproveitado."
            "cancelled" -> "Cancelado"
            else -> error.optString("detail").lineSequence().firstOrNull { it.isNotBlank() }?.trim()
                ?: "O download falhou ($kind)"
        }
    }
}

/** RAM the engine may assume when composing an image; keeps the app well under 1 GB. */
private const val MAX_RAM_MB = 512

object CliEnvironment {
    fun caBundle(context: Context): File {
        val target = File(context.filesDir, "cacert.pem")
        if (!target.exists()) {
            context.assets.open("cacert.pem").use { input -> target.outputStream().use { input.copyTo(it) } }
        }
        return target
    }

    fun tmpDir(context: Context): File = File(context.cacheDir, "tmp").apply { mkdirs() }

    fun jobsDir(context: Context): File = File(context.cacheDir, "jobs").apply { mkdirs() }

    fun tilesDir(context: Context): File = File(context.cacheDir, "tiles").apply { mkdirs() }

    /** Removes staging files and tile caches older than [maxAgeMs]; 0 removes everything. */
    fun cleanCaches(context: Context, maxAgeMs: Long): Long {
        var freed = 0L
        val limit = System.currentTimeMillis() - maxAgeMs
        for (dir in listOf(jobsDir(context), tilesDir(context), tmpDir(context))) {
            dir.listFiles()?.forEach { entry ->
                if (maxAgeMs == 0L || entry.lastModified() < limit) {
                    freed += entry.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
                    entry.deleteRecursively()
                }
            }
        }
        return freed
    }
}
