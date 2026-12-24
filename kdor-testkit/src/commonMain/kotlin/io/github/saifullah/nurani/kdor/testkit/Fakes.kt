package io.github.saifullah.nurani.kdor.testkit

import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadNotifier
import io.github.saifullah.nurani.kdor.core.FileConflict
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.NetworkMonitor
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.core.NetworkStatus
import io.github.saifullah.nurani.kdor.core.file.DownloadStorage
import io.github.saifullah.nurani.kdor.core.file.FileTarget
import io.github.saifullah.nurani.kdor.core.file.PublishedFile
import io.github.saifullah.nurani.kdor.core.file.ReadableFile
import io.github.saifullah.nurani.kdor.core.file.WritableFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** Keeps files in memory. The address of a complete file is its folder and its name. */
class MemoryStorage : DownloadStorage {
    private val files = MutableStateFlow(emptyMap<String, MemoryFile>())

    @Volatile
    var freeBytes: Long? = null

    /** Lets everything that changes something fail. */
    @Volatile
    var error: Exception? = null

    val addresses: Set<String> get() = files.value.keys

    /** For how many bytes each file was created. */
    @Volatile
    var createdSizes: List<Long?> = emptyList()
        private set

    fun read(address: String): ByteArray? = files.value[address]?.read()

    override suspend fun create(id: String, target: FileTarget): String {
        error?.let { throw it }
        val name = path(target, target.fileName)
        if (target.conflict == FileConflict.Fail && name in addresses) throw KdorException(DownloadErrorCode.FileExists, "$name exists")
        val address = "$id.part"
        createdSizes += target.sizeBytes
        files.update { it + (address to MemoryFile()) }
        return address
    }

    override suspend fun open(address: String): WritableFile = Writer(file(address))

    override suspend fun openForReading(address: String): ReadableFile = Reader(file(address).read())

    override suspend fun importFile(address: String, path: String) = throw UnsupportedOperationException()

    override suspend fun publish(address: String, target: FileTarget): PublishedFile {
        val fileName = when (target.conflict) {
            FileConflict.Rename -> generateSequence(0) { it + 1 }
                .map { if (it == 0) target.fileName else "${target.fileName} ($it)" }
                .first { path(target, it) !in addresses }

            else -> target.fileName
        }
        val file = file(address)
        files.update { it - address + (path(target, fileName) to file) }
        return PublishedFile(path(target, fileName), fileName)
    }

    override suspend fun delete(address: String) {
        error?.let { throw it }
        files.update { it - address }
    }

    override suspend fun exists(address: String): Boolean = address in addresses

    override suspend fun freeBytes(target: FileTarget): Long? = freeBytes

    override fun locate(address: String): String = "memory:$address"

    private fun file(address: String) = files.value[address] ?: throw KdorException(DownloadErrorCode.Storage, "No file $address")

    private fun path(target: FileTarget, name: String): String {
        val folder = when (val destination = target.destination) {
            is Destination.AppFolder -> destination.subfolder
            is Destination.PublicDownloads -> "public/" + destination.subfolder
            is Destination.Folder -> destination.path
        }
        return "$folder/$name"
    }

    private inner class Writer(private val file: MemoryFile) : WritableFile {
        override fun write(position: Long, buffer: ByteArray, offset: Int, length: Int) {
            error?.let { throw it }
            file.write(position.toInt(), buffer, offset, length)
        }

        override fun sync() = Unit

        override fun close() = Unit
    }

    private class Reader(private val bytes: ByteArray) : ReadableFile {
        private var position = 0

        override fun read(buffer: ByteArray): Int {
            if (position == bytes.size) return -1
            val count = minOf(buffer.size, bytes.size - position)
            bytes.copyInto(buffer, 0, position, position + count)
            position += count
            return count
        }

        override fun close() = Unit
    }
}

@OptIn(ExperimentalAtomicApi::class)
private class MemoryFile {
    private val isLocked = AtomicBoolean(false)
    private var bytes = ByteArray(0)
    private var size = 0

    fun write(position: Int, buffer: ByteArray, offset: Int, length: Int) = locked {
        val end = position + length
        if (end > bytes.size) bytes = bytes.copyOf(maxOf(end, bytes.size * 2))
        buffer.copyInto(bytes, position, offset, offset + length)
        size = maxOf(size, end)
    }

    fun read(): ByteArray = locked { bytes.copyOf(size) }

    private inline fun <T> locked(action: () -> T): T {
        while (!isLocked.compareAndSet(expectedValue = false, newValue = true)) Unit
        try {
            return action()
        } finally {
            isLocked.store(false)
        }
    }
}

class FakeNetwork(status: NetworkStatus = NetworkStatus.Unmetered) : NetworkMonitor {
    override val status = MutableStateFlow(status)
}

/** Writes down what it is told. */
class RecordingNotifier : DownloadNotifier {
    val updates = MutableStateFlow(emptyList<Download>())
    val removed = MutableStateFlow(emptyList<String>())

    override fun update(download: Download) = updates.update { it + download }

    override fun remove(id: String) = removed.update { it + id }
}

/** Writes down the ids of the active downloads each time, and an empty list for the end. */
class RecordingBackground : BackgroundExecution {
    val calls = MutableStateFlow(emptyList<List<String>>())
    val networks = MutableStateFlow(emptyList<NetworkRequirement>())

    override fun start(active: List<Download>, network: NetworkRequirement) {
        calls.update { it + listOf(active.map { download -> download.id }) }
        networks.update { it + network }
    }

    override fun stop() = calls.update { it + listOf(emptyList()) }
}
