package io.github.saifullah.nurani.kdor.core.http

/** The status codes that matter for downloads. */
public object HttpStatus {
    public const val OK: Int = 200
    public const val PARTIAL_CONTENT: Int = 206
    public const val BAD_REQUEST: Int = 400
    public const val UNAUTHORIZED: Int = 401
    public const val FORBIDDEN: Int = 403
    public const val NOT_FOUND: Int = 404
    public const val REQUEST_TIMEOUT: Int = 408
    public const val GONE: Int = 410
    public const val RANGE_NOT_SATISFIABLE: Int = 416
    public const val TOO_EARLY: Int = 425
    public const val TOO_MANY_REQUESTS: Int = 429
    public const val NOT_IMPLEMENTED: Int = 501

    public fun isSuccess(status: Int): Boolean = status in 200..299

    /** A readable form, for example "404 Not Found". */
    public fun describe(status: Int): String {
        val phrase = when (status) {
            200 -> "OK"
            206 -> "Partial Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            402 -> "Payment Required"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            406 -> "Not Acceptable"
            407 -> "Proxy Authentication Required"
            408 -> "Request Timeout"
            409 -> "Conflict"
            410 -> "Gone"
            412 -> "Precondition Failed"
            416 -> "Range Not Satisfiable"
            425 -> "Too Early"
            429 -> "Too Many Requests"
            451 -> "Unavailable For Legal Reasons"
            500 -> "Internal Server Error"
            501 -> "Not Implemented"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            504 -> "Gateway Timeout"
            else -> return status.toString()
        }
        return "$status $phrase"
    }
}
