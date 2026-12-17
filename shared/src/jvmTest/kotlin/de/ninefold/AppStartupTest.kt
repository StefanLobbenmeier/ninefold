package de.ninefold

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import com.sun.net.httpserver.HttpServer
import io.github.vinceglb.filekit.FileKit
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppStartupTest {
    @get:Rule
    val compose = createComposeRule()

    private fun emptyIndex() = SudokuIndexRepository(MemorySudokuIndexCache()) {
        """{"schemaVersion":1,"generatedAt":"2026-10-15","sources":[],"entries":[]}"""
    }

    @Test
    fun playingPausesBackgroundWorkUntilReturningToCatalog() {
        val playing = mutableListOf<Boolean>()
        var refreshes = 0
        val index = SudokuIndexRepository(MemorySudokuIndexCache()) {
            refreshes++
            """{"schemaVersion":1,"generatedAt":"2026-10-15","sources":[],"entries":[]}"""
        }
        val storage = MemoryAppStorage()
        compose.setContent {
            App(storage = storage, indexRepository = index,
                initialShareLink = puzzleShareLink(SudokuFixtures.classic),
                onPlayingChange = { playing.add(it) })
        }
        compose.onNodeWithText("Okay, start puzzle").performClick()
        compose.runOnIdle {
            assertTrue(playing.last())
            assertEquals(0, refreshes)
        }
        compose.onNodeWithContentDescription("Back to puzzles").performClick()
        compose.runOnIdle { assertEquals(false, playing.last()) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test
    fun puzzleStartsAfterRotatingToShortLandscape() {
        val landscape = androidx.compose.runtime.mutableStateOf(false)
        val storage = MemoryAppStorage()
        val index = emptyIndex()
        val puzzle = SudokuFixtures.classic.copy(title = "Rotation puzzle")
        compose.setContent {
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier.requiredSize(
                    if (landscape.value) 812.dp else 375.dp,
                    if (landscape.value) 300.dp else 812.dp,
                )
            ) {
                App(storage = storage, indexRepository = index, initialShareLink = puzzleShareLink(puzzle))
            }
        }
        compose.runOnIdle { landscape.value = true }
        compose.onNodeWithText("Okay, start puzzle").performClick()
        compose.onNodeWithContentDescription("Back to puzzles").assertIsDisplayed()
        compose.onNodeWithContentDescription("Erase").assertIsDisplayed()
        compose.runOnIdle { landscape.value = false }
        compose.onNodeWithContentDescription("Erase").assertIsDisplayed()
        val erase = compose.onNodeWithContentDescription("Erase").fetchSemanticsNode().boundsInRoot
        val rules = compose.onNodeWithText("Rules").fetchSemanticsNode().boundsInRoot
        assertTrue(rules.top >= erase.bottom, "Portrait actions must sit below the keypad")
    }

    @Test
    fun edgeSwipeReturnsToPlayAndKeepsTheGame() {
        val storage = MemoryAppStorage()
        val puzzle = SudokuFixtures.classic.copy(title = "Swipe puzzle")
        compose.setContent { App(storage = storage, indexRepository = emptyIndex(), initialShareLink = puzzleShareLink(puzzle)) }
        compose.onNodeWithText("Okay, start puzzle").performClick()
        compose.onRoot().performTouchInput { swipe(Offset(2f, 100f), Offset(180f, 100f)) }
        compose.onNodeWithContentDescription("Continue Swipe puzzle")
            .performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Back to puzzles").assertIsDisplayed()
        assertEquals(puzzle, GameRepository(storage).game(puzzle)?.puzzle)
    }

    @Test
    fun pastedSharedLinkReviewsAndImportsWithoutChangingAssignedRules() {
        FileKit.init(appId = "de.ninefold")
        val storage = MemoryAppStorage()
        val puzzle = SudokuFixtures.classic.copy(title = "Pasted puzzle", lines = listOf(
            PuzzleLine(listOf(GridPoint(.5, .5), GridPoint(1.5, .5)), rule = LineRule.GermanWhisper),
            PuzzleLine(listOf(GridPoint(2.5, 2.5), GridPoint(3.5, 2.5))),
        ))
        compose.setContent { App(storage = storage, indexRepository = emptyIndex(), initialShareLink = puzzleShareLink(SudokuFixtures.classic)) }
        compose.onNodeWithText("Okay, start puzzle").performClick()
        compose.onNodeWithContentDescription("Back to puzzles").performClick()
        compose.onNodeWithText("Import").performClick()
        compose.onNodeWithText("Puzzle link").performClick()
        compose.onNodeWithText("Puzzle URL").performTextInput("https://example.com/#puzzle=v1.???")
        compose.onNodeWithText("Load puzzle").performClick()
        compose.onNodeWithText("This puzzle link is damaged or incomplete.").assertIsDisplayed()
        assertEquals(1, GameRepository(storage).games.size)
        compose.onNodeWithText("Puzzle URL").performTextClearance()
        compose.onNodeWithText("Puzzle URL").performTextInput("  " + puzzleShareLink(puzzle) + "  ")
        compose.onNodeWithText("Load puzzle").performClick()
        compose.onNodeWithText("Double-check your import").assertIsDisplayed()
        compose.onNodeWithText("Assign line rules (1 display only)").assertIsDisplayed()
        compose.onNode(isToggleable()).performScrollTo().performClick()
        compose.onNodeWithText("Import puzzle").performScrollTo().performClick()
        compose.onAllNodesWithText("Pasted puzzle", substring = true).assertCountEquals(2)
        compose.onNodeWithText("Okay, start puzzle").performClick()
        compose.waitForIdle()
        assertEquals(puzzle, GameRepository(storage).game(puzzle)?.puzzle)
        assertEquals(SudokuFixtures.classic, GameRepository(storage).game(SudokuFixtures.classic)?.puzzle)
    }

    @Test
    fun sharedPuzzleOpensRulesAndIsSavedWhenStarted() {
        val storage = MemoryAppStorage()
        val puzzle = SudokuFixtures.classic.copy(title = "Shared puzzle")
        compose.setContent { App(storage = storage, indexRepository = emptyIndex(), initialShareLink = puzzleShareLink(puzzle)) }
        compose.onAllNodesWithText("Shared puzzle", substring = true).assertCountEquals(2)
        compose.onNodeWithText("SHARE PUZZLE").assertDoesNotExist()
        compose.onNodeWithText("Copy puzzle link").assertDoesNotExist()
        compose.onNodeWithText("Okay, start puzzle").performClick()
        compose.waitForIdle()
        assertEquals(puzzle, GameRepository(storage).game(puzzle)?.puzzle)
        compose.onNodeWithText("Rules").performClick()
        compose.onNodeWithText("SHARE PUZZLE").assertDoesNotExist()
        compose.onNodeWithText("Copy puzzle link").assertDoesNotExist()
        compose.onNodeWithText("Okay").performClick()
        compose.onNodeWithContentDescription("Share puzzle").assertIsDisplayed().performClick()
        compose.onNodeWithText("Puzzle link copied").assertIsDisplayed()
    }

    @Test
    fun sharedSudokuPadReferenceImportsOnStartup() {
        val storage = MemoryAppStorage()
        val source = "https://sudokupad.app/example"
        val puzzle = SudokuFixtures.classic.copy(title = "SudokuPad original", sourceUrl = source, shareBySource = true)
        val requestedUrls = mutableListOf<String>()
        compose.setContent {
            App(storage = storage, indexRepository = emptyIndex(),
                initialShareLink = DEFAULT_SHARE_BASE_URL + "?sp=example",
                fetchSharedSudokuPad = { url -> requestedUrls += url; puzzle })
        }
        compose.onNodeWithText("Okay, start puzzle").performClick()
        compose.runOnIdle { assertEquals(listOf(source), requestedUrls) }
        assertEquals(puzzle, GameRepository(storage).game(puzzle)?.puzzle)
    }

    @Test
    fun savedCatalogOpensOfflineWithoutRefreshing() {
        val storage = MemoryAppStorage()
        val url = "https://sudokupad.app/synthetic-offline"
        val thumbnailUrl = "https://i.ytimg.com/vi/aaaaaaaaaaa/hqdefault.jpg"
        val puzzle = SudokuFixtures.empty.copy(title = "Offline puzzle", sourceUrl = url)
        storage.write("ninefold.puzzle.$url.v1", Json.encodeToString(puzzle))
        val cache = MemorySudokuIndexCache()
        runBlocking {
            cache.write("""{"schemaVersion":1,"generatedAt":"2026-10-12","sources":[],"entries":[
                {"id":"offline","sourceId":"test","title":"Offline puzzle","publishedAt":"2026-10-12",
                "puzzleUrl":"$url","metadata":{"thumbnailUrl":"$thumbnailUrl"}}
            ]}""")
        }
        var refreshes = 0
        val repository = SudokuIndexRepository(cache) {
            refreshes++
            error("No connection")
        }
        val thumbnailRequests = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            App(storage = storage, indexRepository = repository, resolveThumbnail = { image, cacheOnly ->
                thumbnailRequests += image to cacheOnly
                "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"
            })
        }
        compose.onNodeWithText("Browse").performClick()
        compose.onNodeWithText("Refreshing puzzles…").assertDoesNotExist()
        compose.onNodeWithText("Video puzzle").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(thumbnailUrl to true), thumbnailRequests) }
        compose.onNodeWithContentDescription("Play Offline puzzle").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("Okay, start puzzle").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, refreshes) }
        compose.onNodeWithText("Okay, start puzzle").performClick()
        compose.onNodeWithContentDescription("Back to puzzles").performClick()
        compose.onNodeWithContentDescription("Refresh").performClick()
        compose.onNodeWithText("Could not refresh. Showing the saved sudoku index.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Play Offline puzzle").assertIsEnabled()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test
    fun applicationStartsAndLoadsCatalog() {
        // Use the real JVM HTTP engine against a local server so startup exercises
        // Ktor, coroutines, JSON parsing, Compose, Skiko, and Material without internet access.
        val payload = """{
            "schemaVersion": 1,
            "generatedAt": "2026-10-12T00:00:00Z",
            "sources": [{"id": "test", "name": "Test source"}],
            "entries": [{
                "id": "startup",
                "sourceId": "test",
                "title": "Startup puzzle",
                "publishedAt": "2026-10-12T00:00:00Z",
                "puzzleUrl": "https://sudokupad.app/startup",
                "links": [{"mediaType": "video", "url": "https://www.youtube.com/watch?v=startup"}]
            }]
        }"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/index.json") { exchange ->
            val bytes = payload.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            HttpClient().use { client ->
                val cache = MemorySudokuIndexCache()
                val storage = MemoryAppStorage().also {
                    // Seed offline puzzle data so automatic preparation stays local.
                    it.write("ninefold.puzzle.https://sudokupad.app/startup.v1",
                        Json.encodeToString(SudokuFixtures.empty.copy(title = "Startup puzzle")))
                }
                val repository = SudokuIndexRepository(cache) {
                    client.get("http://127.0.0.1:${server.address.port}/index.json").bodyAsText()
                }
                FileKit.init(appId = "de.ninefold")
                val openedUrls = mutableListOf<String>()
                val uriHandler = object : UriHandler {
                    override fun openUri(uri: String) { openedUrls += uri }
                }
                compose.setContent {
                    CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                        App(indexCache = cache, storage = storage, indexRepository = repository)
                    }
                }

                compose.onNodeWithText("NINEFOLD").assertIsDisplayed()
                compose.onNodeWithText("Browse").performClick()
                compose.onNodeWithText("Find your next challenge").assertIsDisplayed()
                val updatedSummary = " · 1 offline · Updated " + java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT)
                    .format(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).parse("2026-10-12"))
                compose.waitUntil(timeoutMillis = 10_000) {
                    compose.onAllNodesWithText(updatedSummary)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Startup puzzle").assertIsDisplayed()
                compose.onNodeWithText("1 puzzles").assertIsDisplayed()
                compose.onNodeWithText(updatedSummary).assertIsDisplayed()
                compose.onNodeWithContentDescription("Play Startup puzzle").assertIsEnabled()
                compose.onNodeWithText("SudokuPad").performClick()
                compose.onNodeWithText("Source video").performClick()
                assertEquals(listOf("https://sudokupad.app/startup", "https://www.youtube.com/watch?v=startup"), openedUrls)
                compose.onNodeWithText("Find your next challenge").assertIsDisplayed()
                assertEquals("Startup puzzle", runBlocking { repository.cached() }?.entries?.single()?.title)

                // Opening Import also composes the FileKit picker integration.
                compose.onNodeWithText("Import").performClick()
                compose.onNodeWithText("Puzzle link").assertIsDisplayed()
                compose.onNodeWithText("Cancel").performClick()

                // The card body opens the player, independently of the source buttons.
                compose.onNodeWithText("Startup puzzle").performClick()
                compose.onNodeWithText("Okay, start puzzle").assertIsDisplayed()
                compose.onNodeWithText("Okay, start puzzle").performClick()
                compose.onNodeWithContentDescription("Back to puzzles").performClick()
                compose.onNodeWithText("Find your next challenge").assertIsDisplayed()
                compose.onNodeWithText("Play").performClick()
                compose.onNodeWithContentDescription("Continue Startup puzzle").assertIsDisplayed()
            }
        } finally {
            server.stop(0)
        }
    }
}
