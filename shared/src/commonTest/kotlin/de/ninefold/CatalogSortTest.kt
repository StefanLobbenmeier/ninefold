package de.ninefold

import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogSortTest {
    @Test fun sortsByPublicationDateOrVideoLength() {
        val short = entry("short", "2026-10-12", 900)
        val long = entry("long", "2026-10-10", 4000)
        val missing = entry("missing", "2026-10-14", null)
        val zero = entry("zero", "2026-10-13", 0)
        val olderShort = entry("older-short", "2026-10-11", 900)
        val entries = listOf(olderShort, missing, long, zero, short)

        assertEquals(listOf(missing, zero, short, olderShort, long), CatalogSort.Newest.apply(entries))
        assertEquals(listOf(long, olderShort, short, zero, missing), CatalogSort.Oldest.apply(entries))
        assertEquals(listOf(short, olderShort, long, missing, zero), CatalogSort.Easiest.apply(entries))
        assertEquals(listOf(long, short, olderShort, missing, zero), CatalogSort.Hardest.apply(entries))
    }

    private fun entry(id: String, date: String, duration: Int?) =
        SudokuIndexEntry(id, id, "Test", date, "https://sudokupad.app/$id", durationSeconds = duration)
}
