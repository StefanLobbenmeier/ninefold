package de.ninefold

import kotlin.test.*

class GamePlayTest {
    @Test fun clockExcludesBackgroundTimeAndPreservesPartialSeconds() {
        var now = 0L
        val clock = GameClock { now }
        clock.start()
        now = 1_500
        clock.setForeground(false)
        now = 61_500
        clock.start() // Recomposition while hidden must not restart the clock.
        assertEquals(1, clock.elapsedSeconds())
        clock.setForeground(true)
        clock.setForeground(true) // Repeated events must not reset the interval.
        now = 62_000
        assertEquals(2, clock.elapsedSeconds())
        clock.setForeground(false)
        clock.stop() // Completing a puzzle while hidden must prevent resumption.
        now = 100_000
        clock.setForeground(true)
        now = 110_000
        assertEquals(2, clock.elapsedSeconds())
    }

    @Test fun clockInitiallyHiddenWaitsUntilVisibleAndStarted() {
        var now = 0L
        val clock = GameClock { now }
        clock.restore(12)
        clock.setForeground(false)
        clock.start()
        now = 60_000
        assertEquals(12, clock.elapsedSeconds())
        clock.setForeground(true)
        now = 61_000
        assertEquals(13, clock.elapsedSeconds())
        clock.reset()
        clock.setForeground(false)
        clock.setForeground(true)
        now = 70_000
        assertEquals(0, clock.elapsedSeconds())
    }

    @Test fun clockWaitsForStartAndFreezesAtCompletion() {
        var now = 0L
        val clock = GameClock { now }
        now = 5_000
        assertEquals(0, clock.elapsedSeconds())
        clock.start()
        now = 8_000
        clock.start() // Reopening rules must not restart the timer.
        assertEquals(3, clock.elapsedSeconds())
        clock.stop()
        now = 20_000
        assertEquals(3, clock.elapsedSeconds())
        clock.start() // Undoing the final digit resumes elapsed time.
        now = 22_000
        assertEquals(5, clock.elapsedSeconds())
        clock.reset()
        assertEquals(0, clock.elapsedSeconds())
    }

    @Test fun completionRequiresCorrectFinalDigitRegardlessOfCheckingSettings() {
        val puzzle = SudokuFixtures.classic
        val solved = puzzle.solution!!.map { CellState(value = it.digitToInt()) }
        assertTrue(puzzle.isComplete(solved))
        assertFalse(puzzle.isComplete(solved.toMutableList().also { it[80] = CellState() }))
        assertFalse(puzzle.isComplete(solved.toMutableList().also { it[80] = CellState(value = 1) }))
        assertTrue(puzzle.copy(solution = null).isComplete(solved))
        assertFalse(puzzle.copy(solution = null).isComplete(List(81) { CellState(value = 1) }))
    }

    @Test fun completionIgnoresCageSumsContradictedByTheSolution() {
        val solved = SudokuFixtures.classic.solution!!.map { CellState(value = it.digitToInt()) }
        val puzzle = SudokuFixtures.classic.copy(
            cages = listOf(KillerCage(3, setOf(CellPosition(0, 0), CellPosition(0, 1)))),
        )
        assertTrue(puzzle.isComplete(solved))
        assertEquals(setOf(0, 1), checkSudokuRules(puzzle.copy(solution = null), solved).cells)
        assertNull(puzzle.completionCheck(solved.toMutableList().also { it[80] = CellState() }))
    }

    @Test fun aContradictedLineIsDisabledAsAWholeWhileOtherLinesStillApply() {
        val solution = SudokuFixtures.classic.solution!!
        val puzzle = SudokuFixtures.empty.copy(solution = solution, lines = listOf(
            PuzzleLine(listOf(GridPoint(.5, 1.5), GridPoint(.5, 0.5), GridPoint(.5, 2.5)), rule = LineRule.SlowThermometer),
            PuzzleLine(listOf(GridPoint(.5, 3.5), GridPoint(.5, 4.5)), rule = LineRule.SlowThermometer),
        ))
        val solved = solution.map { CellState(value = it.digitToInt()) }
        assertTrue(puzzle.isComplete(solved))
        assertTrue(checkSudokuRules(puzzle.copy(solution = null), solved).cells.isNotEmpty())

        val attempt = puzzle.startingCells().toMutableList().also {
            it[1] = CellState(8)
            it[0] = CellState(5)
            it[3] = CellState(2)
            it[4] = CellState(1)
        }
        assertEquals(setOf(3, 4), checkSudokuRules(puzzle, attempt).cells)
        assertEquals(setOf(0, 1, 3, 4), checkSudokuRules(puzzle.copy(solution = ".".repeat(81)), attempt).cells)
    }

    @Test fun aVariantSolutionCanDisableBasicRulesAndUseZero() {
        val puzzle = SudokuFixtures.empty.copy(solution = "012345678".repeat(9))
        val solved = puzzle.solution!!.map { CellState(it.digitToInt()) }
        assertTrue(puzzle.isComplete(solved))

        val wrong = solved.toMutableList().also { it[1] = CellState(2) }
        assertEquals(setOf(1, 2), checkSudokuRules(puzzle, wrong, includeSpecialRules = false).cells)
        assertFalse(puzzle.isComplete(wrong))
    }

