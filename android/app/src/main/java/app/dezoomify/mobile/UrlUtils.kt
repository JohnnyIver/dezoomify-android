package app.dezoomify.mobile

import android.net.Uri

object UrlUtils {
    private val pattern = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)

    /** First http(s) link found in [text], without trailing punctuation, or null. */
    fun extract(text: String?): String? {
        val match = pattern.find(text ?: return null)?.value ?: return null
        val url = match.trimEnd('.', ',', ';', ')', ']', '!', '?')
        return url.takeIf { !Uri.parse(it).host.isNullOrBlank() }
    }
}
