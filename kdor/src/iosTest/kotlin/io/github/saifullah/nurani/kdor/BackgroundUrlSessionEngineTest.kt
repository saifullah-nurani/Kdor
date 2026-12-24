@file:OptIn(ExperimentalForeignApi::class)

package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.hash.Checksum
import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadError
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadNotifier
import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.KdorLogger
import io.github.saifullah.nurani.kdor.core.RetryPolicy
import io.github.saifullah.nurani.kdor.core.engine.DownloadEngine
import io.github.saifullah.nurani.kdor.core.file.FileTarget
import io.github.saifullah.nurani.kdor.core.http.HttpMethod
import io.github.saifullah.nurani.kdor.core.store.InMemoryDownloadStore
import io.github.saifullah.nurani.kdor.internal.Files
import io.github.saifullah.nurani.kdor.testkit.ServedFile
import io.github.saifullah.nurani.kdor.testkit.TestServer
import io.github.saifullah.nurani.kdor.testkit.serve
import io.github.saifullah.nurani.kdor.testkit.testBytes
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.dataWithContentsOfFile
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class BackgroundUrlSessionEngineTest {

    private class Environment(val server: TestServer, private val storage: SystemDownloadStorage) {
        private val testName = "test-${Random.nextLong()}"
        private val records = InMemoryDownloadStore()
        private val folder = "background tests/$testName"

        /** Each error after which Kdor has tried again. */
        val retries = mutableListOf<DownloadError>()

        var kdor = create(newEngine())
            private set

        fun newEngine() = BackgroundUrlSessionEngine(testName)

        private fun create(next: DownloadEngine) = Kdor {
            name = testName
            engine = next
            storage = this@Environment.storage
            store = records
            notifier = DownloadNotifier.None
            background = BackgroundExecution.None
            retryPolicy = RetryPolicy { attempt, error ->
                if (error.code == DownloadErrorCode.Network && attempt <= 2) 50L.also { retries += error } else null
            }
            progressIntervalMillis = 50
            minSegmentBytes = 64 * 1024
            logger = KdorLogger { _, message, cause -> println("    $message ${cause ?: ""}") }
        }

        /** What an update of the app does when it comes with another engine. */
        fun use(next: DownloadEngine) {
            kdor.close()
            kdor = create(next)
        }

        fun add(url: String, configure: DownloadRequest.Builder.() -> Unit = {}): String = kdor.enqueue(url) {
            destination = Destination.AppFolder(folder)
            configure()
        }.id

        suspend fun wait(id: String, isReached: (Download) -> Boolean): Download = kdor.observe(id).first { it != null && isReached(it) }!!

        suspend fun complete(id: String): Download {
            val result = wait(id) { it.status.isFinished }
            assertEquals(DownloadStatus.Completed, result.status, result.toString())
            return result
        }

        fun filesInFolder(): List<Any?> {
            val path = "${Files.applicationSupport}/downloads/$folder"
            return NSFileManager.defaultManager.contentsOfDirectoryAtPath(path, null).orEmpty()
        }
    }

    private fun read(download: Download): ByteArray {
        val data = NSData.dataWithContentsOfFile(download.file!!)!!
        return data.bytes!!.readBytes(data.length.toInt())
    }

    private fun test(storage: SystemDownloadStorage = SystemDownloadStorage(), block: suspend Environment.() -> Unit) = testInApp {
        val server = TestServer.start()
        val environment = Environment(server, storage)
        try {
            environment.block()
        } catch (e: Throwable) {
            println("The test has failed: $e\n${environment.kdor.downloads.value}\n${server.requests.joinToString("\n")}")
            throw e
        } finally {
            environment.kdor.close()
            server.close()
        }
    }

    private fun slowFile(size: Int = 3_000_000) = ServedFile(testBytes(size), etag = "\"1\"", beforePiece = { delay(5) })

    @Test
    fun downloadsFile() = test {
        val file = slowFile()
        val id = add(server.serve("/files/film.mp4", file))
        val running = wait(id) { it.totalBytes.let { total -> total != null && it.downloadedBytes in 1..<total } }
        assertEquals("film.mp4", running.fileName)
        assertEquals(3_000_000, running.totalBytes)

        val result = complete(id)
        assertContentEquals(file.content, read(result))
        assertEquals("film.mp4", result.fileName)
        assertEquals(listOf<Any?>("film.mp4"), filesInFolder())
        assertEquals(1, server.requests.size)
    }

    @Test
    fun continuesAfterPause() = test {
        val file = slowFile()
        val id = add(server.serve("/a.bin", file))
        wait(id) { it.downloadedBytes > 500_000 }
        kdor.pause(id)
        wait(id) { it.status == DownloadStatus.Paused }
        kdor.resume(id)

        assertContentEquals(file.content, read(complete(id)))
        assertTrue(server.requests.last().rangeStart!! > 0, "It has started again: ${server.requests}")
        assertEquals(emptyList(), retries, "The old task has disturbed the new one")
    }

    /** iOS needs a moment to end the old session, and the new one has the same name. */
    @Test
    fun continuesWithNewInstance() = test {
        val file = slowFile()
        val id = add(server.serve("/a.bin", file))
        repeat(5) {
            val before = kdor.find(id)?.downloadedBytes ?: 0
            wait(id) { it.downloadedBytes > before + 100_000 }
            use(newEngine())
            kdor.awaitLoaded()
        }
        assertContentEquals(file.content, read(complete(id)))
        assertEquals(emptyList(), retries)
    }

    @Test
    fun doesNotShareItsSession() = test {
        val file = slowFile()
        val id = add(server.serve("/a.bin", file))
        wait(id) { it.downloadedBytes > 0 }
        val second = Kdor {
            name = "second"
            engine = newEngine()
            store = InMemoryDownloadStore()
            notifier = DownloadNotifier.None
            background = BackgroundExecution.None
            retryPolicy = RetryPolicy.Never
        }
        val error = assertFailsWith<KdorException> { second.enqueue(server.url).await() }
        second.close()

        assertContains(error.message.orEmpty(), "needs its own identifier")
        assertContentEquals(file.content, read(complete(id)))
    }

    @Test
    fun startsAgainWhenAnotherEngineTakesOver() = test {
        val file = slowFile()
        val id = add(server.serve("/a.bin", file))
        wait(id) { it.downloadedBytes > 500_000 }
        use(UrlSessionEngine())

        assertContentEquals(file.content, read(complete(id)))
    }

    /** Each engine has its bytes at another place. None of them may believe that it has those of the other one. */
    @Test
    fun survivesSeveralChangesOfTheEngine() = test {
        val file = slowFile()
        val id = add(server.serve("/a.bin", file))
        for (next in listOf(UrlSessionEngine(), newEngine(), UrlSessionEngine(), newEngine())) {
            val before = server.requests.size
            use(next)
            wait(id) { server.requests.size > before && it.status == DownloadStatus.Downloading && it.downloadedBytes > 300_000 }
        }
        assertContentEquals(file.content, read(complete(id)))
    }

    /** The bytes that iOS has reported as downloaded are not in our file yet. */
    @Test
    fun doesNotPublishAnEmptyFile() {
        val storage = object : SystemDownloadStorage() {
            var failures = 1

            override suspend fun importFile(address: String, path: String) {
                if (failures-- > 0) throw KdorException(DownloadErrorCode.Storage, "The disk does not work for a moment")
                super.importFile(address, path)
            }
        }
        test(storage) {
            val file = slowFile(1_000_000)
            val id = add(server.serve("/a.bin", file))
            wait(id) { it.status == DownloadStatus.Failed }
            kdor.resume(id)
            wait(id) { it.status == DownloadStatus.Completed }

            assertContentEquals(file.content, read(complete(id)))
            assertEquals(1, server.requests.size, "iOS had the file already")
        }
    }

    @Test
    fun stopsWhenDiskIsFull() {
        val storage = object : SystemDownloadStorage() {
            override suspend fun freeBytes(target: FileTarget): Long? = 1000
        }
        test(storage) {
            val file = slowFile(30_000_000)
            val id = add(server.serve("/a.bin", file))
            assertEquals(DownloadErrorCode.NoSpace, wait(id) { it.status.isFinished }.error?.code)
            assertServerIsFree(file)
        }
    }

    @Test
    fun failsForMissingFile() = test {
        val result = add("${server.url}/missing.pdf").let { id -> wait(id) { it.status.isFinished } }

        assertEquals(DownloadStatus.Failed, result.status)
        assertEquals(404, result.error?.httpStatus)
        assertNull(result.file)
        assertEquals(emptyList(), filesInFolder())
    }

    @Test
    fun sendsHeadersAndBodyAndFollowsRedirects() = test {
        val file = slowFile(100_000)
        server.serve("/target.bin", file)
        server.on("/start") { redirect("/target.bin") }
        val id = add("${server.url}/start") { header("X-Token", "secret") }
        assertContentEquals(file.content, read(complete(id)))
        assertEquals("secret", server.requests("/start").single().headers["X-Token"])

        server.on("/report") { answer(200, "Content-Type" to "application/pdf", body = file.content) }
        val report = add("${server.url}/report") {
            method = HttpMethod.POST
            body = "year=2025".encodeToByteArray()
        }
        assertContentEquals(file.content, read(complete(report)))
        assertEquals("year=2025", server.requests("/report").single().body.decodeToString())
    }

    @Test
    fun noticesDamagedFile() = test {
        val id = add(server.serve("/a.bin", slowFile(100_000))) { checksum = Checksum.md5("00000000000000000000000000000000") }

        assertEquals(DownloadErrorCode.ChecksumMismatch, wait(id) { it.status.isFinished }.error?.code)
        assertEquals(emptyList(), filesInFolder())
    }

    @Test
    fun stopsWhenCancelled() = test {
        val file = slowFile(30_000_000)
        val id = add(server.serve("/a.bin", file))
        wait(id) { it.downloadedBytes > 100_000 }
        kdor.cancel(id)
        wait(id) { it.status == DownloadStatus.Cancelled }
        assertServerIsFree(file)
        assertEquals(emptyList(), filesInFolder())
    }

    private suspend fun assertServerIsFree(file: ServedFile) {
        delay(1.seconds)
        val sent = file.sentBytes
        delay(1.seconds)
        assertEquals(sent, file.sentBytes, "iOS is still downloading")
    }

    @Test
    fun downloadsSeveralFilesAtOnce() = test {
        val files = List(6) { ServedFile(testBytes(200_000, seed = it), beforePiece = { delay(2) }) }
        val ids = files.mapIndexed { index, file -> add(server.serve("/$index.bin", file)) }
        ids.zip(files).forEach { (id, file) -> assertContentEquals(file.content, read(complete(id))) }
    }
}
