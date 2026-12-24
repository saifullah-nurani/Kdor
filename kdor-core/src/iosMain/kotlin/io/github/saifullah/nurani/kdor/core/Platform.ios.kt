package io.github.saifullah.nurani.kdor.core

import platform.Foundation.NSError
import platform.Foundation.NSLog
import platform.Foundation.NSURLErrorAppTransportSecurityRequiresSecureConnection
import platform.Foundation.NSURLErrorBadURL
import platform.Foundation.NSURLErrorClientCertificateRejected
import platform.Foundation.NSURLErrorClientCertificateRequired
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorServerCertificateHasBadDate
import platform.Foundation.NSURLErrorServerCertificateHasUnknownRoot
import platform.Foundation.NSURLErrorServerCertificateNotYetValid
import platform.Foundation.NSURLErrorServerCertificateUntrusted
import platform.Foundation.NSURLErrorTimedOut
import platform.Foundation.NSURLErrorUnsupportedURL

/** Turns an error of URLSession into an exception that says what has happened. */
public fun NSError.asKdorException(): KdorException {
    val code = if (domain != NSURLErrorDomain) {
        DownloadErrorCode.Unknown
    } else {
        when (code) {
            NSURLErrorTimedOut -> DownloadErrorCode.Timeout
            NSURLErrorBadURL, NSURLErrorUnsupportedURL -> DownloadErrorCode.InvalidRequest
            NSURLErrorAppTransportSecurityRequiresSecureConnection,
            NSURLErrorServerCertificateUntrusted,
            NSURLErrorServerCertificateHasBadDate,
            NSURLErrorServerCertificateNotYetValid,
            NSURLErrorServerCertificateHasUnknownRoot,
            NSURLErrorClientCertificateRejected,
            NSURLErrorClientCertificateRequired,
            -> DownloadErrorCode.Security

            else -> DownloadErrorCode.Network
        }
    }
    return KdorException(code, "$localizedDescription ($domain ${this.code})")
}

internal actual fun platformErrorCode(error: Throwable): DownloadErrorCode? = when {
    error is IllegalArgumentException -> DownloadErrorCode.InvalidRequest
    // The exceptions of other libraries for problems with the network. Kotlin/Native has no common class for them.
    error::class.simpleName.orEmpty().let { it.endsWith("TimeoutException") } -> DownloadErrorCode.Timeout
    error::class.simpleName.orEmpty().let { it.endsWith("IOException") || it.endsWith("HttpRequestException") } ->
        DownloadErrorCode.Network

    else -> null
}

internal actual fun writeToSystemLog(level: KdorLogger.LogLevel, message: String, cause: Throwable?) {
    val text = if (cause == null) message else message + "\n" + cause.stackTraceToString()
    // A percent sign means something to NSLog. The text cannot be an argument for "%@", because Kotlin would pass it as a
    // C string, and that ends the app.
    NSLog("Kdor: $text".replace("%", "%%"))
}
