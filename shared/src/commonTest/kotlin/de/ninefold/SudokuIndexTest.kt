package de.ninefold

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class SudokuIndexTest {
    private fun payload(title: String = "New puzzle") = """{
        "schemaVersion": 1, "generatedAt": "2026-10-12T00:00:00Z",
        "sources": [{"id":"ctc", "name":"Cracking the Cryptic", "extra":"retained by publisher"}],
        "entries": [
            {"id":"older", "sourceId":"other", "title":"Older puzzle", "publishedAt":"2026-10-10T00:00:00Z", "puzzleUrl":"https://sudokupad.app/older"},
            {"id":"new", "sourceId":"ctc", "title":"$title", "publishedAt":"2026-10-12T00:00:00Z", "puzzleUrl":"https://sudokupad.app/new", "links":[], "metadata":{}}
        ]
    }"""

    @Test fun parsesPublishedContractAndOrdersNewestFirst() {
        val index = parseSudokuIndex(payload())
        assertEquals(listOf("new", "older"), index.entries.map { it.id })
        assertEquals("Cracking the Cryptic", index.entries.first().source)
        assertEquals("other", index.entries.last().source)
        assertEquals("ctc", index.entries.first().sourceId)
        assertEquals("other", index.entries.last().sourceId)
    }

    @Test fun luciansSourceReachesGasFilterThroughIndexParsing() {
        val entry = parseSudokuIndex(payload().replace("\"ctc\"", "\"lucians-place\"")).entries.first()
        assertEquals(
            listOf(CatalogDifficulty.All, CatalogDifficulty.GenerallyApproachable),
            CatalogDifficulty.entries.filter { it.matches(entry) },
        )
    }

    @Test fun retainsSourceVideoWhenPresent() {
        val index = parseSudokuIndex(payload().replace("\"links\":[]", "\"links\":[{\"mediaType\":\"video\",\"url\":\"https://www.youtube.com/watch?v=aaaaaaaaaaa\"}]"))
        assertEquals("https://www.youtube.com/watch?v=aaaaaaaaaaa", index.entries.first().videoUrl)
        assertNull(index.entries.last().videoUrl)
    }

    @Test fun videoMetadataIsOptionalAndRejectsInvalidValues() {
        fun entry(metadata: String) = parseSudokuIndex(payload().replace("\"metadata\":{}", "\"metadata\":$metadata")).entries.first()
        val video = entry("""{"youtubeVideoId":"aaaaaaaaaaa","durationSeconds":3723}""")
        assertEquals("https://i.ytimg.com/vi/aaaaaaaaaaa/hqdefault.jpg", video.thumbnailUrl)
        assertEquals(3723, video.durationSeconds)
        val invalid = entry("""{"thumbnailUrl":"http://example.com/image.jpg","youtubeVideoId":"../bad","durationSeconds":-1}""")
        assertNull(invalid.thumbnailUrl)
        assertNull(invalid.durationSeconds)
        assertNull(entry("{}").thumbnailUrl)
    }

    @Test fun lastPlayedOrderSurvivesRestartAndRevisitingOlderGames() {
        val storage = MemoryAppStorage()
        val repository = GameRepository(storage)
        val first = SudokuFixtures.classic.copy(title = "First")
        val second = SudokuFixtures.classic.copy(title = "Second")
        repository.markPlayed(first)
        repository.markPlayed(second)
        repository.markPlayed(first)
        assertEquals(listOf(first.storageId(), second.storageId()), GameRepository(storage).recentGames)
    }

    @Test fun refreshPersistsValidIndexForNextVisit() = runTest {
        val cache = MemorySudokuIndexCache()
        val repository = SudokuIndexRepository(cache) { payload() }
        assertNull(repository.cached())
        val refreshed = repository.refresh()
        assertEquals(refreshed, SudokuIndexRepository(cache).cached())
    }

    @Test fun offlineRefreshRetainsSavedIndex() = runTest {
        val cache = MemorySudokuIndexCache().also { it.write(payload("Saved puzzle")) }
        val repository = SudokuIndexRepository(cache) { throw IllegalStateException("Offline") }
        assertFailsWith<IllegalStateException> { repository.refresh() }
        assertEquals("Saved puzzle", repository.cached()?.entries?.first()?.title)
    }

    @Test fun invalidRefreshDoesNotReplaceSavedIndex() = runTest {
        val cache = MemorySudokuIndexCache().also { it.write(payload("Saved puzzle")) }
        val repository = SudokuIndexRepository(cache) { payload().replace("\"schemaVersion\": 1", "\"schemaVersion\": 2") }
        assertFailsWith<IllegalArgumentException> { repository.refresh() }
        assertEquals("Saved puzzle", repository.cached()?.entries?.first()?.title)
    }

    @Test fun corruptOrUnavailableCacheDoesNotPreventRefresh() = runTest {
        val corrupt = MemorySudokuIndexCache().also { it.write("broken") }
        assertNull(SudokuIndexRepository(corrupt).cached())
        val disabled = object : SudokuIndexCache {
            override suspend fun read(): String? = error("Storage disabled")
            override suspend fun write(payload: String) = error("Storage disabled")
        }
        val repository = SudokuIndexRepository(disabled) { payload() }
        assertNull(repository.cached())
        assertEquals(2, repository.refresh().entries.size)
    }

    @Test fun legacyIndexSurvivesFailedMigrationAndIsRemovedAfterRetry() = runTest {
        var saved: String? = "Corrupt cache"
        var legacy: String? = payload("Saved puzzle")
        var writable = false
        val cache = object : SudokuIndexCache {
            override suspend fun read() = saved
            override suspend fun write(payload: String) {
                check(writable)
                saved = payload
            }
            override fun readLegacy() = legacy
            override fun removeLegacy() { legacy = null }
        }
        val repository = SudokuIndexRepository(cache)
        assertEquals("Saved puzzle", repository.cached()?.entries?.first()?.title)
        assertNotNull(legacy)
        assertEquals("Corrupt cache", saved)

        writable = true
        assertEquals("Saved puzzle", repository.cached()?.entries?.first()?.title)
        assertNull(legacy)
        assertEquals("Saved puzzle", SudokuIndexRepository(cache).cached()?.entries?.first()?.title)
    }

    @Test fun newerCachedIndexSupersedesLegacyIndex() = runTest {
        val current = payload("Current puzzle").replace("2026-10-12T00:00:00Z", "2026-10-13T00:00:00Z")
        var legacy: String? = payload("Legacy puzzle")
        val cache = object : SudokuIndexCache {
            override suspend fun read() = current
            override suspend fun write(payload: String) = error("Current cache should be reused")
            override fun readLegacy() = legacy
            override fun removeLegacy() { legacy = null }
        }
        assertEquals("Current puzzle", SudokuIndexRepository(cache).cached()?.entries?.first()?.title)
        assertNull(legacy)
    }

    @Test fun cancellationDoesNotOverwriteCache() = runTest {
        val cache = MemorySudokuIndexCache().also { it.write(payload("Saved puzzle")) }
        val repository = SudokuIndexRepository(cache) { throw CancellationException() }
        assertFailsWith<CancellationException> { repository.refresh() }
        assertEquals("Saved puzzle", repository.cached()?.entries?.first()?.title)
    }

    @Test fun rejectsUnexpectedPuzzleHosts() {
        assertFailsWith<IllegalArgumentException> { parseSudokuIndex(payload().replace("https://sudokupad.app/new", "https://example.com/new")) }
    }
}
