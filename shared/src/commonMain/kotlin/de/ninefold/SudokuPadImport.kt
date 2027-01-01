package de.ninefold

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.isSuccess
import kotlinx.serialization.json.*
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

internal const val SUDOKUPAD_DEFAULT_RULES = "No rules provided for this puzzle. Please check with the associated CTC video, or enquire with the source of the puzzle."
internal const val SUDOKUPAD_CELL_GRID_TARGET = "cell-grids"

private val sudokuPadClient by lazy { HttpClient() }
internal val sudokuPadLink = Regex("^https?://(?:www\\.)?sudokupad\\.app/(?:api/puzzle/)?([^?#]+)", RegexOption.IGNORE_CASE)
private val safePuzzleId = Regex("[A-Za-z0-9_./-]+")

fun sudokuPadPuzzleId(input: String): String? {
    val trimmed = input.trim()
    val id = sudokuPadLink.find(trimmed)?.groupValues?.get(1) ?: trimmed.takeIf { safePuzzleId.matches(it) }
    return id?.trim('/')?.takeIf { it.isNotEmpty() && safePuzzleId.matches(it) && ".." !in it && it.split('/').none { part -> part == "." || part.isEmpty() } }
}

suspend fun importSudokuPadPuzzle(input: String): Puzzle = importSudokuPadPuzzle(input, sudokuPadClient)

internal suspend fun reimportSudokuPadPuzzle(input: String): Puzzle =
    importSudokuPadPuzzle(input, sudokuPadClient, forceRefresh = true)

internal suspend fun fetchArchivedPuzzle(sourceUrl: String, path: String?): Puzzle =
    importSudokuPadPuzzle(sourceUrl, sudokuPadClient, archivePath = path)

internal suspend fun importSudokuPadPuzzle(
    input: String, client: HttpClient, forceRefresh: Boolean = false, archivePath: String? = null,
): Puzzle {
    val id = sudokuPadPuzzleId(input) ?: throw IllegalArgumentException("Enter a sudokupad.app puzzle link.")
    val refresh = if (forceRefresh) "?reimport=${kotlin.random.Random.nextLong()}" else ""
    val path = catalogPuzzlePath(id)
    require(archivePath == null || archivePath == path) { "Invalid puzzle path in index." }
    val response: HttpResponse = client.get(SUDOKU_INDEX_URL.substringBeforeLast('/') + "/" + (archivePath ?: path) + refresh)
    if (!response.status.isSuccess()) {
        require(response.status.value != 404) { "This puzzle is not in the Ninefold catalog." }
        error("The puzzle archive returned ${response.status.value}.")
    }
    val canonicalUrl = "https://sudokupad.app/$id"
    val originalUrl = input.trim().takeIf { it != canonicalUrl && sudokuPadLink.containsMatchIn(it) }
    return parseSudokuPadPayload(response.body(), canonicalUrl).copy(originalSourceUrl = originalUrl, shareBySource = true)
}

internal fun parseSudokuPadPayload(payload: String, sourceUrl: String? = null): Puzzle {
    val packageText = payload.trim()
    require(packageText.length <= 5_000_000) { "This puzzle is too large to import." }
    val (format, encoded) = when {
        packageText.startsWith("fpuzzles") -> "fpuz" to packageText.removePrefix("fpuzzles")
        packageText.startsWith("fpuz") -> "fpuz" to packageText.removePrefix("fpuz")
        packageText.startsWith("scl") -> "scl" to packageText.removePrefix("scl")
        packageText.startsWith("ctc") -> "scl" to packageText.removePrefix("ctc")
        else -> "scl" to packageText
    }
    val decoded = if (encoded.startsWith("{") || encoded.startsWith("[")) encoded
        else lzStringDecompressFromBase64(percentDecode(encoded))
    val root = parsePackedJson(decoded)
    return puzzleFromJson(root, format == "fpuz", sourceUrl).withImportedLineRules().let { puzzle ->
        puzzle.copy(importOmissions = sudokuPadOmissions(root, format == "fpuz", puzzle))
    }
}

private fun parsePackedJson(input: String): JsonObject {
    val json = Json { ignoreUnknownKeys = true; isLenient = true }
    val direct = runCatching { json.parseToJsonElement(input) }.getOrNull()
    val parsed = direct ?: json.parseToJsonElement(unzipPuzzleJson(input))
    return expandPackedProperties(parsed).jsonObject
}

private val packedProperties = mapOf(
    "c" to "color", "ca" to "cages", "ct" to "center", "c1" to "borderColor",
    "c2" to "backgroundColor", "ce" to "cells", "cs" to "cellSize", "a" to "arrows",
    "o" to "overlays", "u" to "underlays", "w" to "width", "h" to "height", "v" to "value",
    "vd" to "videos", "l" to "lines", "r" to "rounded", "re" to "regions", "fs" to "fontSize",
    "th" to "thickness", "hl" to "headLength", "wp" to "wayPoints", "t" to "title",
    "te" to "text", "dur" to "duration", "d2" to "d",
)

private fun expandPackedProperties(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.map { (key, value) ->
        (packedProperties[key] ?: key) to expandPackedProperties(value)
    }.toMap())
    is JsonArray -> JsonArray(element.map(::expandPackedProperties))
    else -> element
}

/** Reverses SudokuPad's PuzzleZipper representation before normal JSON parsing. */
private fun unzipPuzzleJson(packed: String): String {
    val quoted = singleQuotedStringsToJson(packed)
    val strings = mutableListOf<String>()
    val skeleton = buildString {
        var index = 0
        while (index < quoted.length) {
            if (quoted[index] != '"') { append(quoted[index++]); continue }
            val start = index++
            while (index < quoted.length) {
                if (quoted[index] == '\\') index += 2
                else if (quoted[index++] == '"') break
                else Unit
            }
            strings += quoted.substring(start, index)
            append("\"__{S${strings.lastIndex}}__\"")
        }
    }
    var json = skeleton
        .replace(Regex("([,\\{\\[])([a-zA-Z0-9]+):"), "$1\"$2\":")
        .replace(Regex("([,\\{\\[])(?=[,}\\]])"), "$1_")
        .replace("{_}", "{}")
        .replace(Regex("([,\\{\\[])_"), "$1{}")
        .replace(Regex(":f([,}\\]])"), ":false$1")
        .replace(Regex(":t([,}\\]])"), ":true$1")
        .replace(Regex(":#0([,}\\]])"), ":\"#000000\"$1")
        .replace(Regex(":#F([,}\\]])"), ":\"#FFFFFF\"$1")
        .replace(Regex(":([0-9a-fA-F]{6})([,}\\]])"), ":\"#$1\"$2")
    strings.forEachIndexed { index, value -> json = json.replace("\"__{S$index}__\"", value) }
    return json
}

