package de.ninefold

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class BoardSelectionInteractionTest {
    @get:Rule val compose = createComposeRule()

    private fun openPlayer(
        compact: Boolean = false,
        size: Int = 9,
        notes: Map<CellPosition, CellState> = emptyMap(),
        settings: CheckingSettings = CheckingSettings(),
        keyboardController: SoftwareKeyboardController? = null,
        antiKnight: Boolean = false,
        onBrowse: () -> Unit = {},
    ): GameRepository {
        val puzzle = SudokuFixtures.empty.copy(title = "Selection test", size = size,
            givens = ".".repeat(size * size), antiKnight = antiKnight)
        val repository = GameRepository(MemoryAppStorage())
        repository.saveSettings(settings)
        val cells = puzzle.startingCells().toMutableList().also { cells -> notes.forEach { (position, state) -> cells[position.index(size)] = state } }
        repository.saveGame(SavedGame(puzzle, cells, started = true))
        compose.setContent {
            MaterialTheme {
                Box(if (compact) Modifier.width(400.dp) else Modifier) {
                    CompositionLocalProvider(LocalSoftwareKeyboardController provides
                        (keyboardController ?: LocalSoftwareKeyboardController.current)) {
                        SudokuApp(puzzle, repository, shareBaseUrl = "https://example.com/", onBrowse = onBrowse)
                    }
                }
            }
        }
        return repository
    }

    @Test fun compactZeroButtonEntersValuesAndNotes() {
        openPlayer(compact = true)
        clickCell(2, 2)
        val zero = compose.onNode(hasText("0") and hasClickAction())
        val toggleBounds = compose.onNodeWithContentDescription("Switch numbers and letters").fetchSemanticsNode().boundsInRoot
        val zeroBounds = zero.fetchSemanticsNode().boundsInRoot
        val erase = compose.onNodeWithContentDescription("Erase")
        val eraseBounds = erase.fetchSemanticsNode().boundsInRoot
        kotlin.test.assertTrue(toggleBounds.right <= zeroBounds.left && zeroBounds.right <= eraseBounds.left)
        zero.performClick()
        cell(2, 2).assertContentDescriptionContains("column 2, 0", substring = true)
        erase.performClick()
        cell(2, 2).assertContentDescriptionContains("empty", substring = true)
        for (mode in listOf("Corner", "Centre")) {
            compose.onNodeWithText(mode).performClick()
            zero.performClick()
            cell(2, 2).assertContentDescriptionContains("${mode.lowercase()} notes 0", substring = true)
            erase.performClick()
        }
        compose.onNodeWithText("Colour").performClick()
        zero.assertDoesNotExist()
        compose.onNodeWithContentDescription("Pen tool").assertIsOff()
    }

    @Test fun letterKeyboardToggleReplacesZeroWithoutGatingPhysicalKeys() {
        var keyboardRequested = false
        val controller = object : SoftwareKeyboardController {
            override fun show() { keyboardRequested = true }
            override fun hide() { keyboardRequested = false }
        }
        openPlayer(compact = true, settings = CheckingSettings(letters = true), keyboardController = controller)
        val keyboard = compose.onNodeWithContentDescription("Letter keyboard")
        compose.onNode(hasText("0") and hasClickAction()).assertDoesNotExist()
        keyboard.assertIsOff()
        clickCell(2, 2)
        compose.runOnIdle { assertEquals(false, keyboardRequested) }
        compose.onRoot().performKeyInput { pressKey(Key.Q) }
        cell(2, 2).assertContentDescriptionContains("column 2, Q", substring = true)

        keyboard.performClick().assertIsOn()
        clickCell(2, 3)
        compose.runOnIdle { assertEquals(true, keyboardRequested) }
        compose.onNode(hasSetTextAction()).performTextInput("m")
        cell(2, 3).assertContentDescriptionContains("column 3, M", substring = true)
        compose.onRoot().performKeyInput { pressKey(Key.Z) }
        cell(2, 3).assertContentDescriptionContains("column 3, Z", substring = true)

        keyboard.performClick().assertIsOff()
        compose.runOnIdle { assertEquals(false, keyboardRequested) }
        compose.onRoot().performKeyInput { pressKey(Key.J) }
        cell(2, 3).assertContentDescriptionContains("column 3, J", substring = true)
    }

    @Test fun penDrawsAndErasesLinesAndSymbolsWithoutChangingSelection() {
        var browsed = false
        val repository = openPlayer(compact = true, onBrowse = { browsed = true })
        clickCell(2, 2)
        compose.onNodeWithText("Colour").performClick()
        val pen = compose.onNodeWithContentDescription("Pen tool")
        pen.performClick().assertIsOn()
        compose.onNodeWithContentDescription("Red, colour 7").performClick()
        fun marks() = compose.runOnIdle { repository.games.values.single().cells.flatMap { it.penMarks } }
        val red = CellColour.Red.number

        drag(3, 1, 4)
        val centers = (0..2).map { column ->
            PenMark(GridPoint(2.5, column + .5), GridPoint(2.5, column + 1.5), colour = red)
        }
        assertEquals(centers, marks())
        compose.onNodeWithContentDescription("Undo").performClick()
        assertEquals(emptyList(), marks())
        compose.onNodeWithContentDescription("Redo").performClick()
        assertEquals(centers, marks())
        drag(3, 4, 1)
        assertEquals(emptyList(), marks())

        val diagonalStart = cell(4, 4).fetchSemanticsNode().boundsInRoot.center
        val diagonalEnd = cell(5, 5).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput {
            down(diagonalStart)
            moveTo(diagonalStart + (diagonalEnd - diagonalStart) * .55f)
            moveTo(diagonalEnd)
            up()
        }
        assertEquals(listOf(PenMark(GridPoint(3.5, 3.5), GridPoint(4.5, 4.5), colour = red)), marks())
        compose.onNodeWithContentDescription("Undo").performClick()

        val firstCell = cell(2, 2).fetchSemanticsNode().boundsInRoot
        val lastCell = cell(2, 4).fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput {
            down(firstCell.topLeft)
            moveTo(lastCell.topRight)
            up()
        }
        val borders = (1..3).map { column ->
            PenMark(GridPoint(1.0, column.toDouble()), GridPoint(1.0, column + 1.0), colour = red)
        }
        assertEquals(borders, marks())

        compose.onRoot().performTouchInput { click(Offset(firstCell.right, firstCell.center.y)) }
        val borderCross = PenMark(GridPoint(1.5, 2.0), shape = PenShape.Cross, colour = red)
        assertEquals((borders + borderCross).toSet(), marks().toSet())
        compose.onRoot().performTouchInput { click(Offset(firstCell.right, firstCell.center.y)) }
        assertEquals(borders, marks())

        for (shape in listOf(PenShape.Cross, PenShape.Circle)) {
            clickCell(2, 2)
            val symbol = PenMark(GridPoint(1.5, 1.5), shape = shape, colour = red)
            assertEquals((borders + symbol).toSet(), marks().toSet())
        }
        clickCell(2, 2)
        assertEquals(borders, marks())
        val topLeft = cell(1, 1).fetchSemanticsNode().boundsInRoot.topLeft
        val topRight = cell(1, 4).fetchSemanticsNode().boundsInRoot.topRight
        compose.onRoot().performTouchInput {
            down(topLeft + Offset(1f, 1f))
            moveTo(topRight + Offset(0f, 1f))
            up()
        }
        val outerBorder = (0..3).map { column ->
            PenMark(GridPoint(0.0, column.toDouble()), GridPoint(0.0, column + 1.0), colour = red)
        }
        assertEquals(outerBorder + borders, marks())
        compose.runOnIdle { assertEquals(false, browsed) }
        pen.performClick().assertIsOff()
        assertSelection(2 to 2)
    }

    @Test fun dragFromLeftEdgeSelectsCellsWithoutGoingBack() {
        var browsed = false
        openPlayer(compact = true, onBrowse = { browsed = true })
        val firstCell = cell(1, 1).fetchSemanticsNode().boundsInRoot
        val lastCell = cell(1, 5).fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput {
            swipe(Offset(firstCell.left + 1f, firstCell.center.y), lastCell.center)
        }
        assertSelection(1 to 1, 1 to 2, 1 to 3, 1 to 4, 1 to 5)
        compose.runOnIdle { assertEquals(false, browsed) }
    }

    @Test fun smallGridSupportsLastCellInputDraggingAndKeyboardWrap() {
        openPlayer(size = 6)
        assertEquals(36, compose.onAllNodes(hasContentDescription("Row ", substring = true)).fetchSemanticsNodes().size)
        clickCell(6, 6)
        compose.onRoot().performKeyInput { pressKey(Key.Six) }
        cell(6, 6).assertContentDescriptionContains("column 6, 6", substring = true)
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        assertSelection(6 to 1)
        drag(5, 1, 6)
        assertSelection(5 to 1, 5 to 2, 5 to 3, 5 to 4, 5 to 5, 5 to 6)
    }

    @Test fun pauseOpensRulesAndResumeRestoresKeyboardInput() {
        openPlayer()
        compose.onNodeWithContentDescription("Pause game").performClick()
        compose.onNodeWithText("Resume puzzle").assertIsDisplayed()
        compose.onNodeWithText("Game paused. Your timer resumes when you close the rules.").assertIsDisplayed()
        compose.onNodeWithText("Resume puzzle").performClick()
        compose.onRoot().performKeyInput { pressKey(Key.Five) }
        cell(1, 3).assertContentDescriptionContains("column 3, 5", substring = true)
        compose.onNodeWithText("CLASSIC").assertDoesNotExist()
        compose.onNodeWithText("Checking settings").assertDoesNotExist()
        compose.onNodeWithContentDescription("Settings").assertExists()
    }

    private fun cell(row: Int, column: Int) = compose.onNode(
        hasContentDescription("Row $row, column $column,", substring = true),
    )

    private fun clickCell(row: Int, column: Int) {
        cell(row, column).performTouchInput { click() }
    }

    private fun drag(row: Int, from: Int, to: Int) {
        val start = cell(row, from).fetchSemanticsNode().boundsInRoot.center
        val end = cell(row, to).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { down(start); moveTo(end); up() }
    }

    private fun assertSelection(vararg positions: Pair<Int, Int>) {
        assertEquals(positions.size, compose.onAllNodes(
            isSelected() and hasContentDescription("Row ", substring = true),
        ).fetchSemanticsNodes().size)
        positions.forEach { (row, column) -> cell(row, column).assertIsSelected() }
    }

    @Test fun clicksAndDragsStartFreshWhenMultipleIsOff() {
        openPlayer()
        clickCell(2, 2)
        clickCell(2, 2)
        assertSelection(2 to 2)
        drag(3, 1, 3)
        assertSelection(3 to 1, 3 to 2, 3 to 3)
        // Starting inside the group replaces it and includes newly crossed cells.
        drag(3, 2, 4)
        assertSelection(3 to 2, 3 to 3, 3 to 4)
        clickCell(3, 3)
        assertSelection(3 to 3)
        clickCell(3, 3)
        assertSelection(3 to 3)
        clickCell(4, 4)
        assertSelection(4 to 4)
    }

    @Test fun dragClearingAppearsBeforeReleaseAndCanBeUndoneOrDisabled() {
        openPlayer(notes = mapOf(
            CellPosition(2, 0) to CellState(value = 2),
            CellPosition(2, 1) to CellState(centreNotes = setOf(2, 8)),
            CellPosition(2, 2) to CellState(centreNotes = setOf(3, 8)),
        ))
        val start = cell(3, 1).fetchSemanticsNode().boundsInRoot.center
        val middle = cell(3, 2).fetchSemanticsNode().boundsInRoot.center
        val end = cell(3, 3).fetchSemanticsNode().boundsInRoot.center
        val root = compose.onRoot()
        root.performTouchInput { down(start); moveTo(middle) }
        cell(3, 2).assertContentDescriptionContains("column 2, 8", substring = true)
        cell(3, 3).assertContentDescriptionContains("centre notes 3, 8", substring = true)
        root.performTouchInput { moveTo(end) }
        cell(3, 3).assertContentDescriptionContains("column 3, 3", substring = true)
        root.performTouchInput { up() }
        compose.onNodeWithContentDescription("Undo").performClick()
        cell(3, 2).assertContentDescriptionContains("centre notes 2, 8", substring = true)
        cell(3, 3).assertContentDescriptionContains("centre notes 3, 8", substring = true)

        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithContentDescription("Clear pencil marks by dragging").assertIsOn().performClick()
        compose.onNodeWithText("Done").performClick()
        drag(3, 1, 3)
        assertSelection(3 to 1, 3 to 2, 3 to 3)
        cell(3, 2).assertContentDescriptionContains("centre notes 2, 8", substring = true)
        cell(3, 3).assertContentDescriptionContains("centre notes 3, 8", substring = true)
    }

    @Test fun knightMoveDragClearsMatchingNotesAcrossInterveningCells() {
        openPlayer(antiKnight = true, notes = mapOf(
            CellPosition(2, 2) to CellState(value = 3),
            CellPosition(3, 4) to CellState(centreNotes = setOf(3, 7, 9), cornerNotes = setOf(3, 7)),
        ))
        val start = cell(3, 3).fetchSemanticsNode().boundsInRoot.center
        val end = cell(4, 5).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { down(start); moveTo(end); up() }
        cell(4, 5).assertContentDescriptionContains("centre notes 7, 9", substring = true)
        cell(4, 5).assertContentDescriptionContains("corner notes 7", substring = true)
        compose.onNodeWithContentDescription("Undo").performClick()
        cell(4, 5).assertContentDescriptionContains("centre notes 3, 7, 9", substring = true)
    }

    @Test fun multipleAddsCellsAndSwitchingItOffMakesNextGestureReplaceTheGroup() {
        openPlayer()
        clickCell(2, 2)
        compose.onNodeWithContentDescription("Select multiple").performTouchInput { click() }
        clickCell(2, 3)
        clickCell(2, 2)
        assertSelection(2 to 3)
        drag(3, 1, 3)
        assertSelection(2 to 3, 3 to 1, 3 to 2, 3 to 3)
        drag(3, 2, 4)
        assertSelection(2 to 3, 3 to 1)
        compose.onNodeWithContentDescription("Select multiple").performTouchInput { click() }
        assertSelection(2 to 3, 3 to 1)
        clickCell(3, 1)
        assertSelection(3 to 1)
    }

    @Test fun revisitingCellsDuringRemovalDoesNotSelectThemAgain() {
        openPlayer()
        drag(2, 1, 3)
        compose.onNodeWithContentDescription("Select multiple").performTouchInput { click() }
        val start = cell(2, 1).fetchSemanticsNode().boundsInRoot.center
        val end = cell(2, 4).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { down(start); moveTo(end); moveTo(start); up() }
        assertSelection()
    }

    @Test fun semanticClicksStartFreshWhenMultipleIsOff() {
        openPlayer()
        cell(2, 2).performClick()
        assertSelection(2 to 2)
        cell(2, 2).performClick()
        assertSelection(2 to 2)
        drag(2, 1, 3)
        cell(2, 2).performClick()
        assertSelection(2 to 2)
    }

    @Test fun mouseClicksAndDragsStartFreshWhenMultipleIsOff() {
        openPlayer()
        cell(2, 2).performMouseInput { click() }
        assertSelection(2 to 2)
        cell(2, 2).performMouseInput { click() }
        assertSelection(2 to 2)
        val start = cell(3, 1).fetchSemanticsNode().boundsInRoot.center
        val end = cell(3, 3).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performMouseInput { moveTo(start); press(); moveTo(end); release() }
        assertSelection(3 to 1, 3 to 2, 3 to 3)
        compose.onRoot().performMouseInput { moveTo(end); press(); moveTo(start); release() }
        assertSelection(3 to 1, 3 to 2, 3 to 3)
        cell(3, 2).performMouseInput { click() }
        assertSelection(3 to 2)
    }

    @Test fun controlModifiedMouseClicksAddAndRemoveWithoutChangingTheSavedMode() {
        openPlayer()
        val target = cell(2, 2).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performMultiModalInput {
            key { keyDown(Key.CtrlLeft) }
            mouse { click(target) }
            key { keyUp(Key.CtrlLeft) }
        }
        assertSelection(1 to 3, 2 to 2)
        compose.onRoot().performMultiModalInput {
            key { keyDown(Key.CtrlLeft) }
            mouse { click(target) }
            key { keyUp(Key.CtrlLeft) }
        }
        assertSelection(1 to 3)
        compose.onNodeWithContentDescription("Select multiple").assertIsOff()
    }

    @Test fun keyboardMovesExtendsAndTransformsSelection() {
        openPlayer()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        assertSelection(1 to 4)
        compose.onRoot().performKeyInput {
            keyDown(Key.ShiftLeft)
            pressKey(Key.DirectionDown)
            keyUp(Key.ShiftLeft)
        }
        assertSelection(1 to 4, 2 to 4)
        compose.onRoot().performKeyInput {
            keyDown(Key.CtrlLeft)
            pressKey(Key.A)
            keyUp(Key.CtrlLeft)
        }
        assertSelection(*(1..9).flatMap { row -> (1..9).map { column -> row to column } }.toTypedArray())
        compose.onRoot().performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.ShiftLeft)
            pressKey(Key.A)
            keyUp(Key.ShiftLeft)
            keyUp(Key.CtrlLeft)
        }
        assertSelection()
    }

    @Test fun keyboardEntersDigitsSwitchesModesAndSupportsUndoRedo() {
        openPlayer()
        compose.onRoot().performKeyInput { pressKey(Key.Five) }
        cell(1, 3).assertContentDescriptionContains("column 3, 5", substring = true)
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.X); pressKey(Key.Three) }
        cell(1, 4).assertContentDescriptionContains("corner notes 3", substring = true)
        compose.onRoot().performKeyInput {
            keyDown(Key.CtrlLeft)
            pressKey(Key.Four)
            keyUp(Key.CtrlLeft)
        }
        cell(1, 4).assertContentDescriptionContains("centre notes 4", substring = true)
        compose.onRoot().performKeyInput {
            keyDown(Key.CtrlLeft)
            pressKey(Key.Z)
            pressKey(Key.Y)
            keyUp(Key.CtrlLeft)
        }
        cell(1, 4).assertContentDescriptionContains("centre notes 4", substring = true)
        compose.onNodeWithText("Corner").assertIsSelected()
    }

    @Test fun leavingCentrePairCleansCornersAndSupportsUndoRedo() {
        openPlayer()
        drag(2, 1, 2)
        compose.onNodeWithText("Corner").performClick()
        compose.onRoot().performKeyInput { pressKey(Key.Three); pressKey(Key.Eight) }
        compose.onNodeWithText("Centre").performClick()
        compose.onRoot().performKeyInput { pressKey(Key.Two) }
        cell(2, 1).assertContentDescriptionContains("corner notes 3, 8", substring = true)
        compose.onRoot().performKeyInput { pressKey(Key.Eight) }
        cell(2, 2).assertContentDescriptionContains("corner notes 3, 8", substring = true)
        clickCell(3, 4)
        for (column in 1..2) cell(2, column).assertContentDescriptionEquals("Row 2, column $column, empty, centre notes 2, 8")
        compose.onNodeWithContentDescription("Undo").performClick()
        cell(2, 1).assertContentDescriptionContains("corner notes 3, 8", substring = true)
        // Moving after undo must not apply the cleanup again.
        clickCell(4, 4)
        cell(2, 1).assertContentDescriptionContains("corner notes 3, 8", substring = true)
        compose.onNodeWithContentDescription("Redo").performClick()
        cell(2, 1).assertContentDescriptionEquals("Row 2, column 1, empty, centre notes 2, 8")
    }

    @Test fun compactTouchInputCleansExcludedCornersOnlyAfterLeavingCell() {
        openPlayer(compact = true)
        clickCell(2, 2)
        compose.onNodeWithText("Corner").performTouchInput { click() }
        compose.onNode(hasText("3") and hasClickAction() and !hasContentDescription("Row ", substring = true)).performTouchInput { click() }
        compose.onNode(hasText("8") and hasClickAction() and !hasContentDescription("Row ", substring = true)).performTouchInput { click() }
        compose.onNodeWithText("Centre").performTouchInput { click() }
        compose.onNode(hasText("2") and hasClickAction() and !hasContentDescription("Row ", substring = true)).performTouchInput { click() }
        cell(2, 2).assertContentDescriptionContains("corner notes 3, 8", substring = true)
        compose.onNode(hasText("8") and hasClickAction() and !hasContentDescription("Row ", substring = true)).performTouchInput { click() }
        cell(2, 2).assertContentDescriptionContains("corner notes 3, 8", substring = true)
        clickCell(3, 4)
        cell(2, 2).assertContentDescriptionEquals("Row 2, column 2, empty, corner notes 8, centre notes 2, 8")
    }

    @Test fun compactTouchInputClearsMatchingCornerAndCentrePairs() {
        openPlayer(compact = true)
        drag(2, 7, 8)
        fun digit(number: Int) = compose.onNode(hasText(number.toString()) and hasClickAction() and !hasContentDescription("Row ", substring = true)).performTouchInput { click() }
        compose.onNodeWithText("Corner").performTouchInput { click() }
        digit(2)
        digit(3)
        compose.onNodeWithText("Centre").performTouchInput { click() }
        digit(2)
        digit(3)
        for (column in 7..8) cell(2, column).assertContentDescriptionEquals("Row 2, column $column, empty, selected, corner notes 2, 3, centre notes 2, 3")
        clickCell(3, 4)
        for (column in 7..8) cell(2, column).assertContentDescriptionEquals("Row 2, column $column, empty, centre notes 2, 3")
    }

    @Test fun leavingRestoredPairCleansCornersWithoutRetypingCentreNotes() {
        val notes = setOf(CellPosition(1, 6), CellPosition(1, 7)).associateWith {
            CellState(cornerNotes = setOf(2, 3), centreNotes = setOf(2, 3))
        }
        openPlayer(compact = true, notes = notes)
        drag(2, 7, 8)
        for (column in 7..8) cell(2, column).assertContentDescriptionContains("corner notes 2, 3", substring = true)
        clickCell(3, 4)
        for (column in 7..8) cell(2, column).assertContentDescriptionEquals("Row 2, column $column, empty, centre notes 2, 3")
    }

    @Test fun altTemporarilyTogglesLettersInBothDirections() {
        openPlayer()
        compose.onRoot().performKeyInput { keyDown(Key.AltLeft) }
        compose.onNodeWithText("A–Z").assertExists()
        compose.onRoot().performKeyInput { pressKey(Key.A); keyUp(Key.AltLeft) }
        cell(1, 3).assertContentDescriptionContains("A", substring = true)
        compose.onNodeWithText("1–9").performClick()
        compose.onNodeWithText("A–Z").assertExists()
        compose.onRoot().performKeyInput { keyDown(Key.AltLeft) }
        compose.onNodeWithText("1–9").assertExists()
        compose.onRoot().performKeyInput { keyUp(Key.AltLeft) }
        compose.onNodeWithText("A–Z").assertExists()
    }

    @Test fun heldModifiersPreviewTheTemporaryInputMode() {
        openPlayer()
        compose.onRoot().performKeyInput { keyDown(Key.ShiftLeft) }
        compose.onNodeWithText("Corner").assertIsSelected()
        compose.onRoot().performKeyInput { keyDown(Key.CtrlLeft) }
        compose.onNodeWithText("Colour").assertIsSelected()
        compose.onRoot().performKeyInput { keyUp(Key.ShiftLeft) }
        compose.onNodeWithText("Centre").assertIsSelected()
        compose.onRoot().performKeyInput { keyUp(Key.CtrlLeft) }
        compose.onNodeWithText("Digit").assertIsSelected()
    }

    @Test fun doubleTapAndLongPressSelectMatchingContentForTheActiveTool() {
        val puzzle = SudokuFixtures.empty.copy(
            title = "Selection test",
            givens = "4" + ".".repeat(19) + "4" + ".".repeat(60),
        )
        val repository = GameRepository(MemoryAppStorage())
        repository.saveGame(SavedGame(puzzle, puzzle.startingCells(), started = true))
        compose.setContent { MaterialTheme { SudokuApp(puzzle, repository, "https://example.com/", {}) } }

        cell(1, 1).performTouchInput { doubleClick() }
        assertSelection(1 to 1, 3 to 3)
        clickCell(5, 5)
        cell(3, 3).performTouchInput { longClick() }
        assertSelection(1 to 1, 3 to 3)
    }

    @Test fun doubleTapColouredLettersSelectsOnlyMatchingValuesForReplacement() {
        val puzzle = SudokuFixtures.empty
        val cells = puzzle.startingCells().toMutableList().also {
            it[0] = CellState(value = 10, colours = setOf(7))
            it[1] = CellState(value = 10)
            it[2] = CellState(value = 2, colours = setOf(7))
            it[3] = CellState(colours = setOf(7))
        }
        val repository = GameRepository(MemoryAppStorage())
        repository.saveGame(SavedGame(puzzle, cells, started = true))
        compose.setContent { MaterialTheme { SudokuApp(puzzle, repository, "https://example.com/", {}) } }

        compose.onNodeWithText("Colour").performClick()
        cell(1, 1).performTouchInput { doubleClick() }
        assertSelection(1 to 1, 1 to 2)
        compose.onNodeWithText("Digit").performClick()
        compose.onRoot().performKeyInput { pressKey(Key.One) }
        cell(1, 1).assertContentDescriptionContains("column 1, 1, selected", substring = true)
        cell(1, 2).assertContentDescriptionContains("column 2, 1, selected", substring = true)
        cell(1, 3).assertContentDescriptionContains("column 3, 2", substring = true)
        cell(1, 4).assertContentDescriptionContains("empty", substring = true)
    }

    @Test fun adjacentSelectedCellsRenderOnlyExposedBoldEdges() {
        val puzzle = SudokuFixtures.empty
        val selected = setOf(CellPosition(0, 0), CellPosition(0, 1), CellPosition(1, 0), CellPosition(1, 1))
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, puzzle.startingCells(), selected, emptySet(), modifier = Modifier.width(450.dp), onSelect = {})
            }
        }
        val topLeft = cell(1, 1).captureToImage().toPixelMap()
        val moss = Moss
        assertEquals(moss, topLeft[topLeft.width / 2, 1])
        assertEquals(moss, topLeft[1, topLeft.height / 2])
        assertNotEquals(moss, topLeft[topLeft.width - 2, topLeft.height / 2])
        assertNotEquals(moss, topLeft[topLeft.width / 2, topLeft.height - 2])
        val bottomRight = cell(2, 2).captureToImage().toPixelMap()
        assertEquals(moss, bottomRight[bottomRight.width - 2, bottomRight.height / 2])
        assertEquals(moss, bottomRight[bottomRight.width / 2, bottomRight.height - 2])
        assertNotEquals(moss, bottomRight[1, bottomRight.height / 2])
        assertNotEquals(moss, bottomRight[bottomRight.width / 2, 1])
    }

    @Test fun backgroundClearsSelectionWhileKeypadKeepsIt() {
        openPlayer()
        checkBackgroundAndKeypad(compact = false)
    }

    @Test fun compactBackgroundClearsSelectionWhileKeypadKeepsIt() {
        openPlayer(compact = true)
        checkBackgroundAndKeypad(compact = true)
    }

    private fun checkBackgroundAndKeypad(compact: Boolean) {
        drag(2, 1, 3)
        compose.onNode(hasText("5") and !hasText("Digit")).performTouchInput { click() }
        assertSelection(2 to 1, 2 to 2, 2 to 3)
        cell(2, 2).assertContentDescriptionContains("Row 2, column 2, 5", substring = true)
        // Miss both adjacent buttons: their gap must preserve selection for touch and mouse.
        val four = compose.onNodeWithText("4").fetchSemanticsNode().boundsInRoot
        val five = compose.onNode(hasText("5") and !hasContentDescription("Row ", substring = true) and !hasText("Digit")).fetchSemanticsNode().boundsInRoot
        val gap = Offset((four.right + five.left) / 2, five.center.y)
        compose.onRoot().performTouchInput { click(gap) }
        assertSelection(2 to 1, 2 to 2, 2 to 3)
        compose.onRoot().performMouseInput { click(gap) }
        assertSelection(2 to 1, 2 to 2, 2 to 3)
        if (compact) {
            // The entire area below the input's top edge is protected, including side margins.
            compose.onRoot().performTouchInput { click(Offset(1f, five.center.y)) }
            assertSelection(2 to 1, 2 to 2, 2 to 3)
            compose.onRoot().performTouchInput { click(Offset(1f, height - 1f)) }
            assertSelection(2 to 1, 2 to 2, 2 to 3)
        } else {
            compose.onNodeWithText("PLAY").performTouchInput { click() }
            assertSelection(2 to 1, 2 to 2, 2 to 3)
            compose.onRoot().performTouchInput { click(Offset(1f, five.center.y)) }
            assertSelection()
            drag(2, 1, 3)
        }
        val boardY = cell(4, 4).fetchSemanticsNode().boundsInRoot.center.y
        compose.onRoot().performTouchInput { click(Offset(1f, boardY)) }
        assertSelection()
        compose.onNodeWithContentDescription("Select multiple").performTouchInput { click() }
        clickCell(4, 4)
        compose.onNodeWithText("Selection test", substring = true).performTouchInput { click() }
        assertSelection()
    }
    @Test fun colourPaletteSupportsGroupUndoRedoAndIndependentErase() {
        openPlayer(compact = true)
        drag(2, 1, 3)
        compose.onNode(hasText("5") and !hasText("Digit")).performClick()
        compose.onNodeWithText("Colour").performClick()
        compose.onNodeWithContentDescription("Red, colour 7").performClick()
        compose.onNodeWithContentDescription("Blue, colour 9").performClick()
        for (column in 1..3) cell(2, column).assertContentDescriptionContains("colours Red, Blue", substring = true)
        compose.onNodeWithContentDescription("Undo").performClick()
        cell(2, 2).assertContentDescriptionContains("colours Red", substring = true)
        compose.onNodeWithContentDescription("Redo").performClick()
        cell(2, 2).assertContentDescriptionContains("colours Red, Blue", substring = true)
        compose.onNodeWithContentDescription("Erase colours").performClick()
        cell(2, 2).assertContentDescriptionEquals("Row 2, column 2, 5, selected")
        assertSelection(2 to 1, 2 to 2, 2 to 3)
    }

    @Test fun colourStripesStayVisibleOnSelectedCellsAndUnderPuzzleLines() {
        val puzzle = SudokuFixtures.empty.copy(lines = listOf(
            PuzzleLine(listOf(GridPoint(.5, .1), GridPoint(.5, .9)), color = "#000000", thickness = 4.0)
        ))
        val cells = puzzle.startingCells().toMutableList().also { it[0] = CellState(colours = setOf(7, 9)) }
        compose.setContent {
            MaterialTheme {
                SudokuBoard(puzzle, cells, setOf(CellPosition(0, 0)), emptySet(), modifier = Modifier.width(450.dp), onSelect = {})
            }
        }
        val pixels = cell(1, 1).captureToImage().toPixelMap()
        val red = pixels[pixels.width / 4, pixels.height / 4]
        val blue = pixels[pixels.width * 3 / 4, pixels.height / 4]
        kotlin.test.assertTrue(red.red > red.blue)
        kotlin.test.assertTrue(blue.blue > blue.red)
        kotlin.test.assertTrue(pixels[pixels.width / 2, pixels.height / 2].red < .3f)
    }

    @Test fun deselectPromotesSingleCentreDigitAndSupportsUndoRedoAndErase() {
        openPlayer()
        clickCell(2, 2)
        compose.onNodeWithText("Centre").performClick()
        compose.onRoot().performKeyInput { pressKey(Key.Five) }
        cell(2, 2).assertContentDescriptionContains("empty, selected, centre notes 5", substring = true)
        clickCell(3, 3)
        cell(2, 2).assertContentDescriptionContains("column 2, 5", substring = true)
        compose.onNodeWithContentDescription("Undo").performClick()
        cell(2, 2).assertContentDescriptionContains("empty, centre notes 5", substring = true)
        compose.onNodeWithContentDescription("Redo").performClick()
        cell(2, 2).assertContentDescriptionContains("column 2, 5", substring = true)
        clickCell(2, 2)
        compose.onNodeWithText("Digit").performClick()
        compose.onNodeWithContentDescription("Erase").performClick()
        cell(2, 2).assertContentDescriptionContains("empty, selected, centre notes 5", substring = true)
    }

    @Test fun automaticColoursUpdateWhileEditingAndWhenConfigurationChanges() {
        openPlayer(compact = true, settings = CheckingSettings(promoteSingleCentreDigit = false))
        clickCell(2, 2)
        compose.onNodeWithText("Colour").performClick()
        cell(2, 2).assertIsSelected()
        compose.onNodeWithContentDescription("Red, colour 7").performTouchInput { longClick() }
        cell(2, 2).assertIsSelected()
        compose.onNodeWithText("Red colouring").assertExists()
        compose.onNode(isToggleable() and !hasContentDescription("Select multiple") and !hasContentDescription("Pen tool")).performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.onNodeWithText("2").performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.onNodeWithText("Done").performSemanticsAction(SemanticsActions.OnClick) { it() }
        cell(2, 2).assertContentDescriptionEquals("Row 2, column 2, empty, selected")
        compose.onNodeWithText("Centre").performClick()
        compose.onNodeWithText("2").performSemanticsAction(SemanticsActions.OnClick) { it() }
        cell(2, 2).assertContentDescriptionEquals("Row 2, column 2, empty, selected, centre notes 2, colours Red")
        clickCell(3, 3)
        cell(2, 2).assertContentDescriptionEquals("Row 2, column 2, empty, centre notes 2, colours Red")
        compose.onNodeWithContentDescription("Undo").performClick()
        cell(2, 2).assertContentDescriptionEquals("Row 2, column 2, empty")
        compose.onNodeWithContentDescription("Redo").performClick()
        cell(2, 2).assertContentDescriptionContains("colours Red", substring = true)
        clickCell(2, 2)
        compose.onNodeWithText("Colour").performClick()
        compose.onNodeWithContentDescription("Blue, colour 9").performClick()
        clickCell(3, 3)
        compose.onNodeWithContentDescription("Red, colour 7").performTouchInput { longClick() }
        // Changing the matching numbers updates an unselected cell with existing content.
        compose.onNode(hasText("2") and hasAnyAncestor(isDialog())).performSemanticsAction(SemanticsActions.OnClick) { it() }
        cell(2, 2).assertContentDescriptionEquals("Row 2, column 2, empty, centre notes 2, colours Blue")
        compose.onNode(hasText("2") and hasAnyAncestor(isDialog())).performSemanticsAction(SemanticsActions.OnClick) { it() }
        cell(2, 2).assertContentDescriptionContains("colours Red, Blue", substring = true)
        compose.onNode(isToggleable() and !hasContentDescription("Select multiple") and !hasContentDescription("Pen tool")).performSemanticsAction(SemanticsActions.OnClick) { it() }
        cell(2, 2).assertContentDescriptionEquals("Row 2, column 2, empty, centre notes 2, colours Blue")
        compose.onNodeWithText("Done").performSemanticsAction(SemanticsActions.OnClick) { it() }
    }

}
