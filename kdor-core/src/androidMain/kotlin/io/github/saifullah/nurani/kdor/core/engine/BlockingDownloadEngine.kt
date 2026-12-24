package io.github.saifullah.nurani.kdor.core.engine

import io.github.saifullah.nurani.kdor.core.http.HttpHeader
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/**
 * Base class for HTTP clients that block a thread while they wait, such as HttpURLConnection and OkHttp. You write a
 * [BlockingCall], and this class takes care of threads, of cancelling and of compressed answers.
 */
public abstract class BlockingDownloadEngine : StreamingDownloadEngine() {

    // Each connection needs a thread. This view has threads of its own, so the app can still use Dispatchers.IO.
    private val threads = Dispatchers.IO.limitedParallelism(256)

    // Android looks up the address of a server without a time limit. While the network changes, this can take minutes, and
    // nobody can break it. So nobody waits for it either: it ends here, when the download has gone on long ago.
    private val connecting = CoroutineScope(SupervisorJob() + threads)

    /** Prepares a call for [request]. Nothing is sent yet. */
    protected abstract fun newCall(request: HttpRequest): BlockingCall

    override suspend fun <T> execute(request: HttpRequest, block: suspend (HttpResponse) -> T): T = withContext(threads) {
        val call = newCall(request)
        val response = connecting.async { call.connect() }
        val isOver = AtomicBoolean(false)
        // A blocked thread does not notice when its coroutine is cancelled. Somebody else has to break the connection.
        val guard = launch(Dispatchers.Default) {
            try {
                awaitCancellation()
            } finally {
                if (isOver.compareAndSet(false, true)) call.cancel()
            }
        }
        try {
            block(StreamResponse(response.await()))
        } catch (e: Throwable) {
            // A broken connection is not an error if we have broken it.
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            val isBroken = isOver.getAndSet(true)
            guard.cancel()
            if (response.isCompleted) {
                call.close()
            } else {
                if (!isBroken) call.cancel()
                response.invokeOnCompletion { runCatching { call.close() } }
            }
        }
    }
}

/** One request to a client that blocks. */
public interface BlockingCall : AutoCloseable {
    /** Sends the request, follows redirects and waits for the headers. */
    public fun connect(): BlockingResponse

    /** Makes [connect] and reading fail at once. Called from another thread, and possibly before [connect]. */
    public fun cancel()

    /** Gives the connection back. Always called at the end, also after an error, but never while [connect] still runs. */
    override fun close()
}

/**
 * @property url The address that has answered, after all redirects.
 * @property body Not null, also when there is nothing in it.
 */
public class BlockingResponse(
    public val status: Int,
    public val headers: HttpHeaders,
    public val url: String,
    public val body: InputStream,
)

private class StreamResponse(response: BlockingResponse) : HttpResponse {
    // We ask servers not to compress, but some do it anyway. Then nobody else has unpacked the body.
    private val isGzip = response.headers[HttpHeader.CONTENT_ENCODING].equals("gzip", ignoreCase = true)
    private val body: InputStream by lazy { if (isGzip) GZIPInputStream(response.body) else response.body }

    override val status = response.status
    override val headers = response.headers
    override val url = response.url

    override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int = body.read(buffer, offset, length)
}