private fun singleQuotedStringsToJson(input: String): String {
    if ('\'' !in input) return input
    return buildString {
        var index = 0
        var inString = false
        while (index < input.length) {
            val char = input[index++]
            if (!inString) {
                if (char == '\'') { append('"'); inString = true } else append(char)
            } else when {
                char == '\'' -> { append('"'); inString = false }
                char == '\\' && index < input.length && input[index] == '\'' -> { append('\''); index++ }
                char == '"' -> append("\\\"")
                else -> append(char)
            }
        }
        require(!inString) { "The SudokuPad data contains an unfinished string." }
    }
}

private fun puzzleFromJson(root: JsonObject, fpuzzles: Boolean, sourceUrl: String?): Puzzle {
    // Older exports store metadata as non-rendering cage values, e.g. "title: ...".
    // Explicit metadata takes precedence when both representations are present.
    val legacyMetadata = root.array("cages").orEmpty().mapNotNull { element ->
        val value = element.jsonObject.string("value") ?: return@mapNotNull null
        val key = value.substringBefore(':').trim().lowercase()
        if (':' !in value || key !in setOf("title", "author", "rules", "solution")) return@mapNotNull null
        key to JsonPrimitive(value.substringAfter(':').trim())
    }.toMap().let(::JsonObject)
    val nestedMetadata = root.obj("metadata")
    val metadata = JsonObject(legacyMetadata + (nestedMetadata ?: root))
    val sourceCells = (root.array(if (fpuzzles) "grid" else "cells") ?: root.array("cells"))
        ?: throw IllegalArgumentException("The puzzle has no grid.")
    val size = sourceCells.size
    require(size in 1..9 && sourceCells.all { it is JsonArray && it.size == size }) {
        "Only square SudokuPad grids from 1×1 to 9×9 are supported."
    }
    val initialValues = mutableMapOf<Int, Int>()
    val givens = sourceCells.flatMap { row -> row.jsonArray.map { cell ->
        cell.jsonObject["value"]?.asCellSymbol()?.symbolText()?.single() ?: '.'
    } }.joinToString("")
    val fixedGivens = givens.mapIndexed { index, symbol ->
        val cell = sourceCells[index / size].jsonArray[index % size].jsonObject
        if (fpuzzles && cell.boolean("given") != true && symbol != '.') {
            // Unmarked f-puzzles values can contain the setter's completed grid.
            // Only an explicit false denotes an authored editable starting value.
            if (cell.boolean("given") == false) initialValues[index] = symbol.cellSymbolOrNull()!!
            '.'
        } else symbol
    }.joinToString("")
    val cellShading = sourceCells.flatMapIndexed { r, row -> row.jsonArray.mapIndexedNotNull { c, element ->
        element.jsonObject.string("color")?.takeIf(::isImportedCellColor)?.let { color ->
            val fill = if (fpuzzles) fpuzzlesCellFill(color) else color
            PuzzleOverlay(GridPoint(r + .5, c + .5), 1.0, 1.0, fill, rounded = false)
        }
    } }
    val solution = metadata.string("solution") ?: root.array("solution")?.mapNotNull(JsonElement::asCellSymbol)?.joinToString("") { it.symbolText() }
    // f-puzzles can export ruleset at the root alongside a separate metadata object.
    val rulesText = listOfNotNull(nestedMetadata, root, legacyMetadata).firstNotNullOfOrNull { source ->
        source.string("rules")?.takeIf(String::isNotBlank)
            ?: source.string("ruleset")?.takeIf(String::isNotBlank)
    } ?: SUDOKUPAD_DEFAULT_RULES
    val rules = rulesText.trim().lines().map(String::trim)
    val successMessage = importedSuccessMessage(root, metadata)
    val boardImage = metadata.string("bgimage")?.trim()?.takeIf(::isEmbeddedBoardImage)?.let { dataUri ->
        PuzzleBoardImage(
            dataUri = dataUri,
            opacity = metadata.double("bgimageopacity")?.takeIf(Double::isFinite)?.coerceIn(0.0, 1.0)?.toFloat() ?: .2f,
            overlay = metadata.string("bgimagetarget") == "overlay",
        )
    }

    val rawCages = root.array(if (fpuzzles) "killercage" else "cages") ?: root.array("cages") ?: JsonArray(emptyList())
    val fog = mutableSetOf<CellPosition>()
    root.array("foglight")?.forEach { parseCell(it)?.let(fog::add) }
    val fogLinks = root.array("triggereffect")?.mapNotNull { element ->
        val entry = element.jsonObject
        val effect = entry.obj("effect") ?: return@mapNotNull null
        if (effect.string("type") != "foglight") return@mapNotNull null
        val trigger = entry.obj("trigger") ?: return@mapNotNull null
        FogLink(parseFogCells(trigger["cell"], size), parseFogCells(effect["cells"], size))
    }
    // SCL cages are graphical unless uniqueness is explicit or stated in the rules.
    // f-puzzles killercage entries carry killer semantics by definition.
    val defaultUnique = fpuzzles || Regex("killer", RegexOption.IGNORE_CASE).containsMatchIn(rulesText) ||
        Regex("digits (?:cannot|can not|must not) repeat in (?:a )?cages?", RegexOption.IGNORE_CASE).containsMatchIn(rulesText)
    val sharedCageTotal = rules.mapNotNull { rule ->
        Regex("^(?:all )?cages sum to (\\d+|fifteen)[.!]?$", RegexOption.IGNORE_CASE)
            .matchEntire(rule)?.groupValues?.get(1)?.let { if (it.equals("fifteen", true)) 15 else it.toIntOrNull() }
    }.distinct().singleOrNull()?.takeIf { it > 0 }
    val cages = rawCages.mapNotNull { element ->
        val cage = element.jsonObject
        val cells = cage.array("cells").orEmpty().mapNotNull(::parseCell).toSet()
        val value = cage.int("value")
        if (cage.string("value")?.startsWith("foglight", ignoreCase = true) == true) {
            fog += cells
            fog += parseFogCells(JsonPrimitive(cage.string("value")!!.substringAfter(':', "")), size)
            null
        } else if (cells.isNotEmpty() && (value != null || cage.string("value").isNullOrBlank())) {
            KillerCage(value, cells, unique = cage.boolean("unique") ?: defaultUnique,
                ruleTotal = sharedCageTotal.takeIf { value == null }, hidden = cage.boolean("hidden") == true)
        } else null
    }
    val maxima = if (fpuzzles) root.array("maximum").orEmpty().mapNotNull {
        parseFpuzzlesMaximum(it, size)
    }.toSet() else emptySet()
    val lines = parseLines(root, fpuzzles).withImportedDiagonals(root, size) + maximumChevrons(maxima, size)
    val littleKillers = if (fpuzzles) parseFpuzzlesLittleKillers(root, size) else emptyList()
    val rawOverlays = littleKillers.map { PuzzleOverlay(it.position, .6, .6, text = it.value.toString()) } + root.array("overlays").orEmpty().mapNotNull { parseOverlay(it, root.double("cellSize") ?: 50.0) } + if (fpuzzles) parseFpuzzlesOverlays(root, size) else emptyList()
    val (importedOverlays, graphicalQuadruples) = importQuadruples(rawOverlays, rulesText, size)
    val nativeQuadruples = if (fpuzzles) root.array("quadruple").orEmpty().mapNotNull {
        parseFpuzzlesQuadruple(it, size)
    } else emptyList()
    val overlays = importedOverlays + nativeQuadruples.map { clue ->
        PuzzleOverlay(
            center = GridPoint(clue.cells.minOf { it.row } + 1.0, clue.cells.minOf { it.column } + 1.0),
            width = .62, height = .62, backgroundColor = "#FFFFFF", borderColor = "#000000",
            text = quadrupleText(clue.digits), rounded = true, fontSize = if (clue.digits.size > 2) .22 else null,
        )
    }
    // f-puzzles renders cages without totals as shaded regions. Keep their
    // killer uniqueness semantics while preserving that visual distinction.
    val shadedCages = if (fpuzzles) cages.filter { !it.hidden && it.total == null }.flatMap { it.cells }.distinct().map {
        PuzzleOverlay(GridPoint(it.row + .5, it.column + .5), 1.0, 1.0, backgroundColor = "#E0E0E0")
    } else emptyList()
    val maximumShading = maxima.map { cell ->
        PuzzleOverlay(GridPoint(cell.row + .5, cell.column + .5), 1.0, 1.0, backgroundColor = "#CCCCCC")
    }
    val underlays = shadedCages + cellShading + root.array("underlays").orEmpty().mapNotNull { parseOverlay(it, root.double("cellSize") ?: 50.0) } + maximumShading + if (fpuzzles) parseFpuzzlesCellShading(root) else emptyList()
    val arrows = parseArrows(root, fpuzzles, overlays, size) + littleKillers.map { clue ->
        val first = clue.cells.first()
        val dr = (first.row + .5 - clue.position.row).compareTo(0.0)
        val dc = (first.column + .5 - clue.position.column).compareTo(0.0)
        PuzzleArrow(listOf(
            GridPoint(clue.position.row + dr * .35, clue.position.column + dc * .35),
            GridPoint(clue.position.row + dr * .85, clue.position.column + dc * .85),
        ))
    }
    val outsideClues = littleKillers + parseOutsideClues(rulesText, overlays, arrows, size)
        .filter { clue -> littleKillers.none { it.position == clue.position } }
    val hasFog = fogLinks != null || root.containsKey("foglight") || rawCages.any {
        it.jsonObject.string("value")?.startsWith("foglight", ignoreCase = true) == true
    }
    val video = (metadata.array("videos") ?: root.array("videos"))?.firstOrNull()
    return Puzzle(
        title = metadata.string("title") ?: "Imported SudokuPad puzzle",
        author = metadata.string("author") ?: "Unknown setter",
        givens = fixedGivens,
        size = size,
        regions = parseRegions(root, sourceCells, fpuzzles, size),
        initialValues = initialValues,
        solution = solution?.let { raw ->
            raw.filter { it.cellSymbolOrNull() != null }.uppercase().takeIf { it.length == size * size }
                ?: raw.filter(Char::isDigit).takeIf { it.length == size * size }
        },
        cages = cages + if (fpuzzles) root.array("cage").orEmpty().mapNotNull { parseFpuzzlesGraphicalCage(it, size) }
            else emptyList(),
        rules = rules,
        antiKing = metadata.boolean("antiking") ?: root.boolean("antiking") ?: false,
        antiKnight = metadata.boolean("antiknight") ?: root.boolean("antiknight") ?: false,
        lines = lines,
        arrows = arrows,
        overlays = overlays,
        underlays = underlays,
        outsideClues = outsideClues,
        quadruples = graphicalQuadruples + nativeQuadruples,
        fogLights = fog.takeIf { hasFog },
        fogLinks = fogLinks,
        sourceUrl = sourceUrl,
        videoUrl = (metadata.string("video") ?: metadata.string("videoUrl")
            ?: (video as? JsonPrimitive)?.contentOrNull
            ?: (video as? JsonObject)?.let { it.string("url") ?: it.string("id") })?.let { video ->
                when {
                    video.startsWith("https://") -> video
                    Regex("[A-Za-z0-9_-]{11}").matches(video) -> "https://www.youtube.com/watch?v=$video"
                    else -> null
                }
            },
        videoTitle = (video as? JsonObject)?.string("title"),
        successMessage = successMessage,
        boardImage = boardImage,
    )
}

