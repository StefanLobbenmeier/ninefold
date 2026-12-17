package de.ninefold

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.time.Clock

interface AppStorage {
    fun entries(): Map<String, String>? = null
    val browserStorage: Boolean get() = false
    fun read(key: String): String?
    fun write(key: String, payload: String)
    fun remove(key: String) {}
}

class MemoryAppStorage : AppStorage {
    private val records = mutableMapOf<String, String>()
    override fun entries() = records.toMap()
    override fun read(key: String) = records[key]
    override fun remove(key: String) { records.remove(key) }
    override fun write(key: String, payload: String) { records[key] = payload }
}

expect fun platformAppStorage(): AppStorage

@Serializable
internal data class CheckingSettings(
    val catalogProgress: String = "All", val catalogDifficulty: String = "All",
    val catalogRules: Set<String> = emptySet(),
    val catalogSort: CatalogSort = CatalogSort.Newest,
    val letters: Boolean = false, val inputMode: String = "Digit", val multiSelect: Boolean = false,
    val rules: Boolean = true, val automaticRules: Boolean = true,
    val specialRules: Boolean = true, val solution: Boolean = true, val automaticSolution: Boolean = true,
    val automaticRulePencilmarks: Boolean = automaticRules,
    val automaticSolutionPencilmarks: Boolean = automaticSolution,
    val promoteSingleCentreDigit: Boolean = true,
    val centreDigitsRemoveCornerDigits: Boolean = true,
    val clearPencilmarksOnDrag: Boolean = true,
)

@Serializable(with = SavedGameSerializer::class)
internal data class SavedGame(
    val puzzle: Puzzle, val cells: List<CellState>, val started: Boolean,
    val history: List<List<CellState>> = emptyList(), val redo: List<List<CellState>> = emptyList(),
    val automaticColours: Map<Int, AutomaticColourRule> = DefaultAutomaticColours,
    val fadedOutsideClues: Set<PuzzleOverlay> = emptySet(),
    val fadedOutsideArrows: Set<PuzzleArrow> = emptySet(),
    val markedDone: Boolean = false,
    val completedAt: Long? = null,
    val letterReplacements: Map<Int, Int> = emptyMap(),
) {
    val completed: Boolean get() = markedDone || puzzle.isComplete(cells)
}

internal fun Puzzle.storageId(): String = sourceUrl ?: Json.encodeToString(copy(videoUrl = null))

