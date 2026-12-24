package io.github.saifullah.nurani.kdor.core

import io.github.saifullah.nurani.kdor.core.http.HttpStatus
import kotlin.math.pow
import kotlin.random.Random

/** Decides what happens after an error. */
public fun interface RetryPolicy {
    /**
     * @param attempt 1 after the first error. It starts again with 1 when a try has brought new data, so a long download
     * over a bad connection does not use up its attempts.
     * @return how many milliseconds to wait before the next try, or null to let the download fail
     */
    public fun delayMillis(attempt: Int, error: DownloadError): Long?

    public companion object {
        /** Fails at the first error. */
        public val Never: RetryPolicy = RetryPolicy { _, _ -> null }
    }
}

/**
 * Waits longer after each error: with the default values about 1, 2, 4, 8 and 16 seconds. When a server says how long to
 * wait, that counts.
 *
 * Override [shouldRetry] to decide for yourself which errors are worth another try.
 */
public open class ExponentialBackoff(
    private val maxRetries: Int = 5,
    private val firstDelayMillis: Long = 1_000,
    private val maxDelayMillis: Long = 60_000,
    private val factor: Double = 2.0,
) : RetryPolicy {

    init {
        require(maxRetries >= 0 && firstDelayMillis >= 0 && maxDelayMillis >= firstDelayMillis && factor >= 1.0) {
            "Not a valid backoff"
        }
    }

    override fun delayMillis(attempt: Int, error: DownloadError): Long? {
        if (attempt > maxRetries || !shouldRetry(error)) return null
        error.retryAfterMillis?.let { return it }
        val delay = (firstDelayMillis * factor.pow(attempt - 1)).coerceAtMost(maxDelayMillis.toDouble())
        // A little chance, so that not every phone asks again in the same moment after a server was down.
        return (delay * Random.nextDouble(0.85, 1.15)).toLong()
    }

    /** By default errors of the network, and those of the server that usually go away by themselves. */
    protected open fun shouldRetry(error: DownloadError): Boolean = when (error.code) {
        DownloadErrorCode.Network, DownloadErrorCode.Timeout -> true
        DownloadErrorCode.HttpStatus -> error.httpStatus.let { status ->
            status == HttpStatus.REQUEST_TIMEOUT || status == HttpStatus.TOO_EARLY || status == HttpStatus.TOO_MANY_REQUESTS ||
                (status in 500..599 && status != HttpStatus.NOT_IMPLEMENTED)
        }

        else -> false
    }
}
