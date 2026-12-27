package de.ninefold

import kotlin.math.min
import kotlin.math.roundToInt

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

internal val Ink = Color(0xFF202522)
internal val Moss = Color(0xFF28564C)
internal val Sage = Color(0xFFDDE9DD)
internal val Paper = Color(0xFFF7F5EF)
private val Butter = Color(0xFFF1E6BD)
private val ErrorRed = Color(0xFFC94E45)

internal enum class InputMode(val label: String, val mark: String) {
    Digit("Digit", "5"), Corner("Corner", "1·2"), Centre("Centre", "12"), Colour("Colour", "")
}

enum class AppUpdateState { None, Ready, Applying, Failed }

@Composable
@androidx.compose.ui.tooling.preview.Preview
fun App(
    indexCache: SudokuIndexCache? = null,
    storage: AppStorage = platformAppStorage(),
    indexRepository: SudokuIndexRepository? = null,
    initialShareLink: String? = null,
    shareBaseUrl: String = DEFAULT_SHARE_BASE_URL,
    appUpdateState: AppUpdateState = AppUpdateState.None,
    onApplyUpdate: () -> Unit = {},
    onPlayingChange: (Boolean) -> Unit = {},
    resolveThumbnail: (suspend (url: String, cacheOnly: Boolean) -> String?)? = null,
    fetchSharedSudokuPad: suspend (String) -> Puzzle = ::importSudokuPadPuzzle,
) {
    val localIndexCache = remember(storage, indexCache) { indexCache ?: object : SudokuIndexCache {
        override suspend fun read() = storage.read("ninefold.sudoku-index.v1")
        override suspend fun write(payload: String) = storage.write("ninefold.sudoku-index.v1", payload)
    } }
    val games = remember(storage) { GameRepository(storage) }
    val catalogDownloadScope = rememberCoroutineScope()
    MaterialTheme(
        colorScheme = lightColorScheme(primary = Moss, onPrimary = Color.White, primaryContainer = Sage, onPrimaryContainer = Moss, secondary = Moss, secondaryContainer = Sage, onSecondaryContainer = Moss, background = Paper, surface = Color.White, onSurface = Ink, onSurfaceVariant = Color(0xFF68756D), outline = Color(0xFFC6CEC5), error = ErrorRed),
        typography = Typography(),
    ) {
        val startupLink = initialShareLink?.trim()?.takeIf(::isPuzzleShareLink)
        var loadingShare by remember(startupLink) { mutableStateOf(startupLink != null) }
        var shareError by remember(startupLink) { mutableStateOf<String?>(null) }
        var browseTab by remember { mutableStateOf(false) }
        var activePuzzle by remember(startupLink) { mutableStateOf<Puzzle?>(null) }
        LaunchedEffect(startupLink) {
            if (startupLink != null) {
                try {
                    activePuzzle = importPuzzleLink(startupLink, fetchSharedSudokuPad)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    shareError = error.message ?: "Could not import this puzzle link."
                } finally {
                    loadingShare = false
                }
            }
        }
        val repository = remember(localIndexCache, indexRepository) { indexRepository ?: SudokuIndexRepository(localIndexCache) }
        val screenState = rememberSaveableStateHolder()
        val current = activePuzzle
        SideEffect { onPlayingChange(current != null) }
        var showStorage by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (loadingShare) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Loading shared puzzle…")
                }
                else if (current == null) screenState.SaveableStateProvider("catalog") {
                    SudokuCatalog(repository, games, catalogDownloadScope, appUpdateState, onApplyUpdate, browseTab,
                        onTab = { browseTab = it }, resolveThumbnail = resolveThumbnail, onOpen = { activePuzzle = it })
                }
                else key(current) {
                    SudokuApp(current, games, shareBaseUrl, onBrowse = { activePuzzle = null }, fetchSharedSudokuPad = fetchSharedSudokuPad)
                }
            }
            shareError?.let { message -> AlertDialog(
                onDismissRequest = { shareError = null },
                title = { Text("Could not open shared puzzle") }, text = { Text(message) },
                confirmButton = { TextButton({ shareError = null }) { Text("Okay") } },
            ) }
            games.storageError?.let { message ->
                Snackbar(
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding()
                        .clickable(onClickLabel = "Open storage settings") { showStorage = true },
                    action = { TextButton({ showStorage = true }) { Text("Storage settings") } },
                ) { Text(message) }
            }
            if (showStorage) StorageSettingsDialog(games) { showStorage = false }
        }
    }
}

