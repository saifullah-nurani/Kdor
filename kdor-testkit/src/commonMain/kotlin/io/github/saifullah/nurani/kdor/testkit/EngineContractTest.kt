package io.github.saifullah.nurani.kdor.testkit

import io.github.saifullah.nurani.kdor.DownloadTask
import io.github.saifullah.nurani.kdor.Kdor
import io.github.saifullah.nurani.kdor.KdorConfig
import io.github.saifullah.nurani.kdor.KdorSettings
import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadNotifier
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.ExponentialBackoff
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.KdorLogger
import io.github.saifullah.nurani.kdor.core.NetworkMonitor
import io.github.saifullah.nurani.kdor.core.engine.DownloadEngine
import io.github.saifullah.nurani.kdor.core.http.HttpMethod
import io.github.saifullah.nurani.kdor.core.http.Timeouts
import io.github.saifullah.nurani.kdor.core.store.InMemoryDownloadStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** What every engine has to do, tested with a real server and a real Kdor. Inherit from it to test an engine. */
abstract class EngineContractTest {

    abstract fun createEngine(): DownloadEngine

    /** Whether the engine can stop at once while it waits for data. The HttpURLConnection of a computer cannot. */
    open val stopsAtOnce: Boolean get() = true

    protected class Environment(val server: TestServer, val storage: MemoryStorage, val kdor: Kdor) {
        fun content(download: Download): ByteArray? = storage.read(download.file!!.removePrefix("memory:"))
    }

    private suspend fun DownloadTask.awaitStatus(status: DownloadStatus): Download = state.first { it.status == status }

    protected fun test(configure: KdorConfig.() -> Unit = {}, block: suspend Environment.() -> Unit): TestResult = runTest(timeout = 40.seconds) {
        // runTest() skips every delay, but the network needs real time.
        withContext(Dispatchers.Default) {
            val server = TestServer.start()
            val memory = MemoryStorage()
            val start = TimeSource.Monotonic.markNow()
            val log = MutableStateFlow(emptyList<String>())
            val kdor = Kdor {
                name = "test-${Random.nextLong()}"
                engine = createEngine()
                storage = memory
                store = InMemoryDownloadStore()
                notifier = DownloadNotifier.None
                background = BackgroundExecution.None
                networkMonitor = NetworkMonitor.AlwaysOnline
                retryPolicy = ExponentialBackoff(maxRetries = 3, firstDelayMillis = 20)
                minSegmentBytes = 64 * 1024
                progressIntervalMillis = 50
                logger = KdorLogger { _, message, cause ->
                    log.update { it + "${start.elapsedNow()} $message ${cause?.stackTraceToString().orEmpty().take(1500)}" }
                }
                configure()
            }
            try {
                withTimeout(30.seconds) { Environment(server, memory, kdor).block() }
            } catch (e: Throwable) {
                println("The test has failed: $e\n${kdor.downloads.value.joinToString("\n")}")
                println(log.value.joinToString("\n") + "\n" + server.requests.joinToString("\n"))
                throw e
            } finally {
                kdor.close()
                server.close()
            }
        }
    }

