package de.ninefold

import io.ktor.http.encodeURLParameter
import io.ktor.http.parseQueryString
import kotlin.io.encoding.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val DEFAULT_SHARE_BASE_URL = "https://stefanlobbenmeier.github.io/ninefold/"
private const val SHARE_PREFIX = "puzzle=v1."
private const val SUDOKUPAD_SHARE_PREFIX = "puzzle=sudokupad.v1."
private const val SUDOKUPAD_VIDEO_SHARE_PREFIX = "puzzle=sudokupad.v2."
private const val MAX_SHARE_LENGTH = 1_000_000
private const val SUDOKUPAD_URL = "https://sudokupad.app/"
private const val YOUTUBE_URL = "https://www.youtube.com/watch?v="
private val youtubeId = Regex("[A-Za-z0-9_-]{11}")
private val shareJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class SudokuPadVideoShare(val source: String, val video: String)

fun puzzleShareLink(puzzle: Puzzle, baseUrl: String = DEFAULT_SHARE_BASE_URL): String {
    val video = puzzle.videoUrl
    val source = puzzle.sourceUrl?.takeIf {
        puzzle.shareBySource == true && isSudokuPadUrl(it) && (video == null || video.startsWith("https://"))
    }
    val original = puzzle.originalSourceUrl?.takeIf {
        source != null && isSudokuPadUrl(it) && sudokuPadPuzzleId(it) == sudokuPadPuzzleId(source)
    }
    val reference = original ?: source
    val base = baseUrl.substringBefore('#').substringBefore('?')
    if (reference != null) {
        val id = checkNotNull(sudokuPadPuzzleId(reference))
        val sp = if (reference == SUDOKUPAD_URL + id) id else reference
        val yt = video?.let {
            it.removePrefix(YOUTUBE_URL).takeIf(youtubeId::matches) ?: it
        }
        val query = "sp=" + sp.encodeURLParameter() + (yt?.let { "&yt=" + it.encodeURLParameter() } ?: "")
        require(query.length <= MAX_SHARE_LENGTH) { "This puzzle is too large to share as a link." }
        val directory = base.trimEnd('/').removeSuffix("/index.html")
        return "$directory/share/?$query"
    }
    val payload = Base64.UrlSafe.encode(shareJson.encodeToString(puzzle).encodeToByteArray())
    require(payload.length <= MAX_SHARE_LENGTH) { "This puzzle is too large to share as a link." }
    return "$base#$SHARE_PREFIX$payload"
}

private fun shareQuery(link: String): String = link.substringBefore('#').substringAfter('?', "")

private fun hasSudokuPadShareQuery(link: String): Boolean =
    !isSudokuPadUrl(link) && shareQuery(link).splitToSequence('&').any { it.substringBefore('=') == "sp" }

internal fun isPuzzleShareLink(link: String): Boolean =
    link.substringAfter('#', "").startsWith("puzzle=") || hasSudokuPadShareQuery(link)

private fun isSudokuPadUrl(url: String): Boolean = sudokuPadLink.containsMatchIn(url) && sudokuPadPuzzleId(url) != null

internal fun Puzzle.needsShareSourceVerification(): Boolean =
    shareBySource == null && sourceUrl?.let(::isSudokuPadUrl) == true

internal suspend fun Puzzle.verifyShareSource(fetch: suspend (String) -> Puzzle): Puzzle {
    if (!needsShareSourceVerification()) return this
    val archived = try {
        withTimeoutOrNull(3_000) { fetch(checkNotNull(sourceUrl)) }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    } ?: return this
    val candidate = copy(shareBySource = true)
    return if (candidate == archived.copy(videoUrl = videoUrl, originalSourceUrl = originalSourceUrl)) candidate else this
}

private fun sudokuPadSharePrefix(fragment: String): String? = when {
    fragment.startsWith(SUDOKUPAD_SHARE_PREFIX) -> SUDOKUPAD_SHARE_PREFIX
    fragment.startsWith(SUDOKUPAD_VIDEO_SHARE_PREFIX) -> SUDOKUPAD_VIDEO_SHARE_PREFIX
    else -> null
}