@Composable
internal fun SudokuApp(
    puzzle: Puzzle,
    repository: GameRepository,
    shareBaseUrl: String,
    onBrowse: () -> Unit,
    fetchSharedSudokuPad: suspend (String) -> Puzzle = ::importSudokuPadPuzzle,
) {
    val saved = remember(puzzle) { repository.game(puzzle) }
    var cells by remember(puzzle) { mutableStateOf(saved?.cells ?: puzzle.startingCells()) }
    val visibleCells = remember(puzzle, cells) { puzzle.visibleCells(cells) }
    val digitCounts = remember(visibleCells) { visibleCells.mapNotNull { it.value }.groupingBy { it }.eachCount() }
    var automaticColours by remember(puzzle) { mutableStateOf(puzzle.initialAutomaticColours(saved)) }
    var fadedOutsideClues by remember(puzzle) { mutableStateOf(saved?.fadedOutsideClues.orEmpty()) }
    var fadedOutsideArrows by remember(puzzle) { mutableStateOf(saved?.fadedOutsideArrows.orEmpty()) }
    var colourSettings by remember { mutableStateOf<CellColour?>(null) }
    var selected by remember(puzzle) { mutableStateOf(setOf(CellPosition(0, minOf(2, puzzle.size - 1)))) }
    val mode = InputMode.entries.firstOrNull { it.name == repository.settings.inputMode } ?: InputMode.Digit
    var altHeld by remember { mutableStateOf(false) }
    val puzzleUsesLetters = remember(puzzle) { puzzle.hasLetterSymbols }
    var letterReplacements by remember(puzzle) { mutableStateOf(saved?.letterReplacements.orEmpty()) }
    var editingLetter by remember(puzzle) { mutableStateOf<Int?>(null) }
    var puzzleLetterMode by remember(puzzle) { mutableStateOf(true) }
    val letterMode = if (puzzleUsesLetters) puzzleLetterMode else repository.settings.letters
    val letters = letterMode != altHeld
    var keyboardEnabled by remember(puzzle) { mutableStateOf(false) }
    // Keep the text field mounted before a tap so focus can be requested during the gesture.
    val keyboardArmed = keyboardEnabled && letters && mode != InputMode.Colour
    val keyboardFocus = remember { FocusRequester() }
    val softwareKeyboard = LocalSoftwareKeyboardController.current
    val keyboardText = remember(puzzle) { TextFieldState() }
    var temporaryMode by remember { mutableStateOf<InputMode?>(null) }
    var penEnabled by remember(puzzle) { mutableStateOf(false) }
    var penColour by remember(puzzle) { mutableStateOf(CellColour.Green.number) }
    val penActive = penEnabled && mode == InputMode.Colour
    val effectiveMode = if (penActive) InputMode.Colour else temporaryMode ?: mode
    var showRules by remember { mutableStateOf(saved?.started != true) }
    var paused by remember(puzzle) { mutableStateOf(false) }
    var started by remember(puzzle) { mutableStateOf(saved?.started ?: false) }
    val multiSelect = repository.settings.multiSelect
    val clock = remember(puzzle) { GameClock().also { it.restore(repository.elapsed(puzzle)) } }
    val completionResult = remember(puzzle, cells) { puzzle.completionCheck(cells) }
    var markedDone by remember(puzzle) { mutableStateOf(saved?.markedDone == true) }
    fun matchesSavedProgress() = saved?.cells?.let { previous ->
        cells.size == previous.size && cells.indices.all { index ->
            cells[index].copy(penMarks = previous[index].penMarks) == previous[index]
        }
    } == true
    val completed = (markedDone && matchesSavedProgress()) || completionResult?.cells?.isEmpty() == true
    val elapsed = rememberGameElapsed(puzzle, repository, clock, started, completed, paused = paused)
    var completionAcknowledged by remember(puzzle) { mutableStateOf(completed) }
    var showSuccess by remember(puzzle) { mutableStateOf(false) }
    var showChecking by remember { mutableStateOf(false) }
    val settings = repository.settings
    val checkRules = settings.rules
    val checkRulesAutomatically = settings.automaticRules
    val checkRulePencilmarksAutomatically = settings.automaticRulePencilmarks
    val includeSpecialRules = settings.specialRules
    val checkSolution = settings.solution
    val checkSolutionAutomatically = settings.automaticSolution
    val checkSolutionPencilmarksAutomatically = settings.automaticSolutionPencilmarks
    var manualRulesCheck by remember { mutableStateOf(false) }
    var manualSolutionCheck by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(saved?.history ?: emptyList()) }
    var redoStack by remember { mutableStateOf(saved?.redo ?: emptyList()) }
    val rulesResult = remember(puzzle, visibleCells, settings, manualRulesCheck) {
        settings.rulesResult(puzzle, visibleCells, manualRulesCheck)
    }
    val solutionResult = remember(puzzle, visibleCells, selected, settings, manualSolutionCheck) {
        settings.solutionResult(puzzle, visibleCells, manualSolutionCheck, editing = selected)
    }
    val checkResult = rulesResult + solutionResult + (completionResult ?: PuzzleCheckResult())

    LaunchedEffect(completed) {
        if (completed && !completionAcknowledged) showSuccess = true
        completionAcknowledged = completed
    }

    fun save() {
        if (markedDone && !matchesSavedProgress()) markedDone = false
        repository.saveGame(SavedGame(puzzle, cells, started, history, redoStack, automaticColours, fadedOutsideClues, fadedOutsideArrows, markedDone,
            letterReplacements = letterReplacements))
        repository.saveElapsed(puzzle, clock.elapsedSeconds())
    }
    DisposableEffect(puzzle) {
        onDispose { clock.stop(); repository.saveElapsed(puzzle, clock.elapsedSeconds()) }
    }

    fun toggleOutsideClue(clue: PuzzleOverlay) {
        fadedOutsideClues = if (clue in fadedOutsideClues) fadedOutsideClues - clue else fadedOutsideClues + clue
        save()
    }

    fun toggleOutsideArrow(arrow: PuzzleArrow) {
        fadedOutsideArrows = if (arrow in fadedOutsideArrows) fadedOutsideArrows - arrow else fadedOutsideArrows + arrow
        save()
    }

    fun clearManualChecks() { manualRulesCheck = false; manualSolutionCheck = false }
    fun checkNow() { manualRulesCheck = checkRules; manualSolutionCheck = checkSolution }

    var undoDrag by remember(puzzle) { mutableStateOf<BoardSelectionGesture?>(null) }

    fun update(drag: BoardSelectionGesture? = null, transform: (List<CellState>) -> List<CellState>) {
        if (!started) return
        val next = transform(cells)
        if (next == cells) return
        if (drag == null || drag !== undoDrag) history = history + listOf(cells)
        undoDrag = drag
        redoStack = emptyList()
        cells = next
        clearManualChecks()
        save()
    }
    fun enter(number: Int?, inputMode: InputMode = mode) {
        if (penActive) {
            if (number != null && CellColour.fromNumber(number) != null) penColour = number
        } else {
            val symbol = if (inputMode == InputMode.Colour) number else letterReplacements[number] ?: number
            update { puzzle.applyFogInput(it, selected, inputMode, symbol) }
        }
    }
    fun undo() { history.lastOrNull()?.let { undoDrag = null; redoStack = listOf(cells) + redoStack; cells = it; history = history.dropLast(1); clearManualChecks(); save() } }
    fun redo() { redoStack.firstOrNull()?.let { undoDrag = null; history = history + listOf(cells); cells = it; redoStack = redoStack.drop(1); clearManualChecks(); save() } }

    fun setMultiple(enabled: Boolean) {
        repository.saveSettings(repository.settings.copy(multiSelect = enabled))
    }

    fun changeSelection(next: Set<CellPosition>) {
        val leaving = selected - next
        update { updated ->
            finalizeCellInput(puzzle, updated, leaving, next, repository.settings)
        }
        selected = next
    }
    fun clearDragPencilmarks(step: BoardDragStep) {
        if (!repository.settings.clearPencilmarksOnDrag || colourSettings != null) return
        update(step.gesture) {
            clearDraggedPencilmarks(puzzle, it, step.path, step.added, step.targets, puzzle.litCells(step.startCells))
        }
    }
    fun select(position: CellPosition) {
        if (colourSettings != null) return
        changeSelection(BoardSelectionGesture(selected, position, multiSelect).tap())
    }
    fun smartSelect(position: CellPosition, additive: Boolean) {
        if (colourSettings != null) return
        val matches = toolSensitiveSelection(visibleCells, position, effectiveMode)
        if (matches.isNotEmpty()) changeSelection(if (additive) selected + matches else matches)
    }
    fun setMode(next: InputMode) {
        if (next != InputMode.Colour) penEnabled = false
        repository.saveSettings(repository.settings.copy(inputMode = next.name))
    }
    fun togglePen() {
        if (!penActive && mode != InputMode.Colour) setMode(InputMode.Colour)
        penEnabled = !penActive
    }
    fun handleShortcut(shortcut: GameShortcut) {
        when (shortcut) {
            is GameShortcut.Enter -> enter(shortcut.number, shortcut.mode ?: effectiveMode)
            is GameShortcut.MoveSelection -> selected.lastOrNull()?.let { anchor ->
                val next = CellPosition(
                    (anchor.row + shortcut.rowDelta + puzzle.size) % puzzle.size,
                    (anchor.column + shortcut.columnDelta + puzzle.size) % puzzle.size,
                )
                changeSelection(if (shortcut.extend) selected + next else setOf(next))
            }
            is GameShortcut.SelectMode -> setMode(shortcut.mode)
            is GameShortcut.CycleMode -> {
                val modes = InputMode.entries
                setMode(modes[(mode.ordinal + shortcut.delta + modes.size) % modes.size])
            }
            GameShortcut.SelectAll -> changeSelection((0 until puzzle.cellCount).mapTo(linkedSetOf()) { CellPosition(it / puzzle.size, it % puzzle.size) })
            GameShortcut.ClearSelection -> changeSelection(emptySet())
            GameShortcut.InvertSelection -> changeSelection((0 until puzzle.cellCount).mapTo(linkedSetOf()) { CellPosition(it / puzzle.size, it % puzzle.size) } - selected)
            GameShortcut.Undo -> undo()
            GameShortcut.Redo -> redo()
        }
    }
    val clearSelection by rememberUpdatedState { changeSelection(emptySet()) }
    var inputBounds by remember { mutableStateOf<Rect?>(null) }
    var playerCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val focusRequester = remember { FocusRequester() }
    val boardAvailable = !showRules && !showChecking && !showSuccess && colourSettings == null && editingLetter == null
    val penInput = if (penActive && boardAvailable) PenInput(
        colour = penColour,
        onTap = { point -> update { togglePenSymbol(it, puzzle.size, point, penColour) } },
        onStroke = { segments -> update { applyPenStroke(it, puzzle.size, segments) } },
    ) else null
    val openLetterKeyboard = {
        if (keyboardArmed && boardAvailable && selected.isNotEmpty()) {
            keyboardFocus.requestFocus()
            softwareKeyboard?.show()
        }
    }
    fun toggleKeyboard() {
        keyboardEnabled = !keyboardEnabled
        if (!keyboardEnabled) {
            focusRequester.requestFocus()
            softwareKeyboard?.hide()
        }
    }
    fun toggleLetters() {
        if (puzzleUsesLetters) puzzleLetterMode = !puzzleLetterMode
        else repository.saveSettings(repository.settings.copy(letters = !repository.settings.letters))
    }
    val textFieldActive = keyboardEnabled && mode != InputMode.Colour && (letterMode || letters) && boardAvailable
    LaunchedEffect(textFieldActive, selected.isNotEmpty()) {
        if (!textFieldActive || selected.isEmpty()) {
            keyboardText.clearText()
            if (keyboardEnabled && boardAvailable && (selected.isEmpty() || !letters || mode == InputMode.Colour)) {
                focusRequester.requestFocus()
                softwareKeyboard?.hide()
            }
        }
    }
    val enterKeyboardLetter by rememberUpdatedState { symbol: Int -> enter(symbol, effectiveMode) }
    LaunchedEffect(textFieldActive, keyboardText) {
        if (textFieldActive) {
            snapshotFlow { keyboardText.text.toString() to keyboardText.composition }.collect { (text, composition) ->
                if (text.isNotEmpty() && composition == null) {
                    keyboardText.clearText()
                    text.reversed().firstNotNullOfOrNull(Char::letterSymbolOrNull)?.let(enterKeyboardLetter)
                }
            }
        }
    }
    val back by rememberUpdatedState(onBrowse)
    PlayerBackHandler(onBrowse)
    LaunchedEffect(puzzle) { repository.markPlayed(puzzle) }
    LaunchedEffect(puzzle, boardAvailable) {
        if (boardAvailable) focusRequester.requestFocus()
        else { temporaryMode = null; altHeld = false }
    }
    BoxWithConstraints(Modifier.fillMaxSize().focusRequester(focusRequester).onFocusChanged {
        if (!it.hasFocus) { temporaryMode = null; altHeld = false }
    }.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || !boardAvailable) return@onPreviewKeyEvent false
        altHeld = event.isAltPressed
        temporaryMode = when {
            (event.isCtrlPressed || event.isMetaPressed) && event.isShiftPressed -> InputMode.Colour
            event.isCtrlPressed || event.isMetaPressed -> InputMode.Centre
            event.isShiftPressed -> InputMode.Corner
            else -> null
        }
        val shortcut = gameShortcut(
            event.key,
            primaryModifier = event.isCtrlPressed || event.isMetaPressed,
            shift = event.isShiftPressed,
            alt = event.isAltPressed,
            letters = letterMode != event.isAltPressed,
            typedLetter = event.utf16CodePoint.takeIf { it in 0..Char.MAX_VALUE.code }
                ?.toChar()?.letterSymbolOrNull(),
        ) ?: return@onPreviewKeyEvent false
        handleShortcut(shortcut)
        true
    }.onKeyEvent { event ->
        if (event.type == KeyEventType.KeyUp) {
            altHeld = event.isAltPressed
            temporaryMode = when {
                (event.isCtrlPressed || event.isMetaPressed) && event.isShiftPressed -> InputMode.Colour
                event.isCtrlPressed || event.isMetaPressed -> InputMode.Centre
                event.isShiftPressed -> InputMode.Corner
                else -> null
            }
        }
        false
    }.focusable().edgeSwipeBack { back() }.background(Paper)) {
        val compact = maxWidth <= maxHeight - 52.dp
        val landscapePhone = !compact && maxHeight < 600.dp
        if (textFieldActive) {
            BasicTextField(
                state = keyboardText,
                modifier = Modifier.size(1.dp).alpha(0f).focusRequester(keyboardFocus)
                    .semantics { hideFromAccessibility() },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                ),
                lineLimits = TextFieldLineLimits.SingleLine,
            )
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().onGloballyPositioned { playerCoordinates = it }.pointerInput(compact) {
            awaitEachGesture {
                // Board gestures and controls consume their presses before the final pass.
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                val position = playerCoordinates?.localToRoot(down.position)
                val inInput = position != null && inputBounds?.let { bounds ->
                    if (compact) position.y >= bounds.top else bounds.contains(position)
                } == true
                if (!down.isConsumed && !inInput && colourSettings == null) clearSelection()
            }
        }) {
            TopBar(puzzle, shareBaseUrl, fetchSharedSudokuPad, desktop = !compact, elapsed = elapsed,
                canPause = started && !completed, onPause = { paused = true; showRules = true }) { clearSelection(); onBrowse() }
            if (compact) {
                PortraitPlayerLayout(
                    modifier = Modifier.fillMaxSize(),
                    onInputBounds = { inputBounds = it },
                    board = {
                        SudokuBoard(puzzle, cells, selected, checkResult.cells, automaticColours = automaticColours, fadedOutsideClues = fadedOutsideClues, onToggleOutsideClue = ::toggleOutsideClue, fadedOutsideArrows = fadedOutsideArrows, onToggleOutsideArrow = ::toggleOutsideArrow, invalidPencilMarks = checkResult.pencilMarks, modifier = Modifier.fillMaxSize(), additiveSelection = multiSelect, onDragSelection = { if (colourSettings == null) changeSelection(it) }, onDragStep = ::clearDragPencilmarks, onToolSelect = ::smartSelect, onTap = openLetterKeyboard, penInput = penInput, onSelect = ::select)
                    },
                ) {
                    Controls(effectiveMode, letters, ::toggleLetters, keyboardEnabled, ::toggleKeyboard, penActive, penColour, ::togglePen, digitCounts, ::setMode, { enter(it, effectiveMode) }, history.isNotEmpty(), redoStack.isNotEmpty(), ::undo, ::redo, checkRules || checkSolution, ::checkNow, onColourSettings = { colourSettings = it }, letterReplacements = letterReplacements, onEditLetter = { editingLetter = it }, automaticColours = automaticColours, multiple = multiSelect, onMultiple = { setMultiple(!multiSelect) }, onRules = { showRules = true }, onChecking = { showChecking = true }, compact = true)
                }
            } else {
                DesktopPlayerLayout(
                    modifier = Modifier.fillMaxSize(),
                    board = {
                        SudokuBoard(puzzle, cells, selected, checkResult.cells, automaticColours = automaticColours, fadedOutsideClues = fadedOutsideClues, onToggleOutsideClue = ::toggleOutsideClue, fadedOutsideArrows = fadedOutsideArrows, onToggleOutsideArrow = ::toggleOutsideArrow, invalidPencilMarks = checkResult.pencilMarks, modifier = Modifier.fillMaxSize(), additiveSelection = multiSelect, onDragSelection = { if (colourSettings == null) changeSelection(it) }, onDragStep = ::clearDragPencilmarks, onToolSelect = ::smartSelect, onTap = openLetterKeyboard, penInput = penInput, onSelect = ::select)
                    },
                ) {
                    DesktopPlayerSidebar(
                        onInputBounds = { inputBounds = it },
                        rules = {
                            SideCard("PUZZLE NOTES") {
                                RulesText(puzzle.rules)
            if (puzzle.solution == null) Text("Note: This puzzle does not have solution checking.", Modifier.padding(top = 8.dp))
                            }
                        },
                        input = {
                            val density = LocalDensity.current
                            val inputScale = if (landscapePhone) 1f else 0.6f
                            // Reduce the panel height while keeping the small mode labels readable.
                            val inputFontScale = if (landscapePhone) 1f else 0.8f
                            CompositionLocalProvider(LocalDensity provides Density(density.density * inputScale, density.fontScale * inputFontScale / inputScale)) {
                                SideCard("PLAY") { Controls(effectiveMode, letters, ::toggleLetters, keyboardEnabled, ::toggleKeyboard, penActive, penColour, ::togglePen, digitCounts, ::setMode, { enter(it, effectiveMode) }, history.isNotEmpty(), redoStack.isNotEmpty(), ::undo, ::redo, checkRules || checkSolution, ::checkNow, onColourSettings = { colourSettings = it }, letterReplacements = letterReplacements, onEditLetter = { editingLetter = it }, automaticColours = automaticColours, multiple = multiSelect, onMultiple = { setMultiple(!multiSelect) }, onRules = { showRules = true }, onChecking = { showChecking = true }, compact = landscapePhone) }
                            }
                        },
                    )
                }
            }
        }
    }
    editingLetter?.let { letter ->
        LetterReplacementDialog(letter, letterReplacements[letter], onSave = { replacement ->
            letterReplacements = if (replacement == null || replacement == letter) letterReplacements - letter
                else letterReplacements + (letter to replacement)
            save()
            editingLetter = null
        }, onDismiss = { editingLetter = null })
    }
    colourSettings?.let { colour ->
        AutomaticColourDialog(colour, automaticColours[colour.number] ?: AutomaticColourRule(), { rule ->
            automaticColours = automaticColours + (colour.number to rule)
            save()
        }) { colourSettings = null }
    }
    if (showRules) RulesDialog(puzzle, starting = !started, paused = paused) {
        if (!started) { clock.start(); started = true; save() }
        paused = false
        showRules = false
    }
    if (showChecking) CheckingDialog(
        checkRules, { repository.saveSettings(settings.copy(rules = it)); manualRulesCheck = false },
        checkRulesAutomatically, { repository.saveSettings(settings.copy(automaticRules = it)); manualRulesCheck = false },
        checkRulePencilmarksAutomatically, { repository.saveSettings(settings.copy(automaticRulePencilmarks = it)); manualRulesCheck = false },
        includeSpecialRules, { repository.saveSettings(settings.copy(specialRules = it)); manualRulesCheck = false },
        checkSolution, { repository.saveSettings(settings.copy(solution = it)); manualSolutionCheck = false },
        checkSolutionAutomatically, { repository.saveSettings(settings.copy(automaticSolution = it)); manualSolutionCheck = false },
        checkSolutionPencilmarksAutomatically, { repository.saveSettings(settings.copy(automaticSolutionPencilmarks = it)); manualSolutionCheck = false },
        settings.clearPencilmarksOnDrag, { repository.saveSettings(settings.copy(clearPencilmarksOnDrag = it)) },
        settings.promoteSingleCentreDigit, { repository.saveSettings(settings.copy(promoteSingleCentreDigit = it)) },
        settings.centreDigitsRemoveCornerDigits, { repository.saveSettings(settings.copy(centreDigitsRemoveCornerDigits = it)) },
    ) { showChecking = false }
    if (showSuccess) CompletionDialog(puzzle, elapsed, { showSuccess = false }) {
        showSuccess = false
        onBrowse()
    }
}


