package de.ninefold

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*

internal enum class CatalogSort(val label: String) {
    Newest("Newest published"),
    Oldest("Oldest published"),
    Easiest("Easiest first · shortest video"),
    Hardest("Hardest first · longest video");

    fun apply(entries: List<SudokuIndexEntry>): List<SudokuIndexEntry> {
        return when (this) {
            Newest -> entries.sortedByDescending { it.publishedAt }
            Oldest -> entries.sortedBy { it.publishedAt }
            Easiest, Hardest -> entries.sortedWith(
                compareBy<SudokuIndexEntry> {
                    val seconds = it.durationSeconds?.takeIf { duration -> duration > 0 }?.toLong()
                    when {
                        seconds == null -> Long.MAX_VALUE
                        this == Hardest -> -seconds
                        else -> seconds
                    }
                }.thenByDescending { it.publishedAt },
            )
        }
    }
}

@Composable
internal fun CatalogSortMenu(sort: CatalogSort, onSort: (CatalogSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton({ expanded = true }) { Text("Sort") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            CatalogSort.entries.forEach { option ->
                CatalogMenuOption(option.label, sort == option) {
                    expanded = false
                    onSort(option)
                }
            }
        }
    }
}
