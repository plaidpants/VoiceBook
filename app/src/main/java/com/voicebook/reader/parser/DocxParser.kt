package com.voicebook.reader.parser

import android.util.Xml
import com.voicebook.reader.model.BookFormat
import com.voicebook.reader.model.ParsedBook
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * Word (.docx) documents. A .docx is a zip; the text is in word/document.xml as paragraphs (w:p)
 * made of runs (w:r) holding text (w:t). Paragraphs styled as "Title" or "Heading 1" start a new
 * chapter (and are read aloud as its first line). Title/author come from docProps/core.xml.
 *
 * Skipped: tracked deletions (w:delText), field codes (w:instrText), and images.
 */
object DocxParser {

    private const val DOCUMENT = "word/document.xml"

    /** True when the zip bytes are a Word document rather than, say, an EPUB. */
    fun isDocx(bytes: ByteArray): Boolean {
        return try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var e = zis.nextEntry
                var found = false
                while (e != null && !found) {
                    found = e.name == DOCUMENT
                    e = zis.nextEntry
                }
                found
            }
        } catch (t: Throwable) {
            false
        }
    }

    fun parse(id: String, fallbackTitle: String, bytes: ByteArray): ParsedBook {
        val wanted = setOf(DOCUMENT, "word/styles.xml", "docProps/core.xml")
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                if (!e.isDirectory && e.name in wanted) entries[e.name] = zis.readBytes()
                e = zis.nextEntry
            }
        }
        val document = entries[DOCUMENT] ?: throw IllegalStateException("This .docx has no document body.")
        val headingStyles = entries["word/styles.xml"]?.let { chapterStyleIds(it) } ?: DEFAULT_CHAPTER_STYLES
        val (docTitle, docAuthor) = entries["docProps/core.xml"]?.let { coreProps(it) } ?: ("" to "")

        val chapters = mutableListOf<RawChapter>()
        var currentTitle: String? = null
        var current = mutableListOf<String>()
        fun flush() {
            if (current.isNotEmpty()) {
                chapters.add(RawChapter(title = currentTitle ?: docTitle.ifBlank { fallbackTitle }, paragraphs = current))
            }
            current = mutableListOf()
        }

        for ((style, outline, text) in paragraphs(document)) {
            if (text.isBlank()) continue
            val isChapterHeading = (style != null && style in headingStyles) || outline == 0
            if (isChapterHeading && text.length <= 200) {
                flush()
                currentTitle = text
            }
            current.add(text)
        }
        flush()
        if (chapters.isEmpty()) throw IllegalStateException("No readable text found in this document.")

        return TextSegmenter.buildParsedBook(
            id = id,
            title = docTitle.ifBlank { fallbackTitle },
            author = docAuthor.ifBlank { "Word Document" },
            format = BookFormat.DOCX,
            rawChapters = chapters
        )
    }

    private data class Para(val styleId: String?, val outlineLevel: Int?, val text: String)

    private fun local(name: String) = name.substringAfter(':')

    private fun newParser(bytes: ByteArray): XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setInput(ByteArrayInputStream(bytes), "UTF-8")
    }

    private fun paragraphs(xml: ByteArray): List<Para> {
        val out = ArrayList<Para>()
        val p = newParser(xml)
        var depthInPara = 0
        var style: String? = null
        var outline: Int? = null
        val sb = StringBuilder()
        var inText = false
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (local(p.name)) {
                    "p" -> {
                        depthInPara++
                        if (depthInPara == 1) { style = null; outline = null; sb.setLength(0) }
                    }
                    "pStyle" -> if (depthInPara > 0) style = attr(p, "val")
                    "outlineLvl" -> if (depthInPara > 0) outline = attr(p, "val")?.toIntOrNull()
                    "t" -> inText = true
                    "tab", "br", "cr" -> if (depthInPara > 0) sb.append(' ')
                    "noBreakHyphen" -> sb.append('-')
                }
                XmlPullParser.TEXT -> if (inText && depthInPara > 0) sb.append(p.text)
                XmlPullParser.END_TAG -> when (local(p.name)) {
                    "t" -> inText = false
                    "p" -> {
                        depthInPara--
                        if (depthInPara == 0) {
                            out.add(Para(style, outline, sb.toString().replace(Regex("\\s+"), " ").trim()))
                        }
                    }
                }
            }
            event = p.next()
        }
        return out
    }

    private fun attr(p: XmlPullParser, localName: String): String? {
        for (i in 0 until p.attributeCount) {
            if (local(p.getAttributeName(i)) == localName) return p.getAttributeValue(i)
        }
        return null
    }

    private val DEFAULT_CHAPTER_STYLES = setOf("Title", "Heading1")

    /** Style ids whose display name is "Title" or "heading 1" (ids are localized in some Word versions). */
    private fun chapterStyleIds(xml: ByteArray): Set<String> {
        val ids = HashSet<String>(DEFAULT_CHAPTER_STYLES)
        val p = newParser(xml)
        var styleId: String? = null
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (local(p.name)) {
                    "style" -> styleId = attr(p, "styleId")
                    "name" -> {
                        val name = attr(p, "val")?.lowercase()
                        if (styleId != null && (name == "title" || name == "heading 1")) ids.add(styleId!!)
                    }
                }
            }
            event = p.next()
        }
        return ids
    }

    private fun coreProps(xml: ByteArray): Pair<String, String> {
        var title = ""
        var author = ""
        val p = newParser(xml)
        var current: String? = null
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> current = local(p.name)
                XmlPullParser.TEXT -> when (current) {
                    "title" -> title += p.text
                    "creator" -> author += p.text
                }
                XmlPullParser.END_TAG -> current = null
            }
            event = p.next()
        }
        return title.trim() to author.trim()
    }
}