@Composable
private fun TopBar(
    puzzle: Puzzle,
    shareBaseUrl: String,
    fetchSharedSudokuPad: suspend (String) -> Puzzle,
    desktop: Boolean,
    elapsed: Long,
    canPause: Boolean,
    onPause: () -> Unit,
    onBrowse: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var pendingVerification by remember(puzzle) { mutableStateOf(puzzle.needsShareSourceVerification()) }
    var shareablePuzzle by remember(puzzle) { mutableStateOf(puzzle) }
    LaunchedEffect(puzzle) {
        if (pendingVerification) {
            shareablePuzzle = puzzle.verifyShareSource(fetchSharedSudokuPad)
            pendingVerification = false
        }
    }
    val link = remember(shareablePuzzle, shareBaseUrl) { runCatching { puzzleShareLink(shareablePuzzle, shareBaseUrl) } }
    val copyLink: (String) -> Unit = { url ->
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val message = try {
                clipboard.setClipEntry(puzzleLinkClipEntry(url))
                "Puzzle link copied"
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { "Could not copy puzzle link. Please try again." }
            snackbar.showSnackbar(message)
        }
    }
    PopupSnackbar(snackbar)

    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = if (desktop) 12.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBrowse, Modifier.semantics { contentDescription = "Back to puzzles" }) { AppIcon(Glyph.Back) }
        if (desktop) {
            Text(buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Ink)) { append(puzzle.title) }
                withStyle(SpanStyle(color = Color(0xFF737772))) { append("   by ${puzzle.author}") }
            }, modifier = Modifier.weight(1f).padding(horizontal = 12.dp), fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(puzzle.title, color = Ink, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("by ${puzzle.author}", color = Color(0xFF737772), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(formatElapsed(elapsed), color = Ink, fontSize = if (desktop) 16.sp else 13.sp, fontWeight = FontWeight.SemiBold)
        IconButton(onPause, enabled = canPause, modifier = Modifier.semantics { contentDescription = "Pause game" }) { AppIcon(Glyph.Pause) }
        IconButton({
            link.fold(
                onSuccess = { url -> sharePuzzle(url, puzzle.title) { copyLink(url) } },
                onFailure = { error -> scope.launch { snackbar.showSnackbar(error.message ?: "Could not share puzzle") } },
            )
        }, Modifier.semantics { contentDescription = "Share puzzle" }, enabled = !pendingVerification) { AppIcon(Glyph.Share) }
    }
}

@Composable
private fun PopupSnackbar(state: SnackbarHostState) {
    if (state.currentSnackbarData != null) {
        androidx.compose.ui.window.Popup(alignment = Alignment.BottomCenter) {
            SnackbarHost(state, Modifier.padding(16.dp))
        }
    }
}

/** Keep input at the bottom and let lengthy rules scroll in the space above it. */
@Composable
internal fun DesktopPlayerSidebar(
    rules: @Composable () -> Unit,
    input: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onInputBounds: (Rect) -> Unit = {},
) {
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.Bottom) {
        Box(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())) {
            rules()
        }
        Spacer(Modifier.height(16.dp))
        // Also keep every input action reachable in very short landscape windows.
        Box(Modifier.fillMaxWidth().onGloballyPositioned { onInputBounds(it.boundsInRoot()) }
            .verticalScroll(rememberScrollState())) {
            input()
        }
    }
}

// Keep the full board (including outside artwork) just above the bottom-aligned input.
@Composable
internal fun PortraitPlayerLayout(
    modifier: Modifier = Modifier,
    onInputBounds: (Rect) -> Unit = {},
    board: @Composable () -> Unit,
    controls: @Composable () -> Unit,
) {
    Layout(content = {
        Box { board() }
        BoxWithConstraints(Modifier.onGloballyPositioned { onInputBounds(it.boundsInRoot()) }) {
            val density = LocalDensity.current
            val scale = minOf(maxWidth / 350.dp, maxHeight / 258.dp, 1.3f).coerceAtLeast(0.01f)
            CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale)) {
                Column(Modifier.fillMaxWidth()) { controls() }
            }
        }
    }, modifier = modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val frameWidth = minOf(width, (height / 1.5f).toInt())
        val frameHeight = minOf(height, (frameWidth * 2.1f).toInt())
        val margin = 5.dp.roundToPx().coerceAtMost(frameWidth)
        val boardSize = frameWidth - margin
        val controlsWidth = minOf(boardSize, 455.dp.roundToPx())
        val gap = 8.dp.roundToPx()
        val remaining = (frameHeight - boardSize - gap).coerceAtLeast(0)
        val boardPlaceable = measurables[0].measure(Constraints.fixed(boardSize, boardSize))
        val controlsPlaceable = measurables[1].measure(Constraints(
            minWidth = controlsWidth, maxWidth = controlsWidth, maxHeight = remaining,
        ))
        layout(width, height) {
            val top = (height - frameHeight) / 2
            val controlsLeft = (width - controlsWidth) / 2
            val controlsTop = top + frameHeight - controlsPlaceable.height
            boardPlaceable.placeRelative((width - boardSize) / 2, controlsTop - gap - boardSize)
            controlsPlaceable.placeRelative(controlsLeft, controlsTop)
        }
    }
}

