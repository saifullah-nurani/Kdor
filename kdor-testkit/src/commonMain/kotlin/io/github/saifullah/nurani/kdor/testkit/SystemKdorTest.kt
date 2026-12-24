package io.github.saifullah.nurani.kdor.testkit

import io.github.saifullah.nurani.kdor.Kdor
import io.github.saifullah.nurani.kdor.SystemDownloadStorage
import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.hash.Checksum
import io.github.saifullah.nurani.kdor.core.hash.hash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** A Kdor without any setting, so with all the parts that the platform brings along. */
abstract class SystemKdorTest {

    private val name = "Test ${Random.nextLong()}"
    private val storage = SystemDownloadStorage()

    private fun test(block: suspend (TestServer) -> Unit): TestResult = runTest(timeout = 50.seconds) {
        withContext(Dispatchers.Default) {
            val server = TestServer.start()
            try {
                withTimeout(40.seconds) { block(server) }
            } finally {
                server.close()
            }
        }
    }

    private suspend fun read(download: Download): ByteArray = storage.openForReading(download.file!!).use { file ->
        val buffer = ByteArray(100_000)
        generateSequence { file.read(buffer).takeIf { it >= 0 }?.let(buffer::copyOf) }.fold(ByteArray(0), ByteArray::plus)
    }

    @Test
    fun downloadsWithoutAnySetting() = test { server ->
        val kdor = Kdor { name = this@SystemKdorTest.name }
        val files = List(5) { ServedFile(testBytes(1_500_000 + it, seed = it)) }
        val tasks = files.mapIndexed { index, file ->
            kdor.enqueue(server.serve("/$index.bin", file)) {
                destination = Destination.AppFolder("kdor tests")
                checksum = Checksum.of(file.content.hash())
            }
        }
        for ((task, file) in tasks.zip(files)) {
            val download = task.await()
            assertContentEquals(file.content, read(download))
            task.remove(deleteFile = true)
        }
        kdor.downloads.first { it.isEmpty() }
        kdor.close()
    }

    @Test
    fun continuesAfterRestart() = test { server ->
        val file = ServedFile(testBytes(3_000_000))
        val url = server.serve("/a.bin", file)
        val id = "id ${Random.nextLong()}"
        file.beforePiece = { delay(20) }
        val first = Kdor { name = this@SystemKdorTest.name }
        first.enqueue(url) {
            this.id = id
            destination = Destination.AppFolder("kdor tests")
        }
        first.observe(id).first { it != null && it.downloadedBytes > 500_000 }
        first.close()

        file.beforePiece = {}
        val before = server.requests.size
        val second = Kdor { name = this@SystemKdorTest.name }
        second.awaitLoaded()
        assertTrue(assertNotNull(second.find(id)).downloadedBytes > 500_000, second.find(id).toString())
        val result = second.observe(id).first { it?.status == DownloadStatus.Completed }!!
        assertContentEquals(file.content, read(result))
        assertTrue(server.requests.drop(before).all { it.rangeStart!! > 0 || it.headers["If-Range"] != null }, server.requests.toString())

        second.remove(id, deleteFile = true)
        second.close()
        val third = Kdor { name = this@SystemKdorTest.name }
        third.awaitLoaded()
        assertEquals(emptyList(), third.downloads.value)
        assertNull(third.find(id))
        assertTrue(!storage.exists(result.file!!))
        third.close()
    }
}
