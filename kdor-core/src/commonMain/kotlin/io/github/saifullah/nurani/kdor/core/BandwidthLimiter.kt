package io.github.saifullah.nurani.kdor.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.math.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Slows downloads down. All downloads of one Kdor share it. */
public interface BandwidthLimiter {
    /** The limit for all downloads together, or null for none. It can change at any time. */
    public var bytesPerSecond: Long?

    /** Called after [byteCount] bytes have arrived. Returns when the next ones may come. */
    public suspend fun acquire(byteCount: Int)
}

/** Spreads the bytes evenly over time. */
public class SteadyBandwidthLimiter(
    bytesPerSecond: Long? = null,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : BandwidthLimiter {

    @Volatile
    override var bytesPerSecond: Long? = bytesPerSecond
        set(value) {
            require(value == null || value > 0) { "The speed limit must be positive, or null for none" }
            field = value
        }

    private val start = timeSource.markNow()
    private val lock = Mutex()

    /** Until when the bytes that were let through so far take, in seconds since [start]. */
    private var busyUntil = 0.0

    override suspend fun acquire(byteCount: Int) {
        val limit = bytesPerSecond ?: return
        val wait: Duration = lock.withLock {
            val now = start.elapsedNow().inWholeMicroseconds / 1_000_000.0
            busyUntil = max(busyUntil, now) + byteCount.toDouble() / limit
            (busyUntil - now).seconds
        }
        // Very short waits only cost time. They add up in busyUntil and are waited for later.
        if (wait.inWholeMilliseconds >= 5) delay(wait)
    }
}
