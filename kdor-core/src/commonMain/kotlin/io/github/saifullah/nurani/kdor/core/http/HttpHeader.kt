package io.github.saifullah.nurani.kdor.core.http

/** One HTTP header. The names that matter for downloads are constants here. */
public data class HttpHeader(
    public val name: String,
    public val value: String,
) {
    public companion object {
        public const val ACCEPT: String = "Accept"
        public const val ACCEPT_ENCODING: String = "Accept-Encoding"
        public const val ACCEPT_RANGES: String = "Accept-Ranges"
        public const val AUTHORIZATION: String = "Authorization"
        public const val CONTENT_DISPOSITION: String = "Content-Disposition"
        public const val CONTENT_ENCODING: String = "Content-Encoding"
        public const val CONTENT_LENGTH: String = "Content-Length"
        public const val CONTENT_RANGE: String = "Content-Range"
        public const val CONTENT_TYPE: String = "Content-Type"
        public const val COOKIE: String = "Cookie"
        public const val ETAG: String = "ETag"
        public const val IF_RANGE: String = "If-Range"
        public const val LAST_MODIFIED: String = "Last-Modified"
        public const val LOCATION: String = "Location"
        public const val PROXY_AUTHORIZATION: String = "Proxy-Authorization"
        public const val RANGE: String = "Range"
        public const val REFERER: String = "Referer"
        public const val RETRY_AFTER: String = "Retry-After"
        public const val SET_COOKIE: String = "Set-Cookie"
        public const val USER_AGENT: String = "User-Agent"
    }
}
