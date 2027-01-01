package de.ninefold

internal enum class CatalogRule(val label: String) {
    Fog("Fog"), XV("X / V"), GermanWhispers("German whispers"), DutchWhispers("Dutch whispers"),
    KillerCages("Killer cages"), Renban("Renban"), Thermometers("Thermometers"),
    RegionSumLines("Region sum lines"), Palindromes("Palindromes"), Arrows("Arrows"),
    Kropki("Kropki dots"), AntiKnight("Anti-knight"), AntiKing("Anti-king"), Diagonal("Diagonal"),
    Quadruples("Quadruples"), LittleKiller("Little killer"), Skyscrapers("Skyscrapers"),
}

internal fun Puzzle.catalogRules(): Set<CatalogRule> = buildSet {
    fun addIf(rule: CatalogRule, present: Boolean) { if (present) add(rule) }
    val ruleText = rules.joinToString(" ")
    fun mentions(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(ruleText)
    val lineRules = lines.map { it.rule }.toSet()
    val edgeMarks = overlays.filter { it.edgeMarkCells(this@catalogRules.size).size == 2 }
    addIf(CatalogRule.Fog, fogLights != null || fogLinks != null)
    addIf(CatalogRule.XV, edgeMarks.any { it.edgeSum() != null })
    addIf(CatalogRule.GermanWhispers, LineRule.GermanWhisper in lineRules || mentions("""\bgerman\s+whispers?\b"""))
    addIf(CatalogRule.DutchWhispers, LineRule.DutchWhisper in lineRules || mentions("""\bdutch\s+whispers?\b"""))
    addIf(CatalogRule.KillerCages, cages.any { it.total != null || it.ruleTotal != null || it.unique })
    addIf(CatalogRule.Renban, LineRule.Renban in lineRules || mentions("""\brenbans?\b"""))
    addIf(CatalogRule.Thermometers, lineRules.any { it.isThermometer } || mentions("""\bthermometers?\b"""))
    addIf(CatalogRule.RegionSumLines, LineRule.RegionSum in lineRules || mentions("""\bregion[- ]sum lines?\b"""))
    addIf(CatalogRule.Palindromes, LineRule.Palindrome in lineRules || mentions("""\bpalindromes?\b"""))
    addIf(CatalogRule.Arrows, arrows.any { it.bulbCells().isNotEmpty() && it.pathCells.isNotEmpty() })
    addIf(CatalogRule.Kropki, edgeMarks.any { it.isKropkiDot() })
    addIf(CatalogRule.AntiKnight, antiKnight)
    addIf(CatalogRule.AntiKing, antiKing)
    addIf(CatalogRule.Diagonal, LineRule.Diagonal in lineRules)
    addIf(CatalogRule.Quadruples, quadruples.isNotEmpty())
    addIf(CatalogRule.LittleKiller, outsideClues.any { it.type == OutsideClueType.DiagonalSum })
    addIf(CatalogRule.Skyscrapers, outsideClues.any { it.type == OutsideClueType.Skyscraper })
}
