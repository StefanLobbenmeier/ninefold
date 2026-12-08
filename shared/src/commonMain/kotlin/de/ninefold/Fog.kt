package de.ninefold

import kotlin.math.abs
import kotlin.math.round

internal fun Puzzle.litCells(cells: List<CellState>): Set<CellPosition> {
    val gridSize = size
    val initial = fogLights ?: return buildSet { repeat(gridSize) { row -> repeat(gridSize) { column -> add(CellPosition(row, column)) } } }
    return buildSet {
        addAll(initial)
        if (fogLinks != null) {
            fogLinks.forEach { link ->
                if (link.triggers.all { position ->
                    val value = cells.getOrNull(position.index(gridSize))?.enteredValue()
                    value != null && (solution == null || solution.getOrNull(position.index(gridSize))?.cellSymbolOrNull() == value)
                }) addAll(link.cells)
            }
            return@buildSet
        }
        cells.forEachIndexed { index, cell ->
            val position = CellPosition(index / gridSize, index % gridSize)
            val value = cell.enteredValue() ?: return@forEachIndexed
            if (cell.given) {
                if (value == cell.value) add(position)
            } else if (solution == null || solution.getOrNull(index)?.cellSymbolOrNull() == value) {
                for (row in position.row - 1..position.row + 1) for (column in position.column - 1..position.column + 1) {
                    if (row in 0 until gridSize && column in 0 until gridSize) add(CellPosition(row, column))
                }
            }
        }
    }
}

private fun CellState.enteredValue(): Int? = if (given) fogEntry else value

internal fun CellState.withoutGiven(): CellState = copy(value = fogEntry, given = false, fogEntry = null)

internal fun Puzzle.visibleCells(
    cells: List<CellState>, lit: Set<CellPosition> = litCells(cells),
): List<CellState> {
    if (fogLights == null) return cells
    return cells.mapIndexed { index, cell ->
        if (cell.given && CellPosition(index / size, index % size) !in lit) cell.withoutGiven() else cell
    }
}

/** Reveal a whole XV/Kropki mark when either of the two cells sharing its edge is lit. */
internal fun PuzzleOverlay.isRevealedEdgeMark(litCells: Set<CellPosition>): Boolean {
    // SudokuPad exports XV labels with zero-width, 1.05-cell-high text boxes.
    // Their box dimensions describe text sizing rather than the painted glyph bounds.
    if (edgeSum() == null && !isKropkiDot()) return false
    return edgeMarkCells().any { it in litCells }
}

internal fun PuzzleOverlay.isKropkiDot(): Boolean =
    text.isNullOrBlank() && rounded && width > 0 && height > 0 &&
        width <= .5 && height <= .5 && (backgroundColor != null || borderColor != null) &&
        edgeMarkCells().isNotEmpty()

/** Keep partially hidden quadruples clipped by fog; lift the whole clue once all cells are lit. */
internal fun PuzzleOverlay.isRevealedQuadruple(clues: List<QuadrupleClue>, litCells: Set<CellPosition>): Boolean =
    rounded && clues.any { clue ->
        clue.cells.size == 4 && clue.cells.all { it in litCells } &&
            abs(center.row - (clue.cells.map { it.row }.average() + .5)) < .001 &&
            abs(center.column - (clue.cells.map { it.column }.average() + .5)) < .001
    }

internal fun PuzzleOverlay.edgeSum(): Int? {
    if (width !in 0.0..1.1 || height <= 0 || height > 1.1) return null
    return when (text?.trim()?.uppercase()) {
        "X" -> 10
        "V" -> 5
        else -> null
    }
}

internal fun PuzzleOverlay.edgeMarkCells(size: Int = 9): List<CellPosition> {
    fun near(a: Double, b: Double) = abs(a - b) < .001
    val row = round(center.row).toInt()
    val column = round(center.column).toInt()
    val horizontal = row in 1 until size && near(center.row, row.toDouble()) &&
        near(center.column, kotlin.math.floor(center.column) + .5) && center.column in 0.0..<size.toDouble()
    val vertical = column in 1 until size && near(center.column, column.toDouble()) &&
        near(center.row, kotlin.math.floor(center.row) + .5) && center.row in 0.0..<size.toDouble()
    return when {
        horizontal -> listOf(CellPosition(row - 1, center.column.toInt()), CellPosition(row, center.column.toInt()))
        vertical -> listOf(CellPosition(center.row.toInt(), column - 1), CellPosition(center.row.toInt(), column))
        else -> emptyList()
    }
}
