package app.dezoomify.mobile

import android.content.Context
import android.net.Uri

/** How the saved image is encoded. [compression] is the CLI's `--compression` value. */
enum class Quality(val label: String, val hint: String, val extension: String, val mime: String, val compression: Int) {
    HIGH(
        "Alta (recomendado)",
        "JPEG 95, sem subamostragem de cor. Visualmente idêntico ao original, ~10x menor que PNG.",
        "jpg", "image/jpeg", 5,
    ),
    ECONOMY(
        "Econômica",
        "JPEG 88. Ainda ótima para ver na tela; arquivos menores ainda.",
        "jpg", "image/jpeg", 12,
    ),
    LOSSLESS(
        "Sem perdas (PNG)",
        "Pixels exatos, sem nenhuma perda. Arquivos bem grandes.",
        "png", "image/png", 40,
    ),
}

/** Upper bound for the image size; huge images need several GB of RAM to stitch. */
enum class Resolution(val label: String, val args: List<String>) {
    MAX("Máxima disponível", listOf("--largest")),
    UP_TO_20K("Até 20.000 px", listOf("--max-width", "20000", "--max-height", "20000")),
    UP_TO_10K("Até 10.000 px", listOf("--max-width", "10000", "--max-height", "10000")),
    UP_TO_5K("Até 5.000 px", listOf("--max-width", "5000", "--max-height", "5000")),
}

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("dezoomify", Context.MODE_PRIVATE)

    /** Folder picked by the user through the system file picker (a SAF tree). */
    var treeUri: Uri?
        get() = sp.getString("tree", null)?.let(Uri::parse)
        set(value) = sp.edit().putString("tree", value?.toString()).apply()

    var quality: Quality
        get() = runCatching { Quality.valueOf(sp.getString("quality", null) ?: "") }.getOrDefault(Quality.HIGH)
        set(value) = sp.edit().putString("quality", value.name).apply()

    var resolution: Resolution
        get() = runCatching { Resolution.valueOf(sp.getString("resolution", null) ?: "") }.getOrDefault(Resolution.MAX)
        set(value) = sp.edit().putString("resolution", value.name).apply()

    var autoDownload: Boolean
        get() = sp.getBoolean("auto", true)
        set(value) = sp.edit().putBoolean("auto", value).apply()

    /** Last link already handled from the clipboard, so a link is not downloaded twice. */
    var lastClipUrl: String?
        get() = sp.getString("lastClip", null)
        set(value) = sp.edit().putString("lastClip", value).apply()
}