internal fun parseFpuzzlesQuadruple(element: JsonElement, size: Int): QuadrupleClue? {
    val clue = element as? JsonObject ?: return null
    val digits = clue.array("values")?.map { it.asInt()?.takeIf { digit -> digit in 1..size } ?: return null }
        ?: return null
    if (digits.size !in 1..4) return null
    val cells = clue.array("cells")?.map { parseCell(it) ?: return null } ?: return null
    if (cells.size != 4 || cells.distinct().size != 4 ||
        cells.any { it.row !in 0 until size || it.column !in 0 until size }) return null
    if (cells.maxOf { it.row } - cells.minOf { it.row } != 1 ||
        cells.maxOf { it.column } - cells.minOf { it.column } != 1) return null
    return QuadrupleClue(digits, cells)
}

private fun quadrupleText(digits: List<Int>): String =
    digits.chunked(2).joinToString("\n") { it.joinToString(" ") }

private val surroundingCircleRule = Regex(
    """\bdigits in (?:[\w-]+ )*circles must appear (?:at least once )?in (?:the )?(?:four surrounding|surrounding four) cells\b""",
    RegexOption.IGNORE_CASE,
)

/** Some exporters split a quadruple into a circle and one tiny overlay per digit. */
private fun importQuadruples(overlays: List<PuzzleOverlay>, rules: String, size: Int): Pair<List<PuzzleOverlay>, List<QuadrupleClue>> {
    val describesCornerCircles = rules.contains("corner circles", ignoreCase = true) &&
        rules.contains("surrounding four cells", ignoreCase = true)
    val describesIntersectionCircles = rules.contains("circles at the intersection of four cells", ignoreCase = true) &&
        rules.contains("surrounding cells", ignoreCase = true)
    if (!rules.contains("quadruple", ignoreCase = true) && !describesCornerCircles &&
        !describesIntersectionCircles && !surroundingCircleRule.containsMatchIn(rules))
        return overlays to emptyList()
    val labels = mutableSetOf<PuzzleOverlay>()
    val replacements = mutableMapOf<PuzzleOverlay, PuzzleOverlay>()
    val clues = overlays.mapNotNull { circle ->
        val row = circle.center.row.toInt()
        val column = circle.center.column.toInt()
        if (!circle.rounded || circle.width !in .3..1.0 || circle.height !in .3..1.0 ||
            row !in 1 until size || column !in 1 until size ||
            abs(circle.center.row - row) > .001 || abs(circle.center.column - column) > .001) return@mapNotNull null
        val parts = overlays.filter { it != circle && it.width <= .2 && it.height <= .2 &&
            abs(it.center.row - circle.center.row) < circle.height / 2 &&
            abs(it.center.column - circle.center.column) < circle.width / 2 &&
            it.text?.toIntOrNull() in 1..9
        }
        val digits = if (parts.isNotEmpty()) parts.map { it.text!!.toInt() }
            else circle.text.orEmpty().filter(Char::isDigit).map { it.digitToInt() }
        if (digits.isEmpty() || digits.size > 4 || digits.any { it !in 1..9 }) return@mapNotNull null
        labels += parts
        replacements[circle] = circle.copy(text = quadrupleText(digits))
        QuadrupleClue(digits, listOf(CellPosition(row - 1, column - 1), CellPosition(row - 1, column),
            CellPosition(row, column - 1), CellPosition(row, column)))
    }
    return overlays.filterNot { it in labels }.map { replacements[it] ?: it } to clues
}

