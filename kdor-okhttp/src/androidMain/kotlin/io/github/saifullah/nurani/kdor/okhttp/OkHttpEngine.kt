package io.github.saifullah.nurani.kdor.okhttp

import io.github.saifullah.nurani.kdor.core.engine.BlockingCall
import io.github.saifullah.nurani.kdor.core.engine.BlockingDownloadEngine
import io.github.saifullah.nurani.kdor.core.engine.BlockingResponse
import io.github.saifullah.nurani.kdor.core.http.HttpHeader
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.HttpMethod
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import okhttp3.ConnectionPool
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit

/**
 * Downloads with OkHttp.
 *
 * Give it the client of your app, and downloads use its interceptors, its cookies, its certificates and its connections.
 * Only the time limits come from Kdor, because a limit for a whole call makes no sense for a big file. After the network has
 * changed, downloads use connections of their own. Your client itself does not change, and Kdor does not close it.
 */
public open class OkHttpEngine private constructor(client: OkHttpClient, private val isOwnClient: Boolean) : BlockingDownloadEngine() {

    /** Makes a client of its own. */
    public constructor() : this(OkHttpClient(), isOwnClient = true)

    public constructor(client: OkHttpClient) : this(client, isOwnClient = false)

    override val name: String get() = "OkHttp"

    @Volatile
    private var client = client.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .addInterceptor(TimeoutInterceptor)
        .addNetworkInterceptor(SecretInterceptor)
        .build()

    /** Called for each request before it is sent. */
    protected open fun configure(builder: Request.Builder) {}

    override fun newCall(request: HttpRequest): BlockingCall = Call(request)

    /** With HTTP/2, all requests to a server share one connection. A new pool is the only way to get another one. */
    override fun networkChanged() {
        if (isOwnClient) client.connectionPool.evictAll()
        client = client.newBuilder().connectionPool(ConnectionPool()).build()
    }

    override fun close() {
        if (!isOwnClient) return
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private inner class Call(request: HttpRequest) : BlockingCall {
        private val call = client.newCall(request.toOkHttp().also(::configure).build())
        private var response: Response? = null

        override fun connect(): BlockingResponse {
            val response = call.execute().also { response = it }
            val headers = HttpHeaders.Builder()
            response.headers.forEach { (name, value) -> headers.add(name, value) }
            return BlockingResponse(response.code, headers.build(), response.request.url.toString(), response.body.byteStream())
        }

        override fun cancel() = call.cancel()

        override fun close() {
            response?.close()
        }
    }

    private fun HttpRequest.toOkHttp(): Request.Builder {
        val headers = Headers.Builder()
        this.headers.forEach { (name, value) -> headers.addUnsafeNonAscii(name, value) }
        val body = when (method) {
            HttpMethod.POST -> (body ?: ByteArray(0)).toRequestBody()
            else -> null
        }
        return Request.Builder()
            .url(url)
            .headers(headers.build())
            .method(method.name, body)
            .tag(HttpRequest::class.java, this)
    }

    private object TimeoutInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val timeouts = chain.request().tag(HttpRequest::class.java)?.timeouts ?: return chain.proceed(chain.request())
            return chain
                .withConnectTimeout(timeouts.connectMillis.toIntTimeout(), TimeUnit.MILLISECONDS)
                .withReadTimeout(timeouts.readMillis.toIntTimeout(), TimeUnit.MILLISECONDS)
                .proceed(chain.request())
        }

        private fun Long.toIntTimeout() = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** After a redirect to another server, OkHttp only removes Authorization. Cookies that were set by hand would go along. */
    private object SecretInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val first = request.tag(HttpRequest::class.java)
            if (first == null || request.url.isSameServer(first.url.toHttpUrl())) return chain.proceed(request)
            val builder = request.newBuilder()
            for (name in listOf(HttpHeader.COOKIE, HttpHeader.PROXY_AUTHORIZATION)) {
                // Another value comes from the cookie jar, which knows what belongs to which server.
                if (request.header(name) == first.headers[name]) builder.removeHeader(name)
            }
            return chain.proceed(builder.build())
        }

        private fun HttpUrl.isSameServer(other: HttpUrl) = scheme == other.scheme && host == other.host && port == other.port
    }
}
