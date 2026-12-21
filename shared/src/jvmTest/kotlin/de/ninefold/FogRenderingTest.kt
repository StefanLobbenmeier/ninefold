package de.ninefold

import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FogRenderingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun legacyFpuzzlesCellShadingUsesHalfOpacityInRevealedCells() {
        val payload = SudokuFixtures.fpuzzlesPayload(givens = "....", properties = """"foglight":["R1C1","R1C2","R2C2"]""")
            .replace("[{}, {}]", """[{"c":"#F9B"},{"c":"#30609040"}]""")
        val puzzle = requireNotNull(puzzleFromShareLink(puzzleShareLink(parseSudokuPadPayload(payload))))
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, puzzle.startingCells(), emptySet(), emptySet(),
                    modifier = Modifier.width(240.dp).testTag("board"), onSelect = {})
            }
        }

        val pixels = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        val first = pixels.width / 4
        val second = pixels.width * 3 / 4
        assertEquals(Color(0xFFFFCCDD), pixels[first, first])
        assertEquals(Color(0xFFCBD7E3), pixels[second, first])
        assertEquals(Color(0xFFB4B7B5), pixels[first, second])
        assertEquals(Color(0xFFCBD7E3), pixels[second, second])
    }

    @Test fun importedGridLinesStayVisibleAboveFog() {
        val imported = parseSudokuPadPayload(SudokuFixtures.sudokuPadPayload(properties = """
            "foglight":[],
            "lines":[
                {"target":"cell-grids","wayPoints":[[0.5,0.2],[0.5,0.8]],"color":"#fff","thickness":6},
                {"wayPoints":[[0.5,1.2],[0.5,1.8]],"color":"#fff","thickness":6}
            ]
        """))
        val puzzle = requireNotNull(puzzleFromShareLink(puzzleShareLink(imported)))
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, puzzle.startingCells(), emptySet(), emptySet(),
                    modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }

        val pixels = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        val cell = pixels.width / 9f
        assertEquals(Color.White, pixels[(cell * .5f).toInt(), (cell * .5f).toInt()])
        assertEquals(Color(0xFFB4B7B5), pixels[(cell * 1.5f).toInt(), (cell * .5f).toInt()])
        assertTrue(imported.importOmissions.none { it.path.endsWith(".target") })
    }

    @Test fun killerCageOutlineContinuesToTheFogBoundaryAcrossABoxDivider() {
        val left = CellPosition(2, 2)
        val right = CellPosition(2, 3)
        var lit by mutableStateOf(setOf(left))
        val base = SudokuFixtures.empty.copy(cages = listOf(KillerCage(total = 10, cells = setOf(left, right))))
        compose.setContent {
            MaterialTheme {
                val puzzle = base.copy(fogLights = lit)
                SudokuBoard(puzzle, puzzle.startingCells(), emptySet(), emptySet(),
                    modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }
        val board = compose.onNodeWithTag("board")
        val partial = board.captureToImage().toPixelMap()
        compose.runOnIdle { lit = setOf(left, right) }
        val full = board.captureToImage().toPixelMap()
        val density = full.width / 450f
        val inset = kotlin.math.round(2 * density).toInt()
        val axis = BoardAxis(full.width - 2f * inset, kotlin.math.round(.95f * density))
        val boundary = inset + axis.divider(3).toInt()
        val rowTop = inset + axis.divider(2).toInt()
        val rowBottom = boundary
        val cageColor = Color(0xFF826B87)
        fun cagePixels(pixels: androidx.compose.ui.graphics.PixelMap, columns: IntRange) =
            (rowTop until rowBottom).flatMap { y ->
                columns.filter { x -> pixels[x, y] == cageColor }.map { x -> x to y }
            }

        val visibleColumns = (inset + axis.divider(2).toInt()) until boundary
        val hiddenColumns = (boundary + 1) until (inset + axis.divider(4).toInt())
        val visibleOutline = cagePixels(partial, visibleColumns)
        assertTrue(visibleOutline.isNotEmpty())
        assertEquals(cagePixels(full, visibleColumns), visibleOutline)
        assertTrue(cagePixels(partial, hiddenColumns).isEmpty())
        assertTrue(cagePixels(full, hiddenColumns).isNotEmpty())
    }

    @Test fun hiddenWhiteDotLeavesTheGridLineIntactUntilFogLifts() {
        val dot = PuzzleOverlay(GridPoint(.5, 3.0), .34, .34,
            backgroundColor = "#FFFFFF", borderColor = "#000000", rounded = true)
        val trigger = CellPosition(1, 0)
        val base = SudokuFixtures.empty.copy(fogLights = setOf(trigger),
            fogLinks = listOf(FogLink(setOf(trigger), setOf(CellPosition(0, 2), CellPosition(0, 3)))))
        var puzzle by mutableStateOf(base)
        var cells by mutableStateOf(base.startingCells())
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, cells, emptySet(), emptySet(),
                    modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }
        val expected = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        val density = expected.width / 450f
        val inset = kotlin.math.round(2 * density)
        val axis = BoardAxis(expected.width - 2 * inset, kotlin.math.round(.95f * density))
        val x = (inset + axis.at(dot.center.column)).toInt()
        val y = (inset + axis.at(dot.center.row)).toInt()

        compose.runOnIdle { puzzle = base.copy(overlays = listOf(dot)) }
        val hidden = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        assertEquals(expected[x, y], hidden[x, y])

        compose.runOnIdle {
            cells = cells.toMutableList().also { it[trigger.index(base.size)] = CellState(value = 1) }
        }
        val revealed = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        assertEquals(Color.White, revealed[x, y])
    }

    @Test fun hiddenArrowPillsAndShaftLeaveNoTraceAcrossGridDividers() {
        val imported = parseSudokuPadPayload(SudokuFixtures.sudokuPadPayload(properties = """
            "foglight":[],
            "overlays":[
                {"center":[0.5,1],"width":1.8,"height":0.8,"rounded":true,"backgroundColor":"#FFFFFF","borderColor":"#AAAAAA"},
                {"center":[1.5,3],"width":1.8,"height":0.8,"rounded":true,"backgroundColor":"#FFFFFF","borderColor":"#AAAAAA"}
            ],
            "arrows":[
                {"wayPoints":[[1.5,3.9],[1.5,4.5],[4.5,4.5]],"color":"#AAAAAA","thickness":3.2}
            ]
        """))
        var puzzle by mutableStateOf(SudokuFixtures.empty.copy(fogLights = emptySet()))
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, puzzle.startingCells(), emptySet(), emptySet(),
                    modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }
        val board = compose.onNodeWithTag("board")
        val expected = board.captureToImage().toPixelMap()
        compose.runOnIdle { puzzle = imported }
        val hidden = board.captureToImage().toPixelMap()
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            assertEquals(expected[x, y], hidden[x, y], "Hidden artwork changed pixel $x,$y")
        }

        compose.runOnIdle {
            puzzle = imported.copy(fogLights = setOf(
                CellPosition(0, 0), CellPosition(0, 1), CellPosition(1, 2), CellPosition(1, 3),
            ))
        }
        val revealed = board.captureToImage().toPixelMap()
        val density = revealed.width / 450f
        val inset = kotlin.math.round(2 * density)
        val axis = BoardAxis(revealed.width - 2 * inset, kotlin.math.round(.95f * density))
        for (pill in imported.overlays) {
            val x = (inset + axis.at(pill.center.column)).toInt()
            val y = (inset + axis.at(pill.center.row)).toInt()
            assertTrue(expected[x, y] != Color.White)
            assertEquals(Color.White, revealed[x, y])
        }
    }

    @Test fun hiddenXVBackingLeavesTheGridLineIntactUntilFogLifts() {
        val mark = PuzzleOverlay(GridPoint(1.0, 1.5), .35, .35,
            backgroundColor = "#FFFFFF", text = "X", rounded = true)
        val base = SudokuFixtures.empty.copy(fogLights = emptySet())
        var puzzle by mutableStateOf(base)
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, puzzle.startingCells(), emptySet(), emptySet(),
                    modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }
        val board = compose.onNodeWithTag("board")
        val expected = board.captureToImage().toPixelMap()
        val density = expected.width / 450f
        val inset = kotlin.math.round(2 * density)
        val axis = BoardAxis(expected.width - 2 * inset, kotlin.math.round(.95f * density))
        val x = (inset + axis.at(mark.center.column)).toInt()
        val y = (inset + axis.at(mark.center.row)).toInt()
        val radius = (axis.cellSize * .2f).toInt()

        compose.runOnIdle { puzzle = base.copy(overlays = listOf(mark)) }
        val hidden = board.captureToImage().toPixelMap()
        for (dy in -2..2) for (dx in -radius..radius) {
            assertEquals(expected[x + dx, y + dy], hidden[x + dx, y + dy], "Pixel $dx,$dy")
        }

        compose.runOnIdle { puzzle = puzzle.copy(fogLights = setOf(CellPosition(0, 1))) }
        val revealed = board.captureToImage().toPixelMap()
        assertTrue((-radius..radius).any { revealed[x + it, y] == Color.White })
    }

    @Test fun importedQuadruplesCoverThinAndThickGridLinesButStayHiddenByFog() {
        val imported = parseSudokuPadPayload(SudokuFixtures.sudokuPadPayload(properties =
            """"metadata":{"rules":"Quadruple circles contain digits from surrounding cells."},"overlays":[
                {"center":[1,1],"width":0.62,"height":0.62,"rounded":true,"backgroundColor":"#FFFFFF","borderColor":"#000000"},
                {"center":[1,1],"width":0.1,"height":0.1,"text":2},
                {"center":[3,3],"width":0.62,"height":0.62,"rounded":true,"backgroundColor":"#FFFFFF","borderColor":"#000000"},
                {"center":[3,3],"width":0.1,"height":0.1,"text":4}]"""))
        var puzzle by mutableStateOf(imported)
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, puzzle.startingCells(), emptySet(), emptySet(),
                    modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }
        fun checkBacking(expected: Color) {
            val pixels = compose.onNodeWithTag("board").captureToImage().toPixelMap()
            val density = pixels.width / 450f
            val inset = kotlin.math.round(2 * density)
            val axis = BoardAxis(pixels.width - 2 * inset, kotlin.math.round(.95f * density))
            for (intersection in listOf(1.0, 3.0)) {
                val center = inset + axis.at(intersection)
                // Cross a vertical divider inside the backing, above the digit.
                val y = (center - axis.cellSize * .23f).toInt()
                for (dx in -1..1) assertColourClose(expected, pixels[center.toInt() + dx, y])
            }
        }
        checkBacking(Color.White)
        compose.runOnIdle { puzzle = imported.copy(fogLights = emptySet(), fogLinks = emptyList()) }
        // Sample off the divider, since the grid deliberately stays visible over fog.
        val hidden = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        val cell = hidden.width / 9f
        for (intersection in listOf(1, 3)) assertColourClose(Color(0xFFB4B7B5),
            hidden[(cell * (intersection + .1f)).toInt(), (cell * (intersection - .2f)).toInt()])
        compose.runOnIdle { puzzle = imported.copy(fogLights = imported.quadruples.flatMap { it.cells }.toSet()) }
        checkBacking(Color.White)
    }

    @Test fun paintedFogKeepsStripesAndOuterBorderWhileHidingPuzzleArtwork() {
        val puzzle = SudokuFixtures.empty.copy(fogLights = emptySet(), fogLinks = emptyList(),
            lines = listOf(PuzzleLine(listOf(GridPoint(.5, .1), GridPoint(.5, .9)), "#000000")))
        val cells = puzzle.startingCells().toMutableList().also {
            it[0] = CellState(value = 8, given = true, colours = setOf(7, 9))
        }
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, cells, emptySet(), emptySet(), modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }
        val pixels = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        val cell = pixels.width / 9
        val fog = Color(0xFFB4B7B5)
        val red = CellColour.Red.swatch.copy(alpha = .7f).compositeOver(fog)
        val blue = CellColour.Blue.swatch.copy(alpha = .7f).compositeOver(fog)
        assertColourClose(red, pixels[cell / 4, cell / 2])
        assertColourClose(blue, pixels[cell * 3 / 4, cell / 2])
        // The given stays hidden even though the player's paint is visible.
        assertColourClose(blue, pixels[cell * 3 / 5, cell / 2])
        assertEquals(Color(0xFFB4B7B5), pixels[cell * 3 / 2, cell / 2])
        val ink = Color(0xFF202522)
        assertEquals(ink, pixels[pixels.width / 2, 1])
        assertEquals(ink, pixels[1, pixels.height / 2])
        assertEquals(ink, pixels[pixels.width - 2, pixels.height / 2])
        assertEquals(ink, pixels[pixels.width / 2, pixels.height - 2])
    }

    @Test fun everyCellColourIsDarkerInFogAndBrightensWhenRevealed() {
        var lit by mutableStateOf((0..8).map { CellPosition(1, it) }.toSet())
        val cells = SudokuFixtures.empty.startingCells().mapIndexed { index, cell ->
            if (index < 18) cell.copy(colours = setOf(index % 9 + 1)) else cell
        }
        compose.setContent {
            MaterialTheme {
                val puzzle = SudokuFixtures.empty.copy(fogLights = lit, fogLinks = emptyList())
                SudokuBoard(puzzle, cells, emptySet(), emptySet(),
                    modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }
        val pixels = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        val cell = pixels.width / 9
        CellColour.entries.forEachIndexed { column, colour ->
            val x = column * cell + cell / 2
            val fogged = pixels[x, cell / 4]
            val revealed = pixels[x, cell + cell / 4]
            assertTrue(revealed.red - fogged.red > .05f &&
                revealed.green - fogged.green > .05f &&
                revealed.blue - fogged.blue > .05f, "${colour.label} must show fog beneath it")
        }
        compose.runOnIdle { lit = lit + (0..8).map { CellPosition(0, it) } }
        val revealed = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        CellColour.entries.forEachIndexed { column, _ ->
            val x = column * cell + cell / 2
            assertEquals(pixels[x, cell + cell / 4], revealed[x, cell / 4])
        }
    }

    private fun assertColourClose(expected: Color, actual: Color) {
        assertEquals(expected.red, actual.red, .01f)
        assertEquals(expected.green, actual.green, .01f)
        assertEquals(expected.blue, actual.blue, .01f)
        assertEquals(expected.alpha, actual.alpha, .01f)
    }

    @Test fun wholeXVAndDotsMatchFullyLitRenderingFromEitherSide() {
        val marks = listOf("V", "X", null).flatMapIndexed { index, text ->
            listOf(GridPoint(2.0 + index * 2, 4.5), GridPoint(2.5 + index * 2, 7.0)).map { center ->
                PuzzleOverlay(center, .5, .5, if (text == null) "#000000" else "#FFFFFF", text = text, rounded = text == null)
            }
        }
        assertWholeEdgeMarks(marks)
    }

    @Test fun zeroWidthTextBoxesAndOutlinedDotsRenderWholeFromEitherSide() {
        val marks = listOf("v", "x", null).flatMapIndexed { index, text ->
            listOf(GridPoint(2.0 + index * 2, 4.5), GridPoint(2.5 + index * 2, 7.0)).map { center ->
                if (text == null) PuzzleOverlay(center, .34, .34, backgroundColor = "#FFFFFF",
                    borderColor = "#000000", rounded = true, thickness = 1.28)
                else PuzzleOverlay(center, width = 0.0, height = 1.05, borderColor = "#FFFFFF",
                    textColor = "#000000", text = text, rounded = true)
            }
        }
        assertWholeEdgeMarks(marks)
    }

    @Test fun zeroWidthXVTextBoxesDoNotPaintWhiteLines() {
        val marks = listOf(false, true).flatMapIndexed { row, rounded ->
            listOf("V", "X").mapIndexed { column, text ->
                PuzzleOverlay(GridPoint(2.5 + row, 3.0 + column), width = 0.0, height = 1.05,
                    backgroundColor = "#FFFFFF", borderColor = "#FFFFFF", text = text, rounded = rounded)
            }
        }
        var overlays by mutableStateOf(marks.map { it.copy(backgroundColor = null, borderColor = null) })
        compose.setContent {
            MaterialTheme {
                val puzzle = SudokuFixtures.empty.copy(overlays = overlays,
                    fogLights = (0..8).flatMap { row -> (0..8).map { CellPosition(row, it) } }.toSet())
                SudokuBoard(puzzle, puzzle.startingCells(), emptySet(), emptySet(),
                    modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }
        val expected = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        compose.runOnIdle { overlays = marks }
        val actual = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            assertEquals(expected[x, y], actual[x, y], "Unexpected text box paint at $x,$y")
        }
    }

    private fun assertWholeEdgeMarks(marks: List<PuzzleOverlay>) {
        var lit by mutableStateOf((0..8).flatMap { row -> (0..8).map { CellPosition(row, it) } }.toSet())
        compose.setContent {
            MaterialTheme {
                val puzzle = SudokuFixtures.empty.copy(fogLights = lit,
                    overlays = marks.take(3), underlays = marks.drop(3), fogLinks = emptyList())
                SudokuBoard(puzzle, puzzle.startingCells(), emptySet(), emptySet(), modifier = Modifier.width(450.dp).testTag("board"), onSelect = {})
            }
        }
        val fullyLit = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        val cell = fullyLit.width / 9f
        for (side in 0..1) {
            compose.runOnIdle {
                lit = marks.map { mark ->
                    if (mark.center.row % 1.0 == 0.0) CellPosition(mark.center.row.toInt() - side, mark.center.column.toInt())
                    else CellPosition(mark.center.row.toInt(), mark.center.column.toInt() - side)
                }.toSet()
            }
            val halfLit = compose.onNodeWithTag("board").captureToImage().toPixelMap()
            marks.forEach { mark ->
                val x = (mark.center.column * cell).toInt()
                val y = (mark.center.row * cell).toInt()
                // Stay inside the solid fill of dots rendered at 75% of their source size.
                val radius = (cell * if (mark.text.isNullOrBlank()) minOf(.125, mark.width * .25, mark.height * .25) else .2).toInt()
                var compared = 0
                for (dy in -radius..radius) for (dx in -radius..radius) {
                    if (mark.rounded && dx * dx + dy * dy > radius * radius) continue
                    val expected = fullyLit[x + dx, y + dy]
                    // Transparent text boxes inherit fog behind antialiased edges. Compare
                    // solid glyph pixels so the reference still catches a clipped V or X.
                    if (mark.backgroundColor != null || expected == Color.Black) {
                        compared++
                        assertEquals(expected, halfLit[x + dx, y + dy], "${mark.text ?: "Dot"}, side $side, pixel $dx,$dy")
                    }
                }
                assertTrue(compared > 0, "No solid pixels checked for ${mark.text ?: "Dot"}")
            }
        }
        compose.runOnIdle { lit = emptySet() }
        val hidden = compose.onNodeWithTag("board").captureToImage().toPixelMap()
        marks.forEach { mark ->
            assertEquals(Color(0xFFB4B7B5), hidden[(mark.center.column * cell + cell * .1).toInt(), (mark.center.row * cell + cell * .1).toInt()])
        }
    }
}
