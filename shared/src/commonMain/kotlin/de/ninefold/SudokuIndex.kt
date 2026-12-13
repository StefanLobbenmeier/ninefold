package de.ninefold

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.io.encoding.Base64

const val SUDOKU_INDEX_URL = "https://stefanlobbenmeier.github.io/sudoku-index/index.json"

interface SudokuIndexCache {
    suspend fun read(): String?
    suspend fun write(payload: String)
    fun readLegacy(): String? = null
    fun removeLegacy() {}
}

class MemorySudokuIndexCache : SudokuIndexCache {
    private var payload: String? = null
    override suspend fun read() = payload
    override suspend fun write(payload: String) { this.payload = payload }
}

data class SudokuIndexEntry(val id: String, val title: String, val source: String, val publishedAt: String, val puzzleUrl: String, val videoUrl: String? = null, val thumbnailUrl: String? = null, val durationSeconds: Int? = null, val sourceId: String = "",
    val puzzlePath: String? = null, val rules: Set<String> = emptySet(), val originalPuzzleUrl: String? = null,
)
data class SudokuIndex(val generatedAt: String, val entries: List<SudokuIndexEntry>)

internal fun catalogPuzzlePath(id: String): String =
    "puzzles/" + Base64.UrlSafe.encode(id.encodeToByteArray()).trimEnd('=').chunked(120).joinToString("/") + ".json"

internal fun parseSudokuIndex(payload: String): SudokuIndex {
    val root = Json.parseToJsonElement(payload).jsonObject
    require(root["schemaVersion"]?.jsonPrimitive?.int == 1) { "Unsupported sudoku index version." }
    val sources = root.getValue("sources").jsonArray.associate { item ->
        val source = item.jsonObject
        source.getValue("id").jsonPrimitive.content to source.getValue("name").jsonPrimitive.content
    }
    val entries = root.getValue("entries").jsonArray.map { item ->
        val entry = item.jsonObject
        val url = entry.getValue("puzzleUrl").jsonPrimitive.content
        require(url.startsWith("https://sudokupad.app/") && sudokuPadPuzzleId(url) != null) { "Invalid puzzle URL in index." }
        val metadata = entry["metadata"] as? JsonObject
        val videoId = metadata?.get("youtubeVideoId")?.jsonPrimitive?.contentOrNull?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
        SudokuIndexEntry(
            entry.getValue("id").jsonPrimitive.content,
            entry.getValue("title").jsonPrimitive.content,
            sources[entry.getValue("sourceId").jsonPrimitive.content] ?: entry.getValue("sourceId").jsonPrimitive.content,
            entry.getValue("publishedAt").jsonPrimitive.content,
            url,
            entry["links"]?.jsonArray?.firstOrNull { link ->
                link.jsonObject["mediaType"]?.jsonPrimitive?.content == "video"
            }?.jsonObject?.get("url")?.jsonPrimitive?.content?.takeIf { it.startsWith("https://") },
            metadata?.get("thumbnailUrl")?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") }
                ?: videoId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" },
            metadata?.get("durationSeconds")?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
            sourceId = entry.getValue("sourceId").jsonPrimitive.content,
            puzzlePath = entry["puzzlePath"]?.jsonPrimitive?.contentOrNull?.takeIf {
                it == catalogPuzzlePath(checkNotNull(sudokuPadPuzzleId(url)))
            },
            rules = (entry["rules"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.toSet(),
            originalPuzzleUrl = entry["originalPuzzleUrl"]?.jsonPrimitive?.contentOrNull?.takeIf {
                sudokuPadLink.containsMatchIn(it) &&
                    sudokuPadPuzzleId(it) == sudokuPadPuzzleId(url)
            },
        )
    }.distinctBy { it.id }.sortedByDescending { it.publishedAt }
    return SudokuIndex(root.getValue("generatedAt").jsonPrimitive.content, entries)
}

private val indexClient by lazy { HttpClient() }

class SudokuIndexRepository(
    private val cache: SudokuIndexCache,
    private val fetch: (suspend () -> String)? = null,
) {
    var usedOfflineIndex = false
        private set

    suspend fun cached(): SudokuIndex? {
        val saved = tryCache { cache.read()?.let(::parseSudokuIndex) }
        val legacyPayload = tryCache { cache.readLegacy() }
        if (legacyPayload == null) return saved

        val legacy = tryCache { parseSudokuIndex(legacyPayload) }
        if (saved != null && (legacy == null || saved.generatedAt >= legacy.generatedAt)) {
            tryCache { cache.removeLegacy() }
            return saved
        }
        if (legacy != null) {
            save(legacyPayload)
            return legacy
        }
        return null
    }

    private suspend fun save(payload: String) {
        tryCache {
            cache.write(payload)
            cache.removeLegacy()
        }
    }

    private suspend fun <T> tryCache(operation: suspend () -> T): T? = try {
        operation()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        // A missing, invalid or unavailable cache must not prevent use of the catalog.
        null
    }

    suspend fun refresh(): SudokuIndex {
        val payload = withTimeout(15_000) {
            usedOfflineIndex = false
            fetch?.invoke() ?: run {
                val response = indexClient.get(SUDOKU_INDEX_URL)
                require(response.status.isSuccess()) { "Sudoku index returned ${response.status.value}." }
                usedOfflineIndex = response.headers["X-Ninefold-Saved-Index"] == "true"
                response.bodyAsText()
            }
        }
        val index = parseSudokuIndex(payload)
        if (!usedOfflineIndex) save(payload)
        return index
    }
}
