package io.github.saifullah.nurani.kdor

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import androidx.annotation.RequiresApi
import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.file.DownloadStorage
import io.github.saifullah.nurani.kdor.core.file.FileTarget
import io.github.saifullah.nurani.kdor.core.file.PublishedFile
import io.github.saifullah.nurani.kdor.core.file.ReadableFile
import io.github.saifullah.nurani.kdor.core.file.WritableFile
import io.github.saifullah.nurani.kdor.internal.DocumentPlace
import io.github.saifullah.nurani.kdor.internal.FilePlace
import io.github.saifullah.nurani.kdor.internal.MediaStorePlace
import io.github.saifullah.nurani.kdor.internal.Place
import io.github.saifullah.nurani.kdor.internal.PublicFolderPlace
import io.github.saifullah.nurani.kdor.internal.folderNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

// An address is a path or a content:// address.
public actual open class SystemDownloadStorage actual constructor() : DownloadStorage {

    protected open val context: Context get() = KdorInitializer.context

    /** The folder for [Destination.AppFolder]. This one is not part of backups, because Android only saves 25 MB of an app. */
    protected open fun appFolder(): File = File(context.noBackupFilesDir, "downloads")

    /** The folder for [Destination.PublicDownloads] before Android 10. Newer versions do not let apps choose it. */
    protected open fun publicFolder(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    private fun placeFor(destination: Destination): Place = when (destination) {
        is Destination.AppFolder -> FilePlace(appFolder().child(destination.subfolder))
        is Destination.PublicDownloads -> when {
            Build.VERSION.SDK_INT >= 29 -> MediaStorePlace(context, destination.subfolder)
            else -> PublicFolderPlace(context, publicFolder().child(destination.subfolder))
        }

        is Destination.Folder -> when {
            destination.path.isContent -> DocumentPlace(context, Uri.parse(destination.path), FilePlace(File(appFolder(), ".parts")))
            else -> FilePlace(File(destination.path))
        }
    }

    actual override suspend fun create(id: String, target: FileTarget): String = io { placeFor(target.destination).create(id, target) }

    actual override suspend fun publish(address: String, target: FileTarget): PublishedFile =
        io { placeFor(target.destination).publish(address, target) }

    @SuppressLint("UsableSpace") // Lint does not see that this takes caches into account.
    actual override suspend fun freeBytes(target: FileTarget): Long? = io {
        val disk = placeFor(target.destination).disk ?: return@io null
        val size = target.sizeBytes
        if (Build.VERSION.SDK_INT >= 26 && size != null && size > disk.usableSpace) makeRoom(disk, size)
        disk.usableSpace.takeIf { it > 0 }
    }

    /** Space that is full of old caches does not count as free. Android deletes them when an app needs more. */
    @RequiresApi(26)
    private fun makeRoom(disk: File, bytes: Long) {
        val manager = context.getSystemService(StorageManager::class.java)
        try {
            manager.allocateBytes(manager.getUuidForPath(disk), bytes)
        } catch (_: IOException) {
            // Even without the caches it is not enough.
        }
    }

    actual override suspend fun open(address: String): WritableFile = io {
        if (address.isContent) {
            val descriptor = context.contentResolver.openFileDescriptor(Uri.parse(address), "rw") ?: throw FileNotFoundException(address)
            ChannelFile(ParcelFileDescriptor.AutoCloseOutputStream(descriptor).channel)
        } else {
            ChannelFile(RandomAccessFile(address, "rw").channel)
        }
    }

    actual override suspend fun openForReading(address: String): ReadableFile = io { StreamFile(inputStream(address)) }

    actual override suspend fun importFile(address: String, path: String): Unit = io {
        val source = File(path)
        if (address.isContent || !source.renameTo(File(address))) {
            open(address).use { target ->
                source.inputStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    var position = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        target.write(position, buffer, 0, count)
                        position += count
                    }
                }
                target.sync()
            }
            source.delete()
        }
    }

    actual override suspend fun delete(address: String): Unit = io {
        if (address.isContent) DocumentPlace.delete(context, Uri.parse(address)) else File(address).delete()
    }

    actual override suspend fun exists(address: String): Boolean = io {
        try {
            inputStream(address).close()
            true
        } catch (_: FileNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            // This is how Android says that a file in a picked folder does not exist any more.
            false
        }
    }

    actual override fun locate(address: String): String = address

    private fun inputStream(address: String): InputStream = when {
        address.isContent -> context.contentResolver.openInputStream(Uri.parse(address)) ?: throw FileNotFoundException(address)
        else -> FileInputStream(address)
    }

    private suspend fun <T> io(action: suspend () -> T): T = withContext(Dispatchers.IO) { action() }

    private val String.isContent get() = startsWith(ContentResolver.SCHEME_CONTENT + "://")

    private fun File.child(subfolder: String) = folderNames(subfolder).fold(this) { folder, name -> File(folder, name) }
}

/** Writes at any position, also from several threads at the same time. */
private class ChannelFile(private val channel: FileChannel) : WritableFile {

    override fun write(position: Long, buffer: ByteArray, offset: Int, length: Int) {
        val bytes = ByteBuffer.wrap(buffer, offset, length)
        while (bytes.hasRemaining()) channel.write(bytes, position + bytes.position() - offset)
    }

    override fun sync() = channel.force(false)

    override fun close() = channel.close()
}

private class StreamFile(private val stream: InputStream) : ReadableFile {
    override fun read(buffer: ByteArray): Int = stream.read(buffer)

    override fun close() = stream.close()
}
