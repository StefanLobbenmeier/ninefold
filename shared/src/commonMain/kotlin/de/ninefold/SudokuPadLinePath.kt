package de.ninefold

import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.PathParser

internal const val SUDOKUPAD_SVG_CELL_SIZE = 64.0

internal fun String.parseSudokuPadLinePath(): PathParser? {
    val first = firstOrNull { !it.isWhitespace() }
    if (first != 'M' && first != 'm') return null
    val parser = runCatching { PathParser().parsePathString(this) }.getOrNull() ?: return null
    return parser.takeIf {
        it.toNodes().any { node -> node !is PathNode.MoveTo && node !is PathNode.RelativeMoveTo && node != PathNode.Close }
    }
}

internal fun String.toSudokuPadLinePath(): Path? {
    val parser = parseSudokuPadLinePath() ?: return null
    return runCatching {
        val path = parser.toPath()
        val bounds = path.getBounds()
        path.takeIf {
            !it.isEmpty && bounds.left.isFinite() && bounds.top.isFinite() &&
                bounds.right.isFinite() && bounds.bottom.isFinite()
        }
    }.getOrNull()
}
