package dev.opendroid.app.data.tools

import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

data class SearchResult(
    val title: String,
    val url: String,
    val snippet: String,
)

private const val WEB_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

private const val WEB_TRUNCATED_MARKER = "…[truncated]"
private const val WEB_MAX_BODY_BYTES = 512 * 1024
private const val WEB_DEFAULT_SEARCH_COUNT = 5
private const val WEB_MAX_SEARCH_COUNT = 20
private const val WEB_DEFAULT_MAX_CHARS = 12000

private val WEB_ANCHOR_REGEX = Regex(
    "<a\\b([^>]*)>(.*?)</a\\s*>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val WEB_ANY_TAG_REGEX = Regex("<[^>]*>")
private val WEB_COMMENT_REGEX = Regex(
    "<!--.*?-->",
    setOf(RegexOption.DOT_MATCHES_ALL),
)
private val WEB_SCRIPT_REGEX = Regex(
    "<script\\b[^>]*>.*?</script\\s*>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val WEB_STYLE_REGEX = Regex(
    "<style\\b[^>]*>.*?</style\\s*>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val WEB_BR_REGEX = Regex("<br\\b[^>]*>", RegexOption.IGNORE_CASE)
private val WEB_BLOCK_REGEX = Regex("</?(?:p|li|div)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val WEB_TITLE_REGEX = Regex(
    "<title\\b[^>]*>(.*?)</title\\s*>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val WEB_SNIPPET_ELEMENT_REGEX = Regex(
    """<[^>]*\bclass\s*=\s*(["'])[^"']*\b(?:result__snippet|result-snippet)\b[^"']*\1[^>]*>(.*?)</[^>]+>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val WEB_ENTITY_REGEX = Regex("&(#x[0-9a-fA-F]+|#X[0-9a-fA-F]+|#[0-9]+|[A-Za-z]+);")
private val WEB_WHITESPACE_REGEX = Regex("[\\s\u00A0]+")
private val WEB_INLINE_SPACE_REGEX = Regex("[ \\t\u00A0\\u000B\\u000C]+")
private val WEB_BLANK_LINES_REGEX = Regex("\\n{3,}")

private enum class WebAnchorKind { TITLE, SNIPPET }

private data class WebParsedAnchor(
    val kind: WebAnchorKind,
    val title: String = "",
    val url: String = "",
    val snippet: String = "",
    val start: Int = 0,
    val end: Int = 0,
)

private fun webHtmlUnescape(text: String): String {
    if ('&' !in text) return text
    return WEB_ENTITY_REGEX.replace(text) { match ->
        val entity = match.groupValues[1]
        if (entity.startsWith("#")) {
            val codePoint: Int? = if (entity.length > 2 && (entity[1] == 'x' || entity[1] == 'X')) {
                entity.substring(2).toIntOrNull(16)
            } else {
                entity.substring(1).toIntOrNull()
            }
            if (codePoint != null && codePoint in 1..0x10FFFF && codePoint !in 0xD800..0xDFFF) {
                String(Character.toChars(codePoint))
            } else {
                match.value
            }
        } else {
            when (entity.lowercase()) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                "copy" -> "©"
                "reg" -> "®"
                "trade" -> "™"
                "hellip" -> "…"
                "mdash" -> "—"
                "ndash" -> "–"
                "laquo" -> "«"
                "raquo" -> "»"
                "times" -> "×"
                "divide" -> "÷"
                "plusmn" -> "±"
                "deg" -> "°"
                "middot" -> "·"
                "bull" -> "•"
                else -> match.value
            }
        }
    }
}

private fun webStripTags(html: String): String = WEB_ANY_TAG_REGEX.replace(html, "")

private fun webCleanInlineText(html: String): String =
    webHtmlUnescape(webStripTags(html)).replace(WEB_WHITESPACE_REGEX, " ").trim()

private fun webAttrValue(attrs: String, name: String): String? {
    val regex = Regex(
        "(?i)\\b" + Regex.escape(name) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'`=<>]+))",
    )
    val match = regex.find(attrs) ?: return null
    return match.groups[1]?.value ?: match.groups[2]?.value ?: match.groups[3]?.value
}

private fun webPercentDecode(value: String): String {
    if ('%' !in value) return value
    val bytes = ByteArrayOutputStream(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '%' && i + 2 < value.length) {
            val decoded = value.substring(i + 1, i + 3).toIntOrNull(16)
            if (decoded != null) {
                bytes.write(decoded)
                i += 3
                continue
            }
        }
        val codePoint = value.codePointAt(i)
        bytes.write(String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8))
        i += Character.charCount(codePoint)
    }
    return String(bytes.toByteArray(), Charsets.UTF_8)
}

private fun webDecodeDdgHref(rawHref: String): String {
    val href = webHtmlUnescape(rawHref).trim()
    if (href.isEmpty()) return ""
    val marker = "uddg="
    val markerIndex = href.indexOf(marker, ignoreCase = true)
    if (markerIndex >= 0) {
        val start = markerIndex + marker.length
        val nextAmp = href.indexOf('&', start)
        val end = if (nextAmp < 0) href.length else nextAmp
        val decoded = webPercentDecode(href.substring(start, end))
        if (decoded.isNotBlank()) return decoded
    }
    return if (href.startsWith("//")) "https:$href" else href
}

private fun webTruncateWithMarker(text: String, maxChars: Int): String {
    if (maxChars <= 0) return ""
    if (text.length <= maxChars) return text
    if (maxChars <= WEB_TRUNCATED_MARKER.length) return text.take(maxChars)
    val prefix = text.take(maxChars - WEB_TRUNCATED_MARKER.length).trimEnd()
    return if (prefix.isEmpty()) WEB_TRUNCATED_MARKER else prefix + WEB_TRUNCATED_MARKER
}

fun parseDdgResults(html: String, limit: Int): List<SearchResult> {
    if (limit <= 0 || html.isBlank()) return emptyList()

    val classicAnchors = mutableListOf<WebParsedAnchor>()
    val liteAnchors = mutableListOf<WebParsedAnchor>()

    for (match in WEB_ANCHOR_REGEX.findAll(html)) {
        val attrs = match.groupValues[1]
        val inner = match.groupValues[2]
        val classTokens = webAttrValue(attrs, "class")
            ?.split(WEB_WHITESPACE_REGEX)
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val start = match.range.first
        val end = match.range.last + 1

        if ("result__a" in classTokens) {
            classicAnchors += WebParsedAnchor(
                kind = WebAnchorKind.TITLE,
                title = webCleanInlineText(inner),
                url = webDecodeDdgHref(webAttrValue(attrs, "href").orEmpty()),
                start = start,
                end = end,
            )
        }
        if ("result__snippet" in classTokens) {
            classicAnchors += WebParsedAnchor(
                kind = WebAnchorKind.SNIPPET,
                snippet = webCleanInlineText(inner),
                start = start,
                end = end,
            )
        }
        if ("result-link" in classTokens) {
            liteAnchors += WebParsedAnchor(
                kind = WebAnchorKind.TITLE,
                title = webCleanInlineText(inner),
                url = webDecodeDdgHref(webAttrValue(attrs, "href").orEmpty()),
                start = start,
                end = end,
            )
        }
        if ("result-snippet" in classTokens) {
            liteAnchors += WebParsedAnchor(
                kind = WebAnchorKind.SNIPPET,
                snippet = webCleanInlineText(inner),
                start = start,
                end = end,
            )
        }
    }

    val anchors = if (classicAnchors.any { it.kind == WebAnchorKind.TITLE }) classicAnchors else liteAnchors
    if (anchors.none { it.kind == WebAnchorKind.TITLE }) return emptyList()

    val titleIndices = anchors.indices.filter { anchors[it].kind == WebAnchorKind.TITLE }
    val results = mutableListOf<SearchResult>()
    val seenUrls = mutableSetOf<String>()

    for ((position, titleIndex) in titleIndices.withIndex()) {
        if (results.size >= limit) break
        val titleAnchor = anchors[titleIndex]
        if (titleAnchor.title.isBlank()) continue
        if (titleAnchor.url.isNotBlank() && !seenUrls.add(titleAnchor.url)) continue

        val nextTitleIndex = titleIndices.getOrNull(position + 1)
        val nextTitleStart = if (nextTitleIndex != null) anchors[nextTitleIndex].start else html.length
        var snippet = anchors
            .subList(titleIndex + 1, nextTitleIndex ?: anchors.size)
            .firstOrNull { it.kind == WebAnchorKind.SNIPPET }
            ?.snippet
            .orEmpty()

        if (snippet.isBlank() && titleAnchor.end < nextTitleStart) {
            val slice = html.substring(titleAnchor.end, nextTitleStart)
            val snippetMatch = WEB_SNIPPET_ELEMENT_REGEX.find(slice)
            if (snippetMatch != null) {
                snippet = webCleanInlineText(snippetMatch.groupValues[2])
            }
        }

        results += SearchResult(
            title = titleAnchor.title,
            url = titleAnchor.url,
            snippet = snippet,
        )
    }

    return results
}

fun htmlToText(html: String, maxChars: Int): String {
    if (maxChars <= 0 || html.isEmpty()) return ""

    var text = html
    text = WEB_COMMENT_REGEX.replace(text, " ")
    text = WEB_SCRIPT_REGEX.replace(text, " ")
    text = WEB_STYLE_REGEX.replace(text, " ")
    text = WEB_BR_REGEX.replace(text, "\n")
    text = WEB_BLOCK_REGEX.replace(text, "\n")
    text = webStripTags(text)
    text = webHtmlUnescape(text)
    text = text.replace("\r\n", "\n").replace('\r', '\n')

    text = text.lines().joinToString("\n") { line ->
        line.replace(WEB_INLINE_SPACE_REGEX, " ").trim()
    }
    text = WEB_BLANK_LINES_REGEX.replace(text, "\n\n").trim()

    return webTruncateWithMarker(text, maxChars)
}

private fun webExtractTitle(html: String): String {
    val match = WEB_TITLE_REGEX.find(html) ?: return ""
    return webCleanInlineText(match.groupValues[1])
}

private fun Response.webReadBodyCapped(maxBytes: Int = WEB_MAX_BODY_BYTES): String {
    val body = body ?: return ""
    val source = body.source()
    val buffer = Buffer()
    while (buffer.size < maxBytes) {
        val toRead = minOf(8192L, maxBytes - buffer.size)
        val read = source.read(buffer, toRead)
        if (read == -1L) break
    }
    return buffer.readUtf8()
}

private fun JsonObject.webStringArg(vararg names: String): String? {
    for (name in names) {
        val primitive = this[name] as? JsonPrimitive ?: continue
        if (primitive.isString) return primitive.content
        if (primitive.content != "null") return primitive.content
    }
    return null
}

private fun JsonObject.webIntArg(vararg names: String, defaultValue: Int): Int {
    for (name in names) {
        val primitive = this[name] as? JsonPrimitive ?: continue
        val parsed = primitive.content.trim().toIntOrNull()
            ?: primitive.content.trim().toDoubleOrNull()?.toInt()
        if (parsed != null) return parsed
    }
    return defaultValue
}

class WebTools(
    private val client: OkHttpClient = OkHttpClient(),
) : ToolExecutor {

    private val http: OkHttpClient = client.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    override suspend fun execute(invocation: ToolInvocation): ToolOutcome {
        return try {
            withContext(Dispatchers.IO) {
                dispatch(invocation)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolOutcome.Err("${invocation.name} failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun dispatch(invocation: ToolInvocation): ToolOutcome =
        when (invocation.name.trim().lowercase()) {
            "web_search" -> doSearch(invocation.arguments)
            "web_fetch" -> doFetch(invocation.arguments)
            else -> ToolOutcome.Err("unknown tool: ${invocation.name}")
        }

    private fun doSearch(arguments: JsonObject): ToolOutcome {
        val query = arguments.webStringArg("query", "q")?.trim().orEmpty()
        if (query.isBlank()) {
            return ToolOutcome.Err("web_search: missing 'query' argument")
        }
        val count = arguments
            .webIntArg("count", "limit", "maxResults", defaultValue = WEB_DEFAULT_SEARCH_COUNT)
            .coerceIn(1, WEB_MAX_SEARCH_COUNT)

        val url = HttpUrl.Builder()
            .scheme("https")
            .host("html.duckduckgo.com")
            .encodedPath("/html/")
            .addQueryParameter("q", query)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                ToolOutcome.Err("web_search failed: HTTP ${response.code} for query \"$query\"")
            } else {
                val html = response.webReadBodyCapped()
                val results = parseDdgResults(html, count)
                if (results.isEmpty()) {
                    ToolOutcome.Err("web_search: no results for query \"$query\"")
                } else {
                    ToolOutcome.Ok(
                        results.mapIndexed { index, result ->
                            buildString {
                                append("${index + 1}. ${result.title}")
                                append("\n   ${result.url}")
                                if (result.snippet.isNotBlank()) {
                                    append("\n   ${result.snippet}")
                                }
                            }
                        }.joinToString("\n"),
                    )
                }
            }
        }
    }

    private fun doFetch(arguments: JsonObject): ToolOutcome {
        val rawUrl = arguments.webStringArg("url", "href", "link")?.trim().orEmpty()
        if (rawUrl.isBlank()) {
            return ToolOutcome.Err("web_fetch: missing 'url' argument")
        }
        val url = rawUrl.toHttpUrlOrNull()
            ?: return ToolOutcome.Err(
                "web_fetch: invalid URL '$rawUrl' (only http/https URLs are supported)",
            )
        if (url.scheme != "http" && url.scheme != "https") {
            return ToolOutcome.Err(
                "web_fetch: unsupported URL scheme '${url.scheme}' (only http/https URLs are supported)",
            )
        }

        val maxChars = arguments
            .webIntArg("maxChars", "max_chars", "maxLength", defaultValue = WEB_DEFAULT_MAX_CHARS)
            .coerceIn(1, WEB_MAX_BODY_BYTES)

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,application/json;q=0.8,*/*;q=0.5")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                ToolOutcome.Err("web_fetch failed: HTTP ${response.code} for $url")
            } else {
                val contentType = (
                    response.header("Content-Type")
                        ?: response.body?.contentType()?.toString()
                        ?: ""
                    ).lowercase()
                val raw = response.webReadBodyCapped()
                val trimmedStart = raw.trimStart()
                val looksHtml = trimmedStart.startsWith("<!doctype html", ignoreCase = true) ||
                    trimmedStart.startsWith("<html", ignoreCase = true) ||
                    trimmedStart.startsWith("<head", ignoreCase = true) ||
                    trimmedStart.startsWith("<body", ignoreCase = true) ||
                    (trimmedStart.startsWith("<") && raw.contains("</html>", ignoreCase = true))
                val isHtml = contentType.contains("text/html") ||
                    contentType.contains("application/xhtml+xml") ||
                    (contentType.isEmpty() && looksHtml)
                val isTextual = contentType.isEmpty() ||
                    contentType.startsWith("text/") ||
                    contentType.contains("json") ||
                    contentType.contains("xml") ||
                    contentType.contains("javascript") ||
                    contentType.contains("ecmascript")

                when {
                    isHtml -> {
                        val title = webExtractTitle(raw)
                        val withoutTitle = WEB_TITLE_REGEX.replace(raw, " ")
                        val bodyText = htmlToText(withoutTitle, Int.MAX_VALUE)
                        val combined = when {
                            title.isBlank() -> bodyText
                            bodyText.isBlank() -> title
                            bodyText.startsWith(title) -> bodyText
                            else -> "$title\n\n$bodyText"
                        }
                        val text = webTruncateWithMarker(combined, maxChars)
                        if (text.isBlank()) {
                            ToolOutcome.Err("web_fetch: empty response from $url")
                        } else {
                            ToolOutcome.Ok(text)
                        }
                    }
                    isTextual -> {
                        val text = webTruncateWithMarker(raw, maxChars)
                        if (text.isBlank()) {
                            ToolOutcome.Err("web_fetch: empty response from $url")
                        } else {
                            ToolOutcome.Ok(text)
                        }
                    }
                    else -> ToolOutcome.Err(
                        "web_fetch: unsupported content-type '$contentType' (HTTP ${response.code}) for $url",
                    )
                }
            }
        }
    }
}
