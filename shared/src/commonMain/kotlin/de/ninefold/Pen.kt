package de.ninefold

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.round

@Serializable
enum class PenShape { Line, Cross, Circle }

@Serializable
data class PenMark(
    val start: GridPoint,
    val end: GridPoint = start,
    val shape: PenShape = PenShape.Line,
    val colour: Int? = null,
)

private fun GridPoint.distanceTo(other: GridPoint) = hypot(row - other.row, column - other.column)

private fun PenMark.cellIndex(size: Int): Int =
    start.row.toInt().coerceIn(0, size - 1) * size + start.column.toInt().coerceIn(0, size - 1)

internal fun togglePenSymbol(cells: List<CellState>, size: Int, point: GridPoint, colour: Int?): List<CellState> {
    if (point.row !in 0.0..size.toDouble() || point.column !in 0.0..size.toDouble()) return cells
    val center = GridPoint(floor(point.row).coerceAtMost(size - 1.0) + .5, floor(point.column).coerceAtMost(size - 1.0) + .5)
    val dy = point.row - center.row
    val dx = point.column - center.column
    val edge = if (abs(dx) >= abs(dy)) center.copy(column = round(point.column)) else center.copy(row = round(point.row))
    val centerDistance = point.distanceTo(center)
    val onEdge = point.distanceTo(edge) < centerDistance * .75
    if (!onEdge && centerDistance > .5) return cells

    val cross = PenMark(if (onEdge) edge else center, shape = PenShape.Cross, colour = colour)
    val index = cross.cellIndex(size)
    val marks = cells[index].penMarks
    val existing = marks.firstOrNull { it.shape != PenShape.Line && it.start == cross.start }
    val next = when {
        existing == null -> marks + cross
        !onEdge && existing.shape == PenShape.Cross -> marks - existing + cross.copy(shape = PenShape.Circle)
        else -> marks - existing
    }
    return cells.toMutableList().also { it[index] = cells[index].copy(penMarks = next) }
}

/** A drag uses one lattice and either adds or erases according to its first segment. */
internal class PenStroke(private val start: GridPoint, private val size: Int, private val colour: Int?) {
    private val path = mutableListOf<GridPoint>()
    private var centerLine = false

    fun extend(point: GridPoint) {
        if (path.isEmpty()) {
            val rowDelta = point.row - start.row
            val columnDelta = point.column - start.column
            val travel = maxOf(abs(rowDelta), abs(columnDelta))
            if (travel < .7) return
            val center = GridPoint(floor(start.row).coerceIn(0.0, size - 1.0) + .5, floor(start.column).coerceIn(0.0, size - 1.0) + .5)
            val corner = GridPoint(round(start.row).coerceIn(0.0, size.toDouble()), round(start.column).coerceIn(0.0, size.toDouble()))
            // Compare lattices over the first cell even if the pointer event jumped several cells.
            val scale = 1.0 / maxOf(1.0, travel)
            val firstStep = GridPoint(start.row + rowDelta * scale, start.column + columnDelta * scale)
            val centerEnd = nextPoint(center, firstStep, centers = true)
            val borderEnd = nextPoint(corner, firstStep, centers = false)
            centerLine = centerEnd != null && (borderEnd == null ||
                hypot(start.distanceTo(center), firstStep.distanceTo(centerEnd)) <=
                hypot(start.distanceTo(corner), firstStep.distanceTo(borderEnd)))
            val first = if (centerLine) center else corner
            val second = if (centerLine) centerEnd else borderEnd
            if (second == null) return
            path.add(first)
            path.add(second)
        }

        while (true) {
            val next = nextPoint(path.last(), point, centerLine) ?: break
            if (next == path.getOrNull(path.lastIndex - 1)) path.removeAt(path.lastIndex)
            else path.add(next)
        }
    }

    private fun nextPoint(from: GridPoint, to: GridPoint, centers: Boolean): GridPoint? {
        val inset = if (centers) .5 else 0.0
        val dy = to.row.coerceIn(inset, size - inset) - from.row
        val dx = to.column.coerceIn(inset, size - inset) - from.column
        val diagonal = centers && minOf(abs(dx), abs(dy)) >= .6 && minOf(abs(dx), abs(dy)) >= maxOf(abs(dx), abs(dy)) * .5
        if (maxOf(abs(dx), abs(dy)) < .7) return null
        return GridPoint(
            from.row + if (diagonal || abs(dy) > abs(dx)) if (dy > 0) 1.0 else -1.0 else 0.0,
            from.column + if (diagonal || abs(dx) >= abs(dy)) if (dx > 0) 1.0 else -1.0 else 0.0,
        )
    }

    fun segments(): List<PenMark> = path.zipWithNext { a, b ->
        val forward = a.row < b.row || (a.row == b.row && a.column < b.column)
        if (forward) PenMark(a, b, colour = colour) else PenMark(b, a, colour = colour)
    }.distinct()
}

private fun Set<PenMark>.matchingLine(line: PenMark) =
    firstOrNull { it.shape == PenShape.Line && it.start == line.start && it.end == line.end }

internal fun applyPenStroke(cells: List<CellState>, size: Int, segments: List<PenMark>): List<CellState> {
    val first = segments.firstOrNull() ?: return cells
    val erase = cells[first.cellIndex(size)].penMarks.matchingLine(first) != null
    return cells.toMutableList().also { next ->
        segments.forEach { line ->
            val index = line.cellIndex(size)
            val marks = next[index].penMarks
            val existing = marks.matchingLine(line)
            if (erase && existing != null) next[index] = next[index].copy(penMarks = marks - existing)
            if (!erase && existing == null) next[index] = next[index].copy(penMarks = marks + line)
        }
    }
}
