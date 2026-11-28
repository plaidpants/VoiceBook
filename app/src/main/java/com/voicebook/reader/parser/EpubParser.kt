package com.voicebook.reader.parser

import android.util.Xml
import com.voicebook.reader.model.BookFormat
import com.voicebook.reader.model.ParsedBook
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

object EpubParser {

    fun parse(id: String, fallbackTitle: String, inputStream: InputStream): ParsedBook {
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    entries[entry.name] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val opfPath = findOpfPath(entries)
            ?: return TextSegmenter.buildParsedBook(
                id = id,
                title = fallbackTitle,
                author = "Unknown Author",
                format = BookFormat.EPUB,
                rawChapters = extractFallbackHtmlChapters(entries)
            )

        val opfBytes = entries[opfPath] ?: entries.entries.firstOrNull {
            it.key.equals(opfPath, ignoreCase = true)
        }?.value

        if (opfBytes == null) {
            return TextSegmenter.buildParsedBook(
                id = id,
                title = fallbackTitle,
                author = "Unknown Author",
                format = BookFormat.EPUB,
                rawChapters = extractFallbackHtmlChapters(entries)
            )
        }

        val opfDir = opfPath.substringBeforeLast('/', "")
        val opfData = parseOpf(opfBytes)

        val title = opfData.title.ifBlank { fallbackTitle }
        val author = opfData.author.ifBlank { "Unknown Author" }

        val rawChapters = mutableListOf<RawChapter>()
        for (itemId in opfData.spineIds) {
            val href = opfData.manifest[itemId] ?: continue
            val resolvedPath = resolveRelativePath(opfDir, href)
            val htmlBytes = findEntryBytes(entries, resolvedPath) ?: continue
            val html = htmlBytes.toString(StandardCharsets.UTF_8)
            val (heading, paragraphs) = extractTextFromHtml(html)
            if (paragraphs.isNotEmpty()) {
                val chapterTitle = heading.ifBlank { "Section ${rawChapters.size + 1}" }
                rawChapters.add(RawChapter(title = chapterTitle, paragraphs = paragraphs))
            }
        }

        if (rawChapters.isEmpty()) {
            rawChapters.addAll(extractFallbackHtmlChapters(entries))
        }

        return TextSegmenter.buildParsedBook(
            id = id,
            title = title,
            author = author,
            format = BookFormat.EPUB,
            rawChapters = rawChapters
        )
    }

    private fun findOpfPath(entries: Map<String, ByteArray>): String? {
        val containerBytes = entries["META-INF/container.xml"] ?: return entries.keys.firstOrNull {
            it.endsWith(".opf", ignoreCase = true)
        }
        return runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(ByteArrayInputStream(containerBytes), null)
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG && parser.name.endsWith("rootfile")) {
                    val fullPath = parser.getAttributeValue(null, "full-path")
                    if (!fullPath.isNullOrBlank()) return@runCatching fullPath
                }
                eventType = parser.next()
            }
            null
        }.getOrNull() ?: entries.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
    }

    private data class OpfData(
        val title: String,
        val author: String,
        val manifest: Map<String, String>,
        val spineIds: List<String>
    )

    private fun parseOpf(opfBytes: ByteArray): OpfData {
        var title = ""
        var author = ""
        val manifest = mutableMapOf<String, String>()
        val spineIds = mutableListOf<String>()

        runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(ByteArrayInputStream(opfBytes), null)

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    val tag = parser.name.substringAfter(':').lowercase()
                    when (tag) {
                        "title" -> if (title.isBlank()) title = parser.nextText().trim()
                        "creator" -> if (author.isBlank()) author = parser.nextText().trim()
                        "item" -> {
                            val id = parser.getAttributeValue(null, "id")
                            val href = parser.getAttributeValue(null, "href")
                            val mediaType = parser.getAttributeValue(null, "media-type").orEmpty()
                            if (!id.isNullOrBlank() && !href.isNullOrBlank()) {
                                if (mediaType.isBlank() || mediaType.contains("html") || mediaType.contains("xml")) {
                                    manifest[id] = href
                                }
                            }
                        }
                        "itemref" -> {
                            val idref = parser.getAttributeValue(null, "idref")
                            val linear = parser.getAttributeValue(null, "linear")
                            if (!idref.isNullOrBlank() && linear != "no") {
                                spineIds.add(idref)
                            }
                        }
                    }
                }
                eventType = parser.next()
            }
        }

        return OpfData(title, author, manifest, spineIds)
    }

    private fun resolveRelativePath(baseDir: String, href: String): String {
        val cleanHref = href.substringBefore('#')
        val decoded = runCatching {
            URLDecoder.decode(cleanHref, StandardCharsets.UTF_8.name())
        }.getOrDefault(cleanHref)
        val combined = if (baseDir.isBlank()) decoded else "$baseDir/$decoded"
        val parts = mutableListOf<String>()
        for (segment in combined.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(segment)
            }
        }
        return parts.joinToString("/")
    }

    private fun findEntryBytes(entries: Map<String, ByteArray>, path: String): ByteArray? {
        return entries[path] ?: entries.entries.firstOrNull {
            it.key.equals(path, ignoreCase = true)
        }?.value
    }

    private fun extractFallbackHtmlChapters(entries: Map<String, ByteArray>): List<RawChapter> {
        return entries.entries
            .filter {
                val lower = it.key.lowercase()
                lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")
            }
            .sortedBy { it.key }
            .mapIndexedNotNull { idx, entry ->
                val (heading, paragraphs) = extractTextFromHtml(entry.value.toString(StandardCharsets.UTF_8))
                if (paragraphs.isEmpty()) null
                else RawChapter(heading.ifBlank { "Section ${idx + 1}" }, paragraphs)
            }
    }

    fun extractTextFromHtml(html: String): Pair<String, List<String>> {
        val withoutNoise = html
            .replace(Regex("(?is)<head[^>]*>.*?</head>"), " ")
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")

        val headingMatch = Regex("(?is)<h[1-3][^>]*>(.*?)</h[1-3]>").find(withoutNoise)
        val heading = headingMatch?.groupValues?.getOrNull(1)
            ?.replace(Regex("<[^>]+>"), " ")
            ?.let(::decodeHtmlEntities)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            .orEmpty()

        val withBreaks = withoutNoise
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|h[1-6]|li|blockquote|section|tr)>"), "\n\n")
            .replace(Regex("(?i)<(p|div|h[1-6]|li|blockquote)[^>]*>"), "\n")
            .replace(Regex("<[^>]+>"), " ")

        val decoded = decodeHtmlEntities(withBreaks)
        val paragraphs = decoded
            .split(Regex("\\n\\s*\\n+"))
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }

        return heading to paragraphs
    }

    private fun decodeHtmlEntities(text: String): String {
        var result = text
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&ldquo;", "\u201C")
            .replace("&rdquo;", "\u201D")
            .replace("&lsquo;", "\u2018")
            .replace("&rsquo;", "\u2019")
            .replace("&mdash;", "\u2014")
            .replace("&ndash;", "\u2013")
            .replace("&hellip;", "\u2026")

        result = Regex("&#(\\d+);").replace(result) { match ->
            match.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: match.value
        }
        result = Regex("&#x([0-9a-fA-F]+);").replace(result) { match ->
            match.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: match.value
        }
        return result
    }
}