    @Test
    fun downloadsSmallFile() = test {
        val file = ServedFile("Hello".encodeToByteArray(), contentType = "text/plain; charset=utf-8")
        val result = kdor.enqueue(server.serve("/files/hello.txt", file)).await()

        assertContentEquals(file.content, content(result))
        assertEquals("hello.txt", result.fileName)
        assertEquals("text/plain", result.mimeType)
        assertEquals(5, result.totalBytes)
        assertEquals(1f, result.progress)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun splitsBigFile() = test {
        val file = ServedFile(testBytes(1_500_000), beforePiece = { delay(2) })
        val result = kdor.enqueue(server.serve("/big.bin", file)) { connections = 4 }.await()

        assertContentEquals(file.content, content(result))
        assertEquals(4, server.requests.size, server.requests.toString())
        assertTrue(file.mostConnections > 1)
    }

    @Test
    fun downloadsSeveralFilesAtOnce() = test {
        val files = List(6) { ServedFile(testBytes(200_000, seed = it), beforePiece = { delay(1) }) }
        val tasks = files.mapIndexed { index, file -> kdor.enqueue(server.serve("/$index.bin", file)) }
        tasks.zip(files).forEach { (task, file) -> assertContentEquals(file.content, content(task.await())) }
    }

    @Test
    fun usesOneConnectionWithoutRanges() = test {
        val file = ServedFile(testBytes(500_000), acceptsRanges = false)
        val result = kdor.enqueue(server.serve("/a.bin", file)).await()

        assertContentEquals(file.content, content(result))
        assertEquals(1, server.requests.size)
    }

    @Test
    fun downloadsUnknownSize() = test {
        val file = ServedFile(testBytes(300_000), acceptsRanges = false, saysSize = false)
        val result = kdor.enqueue(server.serve("/a.bin", file)).await()

        assertContentEquals(file.content, content(result))
        assertEquals(300_000, result.totalBytes)
    }

    @Test
    fun downloadsChunkedAnswer() = test {
        val bytes = testBytes(100_000)
        server.on("/a.bin") {
            head(200, "Transfer-Encoding" to "chunked")
            bytes.toList().chunked(30_000).forEach {
                write("${it.size.toString(16)}\r\n".encodeToByteArray() + it.toByteArray() + "\r\n".encodeToByteArray())
            }
            write("0\r\n\r\n".encodeToByteArray())
        }
        assertContentEquals(bytes, content(kdor.enqueue(server.url + "/a.bin").await()))
    }

    @Test
    fun downloadsEmptyFile() = test {
        val file = ServedFile(ByteArray(0))
        val result = kdor.enqueue(server.serve("/empty.txt", file)).await()

        assertContentEquals(ByteArray(0), content(result))
        assertEquals(DownloadStatus.Completed, result.status)
        assertEquals(0, result.totalBytes)
    }

    @Test
    fun unpacksCompressedAnswer() = test {
        // "Hello Hello Hello" with gzip. A server should not do this, because we ask for the plain file.
        val packed = "1f8b08000000000000fff348cdc9c957f0409000a91a078c11000000".hexToByteArray()
        server.on("/a.txt") {
            assertEquals("identity", request.headers["Accept-Encoding"])
            answer(200, "Content-Encoding" to "gzip", "Content-Type" to "text/plain", body = packed)
        }
        val result = kdor.enqueue(server.url + "/a.txt").await()
        assertEquals("Hello Hello Hello", content(result)?.decodeToString())
    }

    @Test
    fun sendsHeaders() = test({ headers = io.github.saifullah.nurani.kdor.core.http.HttpHeaders.of("User-Agent" to "Kdor", "X-App" to "1") }) {
        val url = server.serve("/a.bin", ServedFile(testBytes(10)))
        kdor.enqueue(url) {
            header("X-App", "2")
            header("Authorization", "Bearer secret")
        }.await()

        val headers = server.requests.single().headers
        assertEquals("Kdor", headers["User-Agent"])
        assertEquals(listOf("2"), headers.getAll("X-App"))
        assertEquals("Bearer secret", headers["Authorization"])
    }

    @Test
    fun encodesAddress() = test {
        server.on("/my%20f%C3%BCle%20%5B1%5D.txt") { answer(200, body = request.query.encodeToByteArray()) }
        val result = kdor.enqueue(server.url + "/my füle [1].txt?a=b c&d=%2F&e=1+1").await()

        assertEquals("a=b%20c&d=%2F&e=1+1", content(result)?.decodeToString())
        assertEquals("my füle [1].txt", result.fileName)
    }

    @Test
    fun followsRedirects() = test {
        server.on("/start") { redirect("next/step?token=1") }
        server.on("/next/step") { redirect("${server.url}/file.bin", status = 307) }
        val file = ServedFile(testBytes(400_000))
        server.serve("/file.bin", file)
        val result = kdor.enqueue(server.url + "/start") {
            header("Authorization", "Bearer secret")
            header("Cookie", "session=1")
        }.await()

        assertContentEquals(file.content, content(result))
        assertEquals("file.bin", result.fileName)
        val last = server.requests("/file.bin").first().headers
        assertEquals("Bearer secret", last["Authorization"])
        assertEquals("session=1", last["Cookie"])
        assertEquals("bytes=0-", last["Range"])
    }

    @Test
    fun keepsSecretsFromOtherServers() = test {
        server.on("/start") { redirect("${server.otherUrl}/file.bin") }
        val file = ServedFile(testBytes(200))
        server.serve("/file.bin", file)
        val result = kdor.enqueue(server.url + "/start") {
            header("Authorization", "Bearer secret")
            header("Cookie", "session=1")
            header("X-Other", "stays")
        }.await()

        assertContentEquals(file.content, content(result))
        val headers = server.requests("/file.bin").single().headers
        assertNull(headers["Authorization"])
        assertNull(headers["Cookie"])
        assertEquals("stays", headers["X-Other"])
    }

    @Test
    fun givesUpOnEndlessRedirects() = test {
        server.on("/loop") { redirect("/loop") }
        val error = assertFailsWith<KdorException> { kdor.enqueue(server.url + "/loop").await() }.error
        assertTrue(error.code != DownloadErrorCode.ChecksumMismatch, error.toString())
    }

    @Test
    fun postsBody() = test {
        server.on("/export") {
            assertEquals("POST", request.method)
            answer(200, "Content-Disposition" to "attachment; filename=\"export.csv\"", body = request.body)
        }
        val result = kdor.enqueue(server.url + "/export") {
            method = HttpMethod.POST
            body = "year=2025".encodeToByteArray()
            header("Content-Type", "application/x-www-form-urlencoded")
        }.await()

        assertEquals("year=2025", content(result)?.decodeToString())
        assertEquals("export.csv", result.fileName)
        assertEquals("application/x-www-form-urlencoded", server.requests.single().headers["Content-Type"])
    }

    @Test
    fun followsRedirectAfterPost() = test {
        server.on("/export") { redirect("/result.csv", status = 303) }
        val file = ServedFile("a,b".encodeToByteArray())
        server.serve("/result.csv", file)
        val result = kdor.enqueue(server.url + "/export") {
            method = HttpMethod.POST
            body = "year=2025".encodeToByteArray()
        }.await()

        assertEquals("a,b", content(result)?.decodeToString())
        assertEquals("GET", server.requests("/result.csv").single().method)
    }

    @Test
    fun failsForMissingFile() = test {
        val error = assertFailsWith<KdorException> { kdor.enqueue(server.url + "/nothing").await() }.error
        assertEquals(DownloadErrorCode.HttpStatus, error.code)
        assertEquals(404, error.httpStatus)
        assertEquals(1, server.requests.size)
        assertTrue(storage.addresses.isEmpty())
    }

    @Test
    fun triesAgainWhenServerIsBusy() = test {
        val file = ServedFile(testBytes(1000))
        server.on("/a.bin") { if (server.requests.size < 3) answer(503, "Retry-After" to "0") else file.serve(this) }
        assertContentEquals(file.content, content(kdor.enqueue(server.url + "/a.bin").await()))
        assertEquals(3, server.requests.size)
    }

    @Test
    fun continuesAfterLostConnection() = test {
        val file = ServedFile(testBytes(300_000), pieceBytes = 10_000)
        file.beforePiece = { position ->
            if (position == 150_000 && server.requests.size == 1) {
                // Some clients throw away what they have not passed on yet when the connection breaks.
                delay(200)
                closeConnection()
            }
        }
        val result = kdor.enqueue(server.serve("/a.bin", file)) { connections = 1 }.await()

        assertContentEquals(file.content, content(result))
        val (_, second) = server.requests
        assertTrue(second.rangeStart!! in 1..150_000L, second.toString())
        assertEquals("\"v1\"", second.headers["If-Range"])
    }

    @Test
    fun startsAgainAfterLostConnectionWithoutRanges() = test {
        val file = ServedFile(testBytes(300_000), acceptsRanges = false, pieceBytes = 10_000)
        file.beforePiece = { position -> if (position == 150_000 && server.requests.size == 1) closeConnection() }
        val result = kdor.enqueue(server.serve("/a.bin", file)).await()
        assertContentEquals(file.content, content(result))
    }

    @Test
    fun noticesTooShortAnswer() = test {
        val file = ServedFile(testBytes(50_000))
        server.on("/a.bin") {
            if (server.requests.size > 1) return@on file.serve(this)
            head(200, "Content-Length" to "50000")
            write(file.content.copyOf(20_000))
            closeConnection()
        }
        assertContentEquals(file.content, content(kdor.enqueue(server.url + "/a.bin").await()))
    }

    @Test
    fun continuesAfterPause() = test {
        val file = ServedFile(testBytes(400_000), pieceBytes = 10_000)
        // The server stops in the middle, so that the pause does not come too late.
        file.beforePiece = { position -> if (position >= 200_000 && server.requests.size == 1) if (stopsAtOnce) stayConnected() else delay(200) }
        val task = kdor.enqueue(server.serve("/a.bin", file)) { connections = 1 }
        task.state.first { it.downloadedBytes >= 100_000 }
        task.pause()
        val paused = task.awaitStatus(DownloadStatus.Paused)
        assertEquals(0, paused.bytesPerSecond)
        assertEquals(DownloadStatus.Paused, task.state.value.status)

        task.resume()
        assertContentEquals(file.content, content(task.await()))
        assertTrue(server.requests[1].rangeStart!! >= 100_000, server.requests.toString())
    }

    @Test
    fun startsAgainWhenFileHasChanged() = test {
        val file = ServedFile(testBytes(400_000), pieceBytes = 10_000)
        file.beforePiece = { position -> if (position >= 200_000 && server.requests.size == 1) if (stopsAtOnce) stayConnected() else delay(200) }
        val task = kdor.enqueue(server.serve("/a.bin", file)) { connections = 1 }
        task.state.first { it.downloadedBytes >= 100_000 }
        task.pause()
        task.awaitStatus(DownloadStatus.Paused)

        file.content = testBytes(350_000, seed = 2)
        file.etag = "\"v2\""
        task.resume()
        val result = task.await()
        assertContentEquals(file.content, content(result))
        assertEquals(350_000, result.totalBytes)
    }

    @Test
    fun stopsWhileServerIsSilent() = test {
        if (!stopsAtOnce) return@test
        server.on("/a.bin") { stayConnected() }
        val task = kdor.enqueue(server.url + "/a.bin")
        while (server.requests.isEmpty()) delay(10)

        val start = TimeSource.Monotonic.markNow()
        task.cancel()
        // The next download only starts when the first one is really over.
        kdor.settings = KdorSettings(maxConcurrentDownloads = 1)
        kdor.enqueue(server.serve("/b.bin", ServedFile(testBytes(10)))).await()
        assertTrue(start.elapsedNow() < 5.seconds, "It took ${start.elapsedNow()}")
        assertEquals(DownloadStatus.Cancelled, task.state.value.status)
        assertEquals(setOf("/b.bin"), storage.addresses)
    }

    @Test
    fun noticesSilentServer() = test({
        timeouts = Timeouts(connectMillis = 1000, readMillis = 500)
        retryPolicy = io.github.saifullah.nurani.kdor.core.RetryPolicy.Never
    }) {
        server.on("/a.bin") { stayConnected() }
        val error = assertFailsWith<KdorException> { kdor.enqueue(server.url + "/a.bin").await() }.error
        assertEquals(DownloadErrorCode.Timeout, error.code, error.toString())
    }

    @Test
    fun noticesServerThatFallsSilent() = test({
        timeouts = Timeouts(connectMillis = 1000, readMillis = 500)
        retryPolicy = io.github.saifullah.nurani.kdor.core.RetryPolicy.Never
    }) {
        val file = ServedFile(testBytes(100_000), beforePiece = { if (it > 50_000) stayConnected() })
        val error = assertFailsWith<KdorException> { kdor.enqueue(server.serve("/a.bin", file)) { connections = 1 }.await() }.error
        assertEquals(DownloadErrorCode.Timeout, error.code, error.toString())
    }

    @Test
    fun failsWithoutServer() = test({ retryPolicy = io.github.saifullah.nurani.kdor.core.RetryPolicy.Never }) {
        val unused = TestServer.start().also { it.close() }
        val error = assertFailsWith<KdorException> { kdor.enqueue(unused.url + "/a.bin").await() }.error
        assertEquals(DownloadErrorCode.Network, error.code, error.toString())
    }

    @Test
    fun failsForWrongAddress() = test {
        for (url in listOf("not an address", "ftp://example.com/a.bin")) {
            val error = assertFailsWith<KdorException> { kdor.enqueue(url).await() }.error
            assertEquals(DownloadErrorCode.InvalidRequest, error.code, "$url: $error")
        }
    }

    @Test
    fun acceptsServerWithFewConnections() = test {
        val file = ServedFile(testBytes(1_000_000), maxConnections = 1, beforePiece = { delay(1) })
        val result = kdor.enqueue(server.serve("/a.bin", file)) { connections = 4 }.await()
        assertContentEquals(file.content, content(result))
    }

    @Test
    fun acceptsServerThatAnswersOnlyOnce() = test {
        val file = ServedFile(testBytes(1_000_000), beforePiece = { delay(1) })
        server.on("/once.bin") { if (server.requests.size == 1) file.serve(this) else answer(403) }
        val result = kdor.enqueue(server.url + "/once.bin") { connections = 4 }.await()
        assertContentEquals(file.content, content(result))
    }

    @Test
    fun respectsSpeedLimit() = test({ settings = KdorSettings(speedLimit = 1_000_000) }) {
        val file = ServedFile(testBytes(2_000_000))
        val start = TimeSource.Monotonic.markNow()
        val result = kdor.enqueue(server.serve("/a.bin", file)).await()
        val seconds = start.elapsedNow().inWholeMilliseconds / 1000.0

        assertContentEquals(file.content, content(result))
        assertTrue(seconds in 1.8..4.0, "It took $seconds s")
    }

    @Test
    fun slowsServerDown() = test {
        val file = ServedFile(testBytes(40_000_000), beforePiece = { delay(1) })
        val task = kdor.enqueue(server.serve("/a.bin", file)) { connections = 1 }
        task.state.first { it.downloadedBytes > 2_000_000 }
        kdor.settings = KdorSettings(speedLimit = 1_000_000)
        // From here on, the server is as fast as it can be.
        file.beforePiece = {}
        delay(1500)
        assertTrue(file.sentBytes < 25_000_000, "The server got rid of ${file.sentBytes} bytes, but only ${task.state.value.downloadedBytes} were used")

        kdor.settings = KdorSettings()
        assertContentEquals(file.content, content(task.await()))
    }

    @Test
    fun hangsUpWhenItHasEnough() = test {
        val file = ServedFile(testBytes(12_000_000), beforePiece = { delay(1) })
        val result = kdor.enqueue(server.serve("/a.bin", file)) { connections = 4 }.await()
        assertContentEquals(file.content, content(result))
        // The first connection gets an answer with the whole file, and closes it after the first part.
        delay(300)
        assertTrue(file.sentBytes < 15_000_000, "The server has sent ${file.sentBytes} bytes")
    }

    @Test
    fun reportsProgress() = test({ settings = KdorSettings(speedLimit = 1_000_000) }) {
        val task = kdor.enqueue(server.serve("/a.bin", ServedFile(testBytes(1_000_000))))
        val half = task.state.first { it.downloadedBytes > 400_000 }
        assertEquals(DownloadStatus.Downloading, half.status)
        assertEquals(1_000_000, half.totalBytes)
        assertTrue(half.bytesPerSecond in 500_000..2_000_000, "The speed is ${half.bytesPerSecond}")
        assertTrue(assertNotNull(half.remainingMillis) in 100..2_000, "${half.remainingMillis} ms are left")
        task.await()
    }
}