private fun importedSuccessMessage(root: JsonObject, metadata: JsonObject): String? {
    val explicit = listOf(
        metadata.string("successMessage"), root.string("successMessage"),
        metadata.string("msgcorrect"), root.string("msgcorrect"),
    ).firstOrNull { !it.isNullOrBlank() }
    if (explicit != null) return explicit.trim()

    val marker = Regex("^msgcorrect:\\s*([\\s\\S]+)$", RegexOption.IGNORE_CASE)
    return listOf("cages", "killercage", "cage").asSequence()
        .flatMap { root.array(it).orEmpty().asSequence() }
        .mapNotNull { element -> element.jsonObject.string("value") }
        .mapNotNull { value -> marker.matchEntire(value.trim())?.groupValues?.get(1)?.trim() }
        .firstOrNull { it.isNotEmpty() }
}

/** The outside cell and direction define the diagonal, independently of rule wording. */
private fun parseFpuzzlesLittleKillers(root: JsonObject, size: Int): List<OutsideClue> =
    root.array("littlekillersum").orEmpty().mapNotNull { element ->
        val clue = element as? JsonObject ?: return@mapNotNull null
        val position = clue["cell"]?.let(::parsePoint) ?: return@mapNotNull null
        val value = clue.int("value") ?: return@mapNotNull null
        val direction = when (clue.string("direction")) {
            "DR" -> 1 to 1; "DL" -> 1 to -1
            "UR" -> -1 to 1; "UL" -> -1 to -1
            else -> return@mapNotNull null
        }
        if (position.row in 0.0..size.toDouble() && position.column in 0.0..size.toDouble()) return@mapNotNull null
        val cells = diagonalCells(position, PuzzleArrow(listOf(position,
            GridPoint(position.row + direction.first, position.column + direction.second))), size)
        if (cells.isEmpty()) return@mapNotNull null
        OutsideClue(value, position, cells, OutsideClueType.DiagonalSum)
    }

private fun parseOutsideClues(rules: String, overlays: List<PuzzleOverlay>, arrows: List<PuzzleArrow>, size: Int): List<OutsideClue> =
    overlays.mapNotNull { overlay ->
        val value = overlay.text?.toIntOrNull() ?: return@mapNotNull null
        val point = overlay.center
        if (point.row in 0.0..size.toDouble() && point.column in 0.0..size.toDouble()) return@mapNotNull null
        val nearbyArrow = arrows.firstOrNull { arrow -> arrow.points.any {
            abs(it.row - point.row) < .75 && abs(it.column - point.column) < .75
        } }
        val type = when {
            nearbyArrow != null && rules.contains("diagonal", ignoreCase = true) -> OutsideClueType.DiagonalSum
            rules.contains("skyscraper", ignoreCase = true) -> OutsideClueType.Skyscraper
            else -> OutsideClueType.Unspecified
        }
        val cells = when (type) {
            OutsideClueType.DiagonalSum -> diagonalCells(point, requireNotNull(nearbyArrow), size)
            OutsideClueType.Skyscraper -> edgeCells(point, size)
            OutsideClueType.Unspecified -> emptyList()
        }
        OutsideClue(value, point, cells, type)
    }