// SudokuPad fits a landscape frame between 1.7:1 and 2.1:1, with a 5% board margin.
// Metadata lives in the top bar, leaving the full sidebar height for rules and input.
@Composable
internal fun DesktopPlayerLayout(
    modifier: Modifier = Modifier,
    board: @Composable () -> Unit,
    controls: @Composable () -> Unit,
) {
    Layout(content = {
        Box { board() }
        BoxWithConstraints {
            val density = LocalDensity.current
            val scale = minOf(maxWidth / 350.dp, maxHeight / 500.dp, 1.3f).coerceAtLeast(0.01f)
            // Scale the whole panel together: touch targets, icons, labels, spacing and notes.
            CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale)) {
                controls()
            }
        }
    }, modifier = modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val slot = minOf(height, (width / 1.7f).toInt())
        val frameWidth = minOf(width, (height * 2.1f).toInt())
        val margin = (slot * 0.05f).roundToInt()
        val boardSize = (slot - margin).coerceAtLeast(0)
        val controlsWidth = (frameWidth - slot - margin).coerceIn(0, 455.dp.roundToPx())
        val boardPlaceable = measurables[0].measure(Constraints.fixed(boardSize, boardSize))
        val controlsPlaceable = measurables[1].measure(Constraints.fixed(controlsWidth, slot))
        layout(width, height) {
            val left = (width - frameWidth) / 2
            val top = (height - slot) / 2
            val sidebarLeft = left + slot + margin / 2
            boardPlaceable.placeRelative(left + margin / 2, top + margin / 2)
            controlsPlaceable.placeRelative(sidebarLeft, top)
        }
    }
}

@Composable
private fun CompletionDialog(puzzle: Puzzle, elapsed: Long, onViewPuzzle: () -> Unit, onBrowse: () -> Unit) {
    AlertDialog(
        onDismissRequest = onViewPuzzle,
        title = { Text("Puzzle complete!") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(puzzle.successMessage ?: "Congratulations — you solved the puzzle!", lineHeight = 20.sp)
            Text("Completed in ${formatElapsed(elapsed)}", color = Moss, fontWeight = FontWeight.Bold)
        } },
        confirmButton = { Button(onBrowse) { Text("Back to puzzles") } },
        dismissButton = { TextButton(onViewPuzzle) { Text("View puzzle") } },
        shape = RoundedCornerShape(22.dp),
    )
}