    @Test fun multiCellNotesStayConsistentAndPreserveDigits() {
        val selected = (0..3).map { CellPosition(0, it) }.toSet()
        for (mode in listOf(InputMode.Corner, InputMode.Centre)) {
            val cells = List(81) { index -> when (index) {
                0 -> CellState(value = 5, given = true)
                1 -> CellState(value = 7)
                2 -> CellState(cornerNotes = setOf(3), centreNotes = setOf(3))
                else -> CellState()
            } }
            val added = applyInput(cells, selected, mode, 3)
            assertEquals(cells[0], added[0])
            assertEquals(cells[1], added[1])
            for (index in 2..3) assertTrue(3 in if (mode == InputMode.Corner) added[index].cornerNotes else added[index].centreNotes)
            val removed = applyInput(added, selected, mode, 3)
            for (index in 2..3) assertFalse(3 in if (mode == InputMode.Corner) removed[index].cornerNotes else removed[index].centreNotes)
            val erased = applyInput(added, selected, mode, null)
            assertEquals(cells[0], erased[0])
            assertEquals(if (mode == InputMode.Corner) CellState(centreNotes = setOf(3)) else CellState(cornerNotes = setOf(3)), erased[2])
        }
    }
    @Test fun coloursToggleAcrossGivensDigitsAndNotesWithoutChangingThem() {
        val cells = List(81) { index -> when (index) {
            0 -> CellState(value = 5, given = true, colours = setOf(7))
            1 -> CellState(value = 3, colours = setOf(9))
            2 -> CellState(cornerNotes = setOf(1), centreNotes = setOf(2))
            else -> CellState()
        } }
        val selected = (0..2).map { CellPosition(0, it) }.toSet()
        val added = applyInput(cells, selected, InputMode.Colour, 7)
        selected.forEach { assertEquals(cells[it.index].copy(colours = cells[it.index].colours + 7), added[it.index]) }
        assertEquals(cells[3], added[3])
        val removed = applyInput(added, selected, InputMode.Colour, 7)
        assertEquals(emptySet(), removed[0].colours)
        assertEquals(setOf(9), removed[1].colours)
        val cleared = applyInput(added, selected, InputMode.Colour, null)
        selected.forEach { assertEquals(cells[it.index].copy(colours = emptySet()), cleared[it.index]) }
        assertEquals(cells, applyInput(cells, selected, InputMode.Colour, 10))
        assertEquals(cells, applyInput(cells, emptySet(), InputMode.Colour, 7))
    }

    @Test fun digitsAndNotesPreserveColourUntilNumbersAreErased() {
        val cells = List(81) { CellState(colours = setOf(4, 9)) }
        val selected = setOf(CellPosition(0, 0))
        for (mode in listOf(InputMode.Digit, InputMode.Corner, InputMode.Centre)) {
            val entered = applyInput(cells, selected, mode, 2)
            assertEquals(setOf(4, 9), entered[0].colours)
            val erased = applyInput(entered, selected, mode, null)
            assertEquals(cells[0], erased[0])
            assertEquals(CellState(), applyInput(erased, selected, mode, null)[0])
        }
    }

    @Test fun eraseClearsOneCategoryAcrossTheWholeSelection() {
        val selected = (0..4).map { CellPosition(0, it) }.toSet()
        val original = List(81) { index -> when (index) {
            0 -> CellState(cornerNotes = setOf(1, 2))
            1 -> CellState(centreNotes = setOf(3, 4))
            2 -> CellState(colours = setOf(7, 9))
            3 -> CellState(value = 5)
            4 -> CellState(value = 3, given = true, colours = setOf(8))
            else -> CellState(value = 6)
        } }
        for ((mode, order) in listOf(
            InputMode.Corner to listOf(0, 1, 2, 3),
            InputMode.Centre to listOf(1, 0, 2, 3),
            InputMode.Digit to listOf(3, 0, 1, 2),
        )) {
            var cells = original
            val expected = original.toMutableList()
            for (index in order) {
                expected[index] = CellState()
                cells = applyInput(cells, selected, mode, null)
                assertEquals(expected, cells, "Erase $mode category at cell $index")
            }
            assertEquals(cells, applyInput(cells, selected, mode, null))
            assertEquals(original, applyInput(original, emptySet(), mode, null))
        }
    }

    @Test fun erasePreservesOtherCategoriesInTheSameCell() {
        val original = CellState(value = 5, cornerNotes = setOf(1), centreNotes = setOf(2), colours = setOf(7))
        var cells = List(81) { if (it == 0) original else CellState() }
        val selected = setOf(CellPosition(0, 0))
        for (expected in listOf(
            original.copy(cornerNotes = emptySet()),
            CellState(value = 5, colours = setOf(7)),
            CellState(value = 5),
            CellState(),
        )) {
            cells = applyInput(cells, selected, InputMode.Corner, null)
            assertEquals(expected, cells[0])
        }
    }

}
