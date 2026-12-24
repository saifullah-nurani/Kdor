package io.github.saifullah.nurani.kdor.internal

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.FileConflict
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.file.FileTarget
import io.github.saifullah.nurani.kdor.core.file.MimeTypes
import io.github.saifullah.nurani.kdor.core.file.PublishedFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Android looks for a free name first and takes it afterwards. Without this lock, two downloads that finish at the same time
 * could get the same name, and one of the files would be lost.
 */
private val names = Any()

/** A kind of folder. The functions have the same meaning as in DownloadStorage. */
internal interface Place {
    fun create(id: String, target: FileTarget): String
    fun publish(address: String, target: FileTarget): PublishedFile

    /** Somewhere on the same disk, or null when it is not known where the files go. */
    val disk: File?
}

/** A normal folder. The incomplete file is in the same one, so giving it its name takes no time. */
internal open class FilePlace(private val folder: File) : Place {

    override fun create(id: String, target: FileTarget): String {
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw storageError("The folder $folder cannot be created")
        if (target.conflict == FileConflict.Fail && File(folder, target.fileName).exists()) throw fileExists(target.fileName)
        val file = File(folder, partialFileName(id))
        file.delete()
        if (!file.createNewFile()) throw storageError("The file $file cannot be created")
        return file.path
    }

    override fun publish(address: String, target: FileTarget): PublishedFile {
        val partial = File(address)
        // The folder may have another path than at the beginning of the download.
        val folder = partial.parentFile ?: folder
        // createNewFile() is only true for one, also when two downloads with the same name finish at the same time.
        val file = when (target.conflict) {
            FileConflict.Overwrite -> File(folder, target.fileName)
            FileConflict.Fail -> File(folder, target.fileName).takeIf { it.createNewFile() } ?: throw fileExists(target.fileName)
            FileConflict.Rename -> numberedNames(target.fileName).map { File(folder, it) }.first { it.createNewFile() }
        }
        if (!partial.renameTo(file)) {
            if (target.conflict != FileConflict.Overwrite) file.delete()
            throw storageError("$partial cannot get the name ${file.name}")
        }
        return PublishedFile(file.path, file.name)
    }

    override val disk: File? get() = generateSequence(folder) { it.parentFile }.firstOrNull { it.exists() }
}

/** The folder "Download" before Android 10. */
internal class PublicFolderPlace(private val context: Context, folder: File) : FilePlace(folder) {

    override fun create(id: String, target: FileTarget): String {
        if (context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            throw storageError("Before Android 10, the public folder needs the permission WRITE_EXTERNAL_STORAGE")
        }
        return super.create(id, target)
    }

    override fun publish(address: String, target: FileTarget): PublishedFile = super.publish(address, target).also {
        // Without this, the file only appears in galleries and on computers after a restart of the device.
        // Many servers send a photo without saying that it is one, but its name does.
        val type = typeThatKeepsTheName(it.fileName).takeIf { type -> type != MimeTypes.UNKNOWN } ?: target.mimeType
        MediaScannerConnection.scanFile(context, arrayOf(it.address), arrayOf(type), null)
    }
}

/**
 * The folder "Download" since Android 10. Other apps do not see the file until it is complete.
 *
 * The file gets its real name at the end. Android writes down a name at once, but creates the file only when somebody opens
 * it. Until then, two downloads with the same name would get the same file.
 */
@RequiresApi(29)
internal class MediaStorePlace(private val context: Context, subfolder: String) : Place {
    private val resolver = context.contentResolver
    private val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val path = (listOf(Environment.DIRECTORY_DOWNLOADS) + folderNames(subfolder)).joinToString("/", postfix = "/")

