@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.github.saifullah.nurani.kdor.internal

import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.http.HttpHeader
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.HTTPBody
import platform.Foundation.HTTPMethod
import platform.Foundation.HTTPShouldHandleCookies
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.addValue
import platform.Foundation.create
import platform.Foundation.setValue

internal fun HttpRequest.toUrlRequest(): NSMutableURLRequest {
    val address = NSURL.URLWithString(url) ?: throw KdorException(DownloadErrorCode.InvalidRequest, "The address is not valid")
    val request = NSMutableURLRequest.requestWithURL(address)
    request.HTTPMethod = method.name
    // URLSession has only one limit. It counts from the last byte that has arrived, and in the beginning from the start.
    request.setTimeoutInterval(timeouts.readMillis / 1000.0)
    request.setCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
    // Otherwise the saved cookies of the app replace the ones that were set for this download.
    request.HTTPShouldHandleCookies = HttpHeader.COOKIE !in headers
    headers.forEach { (name, value) -> request.addValue(value, forHTTPHeaderField = name) }
    body?.let { request.HTTPBody = it.toData() }
    return request
}

private val SECRET_HEADERS = listOf(HttpHeader.AUTHORIZATION, HttpHeader.PROXY_AUTHORIZATION, HttpHeader.COOKIE)

/** The next request after a redirect. URLSession has chosen its address, we choose which headers go along. */
internal fun HttpHeaders.forRedirect(from: NSURL?, to: NSURLRequest): NSURLRequest {
    val request = to.mutableCopy() as NSMutableURLRequest
    val isSameServer = from?.scheme == to.URL?.scheme && from?.host == to.URL?.host && from?.port == to.URL?.port
    forEach { (name, value) ->
        val isSecret = SECRET_HEADERS.any { it.equals(name, ignoreCase = true) }
        request.setValue(if (isSecret && !isSameServer) null else value, forHTTPHeaderField = name)
    }
    return request
}

internal class UrlResponseHead(response: NSHTTPURLResponse) : ResponseHead {
    override val status: Int = response.statusCode.toInt()
    override val url: String = response.URL?.absoluteString.orEmpty()
    override val headers: HttpHeaders = HttpHeaders.Builder().also { builder ->
        response.allHeaderFields.forEach { (name, value) -> builder.add(name.toString(), value.toString()) }
    }.build()
}

internal fun ByteArray.toData(): NSData {
    if (isEmpty()) return NSData()
    return usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }
}
