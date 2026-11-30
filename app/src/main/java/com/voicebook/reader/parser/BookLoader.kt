package com.voicebook.reader.parser

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.voicebook.reader.model.BookFormat
import com.voicebook.reader.model.ParsedBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object BookLoader {

    suspend fun loadFromUri(context: Context, uri: Uri): ParsedBook = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(context, uri)
        val mimeType = context.contentResolver.getType(uri).orEmpty().lowercase()
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Unable to open selected file.")

        val isZip = bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        val isDocx = isZip && (
            displayName.endsWith(".docx", ignoreCase = true) ||
                mimeType.contains("wordprocessingml") ||
                DocxParser.isDocx(bytes)
            )
        val isEpub = !isDocx && (isZip || mimeType.contains("epub") || displayName.endsWith(".epub", ignoreCase = true))

        val bookId = sha256(uri.toString())
        val fallbackTitle = displayName.substringBeforeLast('.').ifBlank { "Untitled Book" }

        if (isDocx) {
            DocxParser.parse(bookId, fallbackTitle, bytes)
        } else if (isEpub) {
            EpubParser.parse(bookId, fallbackTitle, ByteArrayInputStream(bytes))
        } else {
            val rawText = decodeTextBytes(bytes)
            val paragraphs = splitTxtIntoParagraphs(rawText)
            TextSegmenter.buildParsedBook(
                id = bookId,
                title = fallbackTitle,
                author = "Local Text File",
                format = BookFormat.TXT,
                // "Chapter 1", "PART TWO", "XII" ... written as plain lines become chapters
                rawChapters = TextChapters.split(paragraphs, fallbackTitle)
            )
        }
    }

    private fun decodeTextBytes(bytes: ByteArray): String {
        val text = if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        } else {
            String(bytes, StandardCharsets.UTF_8)
        }
        return text.replace("\r\n", "\n").replace("\r", "\n")
    }

    private fun splitTxtIntoParagraphs(text: String): List<String> {
        val blankLineSplit = text.split(Regex("\\n\\s*\\n+"))
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }

        if (blankLineSplit.size > 1) return blankLineSplit

        return text.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Book"
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }
}
