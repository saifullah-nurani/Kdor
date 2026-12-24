package io.github.saifullah.nurani.kdor.core

import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.ResponseHead

/**
 * Sees every request and answer, and can change or refuse them. Override only what you need:
 *
 * ```kotlin
 * class TokenInterceptor(private val session: Session) : DownloadInterceptor {
 *     override suspend fun onRequest(download: Download, request: HttpRequest) =
 *         request.withHeader("Authorization", "Bearer ${session.freshToken()}")
 * }
 * ```
 *
 * To refuse something, throw a [KdorException], for example with [DownloadErrorCode.Rejected]. The functions are called
 * in the background, and with several connections also at the same time.
 */
public interface DownloadInterceptor {

    /** Called before each request, also when a download continues. Returns the request to send. */
    public suspend fun onRequest(download: Download, request: HttpRequest): HttpRequest = request

    /** Called for each answer, before Kdor looks at it and before the body is read. */
    public suspend fun onResponse(download: Download, response: ResponseHead) {}

    /**
     * The file is complete, but it does not have its real name yet. This is the place to check it.
     *
     * @param file The file: a path, or on Android a `content://` address.
     */
    public suspend fun onFileReady(download: Download, file: String) {}
}
