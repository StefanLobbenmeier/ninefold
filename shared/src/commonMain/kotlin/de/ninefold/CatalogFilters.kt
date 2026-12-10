package de.ninefold

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal enum class CatalogProgress(val label: String) {
    All("Any progress"), Unsolved("Not solved"), Solved("Solved");

    fun matches(completed: Boolean): Boolean = when (this) {
        All -> true
        Unsolved -> !completed
        Solved -> completed
    }
}

internal enum class CatalogDifficulty(val label: String) {
    All("Any difficulty"), GenerallyApproachable("Generally approachable · GAS"), Easy("Easy · under 30 min"), Medium("Medium · 30–60 min"),
    Hard("Hard · 60+ min"), Unknown("Unknown · no video length");

    fun matches(entry: SudokuIndexEntry): Boolean {
        if (this == All) return true
        val isGas = entry.sourceId == "lucians-place"
        if (this == GenerallyApproachable) return isGas
        if (isGas) return false
        val seconds = entry.durationSeconds
        return when (this) {
            Easy -> seconds != null && seconds in 1 until 1800
            Medium -> seconds != null && seconds in 1800 until 3600
            Hard -> seconds != null && seconds >= 3600
            Unknown -> seconds == null || seconds <= 0
            All, GenerallyApproachable -> false
        }
    }
}

@Composable
internal fun CatalogFilters(
    count: Int, total: Int, progress: CatalogProgress, difficulty: CatalogDifficulty,
    onProgress: (CatalogProgress) -> Unit, onDifficulty: (CatalogDifficulty) -> Unit, onReset: () -> Unit,
    sort: CatalogSort, onSort: (CatalogSort) -> Unit,
    summary: String? = null,
    availableRules: Set<String> = emptySet(),
    selectedRules: Set<String> = emptySet(),
    onRule: (String) -> Unit = {},

) {
    var expanded by remember { mutableStateOf(false) }
    val active = (if (progress != CatalogProgress.All) 1 else 0) + (if (difficulty != CatalogDifficulty.All) 1 else 0) + selectedRules.size
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(if (active == 0) "$total puzzles" else "$count of $total puzzles",
                style = MaterialTheme.typography.bodySmall)
            summary?.let { Text(" · $it", style = MaterialTheme.typography.bodySmall) }
        }
        Box {
            TextButton({ expanded = true }) {
                AppIcon(Glyph.Settings)
                Spacer(Modifier.width(6.dp))
                Text(if (active == 0) "Filters" else "Filters · $active")
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.widthIn(max = 320.dp)) {
                if (active > 0) {
                    DropdownMenuItem(text = { Text("Clear filters") }, onClick = onReset)
                    HorizontalDivider()
                }
                Text("Progress", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium)
                CatalogProgress.entries.forEach { option ->
                    CatalogMenuOption(option.label, progress == option) { onProgress(option) }
                }
                HorizontalDivider()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Estimated difficulty", style = MaterialTheme.typography.labelMedium)
                    Text("GAS by source; other levels by video length, not your solve time.", style = MaterialTheme.typography.bodySmall)
                }
                CatalogDifficulty.entries.forEach { option ->
                    CatalogMenuOption(option.label, difficulty == option) { onDifficulty(option) }
                }
                val rules = CatalogRule.entries.filter {
                    it.ordinal <= CatalogRule.KillerCages.ordinal || it.name in availableRules || it.name in selectedRules
                }
                if (rules.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Rules · match all selected", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelMedium)
                    rules.forEach { rule ->
                        CatalogMenuOption(rule.label, rule.name in selectedRules) { onRule(rule.name) }
                    }
                }
            }
        }
        CatalogSortMenu(sort, onSort)
    }
}

@Composable
internal fun CatalogMenuOption(label: String, isSelected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) }, onClick = onClick,
        modifier = Modifier.semantics { selected = isSelected },
        trailingIcon = { if (isSelected) AppIcon(Glyph.Check) },
    )
}
