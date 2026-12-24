@file:OptIn(ExperimentalForeignApi::class)

package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.asKdorException
import io.github.saifullah.nurani.kdor.core.engine.StreamingDownloadEngine
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.HttpResponse
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import io.github.saifullah.nurani.kdor.internal.UrlResponseHead
import io.github.saifullah.nurani.kdor.internal.forRedirect
import io.github.saifullah.nurani.kdor.internal.toUrlRequest
import io.github.saifullah.nurani.kdor.internal.use
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.plus
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURLAuthenticationChallenge
import platform.Foundation.NSURLCredential
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionAuthChallengeDisposition
import platform.Foundation.NSURLSessionAuthChallengePerformDefaultHandling
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.darwin.NSObject
import platform.posix.memcpy

/**
 * Downloads with URLSession while the app is running. It needs no other library.
 *
 * To change how it connects, inherit from it and override one of its functions. [answerChallenge] is the place to accept
 * only certain certificates.
 *
 * URLSession has a single time limit instead of two. It is the one for reading, and it also counts for connecting.
 *
 * @see BackgroundUrlSessionEngine
 */
public open class UrlSessionEngine : StreamingDownloadEngine() {

    override val name: String get() = "URLSession"

    private val exchanges = Exchanges()
    private val session = lazy { NSURLSession.sessionWithConfiguration(configuration(), Delegate(), delegateQueue = null) }

    /** The settings of the session. Called once. */
    protected open fun configuration(): NSURLSessionConfiguration = NSURLSessionConfiguration.defaultSessionConfiguration.apply {
        URLCache = null
        // By default only a few run at the same time. The others would wait until their time is over.
        HTTPMaximumConnectionsPerHost = 64
    }

    /** Called for each request before it is sent. */
    protected open fun configure(request: NSMutableURLRequest) {}

    /** A server shows its certificate or asks for a password. Call [answer] once. By default iOS decides. */
    protected open fun answerChallenge(
        challenge: NSURLAuthenticationChallenge,
        answer: (NSURLSessionAuthChallengeDisposition, NSURLCredential?) -> Unit,
    ) {
        answer(NSURLSessionAuthChallengePerformDefaultHandling, null)
    }

    override suspend fun <T> execute(request: HttpRequest, block: suspend (HttpResponse) -> T): T {
        val task = session.value.dataTaskWithRequest(request.toUrlRequest().also(::configure))
        val exchange = Exchange(request, task)
        exchanges.add(exchange)
        try {
            task.resume()
            return block(exchange.awaitResponse())
        } finally {
            task.cancel()
            exchanges.remove(exchange)
        }
    }

    override fun close() {
        if (session.isInitialized()) session.value.invalidateAndCancel()
    }

    private inner class Delegate : NSObject(), NSURLSessionDataDelegateProtocol {

        override fun URLSession(
            session: NSURLSession,
            dataTask: NSURLSessionDataTask,
            didReceiveResponse: NSURLResponse,
            completionHandler: (NSURLSessionResponseDisposition) -> Unit,
        ) {
            exchanges.find(dataTask)?.onResponse(didReceiveResponse as NSHTTPURLResponse)
            completionHandler(NSURLSessionResponseAllow)
        }

        override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) {
            exchanges.find(dataTask)?.onData(didReceiveData)
        }

        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
            exchanges.find(task)?.onEnd(didCompleteWithError?.asKdorException())
        }

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) {
            val headers = exchanges.find(task)?.request?.headers
            completionHandler(headers?.forRedirect(from = task.originalRequest?.URL, to = newRequest) ?: newRequest)
        }

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didReceiveChallenge: NSURLAuthenticationChallenge,
            completionHandler: (NSURLSessionAuthChallengeDisposition, NSURLCredential?) -> Unit,
        ) {
            answerChallenge(didReceiveChallenge, completionHandler)
        }
    }
}

/** The requests that are running, by the number that the session has given them. */
private class Exchanges {
    private val lock = NSLock()
    private val exchanges = mutableMapOf<ULong, Exchange>()

    fun add(exchange: Exchange) = lock.use { exchanges[exchange.task.taskIdentifier] = exchange }

    fun remove(exchange: Exchange) = lock.use { exchanges -= exchange.task.taskIdentifier }

    fun find(task: NSURLSessionTask): Exchange? = lock.use { exchanges[task.taskIdentifier] }
}

/** Brings what the session tells its delegate to the coroutine that reads. */
private class Exchange(val request: HttpRequest, val task: NSURLSessionDataTask) {
    private val response = CompletableDeferred<NSHTTPURLResponse>()
    private val pieces = Channel<NSData>(Channel.UNLIMITED)

    private val lock = NSLock()
    private var waitingBytes = 0L
    private var isSuspended = false

    suspend fun awaitResponse(): HttpResponse = Response(UrlResponseHead(response.await()))

    fun onResponse(response: NSHTTPURLResponse) {
        this.response.complete(response)
    }

    fun onData(data: NSData) {
        pieces.trySend(data)
        // The session does not wait for us. Without this, a slow reader would fill the memory.
        lock.use {
            waitingBytes += data.length.toLong()
            if (!isSuspended && waitingBytes > MAX_WAITING_BYTES) {
                isSuspended = true
                task.suspend()
            }
        }
    }

    fun onEnd(error: Exception?) {
        if (error != null) response.completeExceptionally(error)
        pieces.close(error)
    }

    private fun onRead(byteCount: Long) = lock.use {
        waitingBytes -= byteCount
        if (isSuspended && waitingBytes < MAX_WAITING_BYTES / 2) {
            isSuspended = false
            task.resume()
        }
    }

    private inner class Response(head: ResponseHead) : HttpResponse, ResponseHead by head {
        private var piece: NSData? = null
        private var position = 0

        override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            while (true) {
                val data = piece ?: next() ?: return -1
                val count = minOf(length, data.length.toInt() - position)
                if (count > 0) {
                    val source = data.bytes!!.reinterpret<ByteVar>() + position
                    buffer.usePinned { memcpy(it.addressOf(offset), source, count.convert()) }
                    position += count
                }
                if (position == data.length.toInt()) {
                    piece = null
                    onRead(data.length.toLong())
                }
                if (count > 0) return count
            }
        }

        private suspend fun next(): NSData? {
            val result = pieces.receiveCatching()
            result.exceptionOrNull()?.let { throw it }
            position = 0
            return result.getOrNull().also { piece = it }
        }
    }

    private companion object {
        const val MAX_WAITING_BYTES = 4L * 1024 * 1024
    }
}
