package io.github.saifullah.nurani.kdor.internal

import kotlin.time.ComparableTimeMark
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

/** The speed over the last seconds. Steady enough to read, and it falls to zero when nothing arrives any more. */
internal class SpeedMeter(private val timeSource: TimeSource.WithComparableMarks) {
    private class Sample(val time: ComparableTimeMark, val bytes: Long)

    private val samples = ArrayDeque<Sample>()

    fun reset(bytes: Long) {
        samples.clear()
        samples += Sample(timeSource.markNow(), bytes)
    }

    fun update(bytes: Long): Long {
        // Less than before: the download has started again.
        if (samples.isEmpty() || bytes < samples.last().bytes) {
            reset(bytes)
            return 0
        }
        val now = timeSource.markNow()
        samples += Sample(now, bytes)
        while (samples.size > 2 && (now - samples[1].time).toDouble(DurationUnit.SECONDS) >= WINDOW_SECONDS) samples.removeFirst()
        val seconds = (now - samples.first().time).toDouble(DurationUnit.SECONDS)
        return if (seconds <= 0) 0 else ((bytes - samples.first().bytes) / seconds).toLong()
    }

    private companion object {
        const val WINDOW_SECONDS = 3.0
    }
}
