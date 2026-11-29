package de.ninefold

import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import kotlin.io.encoding.Base64
import kotlin.test.assertTrue

class BoardImageRenderingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rendersCellColoursOverAnOpaqueSvgWithOnlyAViewBox() {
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
    }
}