@Composable
internal fun SudokuBoard(puzzle: Puzzle, cells: List<CellState>, selected: Set<CellPosition>, conflicts: Set<Int>, uncertain: Set<Int> = emptySet(), invalidPencilMarks: Map<Int, Set<Int>> = emptyMap(), modifier: Modifier = Modifier, additiveSelection: Boolean = false, onDragSelection: ((Set<CellPosition>) -> Unit)? = null, onDragStep: ((BoardDragStep) -> Unit)? = null, onToolSelect: ((CellPosition, Boolean) -> Unit)? = null, automaticColours: Map<Int, AutomaticColourRule> = emptyMap(), interactive: Boolean = true, fadedOutsideClues: Set<PuzzleOverlay> = emptySet(), onToggleOutsideClue: ((PuzzleOverlay) -> Unit)? = null, fadedOutsideArrows: Set<PuzzleArrow> = emptySet(), onToggleOutsideArrow: ((PuzzleArrow) -> Unit)? = null, onTap: () -> Unit = {}, penInput: PenInput? = null, onSelect: (CellPosition) -> Unit) {
    val visibleSelection = if (penInput == null) selected else emptySet()
    val currentSelection by rememberUpdatedState(selected)
    val currentDragSelection by rememberUpdatedState(onDragSelection)
    val currentDragStep by rememberUpdatedState(onDragStep)
    val currentCells by rememberUpdatedState(cells)
    val currentToolSelect by rememberUpdatedState(onToolSelect)
    val currentTap by rememberUpdatedState(onTap)
    val currentAdditive by rememberUpdatedState(additiveSelection)
    val padCells = remember(puzzle) { puzzle.boardPaddingCells() }
    val hasOutside = padCells > 0f
    val litCells = remember(puzzle, cells) { puzzle.litCells(cells) }
    val visibleCells = remember(puzzle, cells, litCells) { puzzle.visibleCells(cells, litCells) }
    // Multi-cell underlay fills are board artwork. Small edge and intersection clues can cover grid strokes.
    val backgroundUnderlays = remember(puzzle) {
        puzzle.underlays.filter {
            it.backgroundColor != null && it.text.isNullOrEmpty() && (it.width > 1 || it.height > 1)
        }
    }
    val revealedMarks = remember(puzzle, litCells) {
        if (puzzle.fogLights == null) emptyList() else (puzzle.underlays + puzzle.overlays).filter {
            it !in backgroundUnderlays &&
                (it.isRevealedEdgeMark(litCells) || it.isRevealedQuadruple(puzzle.quadruples, litCells))
        }
    }
    val hiddenEdgeMarks = remember(puzzle, revealedMarks) {
        if (puzzle.fogLights == null) emptyList() else (puzzle.underlays + puzzle.overlays).filter {
            it.isEdgeMark() && it !in revealedMarks
        }
    }
    val cellGridLines = remember(puzzle.lines) { puzzle.lines.filter(PuzzleLine::onCellGrid) }
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth().aspectRatio(1f)) {
        val boardWidth = maxWidth
        val cellSize = maxWidth / (puzzle.size + padCells * 2)
        val density = LocalDensity.current
        val digitSize = with(density) { (cellSize * .75f).toSp() }
        val inset = with(density) {
            (maxWidth * (padCells / (puzzle.size + padCells * 2)) + 2.dp).roundToPx().toDp()
        }
        // Reserve the extra divider width; match the pixel rounding used by layout spacers.
        val boxGap = if (puzzle.size != 9 || puzzle.regions != null) 0.dp else with(density) { (1.5.dp - .55.dp).roundToPx().toDp() }
        val imageOverlay = puzzle.boardImage?.takeIf { it.overlay && !it.dataUri.startsWith("data:image/svg+xml;base64,") }
        Box(Modifier.fillMaxSize().background(if (hasOutside) Paper else Color.White)) {
            Box(Modifier.fillMaxSize().padding(inset).background(Color.White))
            puzzle.boardImage?.takeUnless { it == imageOverlay }?.let { BoardImage(it, Modifier.matchParentSize()) }
            if (backgroundUnderlays.isNotEmpty()) PuzzleGraphics(puzzle, inset, boxGap, measurer, backgroundUnderlays)
            if (imageOverlay == null) Canvas(Modifier.fillMaxSize().padding(inset)) {
                val x = BoardAxis(size.width, boxGap.toPx(), puzzle.size)
                val y = BoardAxis(size.height, boxGap.toPx(), puzzle.size)
                clipRect {
                    visibleCells.forEachIndexed { index, cell ->
                        drawCellColours(cell.displayColours(automaticColours),
                            Offset(x.start(index % puzzle.size), y.start(index / puzzle.size)),
                            Size(x.cellSize, y.cellSize))
                    }
                }
            }
            val gridGapExclusions = hiddenEdgeMarks + backgroundUnderlays
            GridLines(puzzle, inset, boxGap, gridGapExclusions = gridGapExclusions)
            PuzzleGraphics(puzzle, inset, boxGap, measurer, hiddenOverlays = revealedMarks + gridGapExclusions, fadedOutsideClues = fadedOutsideClues, fadedOutsideArrows = fadedOutsideArrows)
            imageOverlay?.let { BoardImage(it, Modifier.matchParentSize()) }
            if (puzzle.fogLights != null) Canvas(Modifier.matchParentSize().padding(inset)) {
                drawPath(fogMask(puzzle.size, boxGap.toPx(), litCells), Color(0xFFB4B7B5))
            }
            val activePen = penInput.takeIf { interactive }
            var penPreview by remember(puzzle.size, activePen != null) { mutableStateOf(emptyList<PenMark>()) }
            BoardCells(puzzle, boxGap, Modifier.fillMaxSize().padding(inset)) {
                visibleCells.forEachIndexed { index, cell ->
                    val position = CellPosition(index / puzzle.size, index % puzzle.size)
                    val colours = cell.displayColours(automaticColours)
                    val selectionBackground = Color.LightGray.copy(alpha = .3f)
                    val background = when {
                        position in visibleSelection -> selectionBackground
                        index in conflicts -> Color(0xEFFFF1EC)
                        index in uncertain -> Color(0xEFFFEDBD)
                        cell.value != null && visibleSelection.any { visibleCells[it.index(puzzle.size)].value == cell.value } ->
                            selectionBackground.copy(alpha = selectionBackground.alpha * .5f)
                        else -> Color.Transparent
                    }.let { if (colours.isNotEmpty()) it.copy(alpha = minOf(it.alpha, .18f)) else it }
                    Canvas(Modifier.fillMaxSize()) {
                        val fogged = puzzle.fogLights != null && position !in litCells
                        if (fogged || imageOverlay != null) drawCellColours(colours)
                        drawRect(background)
                    }
                }
            }
            // Fog covers artwork, but its hidden cells still need visible boundaries.
            if (puzzle.fogLights != null) GridLines(puzzle, inset, boxGap, litCells)
            if (cellGridLines.isNotEmpty()) Canvas(Modifier.matchParentSize().padding(inset)) {
                val x = BoardAxis(size.width, boxGap.toPx(), puzzle.size)
                val y = BoardAxis(size.height, boxGap.toPx(), puzzle.size)
                cellGridLines.forEach { line ->
                    drawPuzzleLine(line, x.cellSize, puzzle.size) { Offset(x.at(it.column), y.at(it.row)) }
                }
            }
            PenLayer(puzzle.size, cells, inset, boxGap, penPreview)
            Box(Modifier.fillMaxSize().padding(inset).then(
                if (!interactive || onDragSelection == null || penInput != null) Modifier else Modifier.pointerInput(puzzle) {
                    var lastTapPosition: CellPosition? = null
                    var lastTapTime = Long.MIN_VALUE
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val x = BoardAxis(size.width.toFloat(), boxGap.toPx(), puzzle.size)
                        val y = BoardAxis(size.height.toFloat(), boxGap.toPx(), puzzle.size)
                        val start = boardCellAt(x.normalized(down.position.x), y.normalized(down.position.y), puzzle.size)
                        if (start != null) {
                            val modifiers = currentEvent.keyboardModifiers
                            val additive = currentAdditive || modifiers.isCtrlPressed || modifiers.isMetaPressed
                            val isDoubleTap = start == lastTapPosition && down.uptimeMillis - lastTapTime <= 400L
                            val initial = currentSelection
                            val gesture = BoardSelectionGesture(initial, start, additive)
                            val path = mutableListOf(start)
                            val startCells = currentCells
                            var gestureSelection = gesture.visit()
                            var previous = down.position
                            var moved = false
                            var lastEventTime = down.uptimeMillis
                            down.consume()
                            currentDragSelection?.invoke(gestureSelection)
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val crossed = boardCellsAlongSegment(
                                    x.normalized(previous.x), y.normalized(previous.y),
                                    x.normalized(change.position.x), y.normalized(change.position.y),
                                    additive = additive, size = puzzle.size,
                                )
                                for (position in crossed) {
                                    if (position != path.last()) path.add(position)
                                }
                                val next = gesture.visit(crossed)
                                if (next != gestureSelection) {
                                    moved = true
                                    val targets = next - gestureSelection
                                    gestureSelection = next
                                    currentDragSelection?.invoke(next)
                                    if (targets.isNotEmpty()) {
                                        val added = if (additive) next - initial else next
                                        currentDragStep?.invoke(BoardDragStep(gesture, path, added, targets, startCells))
                                    }
                                }
                                previous = change.position
                                lastEventTime = change.uptimeMillis
                                change.consume()
                            } while (change.pressed)
                            val isLongPress = !moved && lastEventTime - down.uptimeMillis >= 500L
                            if (!moved && (isDoubleTap || isLongPress)) {
                                currentToolSelect?.invoke(start, additive)
                                lastTapPosition = null
                                lastTapTime = Long.MIN_VALUE
                            } else if (!moved) {
                                currentDragSelection?.invoke(gesture.tap())
                                lastTapPosition = start
                                lastTapTime = lastEventTime
                            } else {
                                lastTapPosition = null
                                lastTapTime = Long.MIN_VALUE
                            }
                            if (!moved) currentTap()
                        }
                    }
                }
            )) {
                BoardCells(puzzle, boxGap) { repeat(puzzle.size) { row -> repeat(puzzle.size) { column ->
            val position = CellPosition(row, column); val cell = visibleCells[position.index(puzzle.size)]; val isSelected = position in visibleSelection
            val colours = cell.displayColours(automaticColours)
            val textBackdrop = Color.Transparent
            Box(Modifier.fillMaxSize().semantics { this.selected = isSelected; contentDescription = "Row ${row + 1}, column ${column + 1}, ${cell.value?.symbolText() ?: "empty"}${if (isSelected) ", selected" else ""}${if (cell.cornerNotes.isNotEmpty()) ", corner notes ${cell.cornerNotes.sorted().joinToString { it.symbolText() }}" else ""}${if (cell.centreNotes.isNotEmpty()) ", centre notes ${cell.centreNotes.sorted().joinToString { it.symbolText() }}" else ""}${if (colours.isNotEmpty()) ", colours ${colours.sorted().mapNotNull(CellColour::fromNumber).joinToString { it.label }}" else ""}${if (position.index(puzzle.size) in uncertain) ", uncertain reading" else ""}" }.then(if (interactive) Modifier.clickable {
                if (penInput != null) penInput.onTap(GridPoint(row + .5, column + .5))
                else { onSelect(position); onTap() }
            } else Modifier), contentAlignment = Alignment.Center) {
                when {
                    cell.value != null -> Text(cell.value.symbolText(), modifier = Modifier.background(textBackdrop), fontSize = digitSize, lineHeight = digitSize, maxLines = 1, fontWeight = if (cell.given) FontWeight.Black else FontWeight.Medium, color = if (position.index(puzzle.size) in conflicts) ErrorRed else if (cell.given) Ink else Moss)
                    else -> {
                        if (cell.cornerNotes.isNotEmpty()) CornerNotes(cell.cornerNotes, invalidPencilMarks[position.index(puzzle.size)].orEmpty(), cellSize, textBackdrop)
                        if (cell.centreNotes.isNotEmpty()) CentreNotes(cell.centreNotes, invalidPencilMarks[position.index(puzzle.size)].orEmpty(), textBackdrop)
                    }
                }
                if (isSelected) Canvas(Modifier.matchParentSize()) {
                    val width = 2.dp.toPx()
                    // Paint inside exposed edges so neighboring cells share one continuous outline.
                    selectionBorders(position, visibleSelection).forEach { edge ->
                        when (edge) {
                            SelectionBorder.Top -> drawRect(Moss, size = Size(size.width, width))
                            SelectionBorder.Right -> drawRect(Moss, Offset(size.width - width, 0f), Size(width, size.height))
                            SelectionBorder.Bottom -> drawRect(Moss, Offset(0f, size.height - width), Size(size.width, width))
                            SelectionBorder.Left -> drawRect(Moss, size = Size(width, size.height))
                        }
                    }
                }
            }
                } } }
                CageOverlay(puzzle, boxGap, litCells)
                // Paint labels after the cage borders so the backing softens the dashes beneath them.
                BoardCells(puzzle, boxGap) { repeat(puzzle.size) { row -> repeat(puzzle.size) { column ->
                    val position = CellPosition(row, column)
                    val label = puzzle.cages.firstNotNullOfOrNull { cage ->
                        cage.displayLabel?.takeIf {
                            !cage.hidden && position == cage.cells.minByOrNull { cell -> cell.index(puzzle.size) }
                        }
                    }
                    Box(Modifier.fillMaxSize()) {
                        if (label != null && position in litCells) Text(
                            label,
                            Modifier.align(Alignment.TopStart)
                                .padding(start = 3.dp, top = 1.dp)
                                .background(Color.White.copy(alpha = .9f), RoundedCornerShape(1.dp))
                                .padding(horizontal = 1.dp),
                            fontSize = (cellSize.value * .2f).sp,
                            lineHeight = (cellSize.value * .225f).sp,
                            color = Color.Black,
                            fontWeight = FontWeight.Normal,
                        )
                    }
                } } }
            }
            // Text clues can have zero-width artwork; include the glyphs in their tap targets.
            if (interactive && onToggleOutsideClue != null) {
                val extent = with(density) { (boardWidth - inset * 2).toPx() }
                val axis = BoardAxis(extent, with(density) { boxGap.toPx() }, puzzle.size)
                (puzzle.underlays + puzzle.overlays).filter { it.isOutsideTextClue(puzzle.size) }.distinct().forEach { clue ->
                    val fontSize = with(density) { (max(8f, (clue.height * axis.cellSize * .48).toFloat()) / density.density).sp }
                    val textSize = measurer.measure(clue.text.orEmpty(), androidx.compose.ui.text.TextStyle(fontSize = fontSize)).size
                    val width = with(density) { max(axis.cellSize * .8f, max((clue.width * axis.cellSize).toFloat(), textSize.width.toFloat())).toDp() }
                    val height = with(density) { max(axis.cellSize * .8f, max((clue.height * axis.cellSize).toFloat(), textSize.height.toFloat())).toDp() }
                    val left = inset + with(density) { axis.at(clue.center.column).toDp() } - width / 2
                    val top = inset + with(density) { axis.at(clue.center.row).toDp() } - height / 2
                    Box(Modifier.offset(left, top).size(width, height)
                        .semantics { contentDescription = "Outside clue ${clue.text}"; this.selected = clue in fadedOutsideClues }
                        .clickable(onClickLabel = if (clue in fadedOutsideClues) "Restore clue" else "Gray out clue") { onToggleOutsideClue(clue) })
                }
            }
            if (interactive && onToggleOutsideArrow != null) {
                val axis = BoardAxis(with(density) { (boardWidth - inset * 2).toPx() }, with(density) { boxGap.toPx() }, puzzle.size)
                puzzle.arrows.filter { it.isOutsideClue(puzzle.size) }.distinct().forEach { arrow ->
                    val minX = arrow.points.minOf { axis.at(it.column) }
                    val maxX = arrow.points.maxOf { axis.at(it.column) }
                    val minY = arrow.points.minOf { axis.at(it.row) }
                    val maxY = arrow.points.maxOf { axis.at(it.row) }
                    val width = with(density) { max(axis.cellSize * .6f, maxX - minX + axis.cellSize * .3f).toDp() }
                    val height = with(density) { max(axis.cellSize * .6f, maxY - minY + axis.cellSize * .3f).toDp() }
                    val left = inset + with(density) { ((minX + maxX) / 2).toDp() } - width / 2
                    val top = inset + with(density) { ((minY + maxY) / 2).toDp() } - height / 2
                    Box(Modifier.offset(left, top).size(width, height)
                        .semantics { contentDescription = "Outside arrow ${puzzle.arrows.indexOf(arrow) + 1}"; this.selected = arrow in fadedOutsideArrows }
                        .clickable(onClickLabel = if (arrow in fadedOutsideArrows) "Restore arrow" else "Gray out arrow") { onToggleOutsideArrow(arrow) })
                }
            }
            // Fog edge clues can be revealed whole even while adjacent cells remain hidden.
            if (revealedMarks.isNotEmpty()) PuzzleGraphics(puzzle, inset, boxGap, measurer, revealedMarks)
            Canvas(Modifier.fillMaxSize().padding(inset)) {
                val width = 2.dp.toPx()
                // The complete stroke sits outside the cell area.
                drawRect(Ink, Offset(-width / 2, -width / 2),
                    Size(size.width + width, size.height + width), style = Stroke(width))
            }
            if (activePen != null) {
                Box(Modifier.fillMaxSize().padding(inset)
                    .then(penGesture(puzzle.size, boxGap, activePen) { penPreview = it }))
            }
        }
    }
}

// Extend fog to divider centers so it also covers artwork in the box spacers.
private fun DrawScope.fogMask(gridSize: Int, boxGap: Float, litCells: Set<CellPosition>): Path {
    val x = BoardAxis(size.width, boxGap, gridSize)
    val y = BoardAxis(size.height, boxGap, gridSize)
    return Path().apply {
        repeat(gridSize) { row -> repeat(gridSize) { column ->
            if (CellPosition(row, column) !in litCells) addRect(Rect(
                x.at(column.toDouble()), y.at(row.toDouble()),
                x.at(column + 1.0), y.at(row + 1.0),
            ))
        } }
    }
}

