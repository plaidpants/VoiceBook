package com.voicebook.reader.data

import android.content.Context
import com.voicebook.reader.model.Bookmark
import com.voicebook.reader.model.ParsedBook
import com.voicebook.reader.model.ReaderPreferences
import com.voicebook.reader.model.RecentBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

class LibraryRepository(context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val libraryFile = File(context.filesDir, "recent_books.json")
    private val prefsFile = File(context.filesDir, "reader_prefs.json")

    private val _recentBooks = MutableStateFlow<List<RecentBook>>(loadRecentBooksFromDisk())
    val recentBooks: StateFlow<List<RecentBook>> = _recentBooks.asStateFlow()

    private val _preferences = MutableStateFlow(loadPreferencesFromDisk())
    val preferences: StateFlow<ReaderPreferences> = _preferences.asStateFlow()

    private fun loadRecentBooksFromDisk(): List<RecentBook> {
        if (!libraryFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<RecentBook>>(libraryFile.readText())
                .sortedByDescending { it.lastOpenedAt }
        }.getOrDefault(emptyList())
    }

    private fun loadPreferencesFromDisk(): ReaderPreferences {
        if (!prefsFile.exists()) return ReaderPreferences()
        return runCatching {
            json.decodeFromString<ReaderPreferences>(prefsFile.readText())
        }.getOrDefault(ReaderPreferences())
    }

    suspend fun upsertBook(uriString: String, book: ParsedBook): RecentBook = withContext(Dispatchers.IO) {
        val current = _recentBooks.value.toMutableList()
        val existingIdx = current.indexOfFirst { it.id == book.id }
        val now = System.currentTimeMillis()
        val updated = if (existingIdx >= 0) {
            val existing = current[existingIdx]
            existing.copy(
                uriString = uriString,
                title = book.title,
                author = book.author,
                format = book.format.name,
                totalPages = book.totalPages,
                totalSentences = book.totalSentences,
                lastPageIndex = existing.lastPageIndex.coerceIn(0, (book.totalPages - 1).coerceAtLeast(0)),
                lastSentenceIndex = existing.lastSentenceIndex.coerceIn(0, (book.totalSentences - 1).coerceAtLeast(0)),
                lastOpenedAt = now
            )
        } else {
            RecentBook(
                id = book.id,
                uriString = uriString,
                title = book.title,
                author = book.author,
                format = book.format.name,
                lastPageIndex = 0,
                lastSentenceIndex = 0,
                totalPages = book.totalPages,
                totalSentences = book.totalSentences,
                lastOpenedAt = now
            )
        }
        if (existingIdx >= 0) current.removeAt(existingIdx)
        current.add(0, updated)
        saveLibrary(current)
        updated
    }

    suspend fun updateProgress(bookId: String, pageIndex: Int, sentenceIndex: Int) = withContext(Dispatchers.IO) {
        val current = _recentBooks.value.toMutableList()
        val idx = current.indexOfFirst { it.id == bookId }
        if (idx >= 0) {
            val item = current[idx]
            current[idx] = item.copy(
                lastPageIndex = pageIndex.coerceAtLeast(0),
                lastSentenceIndex = sentenceIndex.coerceAtLeast(0),
                lastOpenedAt = System.currentTimeMillis()
            )
            saveLibrary(current)
        }
    }

    suspend fun toggleBookmark(
        bookId: String,
        pageIndex: Int,
        sentenceIndex: Int,
        snippet: String
    ): Boolean = withContext(Dispatchers.IO) {
        val current = _recentBooks.value.toMutableList()
        val idx = current.indexOfFirst { it.id == bookId }
        if (idx < 0) return@withContext false

        val book = current[idx]
        val existingBookmark = book.bookmarks.firstOrNull { it.pageIndex == pageIndex }
        val added: Boolean
        val newBookmarks = if (existingBookmark != null) {
            added = false
            book.bookmarks.filterNot { it.id == existingBookmark.id }
        } else {
            added = true
            val cleanSnippet = snippet.take(90).let { if (snippet.length > 90) "$it…" else it }
            book.bookmarks + Bookmark(
                id = UUID.randomUUID().toString(),
                pageIndex = pageIndex,
                sentenceIndex = sentenceIndex,
                snippet = cleanSnippet,
                createdAt = System.currentTimeMillis()
            )
        }
        current[idx] = book.copy(bookmarks = newBookmarks.sortedBy { it.pageIndex })
        saveLibrary(current)
        added
    }

    suspend fun removeBookmark(bookId: String, bookmarkId: String) = withContext(Dispatchers.IO) {
        val current = _recentBooks.value.toMutableList()
        val idx = current.indexOfFirst { it.id == bookId }
        if (idx >= 0) {
            val book = current[idx]
            current[idx] = book.copy(bookmarks = book.bookmarks.filterNot { it.id == bookmarkId })
            saveLibrary(current)
        }
    }

    suspend fun removeRecentBook(bookId: String) = withContext(Dispatchers.IO) {
        val current = _recentBooks.value.filterNot { it.id == bookId }
        saveLibrary(current)
    }

    suspend fun updatePreferences(transform: (ReaderPreferences) -> ReaderPreferences) = withContext(Dispatchers.IO) {
        val updated = transform(_preferences.value)
        _preferences.value = updated
        prefsFile.writeText(json.encodeToString(updated))
    }

    private fun saveLibrary(books: List<RecentBook>) {
        val sorted = books.sortedByDescending { it.lastOpenedAt }
        _recentBooks.value = sorted
        libraryFile.writeText(json.encodeToString(sorted))
    }
}
