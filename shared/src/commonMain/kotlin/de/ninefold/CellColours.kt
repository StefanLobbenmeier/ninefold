package de.ninefold

import androidx.compose.ui.graphics.Color

/** The nine swatches from SudokuPad's default Colour tool (https://sudokupad.app). */
internal enum class CellColour(val label: String, val swatch: Color, val penSwatch: Color) {
    LightGrey("Light grey", Color(0xFFE6E6E6), Color(0xFFD6D6D6)),
    Grey("Grey", Color(0xFFB0B0B0), Color(0xFF7C7C7C)),
    DarkGrey("Dark grey", Color(0xFF505050), Color(0xFF202020)),
    Green("Green", Color(0xFFD1EFA5), Color(0xFF1F8020)),
    Purple("Purple", Color(0xFFF1B0F6), Color(0xFFC854D3)),
    Orange("Orange", Color(0xFFF3B48F), Color(0xFFCC7919)),
    Red("Red", Color(0xFFF39390), Color(0xFFD32F2D)),
    Yellow("Yellow", Color(0xFFFAE799), Color(0xFFAF9615)),
    Blue("Blue", Color(0xFF8AC1F9), Color(0xFF2578CA));

    val number: Int get() = ordinal + 1
    companion object {
        fun fromNumber(number: Int): CellColour? = entries.getOrNull(number - 1)
    }
}

@kotlinx.serialization.Serializable
internal data class AutomaticColourRule(val enabled: Boolean = false, val numbers: Set<Int> = emptySet())

internal val DefaultAutomaticColours = mapOf(
    CellColour.Green.number to AutomaticColourRule(numbers = setOf(1, 2, 3)),
    CellColour.Yellow.number to AutomaticColourRule(numbers = setOf(4, 5, 6)),
    CellColour.Red.number to AutomaticColourRule(numbers = setOf(7, 8, 9)),
    CellColour.Blue.number to AutomaticColourRule(numbers = setOf(2, 4, 6, 8)),
    CellColour.Orange.number to AutomaticColourRule(numbers = setOf(1, 3, 5, 7, 9)),
)

/** Infer first-open defaults only; saved settings, including disabled rules, always win. */
internal fun Puzzle.initialAutomaticColours(saved: SavedGame?): Map<Int, AutomaticColourRule> {
    saved?.let { return it.automaticColours }
    val text = rules.joinToString("\n")
    fun mentions(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(text)
    val parity = mentions("\\b(?:odd|odds|even|evens|parity)\\b")
    val xv = mentions("\\bXV\\b")
    val v = xv || mentions("\\bV\\b")
    val x = xv || mentions("\\bX\\b")
    val whispers = mentions("\\bgerman[\\s-]+whispers?\\b") ||
        lines.any { it.rule == LineRule.GermanWhisper }
    val entropic = mentions("\\bentropic\\b")
    val enabled = buildSet {
        if (parity) addAll(listOf(CellColour.Blue, CellColour.Orange))
        if (v || x || whispers || entropic) add(CellColour.Green)
        if (x || whispers || entropic) add(CellColour.Red)
        if (whispers || entropic) add(CellColour.Yellow)
    }.map { it.number }.toSet()
    // Sum-5 clues use 1–4; sum-10 clues and German whispers separate around 5.
    // Prefer these bounds when a puzzle also mentions entropic lines.
    val numbers = if (v || x || whispers) mapOf(
        CellColour.Green.number to (1..4).toSet(),
        CellColour.Yellow.number to setOf(5),
        CellColour.Red.number to (6..9).toSet(),
    ) else emptyMap()
    return DefaultAutomaticColours.mapValues { (colour, rule) ->
        rule.copy(enabled = colour in enabled, numbers = numbers[colour] ?: rule.numbers)
    }
}

/** Display colours are derived from live content; only manual colours belong to cell state. */
internal fun CellState.displayColours(rules: Map<Int, AutomaticColourRule>): Set<Int> {
    val numbers = value?.let { setOf(it) } ?: centreNotes
    return colours + CellColour.entries.filter { colour ->
        val rule = rules[colour.number]
        rule?.enabled == true && numbers.isNotEmpty() && numbers.all { it in rule.numbers }
    }.map { it.number }
}
