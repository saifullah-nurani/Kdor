package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.FileConflict
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.file.DownloadStorage
import io.github.saifullah.nurani.kdor.core.file.FileTarget
import io.github.saifullah.nurani.kdor.core.file.PublishedFile
import io.github.saifullah.nurani.kdor.core.file.ReadableFile
import io.github.saifullah.nurani.kdor.core.file.WritableFile
import io.github.saifullah.nurani.kdor.internal.Files
import io.github.saifullah.nurani.kdor.internal.HomePath
import io.github.saifullah.nurani.kdor.internal.fileExists
import io.github.saifullah.nurani.kdor.internal.folderNames
import io.github.saifullah.nurani.kdor.internal.ioDispatcher
import io.github.saifullah.nurani.kdor.internal.numberedNames
import io.github.saifullah.nurani.kdor.internal.partialFileName
import kotlinx.coroutines.withContext

// An address is a path. See HomePath for what is special about it.
public actual open class SystemDownloadStorage actual constructor() : DownloadStorage {

    /** The folder for [Destination.AppFolder]. This one is not part of backups. */
    protected open fun appFolder(): String = "${Files.applicationSupport}/downloads"

    /** The folder for [Destination.PublicDownloads]. The *Files* app shows it when the Info.plist of the app allows that. */
    protected open fun publicFolder(): String = Files.documents

    actual override suspend fun create(id: String, target: FileTarget): String = io {
        val folder = when (val destination = target.destination) {
            is Destination.AppFolder -> appFolder().child(destination.subfolder)
            is Destination.PublicDownloads -> publicFolder().child(destination.subfolder)
            is Destination.Folder -> HomePath.expand(destination.path).trimEnd('/')
        }
        if (target.conflict == FileConflict.Fail && Files.exists("$folder/${target.fileName}")) throw fileExists(target.fileName)
        Files.createFolder(folder)
        if (target.destination is Destination.AppFolder) Files.excludeFromBackup(appFolder())
        val path = "$folder/${partialFileName(id)}"
        Files.create(path, target.sizeBytes)
        HomePath.shorten(path)
    }

    actual override suspend fun open(address: String): WritableFile = io { Files.writer(locate(address)) }

    actual override suspend fun openForReading(address: String): ReadableFile = io { Files.reader(locate(address)) }

    actual override suspend fun importFile(address: String, path: String): Unit = io { Files.move(path, locate(address)) }

    actual override suspend fun publish(address: String, target: FileTarget): PublishedFile = io {
        val partial = locate(address)
        val folder = partial.substringBeforeLast('/')
        // createNew() is only true for one, also when two downloads with the same name finish at the same time.
        val fileName = when (target.conflict) {
            FileConflict.Overwrite -> target.fileName
            FileConflict.Fail -> target.fileName.takeIf { Files.createNew("$folder/$it") } ?: throw fileExists(target.fileName)
            FileConflict.Rename -> numberedNames(target.fileName).first { Files.createNew("$folder/$it") }
        }
        try {
            Files.move(partial, "$folder/$fileName")
        } catch (e: KdorException) {
            if (target.conflict != FileConflict.Overwrite) Files.delete("$folder/$fileName")
            throw e
        }
        PublishedFile(HomePath.shorten("$folder/$fileName"), fileName)
    }

    actual override suspend fun delete(address: String): Unit = io { Files.delete(locate(address)) }

    actual override suspend fun exists(address: String): Boolean = io { Files.exists(locate(address)) }

    /** Unknown, because Apple wants an explanation from each app that asks for it. [create] reserves the space instead. */
    actual override suspend fun freeBytes(target: FileTarget): Long? = null

    actual override fun locate(address: String): String = HomePath.expand(address)

    private suspend fun <T> io(action: suspend () -> T): T = withContext(ioDispatcher) { action() }

    private fun String.child(subfolder: String) = (listOf(this) + folderNames(subfolder)).joinToString("/")
}
