package io.github.saifullah.nurani.kdor.core

import kotlinx.coroutines.TimeoutCancellationException

public enum class DownloadErrorCode {
    /** No connection, or it was lost. */
    Network,

    /** The server did not answer in time. */
    Timeout,

    /** The server refused, see [DownloadError.httpStatus]. */
    HttpStatus,

    /** The server could not prove who it is, or the app does not allow connections without encryption. */
    Security,

    /** The address or a setting of the request is wrong. */
    InvalidRequest,

    /** The device has not enough free space. */
    NoSpace,

    /** A file with this name exists, and the request says [FileConflict.Fail]. */
    FileExists,

    /** The file cannot be written, for example because a permission is missing. */
    Storage,

    /** The file is not the one that was expected, see [DownloadRequest.checksum]. */
    ChecksumMismatch,

    /** A [DownloadInterceptor] did not accept the download. */
    Rejected,

    /** Somebody cancelled the download while you waited for it. A download never fails with this. */
    Cancelled,
    Unknown,
}

/**
 * Why a download failed.
 *
 * @property message For logs and for developers, in English. Show your own text to users.
 * @property httpStatus The status of the server for [DownloadErrorCode.HttpStatus], for example 404.
 * @property retryAfterMillis How long the server asks to wait before the next try.
 */
public data class DownloadError(
    public val code: DownloadErrorCode,
    public val message: String,
    public val httpStatus: Int? = null,
    public val retryAfterMillis: Long? = null,
)

/**
 * The exception of Kdor. Engines, storages and interceptors can throw it to choose the [error] themselves. They can
 * also let the exceptions of their client through, because [asKdorException] knows the usual ones.
 */
public open class KdorException(
    public val error: DownloadError,
    cause: Throwable? = null,
) : Exception(error.message, cause) {
    public constructor(code: DownloadErrorCode, message: String, cause: Throwable? = null) :
        this(DownloadError(code, message), cause)
}

/** Finds out what went wrong. Returns this exception when it is a [KdorException] already. */
public fun Throwable.asKdorException(): KdorException {
    // Clients often wrap the exception that says what happened. The limit is for chains that go in a circle.
    val chain = generateSequence(this) { it.cause }.take(8).toList()
    chain.firstNotNullOfOrNull { it as? KdorException }?.let { return it }

    val known = chain.mapNotNull { error ->
        val code = if (error is TimeoutCancellationException) DownloadErrorCode.Timeout else platformErrorCode(error)
        code?.let { it to error }
    }
    // Almost everything counts as a problem of the network, so another code further down says more.
    val (code, error) = known.firstOrNull { (code) -> code != DownloadErrorCode.Network } ?: known.firstOrNull()
        ?: (DownloadErrorCode.Unknown to this)
    return KdorException(code, readableMessage(error), this)
}

private fun readableMessage(error: Throwable): String {
    val name = error::class.simpleName ?: "Error"
    val message = error.message?.takeIf { it.isNotBlank() } ?: return name
    return "$name: $message"
}

/** The meaning of an exception of the platform, or null when it is not a known one. */
internal expect fun platformErrorCode(error: Throwable): DownloadErrorCode?