/** Converted puzzle data, moves, and small timer records have independent storage keys. */
internal class GameRepository(
    private val storage: AppStorage,
    private val refetchPuzzleData: suspend (String) -> Puzzle = ::reimportSudokuPadPuzzle,
    private val fetchPuzzleData: (suspend (String) -> Puzzle)? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val legacyGames = mutableSetOf<String>()
    private fun readGame(id: String): SavedGame? = runCatching {
        val payload = storage.read("ninefold.game.$id.v1") ?: return@runCatching null
        val game = json.decodeFromString<SavedGame>(payload)
        if (json.parseToJsonElement(payload).jsonObject["historyEncoding"] == null) legacyGames += id
        if (game.puzzle.sourceUrl != null) game.copy(puzzle = game.puzzle.withImportedSlowThermometers()) else game
    }.getOrNull()
    var storageError by mutableStateOf<String?>(null)
        private set
    private inline fun <reified T> read(key: String): T? = runCatching {
        storage.read("ninefold.$key.v1")?.let { json.decodeFromString<T>(it) }
    }.getOrNull()
    private inline fun <reified T> write(key: String, value: T): Boolean = try {
        storage.write("ninefold.$key.v1", json.encodeToString(value)); true
    } catch (error: Throwable) {
        storageError = "Could not save locally. Progress and offline access may be lost: ${error.message.orEmpty()}"
        false
    }
    var settings by mutableStateOf(read<CheckingSettings>("settings") ?: CheckingSettings())
        private set
    var games by mutableStateOf(read<List<String>>("games").orEmpty().mapNotNull { id ->
        readGame(id)?.takeIf { it.cells.size == it.puzzle.cellCount }?.let { id to it.copy(automaticColours = DefaultAutomaticColours + it.automaticColours) }
    }.toMap())
        private set
    private val puzzles = mutableMapOf<String, Puzzle>()
    private val fetchLocks = mutableMapOf<String, Mutex>()

    val statuses = mutableStateMapOf<String, DownloadStatus>()
    val downloadErrors = mutableStateMapOf<String, String>()
    private val downloads = mutableMapOf<String, Job>()
    private var offlinePuzzles = read<List<String>>("offline-puzzles").orEmpty().distinct()
    private var entriesByUrl = emptyMap<String, List<SudokuIndexEntry>>()
    private val offlineLimit = 100
    private var scannedLegacyStorage = false

    private fun removeOfflinePuzzle(url: String) {
        try {
            storage.remove("ninefold.puzzle.$url.v1")
        } catch (error: Exception) {
            storageError = "Could not remove an offline puzzle: ${error.message.orEmpty()}"
            return
        }
        offlinePuzzles = offlinePuzzles - url
        puzzles.remove(url)
        entriesByUrl[url].orEmpty().forEach {
            statuses[it.id] = if (games[url] != null) DownloadStatus.Ready else DownloadStatus.Available
        }
    }

    private fun keepOfflinePuzzle(url: String, puzzle: Puzzle): Boolean {
        if (url !in offlinePuzzles && offlinePuzzles.size >= offlineLimit) {
            removeOfflinePuzzle(offlinePuzzles.last())
            if (offlinePuzzles.size >= offlineLimit) return false
        }
        val next = listOf(url) + offlinePuzzles.filter { it != url }
        if (!write("offline-puzzles", next)) return false
        if (!write("puzzle.$url", puzzle)) {
            write("offline-puzzles", offlinePuzzles)
            return false
        }
        offlinePuzzles = next
        puzzles[url] = puzzle
        entriesByUrl[url].orEmpty().forEach { statuses[it.id] = DownloadStatus.Ready }
        return true
    }
    private val slots = Semaphore(4)

    fun prepare(entries: List<SudokuIndexEntry>, scope: CoroutineScope, downloadMissing: Boolean = true) {
        entriesByUrl = entries.groupBy { it.puzzleUrl }
        val candidates = entries.distinctBy { it.puzzleUrl }.filter { games[it.puzzleUrl] == null }
        val targets = candidates.take(offlineLimit).map { it.puzzleUrl }.toSet()
        downloads.entries.removeAll { (url, job) ->
            if (url !in targets) job.cancel()
            url !in targets || !job.isActive
        }

        if (!scannedLegacyStorage && entries.isNotEmpty()) migrateOfflinePuzzles()
        val previous = offlinePuzzles
        offlinePuzzles.filter { games[it] != null }.forEach(::removeOfflinePuzzle)
        if (previous != offlinePuzzles) write("offline-puzzles", offlinePuzzles)
        val local = offlinePuzzles.toSet()
        entries.forEach { entry ->
            val url = entry.puzzleUrl
            if (games[url] != null || url in local) statuses[entry.id] = DownloadStatus.Ready
            else if (downloads[url]?.isActive != true && statuses[entry.id] != DownloadStatus.Failed) {
                statuses[entry.id] = DownloadStatus.Available
            }
        }
        if (!downloadMissing) return
        candidates.take(offlineLimit).forEach { entry ->
            val url = entry.puzzleUrl
            if (url in local || downloads[url]?.isActive == true) return@forEach
            downloads[url] = scope.launch {
                slots.withPermit {
                    entriesByUrl[url].orEmpty().forEach { statuses[it.id] = DownloadStatus.Downloading }
                    try {
                        fetchPuzzle(entry, persist = true)
                    } catch (error: Throwable) {
                        if (error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
                        entriesByUrl[url].orEmpty().forEach {
                            statuses[it.id] = DownloadStatus.Failed
                            downloadErrors[it.id] = error.message ?: "Try again when connected to the internet."
                        }
                    }
                }
            }
        }
    }

    private fun migrateOfflinePuzzles() {
        scannedLegacyStorage = true
        val storedKeys = runCatching { storage.entries().orEmpty().keys }.getOrDefault(emptySet())
        val knownUrls = (offlinePuzzles + entriesByUrl.keys + storedKeys.mapNotNull { key ->
            key.takeIf { it.startsWith("ninefold.puzzle.") && it.endsWith(".v1") }
                ?.removePrefix("ninefold.puzzle.")?.removeSuffix(".v1")
        }).distinct()
        val previous = offlinePuzzles
        offlinePuzzles = knownUrls.filter { url ->
            runCatching { storage.read("ninefold.puzzle.$url.v1") != null }.getOrDefault(false)
        }
        offlinePuzzles.filter { games[it] != null }.forEach(::removeOfflinePuzzle)
        offlinePuzzles.drop(offlineLimit).forEach(::removeOfflinePuzzle)
        if (offlinePuzzles != previous) write("offline-puzzles", offlinePuzzles)
    }

    fun storageUsage(): StorageUsage = inspectStorage(storage)

    fun saveSettings(value: CheckingSettings) { settings = value; write("settings", settings) }
    var recentGames by mutableStateOf(read<List<String>>("recent-games") ?: games.keys.reversed())
        private set
    // Older saves have play order, but no completion order. Use that order once when migrating.
    private var completedGames = read<List<String>>("completed-games")
        ?: (recentGames + games.keys).distinct().filter { games[it]?.completed == true }

    init {
        completedGames = completedGames.filter { games[it]?.completed == true }.take(2)
        pruneHistory()
        legacyGames.forEach { id -> games[id]?.let { write("game.$id", it) } }
        write("completed-games", completedGames)
    }

    private fun pruneHistory() {
        val retained = completedGames.filter { games[it]?.completed == true }.take(2).toSet()
        games = games.mapValues { (id, game) ->
            if ((game.started && !game.completed) || id in retained || (game.history.isEmpty() && game.redo.isEmpty())) game
            else {
                val trimmed = game.copy(history = emptyList(), redo = emptyList())
                if (write("game.$id", trimmed)) trimmed else game
            }
        }
    }

    fun markPlayed(puzzle: Puzzle) {
        recentGames = listOf(puzzle.storageId()) + recentGames.filter { it != puzzle.storageId() }
        write("recent-games", recentGames)
    }
    fun game(puzzle: Puzzle) = games[puzzle.storageId()]

    fun solvedGames(): List<SavedGame> = games.values.filter { it.completed }.asReversed()
        .sortedByDescending { it.completedAt }

    private fun SavedGame.withCompletionTime(previous: SavedGame?, complete: Boolean = completed): SavedGame {
        val time = when {
            !complete -> null
            previous?.completed == true -> previous.completedAt
            else -> Clock.System.now().toEpochMilliseconds()
        }
        return copy(completedAt = time)
    }

    fun saveGame(game: SavedGame) {
        val id = game.puzzle.storageId()
        val previous = games[id]
        val complete = game.completed
        val newlyCompleted = complete && previous?.completed != true
        val previousCompletions = completedGames
        games = games + (id to game.withCompletionTime(previous, complete))
        completedGames = when {
            newlyCompleted -> listOf(id) + completedGames.filter { it != id }
            !complete -> completedGames.filter { it != id }
            else -> completedGames
        }.take(2)
        pruneHistory()
        write("game.$id", games.getValue(id))
        write("games", games.keys.toList())
        if (completedGames != previousCompletions) write("completed-games", completedGames)
    }
    fun resetGame(puzzle: Puzzle) {
        saveGame(SavedGame(puzzle, puzzle.startingCells(), started = true,
            letterReplacements = game(puzzle)?.letterReplacements.orEmpty()))
        saveElapsed(puzzle, 0)
    }
    fun markDone(puzzle: Puzzle) {
        val game = game(puzzle) ?: return
        saveGame(game.copy(started = true, markedDone = true))
    }
    fun elapsed(puzzle: Puzzle): Long = (read<Long>("timer.${puzzle.storageId()}") ?: 0L).coerceAtLeast(0)
    fun saveElapsed(puzzle: Puzzle, seconds: Long) { write("timer.${puzzle.storageId()}", seconds) }
    fun cachedPuzzle(entry: SudokuIndexEntry): Puzzle? = puzzles[entry.puzzleUrl]
        ?: games[entry.puzzleUrl]?.puzzle
        ?: read<Puzzle>("puzzle.${entry.puzzleUrl}")?.withImportedSlowThermometers()
            ?.also { puzzles[entry.puzzleUrl] = it }

    suspend fun reimportPuzzle(
        sourceUrl: String,
        videoUrl: String? = null,
        fetch: suspend (String) -> Puzzle = refetchPuzzleData,
    ): Puzzle = fetchLocks.getOrPut(sourceUrl) { Mutex() }.withLock {
        require(sudokuPadPuzzleId(sourceUrl) != null) { "This puzzle has no SudokuPad source to reimport." }
        val converted = withTimeout(15_000) { fetch(sourceUrl) }
        // Keep the storage identity and catalog video even if the converter's metadata changes.
        val oldGame = games[sourceUrl]
        val oldPuzzle = oldGame?.puzzle ?: puzzles[sourceUrl] ?: read<Puzzle>("puzzle.$sourceUrl")
        val retainedVideo = videoUrl ?: oldPuzzle?.videoUrl ?: converted.videoUrl
        val puzzle = converted.copy(sourceUrl = sourceUrl, videoUrl = retainedVideo,
            originalSourceUrl = oldPuzzle?.originalSourceUrl ?: converted.originalSourceUrl,
            shareBySource = converted.shareBySource && retainedVideo == converted.videoUrl)
        require(oldGame == null || oldGame.puzzle.size == puzzle.size) { "The archived puzzle has a different grid size." }
        val starting = puzzle.startingCells()
        fun reconcile(cells: List<CellState>) = cells.mapIndexed { index, cell ->
            val clue = starting[index]
            when {
                clue.given -> clue.copy(colours = cell.colours, penMarks = cell.penMarks,
                    fogEntry = cell.fogEntry.takeIf { puzzle.fogLights != null },
                    cornerNotes = cell.cornerNotes.takeIf { cell.given && puzzle.fogLights != null }.orEmpty(),
                    centreNotes = cell.centreNotes.takeIf { cell.given && puzzle.fogLights != null }.orEmpty())
                cell.given -> CellState(colours = cell.colours, penMarks = cell.penMarks)
                else -> cell
            }
        }
        val updatedGame = oldGame?.copy(puzzle = puzzle, cells = reconcile(oldGame.cells),
            history = oldGame.history.map(::reconcile), redo = oldGame.redo.map(::reconcile))
            ?.withCompletionTime(oldGame)
        // Persist the replacement where it is owned: the game record or the catalog cache.
        if (updatedGame != null) check(write("game.$sourceUrl", updatedGame)) {
            "Could not save the reimported puzzle."
        }
        if (updatedGame == null && !keepOfflinePuzzle(sourceUrl, puzzle)) {
            error("Could not save the reimported puzzle for offline play.")
        }
        if (updatedGame != null) {
            games = games + (sourceUrl to updatedGame)
            if (sourceUrl in offlinePuzzles) {
                removeOfflinePuzzle(sourceUrl)
                write("offline-puzzles", offlinePuzzles)
            }
            puzzles.remove(sourceUrl)
        }
        puzzle
    }

    suspend fun fetchPuzzle(entry: SudokuIndexEntry, persist: Boolean = true, fetch: (suspend (String) -> Puzzle)? = fetchPuzzleData): Puzzle = fetchLocks.getOrPut(entry.puzzleUrl) { Mutex() }.withLock {
        cachedPuzzle(entry)?.let { return@withLock it }
        val puzzle = withTimeout(15_000) {
            fetch?.invoke(entry.puzzleUrl) ?: fetchArchivedPuzzle(entry.puzzleUrl, entry.puzzlePath)
        }
            .let {
                val video = entry.videoUrl ?: it.videoUrl
                it.copy(videoUrl = video, originalSourceUrl = entry.originalPuzzleUrl ?: it.originalSourceUrl,
                    shareBySource = it.shareBySource && video == it.videoUrl)
            }
        val saved = keepOfflinePuzzle(entry.puzzleUrl, puzzle)
        check(saved || !persist) { "Puzzle converted, but could not save it for offline play." }
        puzzle
    }
}