@Composable
private fun GridLines(
    puzzle: Puzzle, inset: Dp, boxGap: Dp, litCells: Set<CellPosition>? = null,
    gridGapExclusions: List<PuzzleOverlay> = emptyList(),
) {
    Canvas(Modifier.fillMaxSize().padding(inset)) {
        val thin = .55.dp.toPx()
        val thick = 1.5.dp.toPx()
        val color = Ink.copy(alpha = .65f)
        val horizontal = BoardAxis(size.width, boxGap.toPx(), puzzle.size)
        val vertical = BoardAxis(size.height, boxGap.toPx(), puzzle.size)
        val regions = puzzle.regionCells()
        fun region(row: Int, column: Int) = regions.indexOfFirst { CellPosition(row, column) in it }
        fun drawLines() {
            for (line in 1 until puzzle.size) for (offset in 0 until puzzle.size) {
                val x = horizontal.divider(line)
                val y = vertical.divider(line)
                drawLine(color, Offset(x, vertical.at(offset.toDouble())), Offset(x, vertical.at(offset + 1.0)),
                    if (region(offset, line - 1) != region(offset, line)) thick else thin)
                drawLine(color, Offset(horizontal.at(offset.toDouble()), y), Offset(horizontal.at(offset + 1.0), y),
                    if (region(line - 1, offset) != region(line, offset)) thick else thin)
            }
        }
        if (litCells != null) {
            clipPath(fogMask(puzzle.size, boxGap.toPx(), litCells)) { drawLines() }
            return@Canvas
        }
        // White clue fills erase only grid strokes, leaving cell colours and notes intact.
        val clueGaps = Path().apply {
            (puzzle.underlays + puzzle.overlays).filter { it !in gridGapExclusions && it.backgroundColor?.toComposeColor() == Color.White }.forEach { item ->
                val scale = if (item.isKropkiDot()) .75f else 1f
                val width = (item.width * horizontal.cellSize * scale).toFloat()
                val height = (item.height * horizontal.cellSize * scale).toFloat()
                val center = Offset(horizontal.at(item.center.column), vertical.at(item.center.row))
                val rect = androidx.compose.ui.geometry.Rect(center - Offset(width / 2, height / 2), Size(width, height))
                if (width > 0 && height > 0) {
                    if (item.rounded) addRoundRect(androidx.compose.ui.geometry.RoundRect(rect, CornerRadius(min(width, height) / 2)))
                    else addRect(rect)
                }
            }
        }
        clipPath(clueGaps, ClipOp.Difference) { drawLines() }
    }
}

/** Use the same rounded cell edges for layout, grid lines, and cage dashes. */
@Composable
private fun BoardCells(puzzle: Puzzle, boxGap: Dp, modifier: Modifier = Modifier.fillMaxSize(), content: @Composable () -> Unit) {
    Layout(content, modifier) { children, constraints ->
        val x = BoardAxis(constraints.maxWidth.toFloat(), boxGap.toPx(), puzzle.size)
        val y = BoardAxis(constraints.maxHeight.toFloat(), boxGap.toPx(), puzzle.size)
        val placements = children.mapIndexed { index, child ->
            val left = x.start(index % puzzle.size).roundToInt()
            val top = y.start(index / puzzle.size).roundToInt()
            val width = (x.start(index % puzzle.size) + x.cellSize).roundToInt() - left
            val height = (y.start(index / puzzle.size) + y.cellSize).roundToInt() - top
            Triple(child.measure(Constraints.fixed(width, height)), left, top)
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placements.forEach { (cell, left, top) -> cell.place(left, top) }
        }
    }
}

private fun DrawScope.drawCellColours(colours: Set<Int>, topLeft: Offset = Offset.Zero, area: Size = size) {
    val swatches = colours.sorted().mapNotNull(CellColour::fromNumber)
    swatches.forEachIndexed { stripe, colour ->
        drawRect(colour.swatch.copy(alpha = .7f),
            topLeft + Offset(stripe * area.width / swatches.size, 0f),
            Size(area.width / swatches.size, area.height))
    }
}

private fun DrawScope.drawConstraintLine(points: List<Offset>, color: Color, width: Float) {
    val path = Path()
    // Separate round-capped segments give every waypoint a circle of diameter width.
    // Stroke them together so translucent lines do not darken where segments meet.
    points.zipWithNext().forEach { (start, end) ->
        path.moveTo(start.x, start.y)
        path.lineTo(end.x, end.y)
    }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round))
}

private fun DrawScope.drawPuzzleLine(line: PuzzleLine, cellSize: Float, gridSize: Int, at: (GridPoint) -> Offset) {
    if (line.svgPath != null) {
        val path = line.svgPath.toSudokuPadLinePath() ?: return
        val color = line.color.toComposeColor() ?: return
        val width = (line.thickness * SUDOKUPAD_SVG_CELL_SIZE / 50.0).toFloat()
        if (!width.isFinite() || width <= 0f) return
        val origin = at(GridPoint(0.0, 0.0))
        val extent = at(GridPoint(gridSize.toDouble(), gridSize.toDouble())) - origin
        val svgSize = (gridSize * SUDOKUPAD_SVG_CELL_SIZE).toFloat()
        withTransform({
            translate(origin.x, origin.y)
            scale(extent.x / svgSize, extent.y / svgSize, pivot = Offset.Zero)
        }) {
            drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        return
    }
    val color = line.color.toComposeColor() ?: Color.Gray
    val width = (line.thickness / 50.0 * cellSize).toFloat().coerceAtLeast(2f)
    drawConstraintLine(line.points.map(at), color, width)
    if (line.rule.isThermometer && line.drawThermometerBulb) line.points.firstOrNull()?.let { bulb ->
        drawCircle(color, radius = cellSize * .35f, center = at(bulb))
    }
}

@Composable
private fun BoxScope.PuzzleGraphics(
    puzzle: Puzzle, inset: Dp, boxGap: Dp, measurer: androidx.compose.ui.text.TextMeasurer,
    standaloneOverlays: List<PuzzleOverlay>? = null, hiddenOverlays: List<PuzzleOverlay> = emptyList(),
    fadedOutsideClues: Set<PuzzleOverlay> = emptySet(),
    fadedOutsideArrows: Set<PuzzleArrow> = emptySet(),
) {
    // Isolate artwork so white clue fills can erase earlier strokes without erasing cell colours.
    Canvas(Modifier.matchParentSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        val padding = inset.toPx()
        val x = BoardAxis(size.width - 2 * padding, boxGap.toPx(), puzzle.size)
        val y = BoardAxis(size.height - 2 * padding, boxGap.toPx(), puzzle.size)
        val cell = x.cellSize
        fun at(point: GridPoint) = Offset(padding + x.at(point.column), padding + y.at(point.row))
        fun overlay(item: PuzzleOverlay) {
            fun faded(color: Color) = if (item in fadedOutsideClues) color.copy(alpha = color.alpha * .25f) else color
            val center = at(item.center)
            val scale = if (item.isKropkiDot()) .75f else 1f
            val area = Size((item.width * cell * scale).toFloat(), (item.height * cell * scale).toFloat())
            val topLeft = center - Offset(area.width / 2, area.height / 2)
            val cornerRadius = CornerRadius(min(area.width, area.height) / 2f)
            rotate(item.angle.toFloat(), center) {
                // Zero-width XV boxes size the text; stroking them paints a line behind the glyph.
                if (area.width > 0f && area.height > 0f) {
                    item.backgroundColor?.toComposeColor()?.let { color ->
                        val blendMode = if (color == Color.White && standaloneOverlays == null) BlendMode.Clear else BlendMode.SrcOver
                        if (item.rounded) drawRoundRect(faded(color), topLeft, area, cornerRadius, blendMode = blendMode)
                        else drawRect(faded(color), topLeft, area, blendMode = blendMode)
                    }
                    item.borderColor?.toComposeColor()?.let { color ->
                        if (item.rounded) drawRoundRect(faded(color), topLeft, area, cornerRadius, style = Stroke(item.thickness.toFloat().coerceAtLeast(1f)))
                        else drawRect(faded(color), topLeft, area, style = Stroke(item.thickness.toFloat().coerceAtLeast(1f)))
                    }
                }
                item.text?.takeIf(String::isNotEmpty)?.let { text ->
                    val style = androidx.compose.ui.text.TextStyle(color = faded(item.textColor?.toComposeColor() ?: Ink), fontSize = (max(8f, item.fontSize?.let { (it * cell).toFloat() } ?: (area.height * .48f)) / density).sp, textAlign = TextAlign.Center)
                    val measured = measurer.measure(text, style)
                    drawText(measured, topLeft = center - Offset(measured.size.width / 2f, measured.size.height / 2f))
                }
            }
        }
        if (standaloneOverlays != null) {
            standaloneOverlays.forEach(::overlay)
            return@Canvas
        }
        puzzle.underlays.filterNot { it in hiddenOverlays }.forEach(::overlay)
        puzzle.lines.forEach { line -> if (!line.onCellGrid) drawPuzzleLine(line, cell, puzzle.size, ::at) }
        puzzle.arrows.forEach { arrow ->
            val baseColor = arrow.color.toComposeColor() ?: Color.Gray
            val color = if (arrow in fadedOutsideArrows) baseColor.copy(alpha = baseColor.alpha * .25f) else baseColor
            val width = (arrow.thickness / 50.0 * cell).toFloat().coerceAtLeast(1.5f)
            drawConstraintLine(arrow.points.map(::at), color, width)
            val tip = arrow.points.lastOrNull()?.let(::at); val previous = arrow.points.dropLast(1).lastOrNull()?.let(::at)
            if (tip != null && previous != null) {
                val angle = atan2((tip.y - previous.y).toDouble(), (tip.x - previous.x).toDouble())
                val length = (arrow.headLength * cell).toFloat()
                drawConstraintLine(listOf(
                    Offset(tip.x - length * cos(angle - .55).toFloat(), tip.y - length * sin(angle - .55).toFloat()),
                    tip,
                    Offset(tip.x - length * cos(angle + .55).toFloat(), tip.y - length * sin(angle + .55).toFloat()),
                ), color, width)
            }
        }
        puzzle.overlays.filterNot { it in hiddenOverlays }.forEach(::overlay)
    }
}

private fun String.toComposeColor(): Color? = runCatching {
    val hex = removePrefix("#")
    when (hex.length) {
        3 -> Color(("FF" + hex.map { "$it$it" }.joinToString("")).toLong(16))
        4 -> Color((hex.last().let { "$it$it" } + hex.dropLast(1).map { "$it$it" }.joinToString("")).toLong(16))
        6 -> Color(("FF$hex").toLong(16))
        8 -> Color((hex.takeLast(2) + hex.dropLast(2)).toLong(16))
        else -> error("Unsupported color")
    }
}.getOrNull()

@Composable
private fun BoxScope.CageOverlay(puzzle: Puzzle, boxGap: Dp, litCells: Set<CellPosition>) {
    Box(Modifier.matchParentSize().drawWithCache {
        val width = 1.dp.toPx().roundToInt().coerceAtLeast(1).toFloat()
        val gap = boxGap.toPx()
        val x = BoardAxis(size.width, gap, puzzle.size)
        val y = BoardAxis(size.height, gap, puzzle.size)
        val cw = x.cellSize
        val ch = y.cellSize
        val outlines = Path().apply {
            puzzle.cages.forEach { cage ->
                if (!cage.hidden && cage.cells.any { it in litCells }) {
                    addPath(cageOutline(cage.cells, cw, ch, cageInset(cw), insetY = cageInset(ch), strokeWidth = width, boxGap = x.boxGap))
                }
            }
        }
        val gaps = cageGapMask(cw, ch, columns = puzzle.size, rows = puzzle.size, strokeWidth = width, boxGap = x.boxGap)
        // Clip the true outline at the fog boundary so a cage that continues stays open.
        val visible = Path().apply {
            litCells.forEach { cell ->
                addRect(androidx.compose.ui.geometry.Rect(
                    x.at(cell.column.toDouble()), y.at(cell.row.toDouble()),
                    x.at(cell.column + 1.0), y.at(cell.row + 1.0),
                ))
            }
        }
        val paint = cageOutlinePaint(width)
        onDrawBehind {
            clipPath(visible) {
                clipPath(gaps, ClipOp.Difference) {
                    drawIntoCanvas { it.drawPath(outlines, paint) }
                }
            }
        }
    })
}

// SudokuPad positions marks relative to the centre of a 64-unit cell.
private val cornerMarkOffsets = listOf(
    -15 to -15, 15 to -15, -15 to 15, 15 to 15,
    0 to -15, 0 to 15, -15 to 0, 15 to 0, -5 to 0, 5 to 0,
)

@Composable
private fun CornerNotes(notes: Set<Int>, invalid: Set<Int>, cellSize: Dp, backdrop: Color = Color.Transparent) {
    // Letter input can exceed the ten standard slots. Keep every mark visible.
    val columns = if (notes.size > cornerMarkOffsets.size) kotlin.math.ceil(kotlin.math.sqrt(notes.size.toDouble())).toInt() else 0
    val fraction = if (columns == 0) .275f else .8f / columns
    val noteSize = with(LocalDensity.current) { (cellSize * fraction).toSp() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        notes.sorted().forEachIndexed { index, number ->
            val offset = if (columns == 0) {
                val (x, y) = cornerMarkOffsets[index]
                Modifier.absoluteOffset(cellSize * x / 64, cellSize * y / 64)
            } else {
                val step = cellSize * fraction
                val middle = (columns - 1) / 2f
                Modifier.absoluteOffset(step * (index % columns - middle), step * (index / columns - middle))
            }
            Text(
                number.symbolText(),
                modifier = offset.background(backdrop),
                color = if (number in invalid) ErrorRed else Moss,
                fontSize = noteSize, letterSpacing = 0.sp, lineHeight = noteSize, maxLines = 1,
            )
        }
    }
}

@Composable
private fun CentreNotes(notes: Set<Int>, invalid: Set<Int>, backdrop: Color = Color.Transparent) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val fraction = when (notes.size) {
            in 1..5 -> .30f
            6 -> .2425f
            7 -> .225f
            8 -> .20f
            9 -> .175f
            else -> 1.5f / notes.size
        }
        val noteSize = with(LocalDensity.current) { (maxWidth * fraction).toSp() }
        Text(buildAnnotatedString {
            notes.sorted().forEach { number ->
                withStyle(SpanStyle(color = if (number in invalid) ErrorRed else Moss)) { append(number.symbolText()) }
            }
        }, modifier = Modifier.background(backdrop), fontSize = noteSize, letterSpacing = 0.sp, lineHeight = noteSize, maxLines = 1, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SideCard(label: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = Color.White, border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE1E2DA))) {
        Column(Modifier.padding(18.dp)) { Text(label, color = Color(0xFF83877F), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp); Spacer(Modifier.height(12.dp)); content() }
    }
}

