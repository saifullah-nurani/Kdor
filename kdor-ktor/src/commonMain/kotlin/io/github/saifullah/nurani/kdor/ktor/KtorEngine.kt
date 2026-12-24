package io.github.saifullah.nurani.kdor.ktor

import io.github.saifullah.nurani.kdor.core.engine.StreamingDownloadEngine
import io.github.saifullah.nurani.kdor.core.http.HttpHeader
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.HttpMethod
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.HttpResponse
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.plugin
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.takeFrom
import io.ktor.util.AttributeKey
import io.ktor.util.GZipEncoder
import io.ktor.util.PlatformUtils
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.peek
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.cancel
import kotlinx.io.bytestring.ByteString
import kotlin.concurrent.Volatile

/**
 * Downloads with a Ktor client, on Android and on iOS.
 *
 * Give it the client of your app, and downloads use its engine and its plugins. Only the time limits come from Kdor,
 * because a limit for a whole request makes no sense for a big file. Your client itself does not change, and Kdor does not
 * close it.
 *
 * It also keeps its connections. When the network changes, they are dead, and it can take more than a minute until Ktor
 * notices it. Downloads go on at once when Kdor may make a new client. With OkHttp it needs connections of its own, because
 * otherwise Ktor shares them between all clients:
 *
 * ```kotlin
 * KtorEngine {
 *     HttpClient(OkHttp) {
 *         engine { config { connectionPool(ConnectionPool()) } }
 *     }
 * }
 * ```
 */
public open class KtorEngine private constructor(client: HttpClient, private val createClient: (() -> HttpClient)?) :
    StreamingDownloadEngine() {

    /** Makes a client of its own. Like always with Ktor, the app needs a dependency such as `ktor-client-okhttp` for that. */
    public constructor() : this({ HttpClient() })

    public constructor(client: HttpClient) : this(client, createClient = null)

    /** Uses clients from [createClient]: one now, and a new one each time the network has changed. Kdor closes them. */
    public constructor(createClient: () -> HttpClient) : this(createClient(), createClient)

    override val name: String get() = "Ktor"

    /** On iOS, Ktor's usual engine (Darwin) reads as fast as it can and keeps the data in memory until somebody wants it. */
    override val slowsServerDown: Boolean get() = !PlatformUtils.IS_NATIVE

    @Volatile
    private var client = prepare(client)

    /** The client before the last change of the network. Requests may still use it. */
    private var oldClient: HttpClient? = null

    /** Called for each request before it is sent. */
    protected open fun configure(builder: HttpRequestBuilder) {}

    override suspend fun <T> execute(request: HttpRequest, block: suspend (HttpResponse) -> T): T {
        var next = request
        repeat(MAX_REDIRECTS) {
            var redirect: HttpRequest? = null
            val statement = client.prepareRequest { send(next) }
            val result = statement.execute { response ->
                try {
                    val answer = Response(response)
                    // Ktor follows redirects, but not those of a POST.
                    redirect = if (next.method == HttpMethod.POST) redirect(next, answer) else null
                    if (redirect == null) Result.success(block(answer)) else null
                } finally {
                    // Without this, Ktor sometimes waits forever for the end of an answer that we did not read to the end.
                    response.cancel()
                }
            }
            if (result != null) return result.getOrThrow()
            next = checkNotNull(redirect)
        }
        throw IllegalStateException("More than $MAX_REDIRECTS redirects")
    }

    override fun networkChanged() {
        val newClient = createClient?.invoke() ?: return
        oldClient?.close()
        oldClient = client
        client = prepare(newClient)
    }

    /** Ktor cannot close the settings that we have added without closing the client that they belong to. */
    override fun close() {
        if (createClient == null) return
        oldClient?.close()
        client.close()
    }

    private fun HttpRequestBuilder.send(request: HttpRequest) {
        url(request.url)
        method = io.ktor.http.HttpMethod(request.method.name)
        attributes.put(FirstUrl, Url(request.url))
        request.headers.forEach { (name, value) ->
            // Ktor takes this one from the body.
            if (!name.equals(HttpHeader.CONTENT_TYPE, ignoreCase = true)) headers.append(name, value)
        }
        if (request.method == HttpMethod.POST) {
            val type = request.headers[HttpHeader.CONTENT_TYPE]?.let(ContentType::parse)
            setBody(ByteArrayContent(request.body ?: ByteArray(0), type))
        }
        timeout {
            requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
            connectTimeoutMillis = request.timeouts.connectMillis
            socketTimeoutMillis = request.timeouts.readMillis
        }
        configure(this)
    }

    private class Response(response: io.ktor.client.statement.HttpResponse) : HttpResponse {
        override val status = response.status.value
        override val url = response.request.url.toString()
        override val headers = HttpHeaders.Builder().also { builder ->
            response.headers.forEach { name, values -> values.forEach { builder.add(name, it) } }
        }.build()

        private val source = response
        private var channel: ByteReadChannel? = null

        override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            (channel ?: open().also { channel = it }).readAvailable(buffer, offset, length)

        private suspend fun open(): ByteReadChannel {
            val body = source.bodyAsChannel()
            if (!headers[HttpHeader.CONTENT_ENCODING].equals("gzip", ignoreCase = true)) return body
            // Some engines unpack it by themselves and some do not. The first two bytes tell whether it is still packed.
            return if (body.peek(2) == ByteString(0x1f, 0x8b.toByte())) GZipEncoder.decode(body) else body
        }
    }

    private companion object {
        const val MAX_REDIRECTS = 20
        val SECRET_HEADERS = listOf(HttpHeader.AUTHORIZATION, HttpHeader.PROXY_AUTHORIZATION, HttpHeader.COOKIE)

        val FirstUrl = AttributeKey<Url>("KdorFirstUrl")

        fun prepare(client: HttpClient): HttpClient = client.config {
            // Kdor looks at the status itself.
            expectSuccess = false
            install(HttpTimeout)
        }.also(::keepSecrets)

        /** After a redirect to another server, Ktor only removes Authorization. Cookies that were set by hand would go along. */
        fun keepSecrets(client: HttpClient) {
            client.plugin(HttpSend).intercept { request ->
                val first = request.attributes.getOrNull(FirstUrl)
                if (first != null && !request.url.build().isSameServer(first)) SECRET_HEADERS.forEach(request.headers::remove)
                execute(request)
            }
        }

        fun redirect(request: HttpRequest, response: HttpResponse): HttpRequest? {
            val location = response.headers[HttpHeader.LOCATION] ?: return null
            if (response.status !in setOf(301, 302, 303, 307, 308)) return null
            val from = Url(request.url)
            val to = URLBuilder(from).apply {
                parameters.clear()
                takeFrom(location)
            }.build()
            val headers = if (to.isSameServer(from)) request.headers else SECRET_HEADERS.fold(request.headers) { rest, name -> rest.without(name) }
            // Only these two say that the same request has to be sent again. For the others, browsers just get the new address.
            if (response.status == 307 || response.status == 308) return request.copy(url = to.toString(), headers = headers)
            return HttpRequest(to.toString(), HttpMethod.GET, headers.without(HttpHeader.CONTENT_TYPE), body = null, request.timeouts)
        }

        fun Url.isSameServer(other: Url) = protocol == other.protocol && host == other.host && port == other.port
    }
}
