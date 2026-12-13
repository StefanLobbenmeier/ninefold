@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package de.ninefold

import kotlin.js.JsString
import kotlin.js.Promise
import kotlinx.coroutines.await

@JsFun("(url, cacheOnly) => window.ninefoldThumbnailCache.resolve(url, cacheOnly)")
private external fun resolveThumbnail(url: String, cacheOnly: Boolean): Promise<JsString?>

internal actual suspend fun resolveBrowserThumbnail(url: String, cacheOnly: Boolean): String? =
    resolveThumbnail(url, cacheOnly).await()?.toString()
