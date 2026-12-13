package de.ninefold

import kotlin.js.Promise
import kotlinx.coroutines.await

private fun resolveThumbnail(url: String, cacheOnly: Boolean): Promise<String?> =
    js("window.ninefoldThumbnailCache.resolve(url, cacheOnly)")

internal actual suspend fun resolveBrowserThumbnail(url: String, cacheOnly: Boolean): String? =
    resolveThumbnail(url, cacheOnly).await()