private fun edgeCells(point: GridPoint, size: Int): List<CellPosition> = when {
    point.column < 0 -> List(size) { CellPosition(point.row.toInt().coerceIn(0, size - 1), it) }
    point.column >= size -> List(size) { CellPosition(point.row.toInt().coerceIn(0, size - 1), size - 1 - it) }
    point.row < 0 -> List(size) { CellPosition(it, point.column.toInt().coerceIn(0, size - 1)) }
    point.row >= size -> List(size) { CellPosition(size - 1 - it, point.column.toInt().coerceIn(0, size - 1)) }
    else -> emptyList()
}

private fun diagonalCells(clue: GridPoint, arrow: PuzzleArrow, size: Int): List<CellPosition> {
    val gridSize = size
    val first = arrow.points.first(); val last = arrow.points.last()
    val rowStep = (last.row - first.row).compareTo(0.0)
    val columnStep = (last.column - first.column).compareTo(0.0)
    var row = when { clue.row < 0 -> 0; clue.row >= size -> size - 1; else -> clue.row.toInt() + rowStep }
    var column = when { clue.column < 0 -> 0; clue.column >= size -> size - 1; else -> clue.column.toInt() + columnStep }
    return buildList {
        while (row in 0 until gridSize && column in 0 until gridSize) { add(CellPosition(row, column)); row += rowStep; column += columnStep }
    }
}

private val germanWhisperInstruction = Regex(
    """(?:^|[.!?]\s+)(?:Adjacent digits on (?:a green line|green lines) differ by at least (?:5|five)|Green lines are German whispers)\.""",
    RegexOption.IGNORE_CASE,
)

internal fun Puzzle.withImportedLineRules(): Puzzle = withImportedThermometers().withImportedGermanWhispers()

private fun Puzzle.withImportedGermanWhispers(): Puzzle {
    if (!germanWhisperInstruction.containsMatchIn(rules.joinToString(" ").trim())) return this
    val typedLines = lines.map { line ->
        // SudokuMaker exports this green with an optional CSS alpha channel.
        val green = line.color.lowercase().removeSuffix("ff") == "#67f067"
        if (line.rule == LineRule.Unspecified && green && line.svgPath == null &&
            line.points.size >= 2 && line.points.all { it.isCellCentre(size) }
        ) line.copy(rule = LineRule.GermanWhisper) else line
    }
    return if (typedLines == lines) this else copy(lines = typedLines)
}

private val slowThermometerInstruction = Regex(
    """(?:Normal sudoku rules apply\.\s*)?Slow thermo(?:meters?)?:\s*digits along each thermometer shape must either increase or stay the same at each step, from the round bulb to the tip\.""",
    RegexOption.IGNORE_CASE,
)

private val thermometerInstruction = Regex(
    """(?:^|[.!?]\s+)Digits along a thermometer increase from the bulb end\.""",
    RegexOption.IGNORE_CASE,
)

/** Convert explicit thermometer rules and matching SudokuPad artwork into typed clues. */
private fun Puzzle.withImportedThermometers(): Puzzle {
    val instructions = rules.joinToString(" ").trim()
    val rule = when {
        slowThermometerInstruction.matches(instructions) -> LineRule.SlowThermometer
        thermometerInstruction.containsMatchIn(instructions) -> LineRule.Thermometer
        else -> return this
    }
    val bulbs = (overlays + underlays).filter {
        it.rounded && it.text.isNullOrBlank() && it.width == it.height && it.width in .5..1.0
    }
    if (bulbs.isEmpty()) return this
    val typedLines = lines.map { line ->
        if (line.rule != LineRule.Unspecified) return@map line
        val path = line.importedThermometerPath(bulbs, size) ?: return@map line
        line.copy(
            points = path.map { GridPoint(it.row + .5, it.column + .5) },
            rule = rule,
            drawThermometerBulb = false,
        )
    }
    return if (typedLines == lines) this else copy(lines = typedLines)
}

private fun GridPoint.isCellCentre(size: Int): Boolean =
    cellPositionOrNull(size)?.let { this == GridPoint(it.row + .5, it.column + .5) } == true

private fun PuzzleLine.importedThermometerPath(bulbs: List<PuzzleOverlay>, size: Int): List<CellPosition>? {
    if (!points.all { it.isCellCentre(size) }) return null
    if (points.zipWithNext().any { (a, b) ->
        val rows = abs(a.row - b.row)
        val columns = abs(a.column - b.column)
        rows != 0.0 && columns != 0.0 && rows != columns
    }) return null
    val path = gridPathCells(points, size)
    if (path.size < 2 || path.distinct().size != path.size) return null
    val bulb = bulbs.singleOrNull {
        it.backgroundColor.equals(color, ignoreCase = true) && it.width > thickness / 50.0 &&
            it.center.cellPositionOrNull(size) in path
    }?.center
    return when (bulb) {
        points.first() -> path
        points.last() -> path.reversed()
        else -> null
    }
}

private fun parseLines(root: JsonObject, fpuzzles: Boolean): List<PuzzleLine> {
    val source = root.array("lines") ?: root.array("line") ?: JsonArray(emptyList())
    val generic = source.flatMap { element ->
        val line = element.jsonObject
        // f-puzzles stores generic line colors in outlineC.
        val color = (if (fpuzzles) line.string("outlineC") else null) ?: line.string("lineC") ?: line.string("color")
        val onCellGrid = !fpuzzles && line.string("target") == SUDOKUPAD_CELL_GRID_TARGET
        val groups = if (fpuzzles && line.array("lines") != null) line.array("lines").orEmpty().map(JsonElement::jsonArray)
            else listOf(line.array("wayPoints") ?: JsonArray(emptyList()))
        groups.mapNotNull { points ->
            val parsed = points.mapNotNull(::parsePoint)
            parsed.takeIf { it.size > 1 }?.let {
                PuzzleLine(it, color ?: "#A0A0A0", line.double("thickness") ?: 6.0, onCellGrid = onCellGrid)
            }
        }.ifEmpty {
            val svgPath = if (fpuzzles) null else line.string("d")?.takeIf { it.parseSudokuPadLinePath() != null }
            if (svgPath == null) emptyList() else listOf(PuzzleLine(
                points = emptyList(), color = color ?: "none",
                thickness = (line.double("thickness") ?: 1.0) * 50.0 / SUDOKUPAD_SVG_CELL_SIZE,
                onCellGrid = onCellGrid, svgPath = svgPath,
            ))
        }
    }
    if (!fpuzzles) return generic
    fun explicit(feature: String, rule: LineRule, color: String, thickness: Double) = root.array(feature).orEmpty().flatMap { element ->
        element.jsonObject.array("lines").orEmpty().mapNotNull { group ->
            val points = group.jsonArray.mapNotNull(::parsePoint)
            points.takeIf { it.size > 1 }?.let { PuzzleLine(it, color, thickness, rule) }
        }
    }
    return generic + explicit("thermometer", LineRule.Thermometer, "#B8B8B8", 12.0) +
        explicit("palindrome", LineRule.Palindrome, "#CFCFCF", 6.0)
}

