package de.ninefold

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage

private val boardImageTypes = setOf("image/svg+xml", "image/png", "image/jpeg", "image/gif", "image/webp")

internal fun isEmbeddedBoardImage(dataUri: String): Boolean {
    val type = dataUri.substringBefore(";base64,", missingDelimiterValue = "").removePrefix("data:")
    return dataUri.startsWith("data:") && type in boardImageTypes && dataUri.last() != ','
}

@Composable
internal fun BoardImage(image: PuzzleBoardImage, modifier: Modifier) {
    // Shared puzzles can also supply this field. Only pass embedded image data to Coil.
    val dataUri = remember(image.dataUri) { image.dataUri.takeIf(::isEmbeddedBoardImage) } ?: return
    AsyncImage(
        model = dataUri,
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.FillBounds,
        alpha = image.opacity.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: .2f,
    )
}