/** Decodes self-contained share links. Source references are resolved by [importPuzzleLink]. */
fun puzzleFromShareLink(link: String): Puzzle? {
    val fragment = link.substringAfter('#', "")
    if (!fragment.startsWith("puzzle=") || sudokuPadSharePrefix(fragment) != null) return null
    require(fragment.startsWith(SHARE_PREFIX)) { "This puzzle link uses an unsupported version." }
    val payload = fragment.removePrefix(SHARE_PREFIX)
    require(payload.length in 1..MAX_SHARE_LENGTH) { "This puzzle link is empty or too large." }
    val puzzle = try {
        shareJson.decodeFromString<Puzzle>(Base64.UrlSafe.decode(payload).decodeToString(throwOnInvalidSequence = true))
    } catch (error: Exception) {
        throw IllegalArgumentException("This puzzle link is damaged or incomplete.", error)
    }
    require(puzzle.givens.length == puzzle.cellCount && puzzle.givens.all { it == '.' || it in '0'..'9' }) { "This puzzle link has an invalid grid." }
    require(puzzle.solution == null || (puzzle.solution.length == puzzle.cellCount && puzzle.solution.all { it in '0'..'9' })) { "This puzzle link has an invalid solution." }
    fun CellPosition.valid() = row in 0 until puzzle.size && column in 0 until puzzle.size
    fun GridPoint.valid() = row.isFinite() && column.isFinite()
    require(puzzle.regions.orEmpty().all { region -> region.all { it.valid() } } &&
        puzzle.cages.all { cage -> cage.cells.all { it.valid() } } &&
        puzzle.fogLights.orEmpty().all { it.valid() } &&
        puzzle.fogLinks.orEmpty().all { link -> (link.triggers + link.cells).all { it.valid() } } &&
        puzzle.lines.all { line -> line.points.all { it.valid() } && line.thickness.isFinite() &&
            (line.svgPath == null || line.svgPath.parseSudokuPadLinePath() != null) } &&
        puzzle.arrows.all { arrow -> arrow.points.all { it.valid() } && arrow.pathCells.all { it.valid() } &&
            (arrow.circle?.valid() != false) && arrow.pillCells.all { it.valid() } &&
            arrow.thickness.isFinite() && arrow.headLength.isFinite() } &&
        (puzzle.overlays + puzzle.underlays).all { it.center.valid() && it.width.isFinite() && it.height.isFinite() && it.thickness.isFinite() && (it.fontSize == null || (it.fontSize.isFinite() && it.fontSize > 0)) } &&
        puzzle.quadruples.all { clue -> clue.cells.size == 4 && clue.cells.distinct().size == 4 &&
            clue.cells.all { it.valid() } && clue.digits.size in 1..4 && clue.digits.all { it in 1..9 } } &&
        puzzle.outsideClues.all { clue -> clue.position.valid() && clue.cells.all { it.valid() } }
    ) { "This puzzle link has invalid clue positions." }
    return puzzle
}

internal suspend fun importPuzzleLink(
    input: String,
    fetchSudokuPad: suspend (String) -> Puzzle = ::importSudokuPadPuzzle,
): Puzzle {
    val link = input.trim()
    puzzleFromShareLink(link)?.let { return it }
    val fragment = link.substringAfter('#', "")
    val prefix = sudokuPadSharePrefix(fragment)
    if (prefix != null) {
        val payload = fragment.removePrefix(prefix)
        require(payload.length in 1..MAX_SHARE_LENGTH) { "This puzzle link is empty or too large." }
        val (source, video) = try {
            val contents = Base64.UrlSafe.decode(payload).decodeToString(throwOnInvalidSequence = true)
            if (prefix == SUDOKUPAD_VIDEO_SHARE_PREFIX) {
                val share = shareJson.decodeFromString<SudokuPadVideoShare>(contents)
                share.source to share.video
            } else contents to null
        } catch (error: Exception) {
            throw IllegalArgumentException("This puzzle link is damaged or incomplete.", error)
        }
        return importSudokuPadShare(source, video, fetchSudokuPad)
    }
    if (hasSudokuPadShareQuery(link)) {
        val query = shareQuery(link)
        require(query.length <= MAX_SHARE_LENGTH) { "This puzzle link is too large." }
        val parameters = parseQueryString(query)
        val sp = parameters.getAll("sp")?.singleOrNull().orEmpty()
        val source = if (isSudokuPadUrl(sp)) sp else SUDOKUPAD_URL + sudokuPadPuzzleId(sp).orEmpty()
        val videos = parameters.getAll("yt").orEmpty()
        require(videos.size <= 1) { "This puzzle link has an invalid video URL." }
        val video = videos.singleOrNull()?.let { if (youtubeId.matches(it)) YOUTUBE_URL + it else it }
        return importSudokuPadShare(source, video, fetchSudokuPad)
    }
    require(sudokuPadPuzzleId(link) != null) { "Paste a Ninefold share link or a sudokupad.app puzzle URL." }
    return fetchSudokuPad(link)
}

private suspend fun importSudokuPadShare(source: String, video: String?, fetch: suspend (String) -> Puzzle): Puzzle {
    require(isSudokuPadUrl(source)) { "This puzzle link has an invalid SudokuPad URL." }
    require(video == null || video.startsWith("https://")) { "This puzzle link has an invalid video URL." }
    val puzzle = fetch(source)
    return if (video == null) puzzle else puzzle.copy(videoUrl = video)
}

internal fun Puzzle.withReviewedImport(givens: String, lines: List<PuzzleLine>): Puzzle =
    if (this.givens == givens && this.lines == lines) this
    else copy(givens = givens, lines = lines, shareBySource = false)
