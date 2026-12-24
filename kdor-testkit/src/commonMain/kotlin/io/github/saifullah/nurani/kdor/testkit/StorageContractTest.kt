package io.github.saifullah.nurani.kdor.testkit

import io.github.saifullah.nurani.kdor.SystemDownloadStorage
import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.FileConflict
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.file.DownloadStorage
import io.github.saifullah.nurani.kdor.core.file.FileTarget
import io.github.saifullah.nurani.kdor.core.file.PublishedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** What every storage has to do. Inherit from it once for each kind of folder. */
abstract class StorageContractTest {

    open fun createStorage(): DownloadStorage = SystemDownloadStorage()

    /** The tests delete their files, but not this folder. */
    abstract val destination: Destination

    protected class Environment(val storage: DownloadStorage, private val destination: Destination) {
        private val addresses = MutableStateFlow(emptySet<String>())
        // A test that was interrupted may have left files, so the names are new each time.
        private val run = Random.nextInt(0, Int.MAX_VALUE).toString(36)

        fun name(name: String) = "$run $name"

        fun target(name: String, conflict: FileConflict = FileConflict.Rename) =
            FileTarget(destination, name(name), "application/octet-stream", conflict)

        suspend fun create(target: FileTarget, id: String = "$run ${addresses.value.size}"): String =
            storage.create(id, target).also { address -> addresses.update { it + address } }

        suspend fun write(address: String, content: ByteArray, position: Long = 0) = storage.open(address).use {
            it.write(position, content, 0, content.size)
            it.sync()
        }

        suspend fun publish(address: String, target: FileTarget): PublishedFile =
            storage.publish(address, target).also { file -> addresses.update { it + file.address } }

        suspend fun save(target: FileTarget, content: ByteArray): PublishedFile {
            val address = create(target)
            write(address, content)
            return publish(address, target)
        }

        suspend fun read(address: String): ByteArray = storage.openForReading(address).use { file ->
            val buffer = ByteArray(1000)
            generateSequence { file.read(buffer).takeIf { it >= 0 }?.let(buffer::copyOf) }.fold(ByteArray(0), ByteArray::plus)
        }

        suspend fun clean() = addresses.value.forEach { storage.delete(it) }
    }

    protected fun test(block: suspend Environment.() -> Unit): TestResult = runTest(timeout = 60.seconds) {
        withContext(Dispatchers.Default) {
            val environment = Environment(createStorage(), destination)
            try {
                environment.block()
            } finally {
                environment.clean()
            }
        }
    }

    @Test
    fun writesAndPublishes() = test {
        val target = target("a.bin")
        val content = testBytes(10_000)
        val address = create(target)
        assertTrue(storage.exists(address))
        storage.open(address).use { file ->
            // The parts of a file do not arrive in their order.
            file.write(7_000, content, 7_000, 3_000)
            file.write(0, content, 0, 4_000)
            file.sync()
            file.write(4_000, content, 4_000, 3_000)
        }
        val published = publish(address, target)
        assertEquals(name("a.bin"), published.fileName)
        assertContentEquals(content, read(published.address))
        assertTrue(storage.exists(published.address))
        if (published.address != address) assertTrue(!storage.exists(address))
    }

    @Test
    fun keepsWhatIsThere() = test {
        val target = target("a.bin")
        val content = testBytes(5_000)
        val address = create(target)
        for (start in 0..<5_000 step 1_000) write(address, content.copyOfRange(start, start + 1_000), start.toLong())
        assertContentEquals(content, read(address))
        // Something new does not make the file shorter.
        write(address, content.copyOf(10))
        assertContentEquals(content, read(publish(address, target).address))
    }

    @Test
    fun manyWriteAtOnce() = test {
        val content = testBytes(2_000_000)
        val address = create(target("a.bin"))
        storage.open(address).use { file ->
            coroutineScope {
                repeat(8) { part ->
                    launch(Dispatchers.Default) {
                        for (start in part * 1000..<content.size step 8000) file.write(start.toLong(), content, start, 1000)
                    }
                }
            }
        }
        assertContentEquals(content, read(address))
    }

    @Test
    fun startsAgainWithSameId() = test {
        val target = target("a.bin")
        write(create(target, "same id"), testBytes(100))
        val address = create(target, "same id")
        assertContentEquals(ByteArray(0), read(address))
        assertContentEquals(ByteArray(0), read(publish(address, target).address))
    }

