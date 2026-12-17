package de.ninefold

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlin.io.encoding.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PuzzleSharingTest {
    @Test
    fun browsePuzzleSharesAShortReferenceWithItsCatalogVideo() = runTest {
        val source = "https://sudokupad.app/example"
        val video = "https://www.youtube.com/watch?v=abcdefghijk"
        val entry = SudokuIndexEntry("example", "Example", "Test", "2026-10-12", source,
            videoUrl = video)
        val archived = SudokuFixtures.classic.copy(sourceUrl = source, shareBySource = true)
        val storage = MemoryAppStorage()
        val repository = GameRepository(storage)
        val downloaded = repository.fetchPuzzle(entry) { archived }
        val reimported = repository.reimportPuzzle(source) { archived }
        val cached = requireNotNull(GameRepository(storage).cachedPuzzle(entry))
        assertEquals(downloaded, reimported)
        assertEquals(downloaded, cached)

        val link = puzzleShareLink(cached)
        assertEquals(DEFAULT_SHARE_BASE_URL + "share/?sp=example&yt=abcdefghijk", link)
        assertEquals(cached, importPuzzleLink(link) { url ->
            assertEquals(source, url)
            archived
        })
    }

    @Test
    fun verifiesOlderSavesBeforeSharingBySource() = runTest {
        val source = "https://sudokupad.app/example"
        val archived = SudokuFixtures.classic.copy(sourceUrl = source, shareBySource = true)
        val legacy = archived.copy(shareBySource = null, videoUrl = "https://example.com/video")
        val storage = MemoryAppStorage()
        GameRepository(storage).saveGame(SavedGame(legacy, legacy.startingCells(), started = true))
        val saved = requireNotNull(GameRepository(storage).game(legacy)).puzzle
        val fetch: suspend (String) -> Puzzle = { url -> assertEquals(source, url); archived }
        val verified = saved.verifyShareSource(fetch)
        assertEquals(saved.copy(shareBySource = true), verified)
        assertEquals(verified, importPuzzleLink(puzzleShareLink(verified), fetch))

        val edited = saved.copy(givens = ".".repeat(saved.cellCount))
        assertEquals(edited, puzzleFromShareLink(puzzleShareLink(edited.verifyShareSource(fetch))))
        assertEquals(saved, puzzleFromShareLink(puzzleShareLink(saved.verifyShareSource { error("Offline") })))
    }

    @Test
    fun unchangedSudokuPadImportSharesItsOriginalUrlAfterSaving() = runTest {
        val source = "https://www.sudokupad.app/api/puzzle/example?setting=a%26b#original"
        val client = HttpClient(MockEngine { request ->
            assertTrue(request.url.toString().endsWith("/" + catalogPuzzlePath("example")))
            respond(SudokuFixtures.sudokuPadPayload())
        })
        try {
            val imported = importSudokuPadPuzzle(source, client)
            val reviewed = imported.withReviewedImport(imported.givens, imported.lines)
            val storage = MemoryAppStorage()
            GameRepository(storage).saveGame(SavedGame(reviewed, reviewed.startingCells(), started = true))
            val saved = requireNotNull(GameRepository(storage).game(reviewed)).puzzle
            val link = puzzleShareLink(saved, "https://example.com/ninefold/index.html?old=1#old")
            assertTrue(link.startsWith("https://example.com/ninefold/share/?sp="))
            assertNull(puzzleFromShareLink(link))
            assertEquals(imported, importPuzzleLink("  $link  ") { url ->
                assertEquals(source, url)
                importSudokuPadPuzzle(url, client)
            })
        } finally {
            client.close()
        }
    }

    @Test
    fun stillImportsBothOlderSudokuPadShareFormats() = runTest {
        val source = "https://sudokupad.app/example"
        val video = "https://example.com/video"
        val puzzle = SudokuFixtures.classic.copy(sourceUrl = source)
        val links = listOf("v1." to source, "v2." to """{"source":"$source","video":"$video"}""")
        for ((version, payload) in links) {
            val link = DEFAULT_SHARE_BASE_URL + "#puzzle=sudokupad." + version +
                Base64.UrlSafe.encode(payload.encodeToByteArray())
            assertEquals(puzzle.copy(videoUrl = video.takeIf { version == "v2." }), importPuzzleLink(link) {
                assertEquals(source, it)
                puzzle
            })
        }
    }

    @Test
    fun changingGivensOrLineRulesKeepsTheEditedPuzzleInTheLink() {
        val line = PuzzleLine(listOf(GridPoint(.5, .5), GridPoint(.5, 1.5)))
        val imported = SudokuFixtures.empty.copy(sourceUrl = "https://sudokupad.app/example",
            lines = listOf(line), shareBySource = true)
        val edits = listOf(
            imported.withReviewedImport("1" + ".".repeat(80), imported.lines),
            imported.withReviewedImport(imported.givens, listOf(line.copy(rule = LineRule.Renban))),
        )
        edits.forEach { edited ->
            assertFalse(edited.needsShareSourceVerification())
            assertEquals(edited, puzzleFromShareLink(puzzleShareLink(edited)))
        }
    }

    @Test
    fun rejectsInvalidSudokuPadReferencesBeforeFetching() = runTest {
        val prefix = "https://example.com/#puzzle=sudokupad.v1."
        val foreignUrl = Base64.UrlSafe.encode("https://example.com/puzzle".encodeToByteArray())
        listOf("", "???", foreignUrl).forEach { payload ->
            assertFailsWith<IllegalArgumentException> { importPuzzleLink(prefix + payload) { error("Unexpected fetch") } }
        }
        listOf("sp=", "sp=example&sp=other", "sp=https%3A%2F%2Fexample.com%2Fx", "sp=example&yt=bad").forEach { query ->
            assertFailsWith<IllegalArgumentException> {
                importPuzzleLink(DEFAULT_SHARE_BASE_URL + "share/?$query") { error("Unexpected fetch") }
            }
        }
    }

    @Test
    fun importsPastedSharedLinksLocallyAndKeepsSudokuPadSupport() = runTest {
        val puzzle = SudokuFixtures.classic.copy(sourceUrl = "https://sudokupad.app/example")
        var downloads = 0
        val fetch: suspend (String) -> Puzzle = { downloads++; puzzle }
        assertEquals(puzzle, importPuzzleLink("  " + puzzleShareLink(puzzle) + "\n", fetch))
        assertEquals(0, downloads)
        assertFailsWith<IllegalArgumentException> { importPuzzleLink("https://example.com/#puzzle=v1.???", fetch) }
        assertFailsWith<IllegalArgumentException> { importPuzzleLink("https://example.com/#puzzle=v2.abc", fetch) }
        assertFailsWith<IllegalArgumentException> { importPuzzleLink("https://example.com/", fetch) }
        assertEquals(0, downloads)
        assertEquals(puzzle, importPuzzleLink(" https://sudokupad.app/example ", fetch))
        assertEquals(1, downloads)
    }

    @Test
    fun sharesClassicImportsWithoutASource() {
        val puzzle = SudokuFixtures.classic.copy(title = "Screenshot / manual import", author = "Me", solution = null)
        val link = puzzleShareLink(puzzle)
        assertTrue(link.startsWith(DEFAULT_SHARE_BASE_URL + "#puzzle=v1."))
        assertEquals(puzzle, puzzleFromShareLink(link))
    }

    @Test
    fun preservesCatalogAndVariantPuzzleDataIncludingUnicode() {
        val puzzle = SudokuFixtures.classic.copy(
            title = "霧 & Flüstern 🧩", author = "Zoë", sourceUrl = "https://sudokupad.app/example",
            videoUrl = "https://example.com/video", rules = listOf("差 ≥ 5", "Follow the arrows."),
            cages = listOf(KillerCage(8, setOf(CellPosition(0, 0), CellPosition(0, 1))),
                KillerCage(null, setOf(CellPosition(1, 0), CellPosition(1, 1)))),
            lines = listOf(PuzzleLine(listOf(GridPoint(.5, .5), GridPoint(1.5, .5)), rule = LineRule.GermanWhisper)),
            arrows = listOf(PuzzleArrow(listOf(GridPoint(.5, .5), GridPoint(.5, 1.5)), circle = CellPosition(0, 0), pathCells = listOf(CellPosition(0, 1)))),
            overlays = listOf(PuzzleOverlay(GridPoint(1.0, 1.0), text = "×")),
            underlays = listOf(PuzzleOverlay(GridPoint(2.5, 2.5), backgroundColor = "#ff0000")),
            outsideClues = listOf(OutsideClue(3, GridPoint(-.5, .5), List(9) { CellPosition(it, 0) }, OutsideClueType.Skyscraper)),
            fogLights = setOf(CellPosition(0, 0)),
        )
        val link = puzzleShareLink(puzzle, "https://example.com/nested/index.html?old=1#old")
        assertTrue(link.startsWith("https://example.com/nested/index.html#puzzle=v1."))
        assertTrue(link.substringAfter("v1.").all { it.isLetterOrDigit() || it in "-_=" })
        assertEquals(puzzle, puzzleFromShareLink(link))
        assertEquals(puzzle.storageId(), puzzleFromShareLink(link)!!.storageId())
        assertEquals(emptySet(), puzzleFromShareLink(puzzleShareLink(puzzle.copy(fogLights = emptySet())))!!.fogLights)
    }

    @Test
    fun rejectsBrokenUnsupportedAndUnsafePayloads() {
        assertNull(puzzleFromShareLink("https://example.com/"))
        assertNull(puzzleFromShareLink("https://example.com/#other"))
        listOf("#puzzle=v2.abc", "#puzzle=v1.", "#puzzle=v1.???", "#puzzle=v1." + "a".repeat(1_000_001)).forEach {
            assertFailsWith<IllegalArgumentException> { puzzleFromShareLink(it) }
        }
        val invalid = listOf(
            SudokuFixtures.classic.copy(givens = "1"), SudokuFixtures.classic.copy(solution = ".".repeat(81)),
            SudokuFixtures.classic.copy(cages = listOf(KillerCage(3, setOf(CellPosition(9, 0))))),
        )
        invalid.forEach { puzzle ->
            val link = "#puzzle=v1." + Base64.UrlSafe.encode(Json.encodeToString(puzzle).encodeToByteArray())
            assertFailsWith<IllegalArgumentException> { puzzleFromShareLink(link) }
        }
    }
}
