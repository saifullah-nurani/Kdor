package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.engine.BlockingCall
import io.github.saifullah.nurani.kdor.core.engine.BlockingDownloadEngine
import io.github.saifullah.nurani.kdor.core.engine.BlockingResponse
import io.github.saifullah.nurani.kdor.core.http.HttpHeader
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.HttpMethod
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.encodeUrl
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL

/**
 * Downloads with the [HttpURLConnection] of Android. It needs no other library.
 *
 * To change how it connects, inherit from it and override [openConnection] or [configure]:
 *
 * ```kotlin
 * class PinnedEngine(private val factory: SSLSocketFactory) : HttpUrlConnectionEngine() {
 *     override fun configure(connection: HttpURLConnection) {
 *         (connection as? HttpsURLConnection)?.sslSocketFactory = factory
 *     }
 * }
 * ```
 */
public open class HttpUrlConnectionEngine : BlockingDownloadEngine() {

    override val name: String get() = "HttpURLConnection"

    /** Opens a connection to [url]. Override this to use a proxy or a certain network. */
    protected open fun openConnection(url: URL): HttpURLConnection =
        url.openConnection() as? HttpURLConnection ?: throw MalformedURLException("${url.protocol} is not HTTP")

    /** Called for each connection before it is used, also after each redirect. */
    protected open fun configure(connection: HttpURLConnection) {}

    override fun newCall(request: HttpRequest): BlockingCall = Call(request)

    private inner class Call(private val request: HttpRequest) : BlockingCall {
        private val lock = Any()
        private var connection: HttpURLConnection? = null
        private var isCancelled = false

        override fun connect(): BlockingResponse {
            var next = request
            repeat(MAX_REDIRECTS) {
                val connection = open(next)
                val status = connection.responseCode
                val location = connection.getHeaderField(HttpHeader.LOCATION)
                if (status !in REDIRECTS || location == null) {
                    return BlockingResponse(status, connection.readHeaders(), connection.url.toString(), connection.body(status))
                }
                next = redirect(next, status, connection.url, location)
                // Reads the rest of the answer, so that the connection can be used again.
                connection.body(status).close()
            }
            throw IOException("More than $MAX_REDIRECTS redirects")
        }

        private fun open(request: HttpRequest): HttpURLConnection {
            val connection = openConnection(URL(request.url))
            synchronized(lock) {
                if (isCancelled) throw IOException("Cancelled")
                this.connection = connection
            }
            connection.requestMethod = request.method.name
            connection.connectTimeout = request.timeouts.connectMillis.toIntTimeout()
            connection.readTimeout = request.timeouts.readMillis.toIntTimeout()
            // Its own redirects do not go from http to https, and take passwords along to other servers.
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            request.headers.forEach { (name, value) -> connection.addRequestProperty(name, value) }
            configure(connection)
            request.body?.let { body ->
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            return connection
        }

        override fun cancel() {
            val connection = synchronized(lock) {
                isCancelled = true
                connection
            }
            connection?.disconnect()
        }

        override fun close() {
            // Closes the connection if there is still something to read. Otherwise it can be used again.
            synchronized(lock) { connection }?.disconnect()
        }
    }

    private fun redirect(request: HttpRequest, status: Int, from: URL, location: String): HttpRequest {
        val to = URL(from, encodeUrl(location))
        if (to.protocol != "http" && to.protocol != "https") throw IOException("A redirect to ${to.protocol} is not possible")
        var headers = request.headers
        if (to.protocol != from.protocol || to.host != from.host || to.portOrDefault != from.portOrDefault) {
            headers = SECRET_HEADERS.fold(headers) { rest, name -> rest.without(name) }
        }
        // Only these two say that the same request has to be sent again. For the others, browsers just get the new address.
        val isSameRequest = status == 307 || status == 308 || request.method != HttpMethod.POST
        if (isSameRequest) return request.copy(url = to.toString(), headers = headers)
        return HttpRequest(to.toString(), HttpMethod.GET, headers.without(HttpHeader.CONTENT_TYPE), body = null, request.timeouts)
    }

    private companion object {
        const val MAX_REDIRECTS = 20
        val REDIRECTS = setOf(300, 301, 302, 303, 307, 308)
        val SECRET_HEADERS = listOf(HttpHeader.AUTHORIZATION, HttpHeader.PROXY_AUTHORIZATION, HttpHeader.COOKIE)

        val URL.portOrDefault: Int get() = if (port >= 0) port else defaultPort

        fun Long.toIntTimeout() = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        /** For an error, the body is in another stream. There is none when the server has sent nothing. */
        fun HttpURLConnection.body(status: Int) = (if (status >= 400) errorStream else inputStream) ?: "".byteInputStream()

        fun HttpURLConnection.readHeaders(): HttpHeaders {
            val headers = HttpHeaders.Builder()
            // The key null belongs to the first line of the answer.
            headerFields.forEach { (name: String?, values) -> if (name != null) values.forEach { headers.add(name, it) } }
            return headers.build()
        }
    }
}