@Composable
private fun Controls(mode: InputMode, letters: Boolean, onLetters: () -> Unit, keyboardEnabled: Boolean, onKeyboard: () -> Unit, penActive: Boolean, penColour: Int, onPen: () -> Unit, digitCounts: Map<Int, Int>, onMode: (InputMode) -> Unit, onNumber: (Int?) -> Unit, canUndo: Boolean, canRedo: Boolean, onUndo: () -> Unit, onRedo: () -> Unit, canCheck: Boolean, onCheck: () -> Unit, onColourSettings: (CellColour) -> Unit, letterReplacements: Map<Int, Int>, onEditLetter: (Int) -> Unit, automaticColours: Map<Int, AutomaticColourRule>, multiple: Boolean, onMultiple: () -> Unit, onRules: () -> Unit, onChecking: () -> Unit, compact: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (compact) Column(Modifier.width(48.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CompactAction("Undo", Glyph.Undo, onUndo, canUndo)
            CompactAction("Redo", Glyph.Redo, onRedo, canRedo)
            CompactAction("Check", Glyph.Check, onCheck, canCheck)
            FilledTonalIconToggleButton(multiple, { onMultiple() }, Modifier.size(48.dp).semantics { contentDescription = "Select multiple" }, shape = RoundedCornerShape(12.dp)) { AppIcon(Glyph.Multiple) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.heightIn(max = if (compact) 156.dp else 170.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                (if (letters && mode != InputMode.Colour) 10..35 else 1..9).chunked(3).forEach { numbers ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        numbers.forEach { number ->
                            val colour = if (mode == InputMode.Colour) CellColour.fromNumber(number) else null
                            val buttonModifier = Modifier.weight(1f).height(if (compact) 48.dp else 52.dp)
                            if (colour != null) Surface(
                                modifier = buttonModifier.semantics {
                                    contentDescription = "${colour.label}, colour $number"
                                    if (penActive) selected = number == penColour
                                }.then(if (penActive) Modifier.clickable { onNumber(number) }
                                    else Modifier.combinedClickable(onClick = { onNumber(number) }, onLongClickLabel = "Automatic colouring settings", onLongClick = { onColourSettings(colour) })),
                                shape = RoundedCornerShape(10.dp), color = Color.Transparent,
                                border = if (penActive && number == penColour) androidx.compose.foundation.BorderStroke(2.dp, Moss)
                                    else androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFD3D6CD)),
                            ) {
                                Box(Modifier.fillMaxSize().padding(7.dp).clip(RoundedCornerShape(5.dp)).background(if (penActive) colour.penSwatch else colour.swatch), contentAlignment = Alignment.Center) {
                                    automaticColours[number]?.takeIf { !penActive && it.enabled }?.let { rule ->
                                        Text(rule.numbers.sorted().joinToString(""), color = if (colour == CellColour.DarkGrey) Color.White else Ink, fontWeight = FontWeight.Bold, fontSize = if (rule.numbers.size > 5) 10.sp else 12.sp)
                                    }
                                }
                            } else {
                                val replacement = letterReplacements[number]
                                val onClick = { onNumber(number) }
                                val interaction = if (number in 10..35 && letters) Modifier.combinedClickable(
                                    role = Role.Button,
                                    onClick = onClick,
                                    onLongClickLabel = "Set replacement for ${number.symbolText()}",
                                    onLongClick = { onEditLetter(number) },
                                ) else Modifier.clickable(role = Role.Button, onClick = onClick)
                                Surface(
                                    modifier = buttonModifier.then(interaction),
                                    shape = RoundedCornerShape(10.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFD3D6CD)),
                                    color = if (compact) Color.White else Color.Transparent,
                                ) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text((replacement ?: number).symbolText(), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                                        replacement?.let {
                                            Text(number.symbolText(), Modifier.align(Alignment.TopStart).padding(top = 4.dp, start = 6.dp),
                                                fontSize = 10.sp, lineHeight = 12.sp, color = Moss)
                                        }
                                        val count = digitCounts[replacement ?: number] ?: 0
                                        if (count > 0) Text(
                                            count.toString(),
                                            modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 6.dp)
                                                .semantics { contentDescription = "$count placed" },
                                            fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Medium, color = Moss,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (compact) {
                    FilledTonalButton(onLetters, Modifier.weight(1f).height(48.dp).semantics { contentDescription = "Switch numbers and letters" }, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(0.dp)) { Text(if (letters) "A–Z" else "1–9") }
                    KeypadTool(letters, keyboardEnabled, onKeyboard, mode == InputMode.Colour, penActive, onPen, { onNumber(0) }, Modifier.weight(1f).height(48.dp), RoundedCornerShape(12.dp))
                    FilledTonalIconButton({ onNumber(null) }, Modifier.weight(1f).height(48.dp).semantics { contentDescription = if (mode == InputMode.Colour) "Erase colours" else "Erase" }, enabled = !penActive, shape = RoundedCornerShape(12.dp)) { AppIcon(Glyph.Erase) }
                } else {
                    FilledTonalIconToggleButton(multiple, { onMultiple() }, Modifier.weight(1f).height(52.dp).semantics { contentDescription = "Select multiple" }, shape = RoundedCornerShape(10.dp)) { AppIcon(Glyph.Multiple) }
                    IconButton(onUndo, Modifier.weight(1f).height(52.dp).semantics { contentDescription = "Undo" }, enabled = canUndo) { AppIcon(Glyph.Undo) }
                    KeypadTool(letters, keyboardEnabled, onKeyboard, mode == InputMode.Colour, penActive, onPen, { onNumber(0) }, Modifier.weight(1f).height(52.dp), RoundedCornerShape(10.dp))
                    IconButton({ onNumber(null) }, Modifier.weight(1f).height(52.dp).semantics { contentDescription = if (mode == InputMode.Colour) "Erase colours" else "Erase" }, enabled = !penActive) { AppIcon(Glyph.Erase) }
                }
            }
        }
        Column(Modifier.width(if (compact) 60.dp else 72.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!compact) FilledTonalButton(onLetters, Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) { Text(if (letters) "A–Z" else "1–9") }
            InputMode.entries.forEach { item -> val active = item == mode
                Surface(Modifier.fillMaxWidth().height(if (compact) 48.dp else 52.dp).semantics { selected = active }.clickable { onMode(item) }, shape = RoundedCornerShape(10.dp), color = if (active) Moss else Color(0xFFF0F1EA)) {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        if (item == InputMode.Colour) Canvas(Modifier.size(24.dp, 18.dp)) {
                            listOf(CellColour.Red, CellColour.Yellow, CellColour.Blue).forEachIndexed { index, colour ->
                                drawRect(colour.swatch, Offset(index * size.width / 3, 2.dp.toPx()), Size(size.width / 3, size.height - 4.dp.toPx()))
                            }
                        } else Text(item.mark, color = if (active) Color.White else Ink, fontSize = 17.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
                        Text(item.label, color = if (active) Color.White else Color.Gray, fontSize = 10.sp, lineHeight = 12.sp)
                    }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onRules, Modifier.weight(1f)) { AppIcon(Glyph.Rules); Spacer(Modifier.width(6.dp)); Text("Rules") }
        if (!compact) TextButton(onCheck, Modifier.weight(1f), enabled = canCheck) { AppIcon(Glyph.Check); Spacer(Modifier.width(6.dp)); Text("Check") }
        if (!compact) IconButton(onRedo, Modifier.semantics { contentDescription = "Redo" }, enabled = canRedo) { AppIcon(Glyph.Redo) }
        if (compact) TextButton(onChecking, Modifier.weight(1f)) { AppIcon(Glyph.Settings); Spacer(Modifier.width(6.dp)); Text("Settings") }
        else IconButton(onChecking, Modifier.semantics { contentDescription = "Settings" }) { AppIcon(Glyph.Settings) }
    }
}

@Composable
private fun LetterReplacementDialog(letter: Int, current: Int?, onSave: (Int?) -> Unit, onDismiss: () -> Unit) {
    var text by remember(letter) { mutableStateOf("") }
    val replacement = text.singleOrNull()?.cellSymbolOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Replace ${letter.symbolText()}") },
        text = {
            val focus = remember { FocusRequester() }
            val keyboard = LocalSoftwareKeyboardController.current
            LaunchedEffect(focus) {
                focus.requestFocus()
                keyboard?.show()
            }
            OutlinedTextField(
                value = text,
                onValueChange = { input ->
                    text = input.filter { it in '1'..'9' || it.letterSymbolOrNull() != null }.takeLast(1).uppercase()
                },
                modifier = Modifier.focusRequester(focus),
                label = { Text("Replacement (1–9 or A–Z)") },
                placeholder = { Text((current ?: letter).symbolText()) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { replacement?.let(onSave) }),
            )
        },
        confirmButton = { TextButton({ replacement?.let(onSave) }, enabled = replacement != null) { Text("Save") } },
        dismissButton = {
            Row {
                if (current != null) TextButton({ onSave(null) }) { Text("Reset") }
                TextButton(onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun KeypadTool(
    letters: Boolean,
    keyboardEnabled: Boolean,
    onKeyboard: () -> Unit,
    colourMode: Boolean,
    penActive: Boolean,
    onPen: () -> Unit,
    onZero: () -> Unit,
    modifier: Modifier,
    shape: RoundedCornerShape,
) {
    if (colourMode) {
        FilledTonalIconToggleButton(
            checked = penActive,
            onCheckedChange = { onPen() },
            modifier = modifier.semantics { contentDescription = "Pen tool" },
            shape = shape,
        ) { AppIcon(Glyph.Pen) }
    } else if (letters) {
        FilledTonalIconToggleButton(
            checked = keyboardEnabled,
            onCheckedChange = { onKeyboard() },
            modifier = modifier.semantics { contentDescription = "Letter keyboard" },
            shape = shape,
        ) { AppIcon(Glyph.Keyboard) }
    } else {
        FilledTonalButton(onZero, modifier, shape = shape, contentPadding = PaddingValues(0.dp)) {
            Text("0", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun CompactAction(label: String, glyph: Glyph, onClick: () -> Unit, enabled: Boolean = true) {
    FilledTonalIconButton(onClick, Modifier.size(48.dp).semantics { contentDescription = label }, enabled = enabled, shape = RoundedCornerShape(12.dp)) {
        AppIcon(glyph)
    }
}

@Composable
private fun AutomaticColourDialog(colour: CellColour, rule: AutomaticColourRule, onRule: (AutomaticColourRule) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(5.dp)).background(colour.swatch))
            Text("${colour.label} colouring")
        } },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CheckOption("Automatic colouring", "Update matching cells instantly in this game.", rule.enabled) { onRule(rule.copy(enabled = it)) }
            Text("Choose matching numbers", fontWeight = FontWeight.SemiBold)
            (1..9).chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { number ->
                        FilterChip(selected = number in rule.numbers, onClick = {
                            onRule(rule.copy(numbers = if (number in rule.numbers) rule.numbers - number else rule.numbers + number))
                        }, label = { Text(number.toString()) }, modifier = Modifier.weight(1f))
                    }
                }
            }
            Text("Matches an entered digit or centre marks made up entirely of these numbers. Already coloured cells are skipped. If several colours match, the first in the palette applies.", color = Color.Gray, fontSize = 12.sp)
        } },
        confirmButton = { Button(onDismiss) { Text("Done") } },
    )
}

@Composable
private fun CheckingDialog(
    checkRules: Boolean, onCheckRules: (Boolean) -> Unit,
    automaticRules: Boolean, onAutomaticRules: (Boolean) -> Unit,
    automaticRulePencilmarks: Boolean, onAutomaticRulePencilmarks: (Boolean) -> Unit,
    includeSpecialRules: Boolean, onIncludeSpecialRules: (Boolean) -> Unit,
    checkSolution: Boolean, onCheckSolution: (Boolean) -> Unit,
    automaticSolution: Boolean, onAutomaticSolution: (Boolean) -> Unit,
    automaticSolutionPencilmarks: Boolean, onAutomaticSolutionPencilmarks: (Boolean) -> Unit,
    clearPencilmarksOnDrag: Boolean, onClearPencilmarksOnDrag: (Boolean) -> Unit,
    promoteSingleCentreDigit: Boolean, onPromoteSingleCentreDigit: (Boolean) -> Unit,
    centreDigitsRemoveCornerDigits: Boolean, onCentreDigitsRemoveCornerDigits: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { Button(onDismiss) { Text("Done") } },
        title = { Text("Settings") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CheckOption("Clear pencil marks by dragging", "Drag from a digit, a naked group, or a variant clue to remove candidates from cells you add to the selection.", clearPencilmarksOnDrag, onClearPencilmarksOnDrag)
            CheckOption("Promote single centre digits", "Turn a single centre digit into a placed digit when you deselect its cell.", promoteSingleCentreDigit, onPromoteSingleCentreDigit)
            CheckOption("Centre digits remove corner digits", "Remove excluded corner digits and redundant pair or triplet reminders when you deselect cells.", centreDigitsRemoveCornerDigits, onCentreDigitsRemoveCornerDigits)
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            CheckOption("Check Sudoku rules", "Rows, columns, boxes, and impossible pencil marks.", checkRules, onCheckRules)
            IndentedCheckOption("Include special rules", includeSpecialRules, onIncludeSpecialRules, checkRules)
            IndentedCheckOption("Automatically check entered digits", automaticRules, onAutomaticRules, checkRules)
            IndentedCheckOption("Automatically check pencilmarks", automaticRulePencilmarks, onAutomaticRulePencilmarks, checkRules)
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            CheckOption("Check against solution", "Wrong digits and pencil marks that exclude the solution.", checkSolution, onCheckSolution)
            IndentedCheckOption("Automatically check entered digits", automaticSolution, onAutomaticSolution, checkSolution)
            IndentedCheckOption("Automatically check pencilmarks", automaticSolutionPencilmarks, onAutomaticSolutionPencilmarks, checkSolution)
            Text("Solution checks wait until you leave a cell. Rule checks can run while you type. Checks that are not automatic run when you press Check.", color = Color.Gray, fontSize = 12.sp, lineHeight = 17.sp)
        } },
        shape = RoundedCornerShape(22.dp),
    )
}

@Composable
private fun CheckOption(label: String, description: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChecked, modifier = Modifier.semantics { contentDescription = label })
        Column(Modifier.weight(1f)) { Text(label, fontWeight = FontWeight.SemiBold); Text(description, color = Color.Gray, fontSize = 12.sp) }
    }
}