private fun List<PuzzleLine>.withImportedDiagonals(root: JsonObject, size: Int): List<PuzzleLine> {
    val edge = size.toDouble()
    val diagonals = mapOf(
        "diagonal+" to listOf(GridPoint(0.0, edge), GridPoint(edge, 0.0)),
        "diagonal-" to listOf(GridPoint(0.0, 0.0), GridPoint(edge, edge)),
    )
    val lines = toMutableList()
    for ((flag, points) in diagonals) {
        if (root.boolean(flag) != true) continue
        // SudokuPad's SCL converter can supply both the flag and its artwork.
        val existing = lines.indexOfFirst {
            it.rule == LineRule.Unspecified && (it.points == points || it.points == points.asReversed())
        }
        if (existing >= 0) {
            lines[existing] = lines[existing].copy(rule = LineRule.Diagonal)
        } else {
            lines += PuzzleLine(points, color = "#34BBE6", thickness = 2.0, rule = LineRule.Diagonal)
        }
    }
    return lines
}

internal fun parseFpuzzlesGraphicalCage(element: JsonElement, size: Int): KillerCage? {
    val cage = element as? JsonObject ?: return null
    val label = cage.string("value")?.takeUnless(String::isBlank)
    // These are reserved for fog or metadata rather than printed cage labels.
    if (label in setOf("FOW", "FOGLIGHT") || label?.contains(Regex("^[a-z]+: ")) == true) return null
    val cells = cage.array("cells").orEmpty().mapNotNull(::parseCell)
        .filter { it.row in 0 until size && it.column in 0 until size }.toSet()
    if (cells.isEmpty()) return null
    return KillerCage(total = null, cells = cells, unique = false, hidden = cage.boolean("hidden") == true, label = label)
}

private fun fpuzzlesOverlayCenter(part: JsonObject): GridPoint? {
    part["cell"]?.let(::parsePoint)?.let { return it }
    val cells = part.array("cells").orEmpty().mapNotNull(::parseCell)
    if (cells.isEmpty()) return null
    return GridPoint(cells.map { it.row + .5 }.average(), cells.map { it.column + .5 }.average())
}

internal fun parseFpuzzlesText(element: JsonElement): PuzzleOverlay? {
    val part = element as? JsonObject ?: return null
    val center = fpuzzlesOverlayCenter(part) ?: return null
    val text = part.string("value")?.takeUnless(String::isEmpty) ?: return null
    val size = part.double("size")?.takeIf { it.isFinite() && it > 0 } ?: 1.0
    return PuzzleOverlay(
        center = center, width = .25, height = .25, textColor = part.string("fontC"), text = text,
        fontSize = (32 * size).roundToInt() / SUDOKUPAD_SVG_CELL_SIZE,
        angle = part.double("angle") ?: 0.0,
    )
}

private fun parseFpuzzlesOverlays(root: JsonObject, size: Int): List<PuzzleOverlay> = buildList {
    // Decorative shapes may sit between two cells or at a four-cell intersection.
    for (feature in listOf("circle", "rectangle")) root.array(feature).orEmpty().forEach { element ->
        val shape = element.jsonObject
        val center = fpuzzlesOverlayCenter(shape) ?: return@forEach
        add(PuzzleOverlay(
            center = center,
            width = shape.double("width") ?: .5,
            height = shape.double("height") ?: .5,
            backgroundColor = shape.string("baseC") ?: "#FFFFFF",
            borderColor = shape.string("outlineC") ?: "#000000",
            textColor = shape.string("fontC") ?: "#000000",
            text = shape.string("value"),
            rounded = feature == "circle",
        ))
    }
    fun pairMarks(feature: String, background: String, border: String?) {
        root.array(feature).orEmpty().forEach { element ->
            val mark = element.jsonObject
            val cells = mark.array("cells").orEmpty().mapNotNull(::parseCell)
            if (cells.size == 2) {
                val center = GridPoint((cells[0].row + cells[1].row + 1) / 2.0, (cells[0].column + cells[1].column + 1) / 2.0)
                val value = mark.string("value")
                val bareX = feature == "xv" && value?.trim().equals("X", ignoreCase = true)
                add(PuzzleOverlay(center, .33, .33, background, border.takeUnless { bareX },
                    if (background == "#000000") "#FFFFFF" else "#000000", value, rounded = !bareX))
            }
        }
    }
    pairMarks("difference", "#FFFFFF", "#000000")
    pairMarks("ratio", "#000000", null)
    pairMarks("xv", "#FFFFFF", "#000000")
    for (element in (root.array("arrows") ?: root.array("arrow")).orEmpty()) {
        val arrow = element.jsonObject
        val pill = fpuzzlesArrowPillCells(arrow, size)
        if (pill.isNotEmpty()) {
            val first = pill.first()
            val last = pill.last()
            val center = GridPoint((first.row + last.row + 1) / 2.0, (first.column + last.column + 1) / 2.0)
            add(PuzzleOverlay(center, last.column - first.column + .8, last.row - first.row + .8,
                "#FFFFFF", "#999999", rounded = true))
        } else {
            for (cell in arrow.array("cells").orEmpty().mapNotNull(::parseCell)) {
                add(PuzzleOverlay(GridPoint(cell.row + .5, cell.column + .5), .8, .8, "#FFFFFF", "#999999", rounded = true))
            }
        }
    }
    root.array("text").orEmpty().mapNotNullTo(this, ::parseFpuzzlesText)
}

internal fun parseFpuzzlesMaximum(element: JsonElement, size: Int): CellPosition? =
    (element as? JsonObject)?.get("cell")?.let(::parseCell)
        ?.takeIf { it.row in 0 until size && it.column in 0 until size }

