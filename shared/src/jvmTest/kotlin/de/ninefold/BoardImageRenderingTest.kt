package de.ninefold

import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import kotlin.io.encoding.Base64
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BoardImageRenderingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rendersCellColoursAndGridLinesOverAnOpaqueSvgWithOnlyAViewBox() {
        val svg = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="-10 -10 100 100">
                <path fill="#FF0000" d="M-10 -10h100v100h-100z"/>
            </svg>
        """.trimIndent()
        val dataUri = "data:image/svg+xml;base64," + Base64.encode(svg.encodeToByteArray())
        val puzzle = SudokuFixtures.empty.copy(boardImage = PuzzleBoardImage(dataUri, 1f, overlay = true))
        val cells = puzzle.startingCells().toMutableList().apply {
            this[CellPosition(4, 3).index(puzzle.size)] = CellState(colours = setOf(CellColour.Blue.number))
        }
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, cells, emptySet(), emptySet(),
                    modifier = Modifier.width(240.dp).testTag("board"), onSelect = {})
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            val pixels = compose.onNodeWithTag("board").captureToImage().toPixelMap()
            pixels[pixels.width / 2, pixels.height / 2] == Color.Red
        }
        val pixels = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        val colouredCell = pixels[pixels.width * 2 / 5, pixels.height / 2]
        assertTrue(colouredCell.blue > colouredCell.red, "Expected a blue cell over the red SVG, got $colouredCell")
        for (divider in listOf(5, 6)) {
            val line = pixels.sampleCellPoint(puzzle, 4.5, divider.toDouble())
            assertTrue(line.red < .95f, "Expected grid divider $divider over the red SVG, got $line")
        }
    }

    @Test fun rendersCellColoursAndGridLinesOverMultiCellUnderlays() {
        val puzzle = SudokuFixtures.empty.copy(underlays = listOf(
            PuzzleOverlay(GridPoint(4.5, 4.5), 9.0, 9.0, backgroundColor = "#FF0000"),
            PuzzleOverlay(GridPoint(2.5, 4.5), 9.0, 1.0, backgroundColor = "#FFFFFF"),
        ))
        val cells = puzzle.startingCells().toMutableList().apply {
            this[CellPosition(4, 3).index(puzzle.size)] = CellState(colours = setOf(CellColour.Blue.number))
        }
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, cells, emptySet(), emptySet(),
                    modifier = Modifier.width(240.dp).testTag("board"), onSelect = {})
            }
        }
        val pixels = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        fun sample(row: Double, column: Double) = pixels.sampleCellPoint(puzzle, row, column)

        assertEquals(Color.Red, sample(4.5, 4.5))
        assertEquals(Color.White, sample(2.5, 4.5))
        val colouredCell = sample(4.5, 3.5)
        assertTrue(colouredCell.blue > colouredCell.red, "Expected blue over the red underlay, got $colouredCell")
        assertTrue(sample(4.5, 5.0).red < .95f, "Expected the thin divider over the red underlay")
        assertTrue(sample(2.5, 6.0).red < .95f, "Expected the box divider over the white underlay")
    }

    private fun PixelMap.sampleCellPoint(puzzle: Puzzle, row: Double, column: Double): Color {
        val density = width / 240f
        val padding = puzzle.boardPaddingCells()
        val inset = (width * padding / (puzzle.size + 2 * padding) + 2 * density).roundToInt()
        val axis = BoardAxis(width - 2f * inset, (.95f * density).roundToInt().toFloat())
        return this[(inset + axis.at(column)).toInt(), (inset + axis.at(row)).toInt()]
    }
}
