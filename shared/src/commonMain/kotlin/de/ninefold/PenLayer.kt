package de.ninefold

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp

internal class PenInput(
    val colour: Int?,
    val onTap: (GridPoint) -> Unit,
    val onStroke: (List<PenMark>) -> Unit,
)

@Composable
internal fun penGesture(
    gridSize: Int,
    boxGap: Dp,
    input: PenInput,
    onPreview: (List<PenMark>) -> Unit,
): Modifier {
    val currentInput by rememberUpdatedState(input)
    val currentPreview by rememberUpdatedState(onPreview)
    return Modifier.pointerInput(gridSize, boxGap) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val pen = currentInput
            val x = BoardAxis(size.width.toFloat(), boxGap.toPx(), gridSize)
            val y = BoardAxis(size.height.toFloat(), boxGap.toPx(), gridSize)
            if (x.cellSize <= 0f || y.cellSize <= 0f) return@awaitEachGesture
            fun gridPoint(position: Offset) = GridPoint(
                (y.normalized(position.y) * gridSize).toDouble(),
                (x.normalized(position.x) * gridSize).toDouble(),
            )
            val start = gridPoint(down.position)
            val stroke = PenStroke(start, gridSize, pen.colour)
            val tapSlop = minOf(viewConfiguration.touchSlop, x.cellSize * .25f)
            var dragged = false
            var preview = emptyList<PenMark>()
            down.consume()
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                    dragged = dragged || (change.position - down.position).getDistance() > tapSlop
                    if (dragged) {
                        stroke.extend(gridPoint(change.position))
                        preview = stroke.segments()
                        currentPreview(preview)
                    }
                    change.consume()
                    if (!change.pressed) {
                        if (dragged) currentInput.onStroke(preview)
                        else currentInput.onTap(start)
                    }
                } while (change.pressed)
            } finally {
                currentPreview(emptyList())
            }
        }
    }
}

@Composable
internal fun PenLayer(gridSize: Int, cells: List<CellState>, inset: Dp, boxGap: Dp, preview: List<PenMark>) {
    val marks = remember(cells, preview, gridSize) {
        applyPenStroke(cells, gridSize, preview).flatMap { it.penMarks }
    }
    if (marks.isEmpty()) return
    Canvas(Modifier.fillMaxSize().padding(inset)) {
        val x = BoardAxis(size.width, boxGap.toPx(), gridSize)
        val y = BoardAxis(size.height, boxGap.toPx(), gridSize)
        fun position(point: GridPoint) = Offset(x.at(point.column), y.at(point.row))

        val width = x.cellSize * .065f
        marks.forEach { mark ->
            val color = mark.colour?.let(CellColour::fromNumber)?.penSwatch ?: CellColour.Green.penSwatch
            val start = position(mark.start)
            when (mark.shape) {
                PenShape.Line -> drawLine(color, start, position(mark.end), width, StrokeCap.Round)
                PenShape.Cross -> {
                    val radius = x.cellSize * .14f
                    val diagonal = Offset(radius, radius)
                    val otherDiagonal = Offset(radius, -radius)
                    // A light outline keeps an X visible on top of a dark cell border.
                    drawLine(Color.White, start - diagonal, start + diagonal, width * 1.6f, StrokeCap.Round)
                    drawLine(Color.White, start - otherDiagonal, start + otherDiagonal, width * 1.6f, StrokeCap.Round)
                    drawLine(color, start - diagonal, start + diagonal, width, StrokeCap.Round)
                    drawLine(color, start - otherDiagonal, start + otherDiagonal, width, StrokeCap.Round)
                }
                PenShape.Circle -> drawCircle(color, x.cellSize * .33f, start, style = Stroke(width))
            }
        }
    }
}