private fun maximumChevrons(cells: Set<CellPosition>, size: Int): List<PuzzleLine> = buildList {
    val directions = listOf(-1 to 0, 0 to 1, 1 to 0, 0 to -1)
    for (cell in cells) for ((dr, dc) in directions) {
        val neighbor = CellPosition(cell.row + dr, cell.column + dc)
        if (neighbor.row !in 0 until size || neighbor.column !in 0 until size || neighbor in cells) continue
        val row = cell.row + .5
        val column = cell.column + .5
        add(PuzzleLine(listOf(
            GridPoint(row + .39 * dr + .1 * dc, column + .39 * dc - .1 * dr),
            GridPoint(row + .44 * dr, column + .44 * dc),
            GridPoint(row + .39 * dr - .1 * dc, column + .39 * dc + .1 * dr),
        ), color = "#000000", thickness = 1.0))
    }
}

private fun parseFpuzzlesCellShading(root: JsonObject): List<PuzzleOverlay> = buildList {
    root.array("even").orEmpty().forEach { element -> parseCell(element.jsonObject["cell"] ?: element)?.let { cell ->
        add(PuzzleOverlay(GridPoint(cell.row + .5, cell.column + .5), .55, .55, "#CFCFCF", rounded = false))
    } }
    root.array("odd").orEmpty().forEach { element -> parseCell(element.jsonObject["cell"] ?: element)?.let { cell ->
        add(PuzzleOverlay(GridPoint(cell.row + .5, cell.column + .5), .55, .55, "#FFFFFF", "#777777", rounded = true))
    } }
}

internal fun fpuzzlesArrowPillCells(arrow: JsonObject, size: Int): List<CellPosition> {
    val source = arrow.array("cells").orEmpty()
    val cells = source.mapNotNull(::parseCell).sortedWith(compareBy({ it.row }, { it.column }))
    if (cells.size < 2 || cells.size != source.size ||
        cells.any { it.row !in 0 until size || it.column !in 0 until size }) return emptyList()
    val first = cells.first()
    val last = cells.last()
    val horizontal = first.row == last.row && cells.withIndex().all { (index, cell) -> cell.column == first.column + index }
    val vertical = first.column == last.column && cells.withIndex().all { (index, cell) ->
        cell.column == first.column && cell.row == first.row + index
    }
    return if (horizontal || vertical) cells else emptyList()
}

private fun parseArrows(root: JsonObject, fpuzzles: Boolean, overlays: List<PuzzleOverlay>, size: Int): List<PuzzleArrow> {
    val source = root.array("arrows") ?: root.array("arrow") ?: JsonArray(emptyList())
    return source.flatMap { element ->
        val arrow = element.jsonObject
        if (fpuzzles && arrow.array("lines") != null) {
            val circle = arrow.array("cells")?.singleOrNull()?.let(::parseCell)
                ?.takeIf { it.row in 0 until size && it.column in 0 until size }
            val pillCells = fpuzzlesArrowPillCells(arrow, size)
            arrow.array("lines").orEmpty().mapNotNull { line ->
                val points = line.jsonArray.mapNotNull(::parsePoint)
                points.takeIf { it.size > 1 }?.let {
                    PuzzleArrow(it, circle = circle, pathCells = gridPathCells(points, size).distinct(), pillCells = pillCells)
                }
            }
        } else {
            val points = arrow.array("wayPoints").orEmpty().mapNotNull(::parsePoint)
            if (points.size < 2) emptyList() else {
                val start = points.first()
                val bulb = overlays.filter { it.rounded && it.width in .5..1.1 && it.height in .5..1.1 }
                    .minByOrNull { (it.center.row - start.row).pow(2) + (it.center.column - start.column).pow(2) }
                    ?.takeIf { abs(it.center.row - start.row) <= .7 && abs(it.center.column - start.column) <= .7 }
                listOf(PuzzleArrow(
                    points, arrow.string("color") ?: "#777777", arrow.double("thickness") ?: 3.0,
                    arrow.double("headLength") ?: .3, bulb?.center?.cellPositionOrNull(size),
                    gridPathCells(points, size).distinct(),
                ))
            }
        }
    }
}

private fun parseOverlay(element: JsonElement, cellSize: Double): PuzzleOverlay? {
    val value = element.jsonObject
    val sourceCenter = value["center"]?.let(::parsePoint) ?: return null
    val fontSize = value.double("fontSize")?.takeIf { it > 0 && cellSize > 0 }?.div(cellSize)
    val center = if (value.string("dominant-baseline") == "alphabetic" && fontSize != null)
        sourceCenter.copy(row = sourceCenter.row - fontSize * .3) else sourceCenter
    return PuzzleOverlay(
        center, value.double("width") ?: .3, value.double("height") ?: .3,
        // SVG stroke styles the label; only borderColor outlines the backing shape.
        value.string("backgroundColor"), value.string("borderColor"),
        value.string("color") ?: value.string("textColor"), value["text"]?.asString(),
        value.boolean("rounded") ?: (value.int("rounded") == 1), value.double("thickness") ?: 1.0,
        fontSize = fontSize, angle = value.double("angle") ?: 0.0,
    )
}

private fun parsePoint(element: JsonElement): GridPoint? {
    if (element is JsonPrimitive && element.isString) return parseCell(element)?.let { GridPoint(it.row + .5, it.column + .5) }
    val pair = element as? JsonArray ?: return null
    return GridPoint(pair.getOrNull(0)?.asDouble() ?: return null, pair.getOrNull(1)?.asDouble() ?: return null)
}

/** SudokuPad cell lists concatenate rNcN coordinates and rectangular ranges. */
private fun parseFogCells(element: JsonElement?, size: Int = 9): Set<CellPosition> {
    val gridSize = size
    if (element is JsonArray) return element.mapNotNull(::parseCell).filter { it.row in 0 until gridSize && it.column in 0 until gridSize }.toSet()
    val text = element?.asString()?.replace(Regex("[, ]+"), "") ?: return emptySet()
    return buildSet {
        Regex("r(\\d+)c(\\d+)(?:-r(\\d+)c(\\d+))?", RegexOption.IGNORE_CASE).findAll(text).forEach { match ->
            val (r1, c1, r2, c2) = match.destructured
            val rows = r1.toInt().coerceAtLeast(1)..(r2.toIntOrNull() ?: r1.toInt()).coerceAtMost(gridSize)
            val columns = c1.toInt().coerceAtLeast(1)..(c2.toIntOrNull() ?: c1.toInt()).coerceAtMost(gridSize)
            for (row in rows) for (column in columns) {
                if (row in 1..gridSize && column in 1..gridSize) add(CellPosition(row - 1, column - 1))
            }
        }
    }
}