    override fun create(id: String, target: FileTarget): String {
        if (target.conflict == FileConflict.Fail) refuseExisting(visibleName(target))
        // The ending is the real one, because Android 10 decides now whether galleries and music players show the file.
        val type = typeThatKeepsTheName(target.fileName)
        val ending = if (type == MimeTypes.UNKNOWN) "" else "." + target.fileName.substringAfterLast('.')
        val values = ContentValues()
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, partialFileName(id).removePrefix(".") + ending)
        values.put(MediaStore.MediaColumns.MIME_TYPE, type)
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, path)
        values.put(MediaStore.MediaColumns.IS_PENDING, 1)
        return synchronized(names) {
            val uri = resolver.insert(collection, values) ?: throw storageError("Android did not create a file in $path")
            try {
                resolver.openFileDescriptor(uri, "rw")?.close()
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            uri.toString()
        }
    }

    override fun publish(address: String, target: FileTarget): PublishedFile = synchronized(names) {
        val uri = Uri.parse(address)
        val files = ownFiles()
        // The app may have ended right after it did this for the first time.
        files.entries.firstOrNull { ContentUris.parseId(it.value) == ContentUris.parseId(uri) }?.let { return PublishedFile(address, it.key) }

        var name = visibleName(target)
        when (target.conflict) {
            // Android adds a number to the name when it is taken. After 32 files it gives up, so we skip those that we know.
            FileConflict.Rename -> name = numberedNames(name).first { it !in files }
            FileConflict.Overwrite -> files[name]?.let { resolver.delete(it, null, null) }
            FileConflict.Fail -> refuseExisting(name)
        }
        val values = ContentValues()
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        values.put(MediaStore.MediaColumns.MIME_TYPE, typeThatKeepsTheName(name))
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)

        val fileName = nameOf(uri) ?: throw storageError("Somebody has deleted ${target.fileName} during the download")
        if (fileName != name && target.conflict == FileConflict.Fail) {
            // The other file belongs to another app, so we could not see it before.
            resolver.delete(uri, null, null)
            throw fileExists(name)
        }
        PublishedFile(address, fileName)
    }

    override val disk: File get() = Environment.getExternalStorageDirectory()

    /** Android does not allow hidden files here. */
    private fun visibleName(target: FileTarget) = if (target.fileName.startsWith(".")) "_${target.fileName}" else target.fileName

    private fun refuseExisting(fileName: String) {
        val file = ownFiles()[fileName] ?: return
        try {
            resolver.openFileDescriptor(file, "r")?.close()
        } catch (_: FileNotFoundException) {
            // Somebody has deleted it, but Android has not noticed that yet.
            resolver.delete(file, null, null)
            return
        }
        throw fileExists(fileName)
    }

    /**
     * The complete files of this app in this folder. An app does not see the others. With the permission to read media it
     * sees some of them, but it must not replace them.
     */
    private fun ownFiles(): Map<String, Uri> {
        // "Photo.jpg" and "photo.jpg" are the same file here.
        val files = sortedMapOf<String, Uri>(String.CASE_INSENSITIVE_ORDER)
        val columns = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.IS_PENDING,
        )
        resolver.query(collection, columns, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(path), null)?.use {
            while (it.moveToNext()) {
                val isComplete = it.getInt(3) == 0
                if (isComplete && it.getString(2) == context.packageName) files[it.getString(1)] = ContentUris.withAppendedId(collection, it.getLong(0))
            }
        }
        return files
    }

    private fun nameOf(uri: Uri): String? {
        if (Build.VERSION.SDK_INT > 29) return resolver.displayName(uri)
        // Android 10 may give the file a number without writing it down. Then only the path is right.
        @Suppress("DEPRECATION")
        val file = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        val writtenDown = resolver.displayName(uri)
        val name = file?.let { File(it).name } ?: return writtenDown
        if (name != writtenDown) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }, null, null)
        }
        return name
    }
}

/** A folder that the user has picked. It can be on a memory card, on a USB stick or in a cloud. */
internal class DocumentPlace(private val context: Context, private val tree: Uri, private val parts: FilePlace) : Place {
    private val resolver = context.contentResolver
    private val folderId = DocumentsContract.getTreeDocumentId(tree)
    private val folder = document(folderId)

    override fun create(id: String, target: FileTarget): String {
        if (target.conflict == FileConflict.Fail && target.fileName in files()) throw fileExists(target.fileName)
        val file = createDocument(partialFileName(id).removePrefix("."))
        if (canBeRenamed(file) && canWriteAnywhere(file)) return file.toString()
        // A cloud only takes whole files, from the beginning to the end. So the parts have to be somewhere else first.
        delete(context, file)
        return parts.create(id, target)
    }

