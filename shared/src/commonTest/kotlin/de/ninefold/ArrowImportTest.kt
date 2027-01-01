package de.ninefold

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArrowImportTest {
    @Test fun sparseDiagonalArrowChecksTheIntermediateDigit() {
        val puzzle = parseSudokuPadPayload(SudokuFixtures.sudokuPadPayload(properties = """
            "overlays":[{"center":[2.5,2.5],"width":0.8,"height":0.8,"rounded":true}],
            "arrows":[{"wayPoints":[[2.2,2.2],[0.5,0.5]]}]
        """))
        assertEquals(CellPosition(2, 2), puzzle.arrows.single().circle)
        assertEquals(listOf(CellPosition(2, 2), CellPosition(1, 1), CellPosition(0, 0)), puzzle.arrows.single().pathCells)
        val cells = puzzle.startingCells().toMutableList().apply {
            this[20] = CellState(value = 9)
            this[10] = CellState(value = 8)
            this[0] = CellState(value = 1)
        }
        assertTrue(checkSudokuRules(puzzle, cells).cells.isEmpty())
        cells[10] = CellState()
        assertTrue(checkSudokuRules(puzzle, cells).cells.isEmpty())
        cells[10] = CellState(value = 7)
        assertEquals(setOf(0, 10, 20), checkSudokuRules(puzzle, cells).cells)
    }

    @Test fun tracesHorizontalVerticalAndBentShaftsInOrder() {
        val puzzle = parseSudokuPadPayload(SudokuFixtures.sudokuPadPayload(properties = """
            "arrows":[{"wayPoints":[[0.5,0.5],[0.5,2.5],[2.5,2.5],[0.5,0.5]]}]
        """))
        assertEquals(listOf(CellPosition(0, 0), CellPosition(0, 1), CellPosition(0, 2),
            CellPosition(1, 2), CellPosition(2, 2), CellPosition(1, 1)), puzzle.arrows.single().pathCells)
    }

    @Test fun tracesSparseFpuzzlesArrows() {
        val puzzle = parseSudokuPadPayload(SudokuFixtures.fpuzzlesPayload(properties = """
            "arrow":[{"cells":["R1C1"],"lines":[["R1C1","R3C3"]]}]
        """))
        assertEquals(listOf(CellPosition(0, 0), CellPosition(1, 1), CellPosition(2, 2)), puzzle.arrows.single().pathCells)
        assertEquals(.8, puzzle.overlays.single().width)
        assertEquals(.8, puzzle.overlays.single().height)
    }

    @Test fun importsOneRoundedPillForEachFpuzzlesArrowBulb() {
        val puzzle = parseSudokuPadPayload(SudokuFixtures.fpuzzlesPayload(properties = """
            "arrow":[
                {"cells":["R2C4","R2C3"],"lines":[["R2C3","R2C1"],["R2C4","R3C5"]]},
                {"cells":["R5C5","R4C5"],"lines":[["R5C5","R6C6"]]}
            ]
        """))

        assertEquals(listOf(
            PuzzleOverlay(GridPoint(1.5, 3.0), 1.8, .8, "#FFFFFF", "#999999", rounded = true),
            PuzzleOverlay(GridPoint(4.0, 4.5), .8, 1.8, "#FFFFFF", "#999999", rounded = true),
        ), puzzle.overlays)
        assertEquals(3, puzzle.arrows.size)
    }

    @Test fun checksFpuzzlesPillDigitsInReadingOrderAndExcludesThemFromTheShaftSum() {
        val puzzle = parseSudokuPadPayload(SudokuFixtures.fpuzzlesPayload(properties = """
            "arrow":[{"cells":["R1C2","R1C1"],"lines":[["R1C1","R1C4"]]}]
        """))
        val cells = puzzle.startingCells().toMutableList().apply {
            this[0] = CellState(value = 1)
            this[1] = CellState(value = 3)
            this[2] = CellState(value = 5)
            this[3] = CellState(value = 8)
        }
        assertTrue(checkSudokuRules(puzzle, cells).cells.isEmpty())
        cells[3] = CellState()
        assertTrue(checkSudokuRules(puzzle, cells).cells.isEmpty())
        cells[3] = CellState(value = 7)
        assertEquals(setOf(0, 1, 2, 3), checkSudokuRules(puzzle, cells).cells)
    }

    @Test fun clipsOutsideSegmentsToTheGrid() {
        val puzzle = parseSudokuPadPayload(SudokuFixtures.sudokuPadPayload(properties = """
            "arrows":[{"wayPoints":[[-0.5,0.5],[2.5,0.5]]},{"wayPoints":[[-0.5,0.5],[-0.5,2.5]]}]
        """))
        assertEquals(listOf(CellPosition(0, 0), CellPosition(1, 0), CellPosition(2, 0)), puzzle.arrows[0].pathCells)
        assertTrue(puzzle.arrows[1].pathCells.isEmpty())
    }
}
