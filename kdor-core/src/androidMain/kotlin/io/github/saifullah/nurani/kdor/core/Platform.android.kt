package io.github.saifullah.nurani.kdor.core

import android.util.Log
import java.io.IOException
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URISyntaxException
import java.net.UnknownServiceException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

internal actual fun platformErrorCode(error: Throwable): DownloadErrorCode? = when (error) {
    is SocketTimeoutException -> DownloadErrorCode.Timeout
    is MalformedURLException, is URISyntaxException -> DownloadErrorCode.InvalidRequest
    is SSLPeerUnverifiedException, is CertificateException -> DownloadErrorCode.Security
    // A connection that breaks during the handshake is not a problem of the certificate, and the next try may work.
    is SSLHandshakeException -> if (error.hasCause<CertificateException>()) DownloadErrorCode.Security else DownloadErrorCode.Network
    is UnknownServiceException -> if (error.isCleartext()) DownloadErrorCode.Security else DownloadErrorCode.Network
    is IOException -> when {
        error.isCleartext() -> DownloadErrorCode.Security
        error.message.orEmpty().let { "ENOSPC" in it || "No space left" in it } -> DownloadErrorCode.NoSpace
        else -> DownloadErrorCode.Network
    }

    is SecurityException -> DownloadErrorCode.Storage
    is IllegalArgumentException -> DownloadErrorCode.InvalidRequest
    else -> null
}

/** Android blocks http:// unless the app allows it. Trying again does not help. */
private fun IOException.isCleartext() = message.orEmpty().contains("cleartext", ignoreCase = true)

private inline fun <reified T : Throwable> Throwable.hasCause() = generateSequence(cause) { it.cause }.take(8).any { it is T }

internal actual fun writeToSystemLog(level: KdorLogger.LogLevel, message: String, cause: Throwable?) {
    val priority = if (level == KdorLogger.LogLevel.Warning) Log.WARN else Log.INFO
    Log.println(priority, "Kdor", if (cause == null) message else message + "\n" + Log.getStackTraceString(cause))
}
