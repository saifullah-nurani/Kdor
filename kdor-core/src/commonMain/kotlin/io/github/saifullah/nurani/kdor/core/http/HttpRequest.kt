package io.github.saifullah.nurani.kdor.core.http

/** One request that an engine sends. A download can need several, for example one for each connection. */
public class HttpRequest(
    public val url: String,
    public val method: HttpMethod = HttpMethod.GET,
    public val headers: HttpHeaders = HttpHeaders.Empty,
    public val body: ByteArray? = null,
    public val timeouts: Timeouts = Timeouts(),
) {
    public fun copy(
        url: String = this.url,
        method: HttpMethod = this.method,
        headers: HttpHeaders = this.headers,
        body: ByteArray? = this.body,
        timeouts: Timeouts = this.timeouts,
    ): HttpRequest = HttpRequest(url, method, headers, body, timeouts)

    /** A copy in which the header [name] has only this [value]. */
    public fun withHeader(name: String, value: String): HttpRequest = copy(headers = headers.with(name, value))

    override fun toString(): String = "$method ${url.withoutQuery()} $headers"
}

/**
 * @property connectMillis How long to wait for a connection to the server.
 * @property readMillis How long the server may stay silent before the connection counts as lost. This is not a
 * limit for the whole download, which can take as long as it needs.
 */
public data class Timeouts(
    public val connectMillis: Long = 15_000,
    public val readMillis: Long = 30_000,
) {
    init {
        require(connectMillis > 0 && readMillis > 0) { "Timeouts must be positive" }
    }
}

/** For logs: the part after the question mark often contains a token. */
internal fun String.withoutQuery(): String {
    val end = indexOfAny(charArrayOf('?', '#'))
    return if (end < 0) this else substring(0, end) + "?…"
}

/** Throws when a header would break the request. Servers may send what they like, so this is only for what we send. */
internal fun HttpHeaders.requireValid() {
    forEach { (name, value) ->
        require(name.isNotEmpty() && name.all { it in '!'..'~' && it != ':' }) { "Not a valid header name: \"$name\"" }
        // A line break would let the value add headers of its own.
        require(value.none { it == '\r' || it == '\n' || it == '\u0000' }) { "The header $name contains a line break" }
    }
}
