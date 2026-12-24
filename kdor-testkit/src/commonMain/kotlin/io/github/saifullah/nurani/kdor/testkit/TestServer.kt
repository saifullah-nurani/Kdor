package io.github.saifullah.nurani.kdor.testkit

import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readFully
import io.ktor.utils.io.readLine
import io.ktor.utils.io.writeByteArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A small HTTP server that does exactly what a test tells it, also what no good server would do: stay silent, close the
 * connection in the middle, or send something else than it has announced.
 */
class TestServer private constructor(private val selector: SelectorManager, private val socket: ServerSocket) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val port = (socket.localAddress as InetSocketAddress).port
    private val received = MutableStateFlow(emptyList<Request>())
    private val handlers = MutableStateFlow(emptyMap<String, suspend Exchange.() -> Unit>())

    /** The address without a slash at the end. */
    val url = "http://127.0.0.1:$port"

    /** The same server under another name. For HTTP clients, this is another server. */
    val otherUrl = "http://localhost:$port"

    /** Everything that was asked so far. */
    val requests: List<Request> get() = received.value

    fun requests(path: String): List<Request> = requests.filter { it.path == path }

    /** Answers requests for [path]. Without a handler, the answer is 404. */
    fun on(path: String, handler: suspend Exchange.() -> Unit) = handlers.update { it + (path to handler) }

    fun close() {
        scope.cancel()
        socket.close()
        selector.close()
    }

    private fun start() {
        scope.launch {
            var number = 0
            while (true) {
                val connection = try {
                    socket.accept()
                } catch (e: Exception) {
                    // close() has closed the socket under our feet.
                    ensureActive()
                    throw e
                }
                val id = ++number
                launch { serve(connection, id) }
            }
        }
    }

    private suspend fun serve(connection: Socket, id: Int) {
        val input = connection.openReadChannel()
        val output = connection.openWriteChannel(autoFlush = true)
        try {
            while (true) {
                val request = readRequest(input, id) ?: break
                received.update { it + request }
                val exchange = Exchange(request, output)
                val handler = handlers.value[request.path] ?: { answer(404, body = "Nothing here".encodeToByteArray()) }
                exchange.handler()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The client has closed the connection, or the handler wants to close it.
        } finally {
            connection.close()
        }
    }

    private suspend fun readRequest(input: ByteReadChannel, connection: Int): Request? {
        val (method, target) = (input.readLine() ?: return null).split(' ')
        val headers = HttpHeaders.Builder()
        while (true) {
            val line = input.readLine() ?: return null
            if (line.isEmpty()) break
            headers.add(line.substringBefore(':').trim(), line.substringAfter(':').trim())
        }
        val fields = headers.build()
        val body = ByteArray(fields["Content-Length"]?.toInt() ?: 0)
        input.readFully(body)
        return Request(method, target.substringBefore('?'), target.substringAfter('?', ""), fields, body, connection)
    }

    /** @property connection The same number for requests that came through the same connection. */
    class Request(
        val method: String,
        val path: String,
        val query: String,
        val headers: HttpHeaders,
        val body: ByteArray,
        val connection: Int,
    ) {
        /** The first byte that was asked for, or null when the whole file was. */
        val rangeStart: Long? get() = headers["Range"]?.removePrefix("bytes=")?.substringBefore('-')?.toLong()

        /** The last byte that was asked for, or null when it was everything up to the end. */
        val rangeEnd: Long? get() = headers["Range"]?.substringAfter('-')?.toLongOrNull()

        override fun toString() = "$method $path $headers"
    }

    class Exchange(val request: Request, private val output: ByteWriteChannel) {
        /** Sends only the first part of an answer. */
        suspend fun head(status: Int, vararg headers: Pair<String, String?>) {
            val text = buildString {
                append("HTTP/1.1 $status Status\r\n")
                headers.forEach { (name, value) -> if (value != null) append("$name: $value\r\n") }
                append("\r\n")
            }
            output.writeByteArray(text.encodeToByteArray())
        }

        suspend fun write(bytes: ByteArray) = output.writeByteArray(bytes)

        /** Sends a whole answer. */
        suspend fun answer(status: Int, vararg headers: Pair<String, String?>, body: ByteArray = ByteArray(0)) {
            head(status, *headers, "Content-Length" to body.size.toString())
            if (request.method != "HEAD") write(body)
        }

        suspend fun redirect(location: String, status: Int = 302) = answer(status, "Location" to location)

        fun closeConnection(): Nothing = throw ConnectionClosed()

        /** Says nothing more until the client gives up. */
        suspend fun stayConnected(): Nothing = awaitCancellation()
    }

    private class ConnectionClosed : Exception()

    companion object {
        suspend fun start(): TestServer {
            val selector = SelectorManager(Dispatchers.Default)
            return TestServer(selector, aSocket(selector).tcp().bind("127.0.0.1", 0)).also { it.start() }
        }
    }
}
