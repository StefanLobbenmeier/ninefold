package de.ninefold

import kotlin.js.Promise
import kotlinx.coroutines.await

private fun readCachedIndex(): Promise<String?> = js("window.ninefoldIndexCache.read()")
private fun writeCachedIndex(payload: String): Promise<Boolean> = js("window.ninefoldIndexCache.write(payload)")

internal actual suspend fun readBrowserIndex() = readCachedIndex().await()
internal actual suspend fun writeBrowserIndex(payload: String) {
    check(writeCachedIndex(payload).await()) { "Could not verify the saved catalog." }
}

internal actual fun readLegacyBrowserIndex(): String? = js("window.ninefoldIndexCache.readLegacy()") as String?
internal actual fun removeLegacyBrowserIndex() { js("window.ninefoldIndexCache.removeLegacy()") }

internal actual fun browserPageUrl(): String = js("window.location.href") as String

internal actual fun openBrowserExternalLink(uri: String) {
    js("window.ninefoldOpenExternalLink(uri)")
}
