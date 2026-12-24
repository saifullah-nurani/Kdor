package io.github.saifullah.nurani.kdor.core.http

import io.github.saifullah.nurani.kdor.core.DownloadError
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.KdorException

/** What a server answered, without the body. */
public interface ResponseHead {
    public val status: Int
    public val headers: HttpHeaders

    /** The address that answered. After a redirect, this is not the address that was asked for. */
    public val url: String
}

/** An answer whose body is read piece by piece, so that a file of any size fits in memory. */
public interface HttpResponse : ResponseHead {
    /**
     * Reads at most [length] bytes into [buffer], beginning at [offset]. Waits until there is at least one byte.
     *
     * @return the number of bytes, or -1 at the end of the body
     */
    public suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int
}

public val ResponseHead.isSuccessful: Boolean get() = HttpStatus.isSuccess(status)

/** The type of the file without additions, for example "text/plain" for "text/plain; charset=utf-8". */
public val ResponseHead.mimeType: String?
    get() = headers[HttpHeader.CONTENT_TYPE]?.substringBefore(';')?.trim()?.lowercase()?.takeIf { '/' in it }

/** The size of the body, or null when the server does not say it or sends a compressed form. */
public val ResponseHead.contentLength: Long?
    get() = if (isCompressed) null else headers[HttpHeader.CONTENT_LENGTH]?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

/** The size of the whole file, also when this response contains only a part of it. */
public val ResponseHead.fileSize: Long?
    get() = when {
        isCompressed -> null
        status == HttpStatus.PARTIAL_CONTENT -> contentRange?.total
        else -> contentLength
    }

/** The error for an answer that is not [successful][isSuccessful]. */
public fun ResponseHead.asKdorException(): KdorException = KdorException(
    DownloadError(
        DownloadErrorCode.HttpStatus,
        "The server answered ${HttpStatus.describe(status)}",
        httpStatus = status,
        retryAfterMillis = retryAfterMillis,
    ),
)

internal val ResponseHead.isCompressed: Boolean
    get() = headers[HttpHeader.CONTENT_ENCODING]?.trim()?.lowercase().let { it != null && it.isNotEmpty() && it != "identity" }

internal val ResponseHead.contentRange: ContentRange?
    get() = headers[HttpHeader.CONTENT_RANGE]?.let(ContentRange::parse)

/** Whether the server can send a part of the file. */
internal val ResponseHead.acceptsRanges: Boolean
    get() = !isCompressed &&
        (status == HttpStatus.PARTIAL_CONTENT || headers[HttpHeader.ACCEPT_RANGES]?.contains("bytes", ignoreCase = true) == true)

/** How long the server asks to wait. Only the form in seconds, which is what servers use for downloads. */
internal val ResponseHead.retryAfterMillis: Long?
    get() = headers[HttpHeader.RETRY_AFTER]?.trim()?.toLongOrNull()?.takeIf { it in 0..86_400 }?.times(1000)

/** A Content-Range header: "bytes 0-499/1234", "bytes 0-499/&#42;" or "bytes &#42;/1234". */
internal data class ContentRange(
    val start: Long?,
    /** The first byte after the range. */
    val end: Long?,
    val total: Long?,
) {
    companion object {
        fun parse(header: String): ContentRange? {
            val text = header.trim()
            if (!text.startsWith("bytes", ignoreCase = true)) return null
            val (range, size) = text.drop("bytes".length).trim(' ', '=').split('/').takeIf { it.size == 2 } ?: return null
            val total = size.trim().toLongOrNull()
            if (range.trim() == "*") return ContentRange(null, null, total)
            val (first, last) = range.split('-').takeIf { it.size == 2 } ?: return null
            val start = first.trim().toLongOrNull() ?: return null
            val end = last.trim().toLongOrNull()?.plus(1) ?: return null
            return ContentRange(start, end, total).takeIf { start in 0..<end && (total == null || end <= total) }
        }
    }
}
