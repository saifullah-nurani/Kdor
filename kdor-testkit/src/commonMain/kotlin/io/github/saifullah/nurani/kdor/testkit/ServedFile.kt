package io.github.saifullah.nurani.kdor.testkit

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.flow.update
import kotlin.concurrent.Volatile
import kotlin.random.Random

/** Something that looks random, but is the same each time. */
fun testBytes(size: Int, seed: Int = 1): ByteArray = Random(seed).nextBytes(size)

/** A file on the [TestServer] that behaves like on a good server. Each property makes it a little worse. */
class ServedFile(
    @Volatile var content: ByteArray,
    @Volatile var etag: String? = "\"v1\"",
    @Volatile var lastModified: String? = null,
    @Volatile var acceptsRanges: Boolean = true,
    @Volatile var saysSize: Boolean = true,
    @Volatile var contentType: String? = "application/octet-stream",
    @Volatile var disposition: String? = null,
    /** More than this get the status 503. */
    @Volatile var maxConnections: Int = Int.MAX_VALUE,
    private val pieceBytes: Int = 16 * 1024,
    /** Called before each piece of an answer, with the position in the file. It can wait or close the connection. */
    @Volatile var beforePiece: suspend TestServer.Exchange.(position: Int) -> Unit = {},
) {
    private val connections = MutableStateFlow(0)
    private val sent = MutableStateFlow(0L)

    /** How many bytes the clients have taken so far. The system on the way can hold a few megabytes. */
    val sentBytes: Long get() = sent.value

    /** How many connections there were at most at the same time. */
    @Volatile
    var mostConnections = 0
        private set

    suspend fun serve(exchange: TestServer.Exchange) {
        val current = connections.updateAndGet { it + 1 }
        mostConnections = maxOf(mostConnections, current)
        try {
            if (current > maxConnections) exchange.answer(503) else exchange.serveContent()
        } finally {
            connections.update { it - 1 }
        }
    }

    private suspend fun TestServer.Exchange.serveContent() {
        val bytes = content
        val version = request.headers["If-Range"]
        val isSame = version == null || version == etag || version == lastModified
        val start = request.rangeStart?.takeIf { acceptsRanges && isSame }?.toInt()
        val common = arrayOf(
            "ETag" to etag,
            "Last-Modified" to lastModified,
            "Content-Type" to contentType,
            "Content-Disposition" to disposition,
            "Accept-Ranges" to if (acceptsRanges) "bytes" else null,
        )
        when {
            start == null && saysSize -> {
                head(200, *common, "Content-Length" to bytes.size.toString())
                send(bytes, 0, bytes.size)
            }

            // Without a size, only the end of the connection says that this was everything.
            start == null -> {
                head(200, *common, "Connection" to "close")
                send(bytes, 0, bytes.size)
                closeConnection()
            }

            start >= bytes.size -> answer(416, "Content-Range" to "bytes */${bytes.size}")

            else -> {
                val end = minOf(request.rangeEnd?.toInt() ?: Int.MAX_VALUE, bytes.size - 1) + 1
                val size = if (saysSize) bytes.size.toString() else "*"
                head(206, *common, "Content-Range" to "bytes $start-${end - 1}/$size", "Content-Length" to (end - start).toString())
                send(bytes, start, end)
            }
        }
    }

    private suspend fun TestServer.Exchange.send(bytes: ByteArray, start: Int, end: Int) {
        if (request.method == "HEAD") return
        var position = start
        while (position < end) {
            beforePiece(position)
            val next = minOf(position + pieceBytes, end)
            write(bytes.copyOfRange(position, next))
            sent.update { it + next - position }
            position = next
        }
    }
}

fun TestServer.serve(path: String, file: ServedFile): String {
    on(path) { file.serve(this) }
    return url + path
}