@Composable
private fun IndentedCheckOption(label: String, checked: Boolean, onChecked: (Boolean) -> Unit, enabled: Boolean) {
    Row(Modifier.padding(start = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChecked, enabled = enabled)
        Text(label, color = if (enabled) Ink else Color.Gray)
    }
}

@Composable
private fun RulesDialog(puzzle: Puzzle, starting: Boolean, paused: Boolean = false, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = { if (!starting) onDismiss() },
        confirmButton = { Button(onDismiss) { Text(if (starting) "Okay, start puzzle" else if (paused) "Resume puzzle" else "Okay") } },
        containerColor = Color.White,
        title = { Column { Text(puzzle.title, maxLines = 2, overflow = TextOverflow.Ellipsis); Text("by ${puzzle.author}", style = MaterialTheme.typography.bodyMedium, color = Moss) } },
        text = { Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
            Text("RULES", color = Moss, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            RulesText(puzzle.rules)
            if (puzzle.solution == null) Text("Note: This puzzle does not have solution checking.", Modifier.padding(top = 8.dp))
            if (puzzle.videoUrl != null || puzzle.sourceUrl != null) HorizontalDivider(Modifier.padding(vertical = 8.dp))
            puzzle.videoUrl?.let { url -> TextButton({ uriHandler.openUri(url) }) { Text(puzzle.videoTitle?.let { "Featured in video: \"$it\"" } ?: "Watch source video") } }
            (puzzle.originalSourceUrl ?: puzzle.sourceUrl)?.let { url -> TextButton({ uriHandler.openUri(url) }) { Text("Open original SudokuPad") } }
            if (paused) Text("Game paused. Your timer resumes when you close the rules.", color = Color.Gray, fontSize = 12.sp)
            if (starting) Text("Your timer starts when you tap Okay.", color = Color.Gray, fontSize = 12.sp)
        } }, shape = RoundedCornerShape(22.dp),
    )
}
