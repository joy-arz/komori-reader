package app.komori.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Element

internal fun Element.httpsReaderImage(): String? =
    if (attr("src").isBlank()) null else absUrl("src").takeIf { it.toHttpUrlOrNull()?.isHttps == true }

/** Look at responsive alternatives only within the image's own slot. */
internal fun Element.httpsIndexedReaderImage(): String? {
    httpsReaderImage()?.let { return it }
    httpsSrcsetImage()?.let { return it }
    val picture = parent()?.takeIf { it.normalName() == "picture" } ?: return null
    val children = picture.children()
    if (children.count { it.normalName() == "img" } != 1) return null
    return children.asSequence().takeWhile { it !== this }
        .filter { it.normalName() == "source" }.firstNotNullOfOrNull { it.httpsSrcsetImage() }
}

private val srcsetDescriptor = Regex("(?:[1-9][0-9]*w|(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)x)")

private fun Element.httpsSrcsetImage(): String? {
    val value = attr("srcset")
    val base = baseUri().toHttpUrlOrNull()
    var pos = 0
    while (pos < value.length) {
        while (pos < value.length && (value[pos].isWhitespace() || value[pos] == ',')) pos++
        val start = pos
        // A comma inside a URL (e.g. a data URI or signed query) is not a separator.
        while (pos < value.length && !value[pos].isWhitespace()) pos++
        if (pos == start) break
        val token = value.substring(start, pos)
        val descriptor = if (token.endsWith(',')) "" else {
            val descriptorStart = pos
            var parentheses = 0
            while (pos < value.length && (value[pos] != ',' || parentheses > 0)) {
                when (value[pos++]) {
                    '(' -> parentheses++
                    ')' -> if (parentheses > 0) parentheses--
                }
            }
            value.substring(descriptorStart, pos).trim()
        }
        if (descriptor.isNotEmpty() && !srcsetDescriptor.matches(descriptor)) continue
        val url = token.trimEnd(',')
        val resolved = url.toHttpUrlOrNull() ?: base?.resolve(url)
        if (resolved?.isHttps == true) return resolved.toString()
    }
    return null
}

/** Validate slots, not distinct URLs. Several elements can represent one responsive page. */
internal fun indexedReaderImages(
    candidates: List<Pair<Int, String?>>,
    firstIndex: Int,
    sourceName: String,
): List<String> {
    val pages = sortedMapOf<Int, String?>()
    for ((index, url) in candidates) {
        if (pages[index] == null) pages[index] = url
    }
    return pages.entries.mapIndexed { offset, (index, url) ->
        if (index != firstIndex + offset || url == null)
            throw ContentFailure("Incomplete page manifest from $sourceName.")
        url
    }
}
