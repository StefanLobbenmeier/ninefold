package de.ninefold

internal expect suspend fun readBrowserIndex(): String?
internal expect suspend fun writeBrowserIndex(payload: String)
internal expect fun readLegacyBrowserIndex(): String?
internal expect fun removeLegacyBrowserIndex()

internal object BrowserIndexCache : SudokuIndexCache {
    override suspend fun read() = readBrowserIndex()
    override suspend fun write(payload: String) = writeBrowserIndex(payload)
    override fun readLegacy() = readLegacyBrowserIndex()
    override fun removeLegacy() = removeLegacyBrowserIndex()
}