    /** Several downloads can start at the same moment, before the first byte of any of them has arrived. */
    @Test
    fun keepsFilesWithSameNameApart() = test {
        val target = target("photo.jpg")
        val addresses = coroutineScope { List(4) { index -> async(Dispatchers.Default) { create(target, "$name $index") } }.awaitAll() }
        assertEquals(4, addresses.toSet().size, addresses.toString())
        addresses.forEachIndexed { index, address -> write(address, testBytes(100, seed = index)) }
        val files = addresses.map { publish(it, target) }
        assertEquals(listOf("photo.jpg", "photo (1).jpg", "photo (2).jpg", "photo (3).jpg").map(::name), files.map { it.fileName })
        files.forEachIndexed { index, file -> assertContentEquals(testBytes(100, seed = index), read(file.address)) }
    }

    @Test
    fun numbersFiles() = test {
        val target = target("photo.jpg")
        val files = List(3) { save(target, byteArrayOf(it.toByte())) }
        assertEquals(listOf("photo.jpg", "photo (1).jpg", "photo (2).jpg").map(::name), files.map { it.fileName })
        files.forEachIndexed { index, file -> assertContentEquals(byteArrayOf(index.toByte()), read(file.address)) }
    }

    /** Android itself gives up after 32. */
    @Test
    fun numbersManyFiles() = test {
        val target = target("photo.jpg")
        val files = List(35) { save(target, byteArrayOf(it.toByte())) }
        assertEquals(List(35) { name(if (it == 0) "photo.jpg" else "photo ($it).jpg") }, files.map { it.fileName })
        assertContentEquals(byteArrayOf(34), read(files.last().address))
    }

    @Test
    fun numbersFilesThatFinishTogether() = test {
        val target = target("photo.jpg")
        val addresses = List(6) { index -> create(target).also { write(it, byteArrayOf(index.toByte())) } }
        val files = coroutineScope { addresses.map { async(Dispatchers.Default) { publish(it, target) } }.awaitAll() }
        assertEquals(6, files.map { it.fileName }.toSet().size, files.toString())
        files.forEachIndexed { index, file -> assertContentEquals(byteArrayOf(index.toByte()), read(file.address)) }
    }

    @Test
    fun replacesFile() = test {
        val target = target("a.txt", FileConflict.Overwrite)
        save(target, testBytes(5_000))
        val second = save(target, testBytes(10, seed = 2))
        assertEquals(name("a.txt"), second.fileName)
        assertContentEquals(testBytes(10, seed = 2), read(second.address))
    }

    @Test
    fun refusesExistingFile() = test {
        val target = target("a.txt", FileConflict.Fail)
        val late = create(target)
        val first = save(target, testBytes(10))
        assertEquals(name("a.txt"), first.fileName)
        // One is refused at the beginning, the other one at the end, because the file was not there before.
        val errors = listOf(assertFailsWith<KdorException> { create(target) }, assertFailsWith<KdorException> { publish(late, target) })
        for (error in errors) assertEquals(DownloadErrorCode.FileExists, error.error.code, error.toString())
        assertContentEquals(testBytes(10), read(first.address))
    }

    @Test
    fun deletes() = test {
        val target = target("a.bin")
        val open = create(target)
        val complete = save(target, testBytes(10)).address
        for (address in listOf(open, complete)) {
            storage.delete(address)
            assertTrue(!storage.exists(address), address)
            // It may be gone already.
            storage.delete(address)
        }
        assertEquals(name("a.bin"), save(target, testBytes(10)).fileName)
    }

    @Test
    fun importsFile() = test {
        val other = SystemDownloadStorage()
        val source = other.create("source of $name", FileTarget(Destination.AppFolder("kdor tests"), "a", null, FileConflict.Rename))
        val content = testBytes(700_000)
        write(source, content)
        val target = target("a.bin")
        val address = create(target)
        storage.importFile(address, other.locate(source))
        assertContentEquals(content, read(publish(address, target).address))
        assertTrue(!other.exists(source))
    }

    @Test
    fun acceptsManyNames() = test {
        val names = listOf("ü 日本 😀.txt", "no ending", "two.dots.tar.gz", "notes.md", "it's 100% & more; (1).pdf", "app.apk", "UPPER.JPG", "a.unknownending")
        for (name in names) assertEquals(name(name), save(target(name), byteArrayOf(1)).fileName)
    }

    @Test
    fun knowsFreeSpace() = test {
        val target = target("a.bin")
        val tooMuch = 1L shl 60
        for (size in listOf(null, 1, tooMuch)) {
            val free = storage.freeBytes(target.copy(sizeBytes = size))
            assertTrue(free == null || free in 1..<tooMuch, "$free")
        }
    }

    private val Environment.name get() = name("")
}
