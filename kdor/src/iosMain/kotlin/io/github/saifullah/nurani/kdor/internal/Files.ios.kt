@file:OptIn(ExperimentalForeignApi::class)

package io.github.saifullah.nurani.kdor.internal

import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.file.ReadableFile
import io.github.saifullah.nurani.kdor.core.file.WritableFile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSSearchPathDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.posix.EDQUOT
import platform.posix.EEXIST
import platform.posix.ENOENT
import platform.posix.ENOSPC
import platform.posix.F_ALLOCATEALL
import platform.posix.F_BARRIERFSYNC
import platform.posix.F_OK
import platform.posix.F_PEOFPOSMODE
import platform.posix.F_PREALLOCATE
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_RDONLY
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.access
import platform.posix.close
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fstore_t
import platform.posix.fsync
import platform.posix.open
import platform.posix.pwrite
import platform.posix.read
import platform.posix.rename
import platform.posix.strerror
import platform.posix.unlink

// Apple wants every app to explain why it reads the free space or the dates of files. The functions here do neither, so an
// app with Kdor needs no privacy manifest for it.

internal object Files {
    private const val PERMISSIONS = 0x1A4 // 0644

    val applicationSupport: String get() = systemFolder(NSApplicationSupportDirectory)
    val documents: String get() = systemFolder(NSDocumentDirectory)

    private fun systemFolder(folder: NSSearchPathDirectory) =
        NSSearchPathForDirectoriesInDomains(folder, NSUserDomainMask, true).first() as String

    fun createFolder(path: String) {
        if (exists(path)) return
        val isCreated = NSFileManager.defaultManager.createDirectoryAtPath(path, true, null, null)
        if (!isCreated) throw KdorException(DownloadErrorCode.Storage, "The folder $path cannot be created")
    }

    /** Big files in a backup are a reason for Apple to reject an app. */
    fun excludeFromBackup(folder: String) {
        NSURL.fileURLWithPath(folder).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
    }

    fun exists(path: String): Boolean = access(path, F_OK) == 0

    /**
     * Creates an empty file and reserves the space for it. So a download that does not fit fails at the beginning, and not
     * after it has filled the device.
     */
    fun create(path: String, sizeBytes: Long?) {
        val file = open(path, O_WRONLY or O_CREAT or O_TRUNC, PERMISSIONS)
        if (file < 0) throw fileError("$path cannot be created")
        try {
            if (sizeBytes != null && sizeBytes > 0) reserve(file, sizeBytes)
        } catch (e: KdorException) {
            unlink(path)
            throw e
        } finally {
            close(file)
        }
    }

    private fun reserve(file: Int, sizeBytes: Long) = memScoped {
        val space = alloc<fstore_t> {
            fst_flags = F_ALLOCATEALL.convert()
            fst_posmode = F_PEOFPOSMODE
            fst_offset = 0
            fst_length = sizeBytes
            fst_bytesalloc = 0
        }
        // Other errors only mean that this file system cannot reserve anything.
        if (fcntl(file, F_PREALLOCATE, space.ptr) == -1 && errno == ENOSPC) {
            throw KdorException(DownloadErrorCode.NoSpace, "There is not enough space for $sizeBytes bytes")
        }
    }

    /** Creates an empty file, but only when there is none yet. */
    fun createNew(path: String): Boolean {
        val file = open(path, O_WRONLY or O_CREAT or O_EXCL, PERMISSIONS)
        if (file < 0 && errno == EEXIST) return false
        if (file < 0) throw fileError("$path cannot be created")
        close(file)
        return true
    }

    fun move(from: String, to: String) {
        if (rename(from, to) != 0) throw fileError("$from cannot be moved to $to")
    }

    fun delete(path: String) {
        if (unlink(path) != 0 && errno != ENOENT) throw fileError("$path cannot be deleted")
    }

    fun writer(path: String): WritableFile {
        val file = open(path, O_WRONLY)
        if (file < 0) throw fileError("$path cannot be opened")
        return Writer(file, path)
    }

    fun reader(path: String): ReadableFile {
        val file = open(path, O_RDONLY)
        if (file < 0) throw fileError("$path cannot be opened")
        return Reader(file, path)
    }

    private class Writer(private val file: Int, private val path: String) : WritableFile {
        override fun write(position: Long, buffer: ByteArray, offset: Int, length: Int) {
            if (length == 0) return
            buffer.usePinned { pinned ->
                var written = 0
                while (written < length) {
                    val count = pwrite(file, pinned.addressOf(offset + written), (length - written).convert(), position + written)
                    if (count <= 0) throw fileError("$path cannot be written")
                    written += count.toInt()
                }
            }
        }

        // The usual fsync() of iOS does not wait for the disk itself.
        override fun sync() {
            if (fcntl(file, F_BARRIERFSYNC) == -1 && fsync(file) != 0) throw fileError("$path cannot be written")
        }

        override fun close() {
            close(file)
        }
    }

    private class Reader(private val file: Int, private val path: String) : ReadableFile {
        override fun read(buffer: ByteArray): Int {
            val count = buffer.usePinned { read(file, it.addressOf(0), buffer.size.convert()) }.toInt()
            if (count < 0) throw fileError("$path cannot be read")
            return if (count == 0) -1 else count
        }

        override fun close() {
            close(file)
        }
    }

    private fun fileError(message: String): KdorException {
        val number = errno
        val code = if (number == ENOSPC || number == EDQUOT) DownloadErrorCode.NoSpace else DownloadErrorCode.Storage
        return KdorException(code, "$message: ${strerror(number)?.toKString()}")
    }
}

/**
 * The folder of an app gets another path with each update of the app, and its old path is of no use any more. So Kdor
 * saves "~/Documents/a.pdf" and finds out what "~" is when it needs the file.
 */
internal object HomePath {
    private const val CONTAINERS = "/Containers/Data/Application/"

    fun shorten(path: String): String {
        val home = NSHomeDirectory()
        return if (path.startsWith("$home/")) "~" + path.removePrefix(home) else path
    }

    fun expand(path: String): String {
        if (path.startsWith("~/")) return NSHomeDirectory() + path.drop(1)
        // An app can also have given us such a path before the update, as the folder of a download.
        val container = path.indexOf(CONTAINERS)
        if (container < 0) return path
        val rest = path.indexOf('/', container + CONTAINERS.length)
        return NSHomeDirectory() + if (rest < 0) "" else path.substring(rest)
    }
}
