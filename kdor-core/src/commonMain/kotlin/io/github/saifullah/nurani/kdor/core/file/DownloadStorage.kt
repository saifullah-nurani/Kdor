package io.github.saifullah.nurani.kdor.core.file

import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.FileConflict

/**
 * Where the bytes of downloads are kept. Implement it to write somewhere else, for example encrypted or into a database.
 * To change only a detail, inherit from the storage that Kdor uses by default.
 *
 * Kdor remembers a file by its *address*, a text that the storage makes up. Kdor saves it and passes it back, also after a
 * restart of the app. While a download runs, the file should not look complete to other apps.
 */
public interface DownloadStorage {

    /**
     * Creates an empty file.
     *
     * @param id Different for each download, also between several Kdors in an app. It can contain any characters. If there is
     * a file for it already, replace it.
     * @return the address of the file
     */
    public suspend fun create(id: String, target: FileTarget): String

    /** Opens a file to write into it. What it contains already stays. */
    public suspend fun open(address: String): WritableFile

    public suspend fun openForReading(address: String): ReadableFile

    /** Makes the file at [address] contain what the file at [path] contains. The file at [path] is not needed after that. */
    public suspend fun importFile(address: String, path: String)

    /** The download is complete: gives the file its real name. */
    public suspend fun publish(address: String, target: FileTarget): PublishedFile

    /** Deletes a file. Nothing happens when it does not exist. */
    public suspend fun delete(address: String)

    public suspend fun exists(address: String): Boolean

    /** How many bytes fit into the folder of [target], or null when that is unknown. */
    public suspend fun freeBytes(target: FileTarget): Long?

    /**
     * Turns an address into what an app uses to open the file: a path, or on Android a `content://` address. This is
     * [Download.file][io.github.saifullah.nurani.kdor.core.Download.file].
     */
    public fun locate(address: String): String = address
}

/**
 * Where a file goes when it is complete.
 *
 * @property sizeBytes How big the file will be, or null when the server does not say it.
 */
public data class FileTarget(
    public val destination: Destination,
    public val fileName: String,
    public val mimeType: String?,
    public val conflict: FileConflict,
    public val sizeBytes: Long? = null,
)

/**
 * A complete file.
 *
 * @property address The address that the file has now.
 * @property fileName The name that the file has got. With [FileConflict.Rename] it can be another one than planned.
 */
public data class PublishedFile(public val address: String, public val fileName: String)

/** A file that is being downloaded. */
public interface WritableFile : AutoCloseable {
    /**
     * Writes [length] bytes of [buffer], beginning at [offset], to [position] in the file. The position can be behind the
     * end of the file. Several connections write at the same time, so all functions have to work from several threads.
     */
    public fun write(position: Long, buffer: ByteArray, offset: Int, length: Int)

    /** Makes sure that what was written so far is still there when the device suddenly turns off. */
    public fun sync()
}

/** A file that is read from its beginning to its end. */
public interface ReadableFile : AutoCloseable {
    /** Fills [buffer] with the next bytes. Returns how many there are, or -1 at the end of the file. */
    public fun read(buffer: ByteArray): Int
}
