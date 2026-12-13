@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package de.ninefold

import kotlin.js.JsBoolean
import kotlin.js.JsString
import kotlin.js.Promise
import kotlin.js.toBoolean
import kotlinx.coroutines.await

@JsFun("() => window.ninefoldIndexCache.read()")
private external fun readCachedIndex(): Promise<JsString?>

@JsFun("(payload) => window.ninefoldIndexCache.write(payload)")
private external fun writeCachedIndex(payload: String): Promise<JsBoolean>

internal actual suspend fun readBrowserIndex() = readCachedIndex().await()?.toString()
internal actual suspend fun writeBrowserIndex(payload: String) {
    check(writeCachedIndex(payload).await().toBoolean()) { "Could not verify the saved catalog." }
}

@JsFun("() => window.ninefoldIndexCache.readLegacy()")
internal actual external fun readLegacyBrowserIndex(): String?

@JsFun("() => window.ninefoldIndexCache.removeLegacy()")
internal actual external fun removeLegacyBrowserIndex()

@JsFun("() => window.location.href")
internal actual external fun browserPageUrl(): String

@JsFun("(uri) => window.ninefoldOpenExternalLink(uri)")
internal actual external fun openBrowserExternalLink(uri: String)