    override fun publish(address: String, target: FileTarget): PublishedFile {
        val isInFolder = address.startsWith(ContentResolver.SCHEME_CONTENT)
        fun take(name: String) = if (isInFolder) renameDocument(Uri.parse(address), name) else createDocument(name)
        val file = synchronized(names) {
            val existing = if (target.conflict == FileConflict.Rename) null else files()[target.fileName]
            if (existing != null && target.conflict == FileConflict.Fail) throw fileExists(target.fileName)
            if (existing != null) delete(context, document(existing))
            try {
                // The folder adds a number to the name when it is taken.
                take(target.fileName)
            } catch (e: FileNotFoundException) {
                // Those of Android give up after 32 files.
                val files = files()
                val freeName = numberedNames(target.fileName).first { it !in files }
                if (freeName == target.fileName) throw e
                take(freeName)
            }
        }
        // This can take long, so the other downloads do not wait for it.
        if (!isInFolder) move(File(address), file)
        return PublishedFile(file.toString(), resolver.displayName(file) ?: target.fileName)
    }

    private fun move(source: File, file: Uri) {
        try {
            val output = resolver.openOutputStream(file) ?: throw storageError("The folder does not accept the file")
            output.use { source.inputStream().use { input -> input.copyTo(it, 256 * 1024) } }
        } catch (e: Exception) {
            delete(context, file)
            throw e
        }
        source.delete()
    }

    override val disk: File? get() = null

    private fun createDocument(name: String): Uri = try {
        DocumentsContract.createDocument(resolver, folder, typeThatKeepsTheName(name), name)
    } catch (e: SecurityException) {
        throw KdorException(
            DownloadErrorCode.Storage,
            "No access to the folder. Call ContentResolver.takePersistableUriPermission() after the user has picked it", e,
        )
    } ?: throw FileNotFoundException("The folder did not create the file $name")

    /** The address is a new one, because in most folders it contains the name. */
    private fun renameDocument(file: Uri, name: String): Uri = DocumentsContract.renameDocument(resolver, file, name)
        ?: throw FileNotFoundException("The folder did not give the file the name $name")

    /** The incomplete file has another name than the complete one. */
    private fun canBeRenamed(file: Uri): Boolean {
        val flags = resolver.query(file, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)
            ?.use { if (it.moveToFirst()) it.getInt(0) else null } ?: 0
        return flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0
    }

    private fun canWriteAnywhere(file: Uri): Boolean = try {
        resolver.openFileDescriptor(file, "rw")?.use { Os.lseek(it.fileDescriptor, 0, OsConstants.SEEK_CUR) } != null
    } catch (_: ErrnoException) {
        false
    } catch (_: IOException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    /** The ids of all files in the folder, by their names. */
    private fun files(): Map<String, String> = resolver.query(
        DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId),
        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID),
        null, null, null,
    )?.use { cursor ->
        buildMap { while (cursor.moveToNext()) cursor.getString(0)?.let { put(it, cursor.getString(1)) } }
    }.orEmpty()

    private fun document(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    companion object {
        /** Deletes a file in the media store or in a picked folder. Nothing happens when it does not exist any more. */
        fun delete(context: Context, file: Uri) {
            try {
                if (DocumentsContract.isDocumentUri(context, file)) {
                    DocumentsContract.deleteDocument(context.contentResolver, file)
                } else {
                    context.contentResolver.delete(file, null, null)
                }
            } catch (_: FileNotFoundException) {
            } catch (_: IllegalArgumentException) {
                // This is how some providers say that there is no such file.
            }
        }
    }
}

/**
 * Android adds an ending when name and type do not match: "notes.md" as "text/plain" becomes "notes.md.txt". So it gets the
 * type that it knows for the ending, no matter what the server says.
 */
private fun typeThatKeepsTheName(fileName: String): String {
    val extension = fileName.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: MimeTypes.UNKNOWN
}

private fun ContentResolver.displayName(uri: Uri): String? =
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

private fun storageError(message: String) = KdorException(DownloadErrorCode.Storage, message)