private fun parseCell(element: JsonElement): CellPosition? {
    if (element is JsonArray) return CellPosition(element.getOrNull(0)?.asInt() ?: return null, element.getOrNull(1)?.asInt() ?: return null)
    val match = Regex("R(\\d+)C(\\d+)", RegexOption.IGNORE_CASE).matchEntire(element.asString() ?: return null) ?: return null
    return CellPosition((match.groupValues[1].toIntOrNull() ?: return null) - 1,
        (match.groupValues[2].toIntOrNull() ?: return null) - 1)
}

private fun JsonObject.obj(name: String): JsonObject? = get(name) as? JsonObject
private fun JsonObject.array(name: String): JsonArray? = get(name) as? JsonArray
private fun JsonObject.string(name: String): String? = get(name)?.asString()
private fun JsonObject.int(name: String): Int? = get(name)?.asInt()
private fun JsonObject.double(name: String): Double? = get(name)?.asDouble()
private fun JsonObject.boolean(name: String): Boolean? = (get(name) as? JsonPrimitive)?.booleanOrNull
private fun JsonElement.asString(): String? = (this as? JsonPrimitive)?.contentOrNull
private fun JsonElement.asCellSymbol(): Int? =
    asInt()?.takeIf { it in 0..9 } ?: asString()?.singleOrNull()?.letterSymbolOrNull()
private fun JsonElement.asInt(): Int? = (this as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
private fun JsonElement.asDouble(): Double? = (this as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()

private fun percentDecode(value: String): String {
    val bytes = mutableListOf<Byte>()
    var index = 0
    while (index < value.length) {
        if (value[index] == '%' && index + 2 < value.length) {
            val byte = value.substring(index + 1, index + 3).toIntOrNull(16)
            if (byte != null) { bytes += byte.toByte(); index += 3; continue }
        }
        // Encoded puzzle packages are ASCII; retain unexpected unicode as UTF-8 through its chars.
        bytes += value[index].code.toByte(); index++
    }
    return bytes.toByteArray().decodeToString()
}

/** LZ-String's `decompressFromBase64`, used by fpuz and scl packages. */
internal fun lzStringDecompressFromBase64(input: String): String {
    if (input.isEmpty()) return ""
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/="
    return lzDecompress(input.length, 32) { index -> alphabet.indexOf(input[index]).coerceAtLeast(0) }
}

private fun lzDecompress(length: Int, resetValue: Int, nextValue: (Int) -> Int): String {
    val dictionary = mutableListOf("0", "1", "2")
    var enlargeIn = 4
    var dictSize = 4
    var numBits = 3
    var dataValue = nextValue(0)
    var dataPosition = resetValue
    var dataIndex = 1
    fun readBits(count: Int): Int {
        var bits = 0; var power = 1
        repeat(count) {
            val bit = dataValue and dataPosition
            dataPosition = dataPosition shr 1
            if (dataPosition == 0) { dataPosition = resetValue; dataValue = if (dataIndex < length) nextValue(dataIndex++) else 0 }
            if (bit > 0) bits = bits or power
            power = power shl 1
        }
        return bits
    }
    val first = when (readBits(2)) {
        0 -> readBits(8).toChar().toString()
        1 -> readBits(16).toChar().toString()
        else -> return ""
    }
    dictionary += first
    var w = first
    val result = StringBuilder(first)
    while (dataIndex <= length) {
        var code = readBits(numBits)
        when (code) {
            0 -> { dictionary += readBits(8).toChar().toString(); code = dictSize++; enlargeIn-- }
            1 -> { dictionary += readBits(16).toChar().toString(); code = dictSize++; enlargeIn-- }
            2 -> return result.toString()
        }
        if (enlargeIn == 0) { enlargeIn = 2.0.pow(numBits).toInt(); numBits++ }
        val entry = dictionary.getOrNull(code) ?: if (code == dictSize) w + w.first() else throw IllegalArgumentException("Invalid SudokuPad compression data.")
        result.append(entry)
        dictionary += w + entry.first()
        dictSize++
        enlargeIn--
        w = entry
        if (enlargeIn == 0) { enlargeIn = 2.0.pow(numBits).toInt(); numBits++ }
    }
    throw IllegalArgumentException("Incomplete SudokuPad compression data.")
}

/** Restrict authored shading to unambiguous CSS hex colors; other encodings remain reported. */
internal fun isImportedCellColor(value: String): Boolean =
    Regex("^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$").matches(value)

private fun fpuzzlesCellFill(color: String): String {
    val rgb = when (color.length) {
        4 -> color.drop(1).map { "$it$it" }.joinToString("", prefix = "#")
        7 -> color
        else -> return color // CSS hex already includes alpha.
    }
    // SudokuPad uses half opacity for legacy f-puzzles shading with an RGB fill.
    return when (rgb.uppercase()) {
        "#000000", "#FFFFFF", "#CFCFCF" -> color
        else -> "${rgb}80"
    }
}

/** Preserve exported regions, including rectangular and irregular boxes. */
private fun parseRegions(root: JsonObject, cells: JsonArray, fpuzzles: Boolean, size: Int): List<Set<CellPosition>>? {
    val explicit = root.array("regions")?.map { region -> region.jsonArray.mapNotNull(::parseCell).toSet() }
    val regions = explicit ?: if (fpuzzles) {
        val entries = cells.flatMapIndexed { row, values -> values.jsonArray.mapIndexedNotNull { column, cell ->
            cell.jsonObject.int("region")?.let { it to CellPosition(row, column) }
        } }
        if (entries.isEmpty()) return null
        entries.groupBy({ it.first }, { it.second }).values.map { it.toSet() }
    } else return null
    require(regions.all { region -> region.all { it.row in 0 until size && it.column in 0 until size } }) {
        "The puzzle has region cells outside its grid."
    }
    return regions
}
