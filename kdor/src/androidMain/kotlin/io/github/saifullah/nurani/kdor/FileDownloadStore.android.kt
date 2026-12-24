package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.store.TextDownloadStore
import io.github.saifullah.nurani.kdor.internal.fileKey
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

public actual open class FileDownloadStore actual constructor(private val name: String) : TextDownloadStore() {

    /** Where the files are. Override this to keep them somewhere else. */
    protected open val folder: File by lazy { File(KdorInitializer.context.noBackupFilesDir, "kdor/${fileKey(name)}") }

    actual override suspend fun readAll(): List<String> =
        folder.listFiles { file -> file.extension == EXTENSION }.orEmpty().map { it.readText() }

    actual override suspend fun write(id: String, text: String) {
        folder.mkdirs()
        val file = file(id)
        // The old file stays complete until the new one is, also when the device turns off in between.
        val new = File(folder, "${file.name}.new")
        FileOutputStream(new).use {
            it.write(text.encodeToByteArray())
            it.fd.sync()
        }
        if (!new.renameTo(file)) throw IOException("$file cannot be replaced")
    }

    actual override suspend fun remove(id: String) {
        file(id).delete()
    }

    private fun file(id: String) = File(folder, "${fileKey(id)}.$EXTENSION")

    private companion object {
        const val EXTENSION = "json"
    }
}
