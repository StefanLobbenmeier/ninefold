package de.ninefold

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Paths refer to expanded source JSON, not to the rendered puzzle. No source payload is retained. */
@Serializable
data class ImportOmission(val path: String, val kind: String, val detail: String)

internal fun sudokuPadOmissions(root: JsonObject, fpuzzles: Boolean, puzzle: Puzzle): List<ImportOmission> {
    val result = mutableListOf<ImportOmission>()
    fun meaningful(v: JsonElement): Boolean = when (v) {
        JsonNull -> false
        is JsonObject -> v.values.any(::meaningful)
        is JsonArray -> v.any(::meaningful)
        else -> (v as JsonPrimitive).contentOrNull?.let { it.isNotBlank() } == true
    }
    fun report(path: String, detail: String, kind: String = "ignored") { result += ImportOmission(path, kind, detail) }
    fun fields(obj: JsonObject, path: String, supported: String) {
        val known = supported.split(' ').toSet()
        obj.forEach { (key, value) -> if (key !in known && meaningful(value)) report("$path.$key", "Source property is not imported.") }
    }
    val metadata = "title author rules ruleset solution antiking antiknight video videoUrl videos successMessage msgcorrect bgimage bgimageopacity bgimagetarget"
    val fpuzzlesOnly = listOf("cage", "text", "thermometer", "palindrome", "circle", "rectangle", "difference", "ratio", "xv", "even", "odd", "littlekillersum", "quadruple", "maximum")
    fields(root, "$", "$metadata id size regions cellSize cells grid metadata cages killercage lines line arrows arrow overlays underlays foglight triggereffect diagonal+ diagonal- ${fpuzzlesOnly.joinToString(" ")}")
    (root["metadata"] as? JsonObject)?.let { fields(it, "$.metadata", metadata) }
    val graphicalArrays = listOf("cages", "killercage", "lines", "line", "arrows", "arrow", "overlays", "underlays", "foglight", "triggereffect") + fpuzzlesOnly
    graphicalArrays.forEach { key ->
        root[key]?.takeIf { meaningful(it) && it !is JsonArray }?.let {
            report("$.$key", "Expected an array; source content is not parsed.")
        }
    }
    if (!fpuzzles) for (key in fpuzzlesOnly) {
        if (meaningful(root[key] ?: JsonNull)) report("$.$key", "This source feature is only parsed in f-puzzles format.")
    }
    val sourceMetadata = root["metadata"] as? JsonObject
    val imageMetadata = sourceMetadata ?: root
    if (meaningful(imageMetadata["bgimage"] ?: JsonNull) && puzzle.boardImage == null) {
        val path = if (sourceMetadata == null) "$.bgimage" else "$.metadata.bgimage"
        report(path, "Board artwork must be an embedded SVG, PNG, JPEG, GIF, or WebP image.")
    }
    val sourceSolution = sourceMetadata?.get("solution") ?: root["solution"]
    if (meaningful(sourceSolution ?: JsonNull) && puzzle.solution == null)
        report("$.solution", "Solution is discarded because it does not produce ${puzzle.cellCount} digits.")
    for (key in listOf("videos")) {
        val videos = ((root["metadata"] as? JsonObject)?.get(key) ?: root[key]) as? JsonArray
        (videos?.firstOrNull() as? JsonObject)?.let { fields(it, "$.videos[0]", "url id title") }
        if (videos != null && videos.size > 1) report("$.$key", "Only the first video is considered.", "partial")
    }
    fun objects(key: String, supported: String, inspect: (JsonObject, String) -> Unit = { _, _ -> }) {
        (root[key] as? JsonArray)?.forEachIndexed { i, value ->
            val path = "$.${key}[$i]"
            val obj = value as? JsonObject
            if (obj == null) report(path, "Entry cannot be parsed.") else { fields(obj, path, supported); inspect(obj, path) }
        }
    }
    fun point(v: JsonElement): Boolean = when (v) {
        is JsonArray -> v.size == 2 && v.all { (it as? JsonPrimitive)?.doubleOrNull != null }
        is JsonPrimitive -> Regex("[rR][1-9][cC][1-9]").matches(v.content)
        else -> false
    }
    fun points(v: JsonElement?, path: String, minimum: Int) {
        val array = v as? JsonArray
        if (array == null || array.count(::point) < minimum) report(path, "Geometry is dropped or incomplete.", "partial")
        array?.forEachIndexed { i, item -> if (!point(item)) report("$path[$i]", "Coordinate is ignored or truncated.", "partial") }
    }
    for (key in listOf("cells", "grid")) (root[key] as? JsonArray)?.forEachIndexed { r, row ->
        (row as? JsonArray)?.forEachIndexed { c, cell -> (cell as? JsonObject)?.let {
            val path = "$.${key}[$r][$c]"
            fields(it, path, if (fpuzzles) "value given color region" else "value given color")
            if (meaningful(it["given"] ?: JsonNull) && (it["given"] as? JsonPrimitive)?.booleanOrNull == null)
                report("$path.given", "Unrecognized fixed-clue flag; only boolean flags are supported.")
            if (meaningful(it["color"] ?: JsonNull) &&
                (it["color"] as? JsonPrimitive)?.contentOrNull?.let(::isImportedCellColor) != true)
                report("$path.color", "Cell shading is only imported for CSS hex colors.")
            val digit = (it["value"] as? JsonPrimitive)?.intOrNull
            if (meaningful(it["value"] ?: JsonNull) && digit !in 0..9) report("$.${key}[$r][$c].value", "Value is not imported as a digit.")
        } }
    }
    for (key in listOf("overlays", "underlays")) objects(key, "center width height backgroundColor borderColor stroke color textColor text rounded thickness fontSize angle") { obj, path ->
        if (obj["center"]?.let(::point) != true) report(path, "Overlay has no usable center and is dropped.")
    }
    for (key in listOf("lines", "line", "arrows", "arrow", "thermometer", "palindrome")) objects(key,
        when {
            key in listOf("thermometer", "palindrome") -> "lines"
            key in listOf("arrows", "arrow") -> if (fpuzzles) "lines cells wayPoints color thickness headLength" else "wayPoints color thickness headLength"
            else -> if (fpuzzles) "lines wayPoints outlineC lineC color thickness" else "wayPoints d lineC color thickness target"
        }) { obj, path ->
        val sclLine = !fpuzzles && key in listOf("lines", "line")
        if (sclLine && meaningful(obj["target"] ?: JsonNull) &&
            (obj["target"] as? JsonPrimitive)?.content !in setOf("arrows", SUDOKUPAD_CELL_GRID_TARGET)) {
            report("$path.target", "Source line layer is not imported.")
        }
        if (fpuzzles && key in listOf("arrows", "arrow") && obj["lines"] is JsonArray) {
            for (style in listOf("color", "thickness", "headLength")) if (meaningful(obj[style] ?: JsonNull))
                report("$path.$style", "f-puzzles arrow styling is not imported.")
        }
        if (fpuzzles && obj["lines"] is JsonArray) (obj["lines"] as JsonArray).forEachIndexed { i, group -> points(group, "$path.lines[$i]", 2) }
        else if (sclLine && (obj["wayPoints"] as? JsonArray).orEmpty().count(::point) < 2 && meaningful(obj["d"] ?: JsonNull)) {
            if ((obj["d"] as? JsonPrimitive)?.contentOrNull?.parseSudokuPadLinePath() == null)
                report("$path.d", "SVG line path cannot be parsed.", "partial")
        } else points(obj["wayPoints"], "$path.wayPoints", 2)
        if (fpuzzles && key in listOf("arrows", "arrow") && ((obj["cells"] as? JsonArray)?.size ?: 0) > 1 &&
            fpuzzlesArrowPillCells(obj, puzzle.size).isEmpty()) {
            report("$path.cells", "Arrow pill cells must form a contiguous row or column for validation.", "validation")
        }
    }
    for (key in listOf("cages", "killercage")) objects(key, "cells value unique hidden") { obj, path ->
        val value = (obj["value"] as? JsonPrimitive)?.content.orEmpty()
        if (meaningful(obj["unique"] ?: JsonNull) && (obj["unique"] as? JsonPrimitive)?.booleanOrNull == null)
            report("$path.unique", "Unrecognized cage uniqueness; only boolean flags are supported.")
        if (meaningful(obj["hidden"] ?: JsonNull) && (obj["hidden"] as? JsonPrimitive)?.booleanOrNull == null)
            report("$path.hidden", "Unrecognized cage visibility; only boolean flags are supported.")
        val marker = value.substringBefore(':').lowercase().trim()
        if (marker !in setOf("title", "author", "rules", "solution", "msgcorrect", "foglight")) {
            points(obj["cells"], "$path.cells", 1)
            if (value.isNotBlank() && value.toIntOrNull() == null) report("$path.value", "Non-numeric cage label and cage are dropped.")
        }
    }
    if (fpuzzles) {
        objects("cage", "cells value hidden") { obj, path ->
            if (parseFpuzzlesGraphicalCage(obj, puzzle.size) == null)
                report(path, "Graphical cage has no usable outline or uses a reserved label.")
            else points(obj["cells"], "$path.cells", 1)
        }
        objects("text", "cell cells value fontC size angle") { obj, path ->
            if (parseFpuzzlesText(obj) == null) report(path, "Text has no usable center or value and is dropped.")
        }
        if ((root["cage"] as? JsonArray).orEmpty().any { parseFpuzzlesGraphicalCage(it, puzzle.size) != null })
            report("$.cage", "Graphical cage borders and labels are display only.", "validation")
    }
    if (puzzle.cages.any { !it.hidden && it.displayLabel == null && it.ruleTotal == null })
        report("$.rules", "Unlabelled cages preserve geometry and any uniqueness rule; additional cage rules require manual review in special rules.", "validation")
    objects("triggereffect", "trigger effect") { obj, path ->
        val trigger = obj["trigger"] as? JsonObject
        val effect = obj["effect"] as? JsonObject
        if ((effect?.get("type") as? JsonPrimitive)?.content != "foglight" || trigger == null) report(path, "Only foglight effects with a trigger are imported.")
        else {
            fields(trigger, "$path.trigger", "cell")
            fields(effect, "$path.effect", "type cells")
            if (trigger["cell"] == null || effect["cells"] == null) report(path, "Fog link is missing its trigger or reveal cells.", "partial")
        }
    }
    objects("littlekillersum", "cell cells direction value") { obj, path ->
        val position = (obj["cell"] as? JsonPrimitive)?.contentOrNull?.let {
            Regex("[rR](\\d+)[cC](\\d+)").matchEntire(it)
        }?.let { GridPoint(it.groupValues[1].toInt() - .5, it.groupValues[2].toInt() - .5) }
        if (fpuzzles && (position == null || puzzle.outsideClues.none { it.position == position }))
            report(path, "Little killer clue has no usable outside cell, direction, or total and is dropped.")
    }
    if (fpuzzles) objects("quadruple", "cells values") { obj, path ->
        if (parseFpuzzlesQuadruple(obj, puzzle.size) == null)
            report(path, "Quadruple has invalid digits or does not cover a 2×2 block.")
    }
    if (fpuzzles) objects("maximum", "cell") { obj, path ->
        if (parseFpuzzlesMaximum(obj, puzzle.size) == null)
            report(path, "Maximum clue has no usable cell.")
    }
    for (key in listOf("circle", "rectangle", "difference", "ratio", "xv", "even", "odd")) objects(key, "cells cell value width height baseC outlineC fontC")
    if (puzzle.lines.any { it.rule == LineRule.Unspecified } || listOf("difference", "ratio", "xv", "even", "odd").any { meaningful(root[it] ?: JsonNull) })
        report("$.rules", "Some graphical clues have no automatic validation; original rule text is preserved in special rules.", "validation")
    if (puzzle.rules.any { it.isNotBlank() && it != "Normal sudoku rules apply." && it != SUDOKUPAD_DEFAULT_RULES })
        report("$.rules", "Original rule text is preserved for manual review in special rules; only modeled constraints are automatically checked.", "validation")
    return result
}
