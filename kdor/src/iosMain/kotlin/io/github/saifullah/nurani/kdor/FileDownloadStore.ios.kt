@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.store.TextDownloadStore
import io.github.saifullah.nurani.kdor.internal.Files
import io.github.saifullah.nurani.kdor.internal.fileKey
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

public actual open class FileDownloadStore actual constructor(private val name: String) : TextDownloadStore() {

    /** Where the files are. Override this to keep them somewhere else. */
    protected open val folder: String by lazy { "${Files.applicationSupport}/kdor/${fileKey(name)}" }

    actual override suspend fun readAll(): List<String> =
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(folder, null).orEmpty()
            .mapNotNull { it as? String }
            .filter { it.endsWith(EXTENSION) }
            .mapNotNull { NSString.stringWithContentsOfFile("$folder/$it", NSUTF8StringEncoding, null) }

    actual override suspend fun write(id: String, text: String) {
        if (!Files.exists(folder)) {
            Files.createFolder(folder)
            Files.excludeFromBackup(folder)
        }
        // The old file stays complete until the new one is.
        val isWritten = NSString.create(string = text).writeToFile(path(id), atomically = true, NSUTF8StringEncoding, null)
        if (!isWritten) throw KdorException(DownloadErrorCode.Storage, "${path(id)} cannot be written")
    }

    actual override suspend fun remove(id: String) {
        Files.delete(path(id))
    }

    private fun path(id: String) = "$folder/${fileKey(id)}$EXTENSION"

    private companion object {
        const val EXTENSION = ".json"
    }
}
