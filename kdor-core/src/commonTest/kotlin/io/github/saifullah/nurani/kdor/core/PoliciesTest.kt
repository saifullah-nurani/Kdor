package io.github.saifullah.nurani.kdor.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PoliciesTest {

    private fun error(code: DownloadErrorCode, status: Int? = null, retryAfter: Long? = null) = DownloadError(code, "", status, retryAfter)

    @Test
    fun waitsLongerEachTime() {
        val policy = ExponentialBackoff(maxRetries = 8, firstDelayMillis = 1000, maxDelayMillis = 30_000)
        val network = error(DownloadErrorCode.Network)
        for ((attempt, expected) in listOf(1 to 1000, 2 to 2000, 3 to 4000, 5 to 16_000, 6 to 30_000, 8 to 30_000)) {
            val delay = assertNotNull(policy.delayMillis(attempt, network))
            assertTrue(delay in expected * 85L / 100..expected * 115L / 100, "attempt $attempt: $delay")
        }
        assertNull(policy.delayMillis(9, network))
    }

    @Test
    fun retriesOnlyWhatCanHelp() {
        val policy = ExponentialBackoff()
        fun retries(error: DownloadError) = policy.delayMillis(1, error) != null
        for (status in listOf(408, 425, 429, 500, 502, 503, 504)) assertTrue(retries(error(DownloadErrorCode.HttpStatus, status)), "$status")
        for (status in listOf(400, 401, 403, 404, 410, 501)) assertTrue(!retries(error(DownloadErrorCode.HttpStatus, status)), "$status")
        val helpful = setOf(DownloadErrorCode.Network, DownloadErrorCode.Timeout)
        for (code in DownloadErrorCode.entries - DownloadErrorCode.HttpStatus) assertEquals(code in helpful, retries(error(code)), code.name)
        assertEquals(7000, policy.delayMillis(1, error(DownloadErrorCode.HttpStatus, 503, retryAfter = 7000)))
        assertNull(RetryPolicy.Never.delayMillis(1, error(DownloadErrorCode.Network)))
    }

    @Test
    fun limitsSpeedOfAllTogether() = runTest {
        val limiter = SteadyBandwidthLimiter(bytesPerSecond = 1000, timeSource = testTimeSource)
        repeat(4) { launch { repeat(5) { limiter.acquire(100) } } }
        testScheduler.advanceUntilIdle()
        assertEquals(2000, currentTime)
    }

    @Test
    fun doesNotSaveUpUnusedSpeed() = runTest {
        val limiter = SteadyBandwidthLimiter(bytesPerSecond = 1000, timeSource = testTimeSource)
        testScheduler.advanceTimeBy(60_000)
        limiter.acquire(500)
        limiter.acquire(500)
        assertEquals(61_000, currentTime)
    }

    @Test
    fun limitCanChange() = runTest {
        val limiter = SteadyBandwidthLimiter(timeSource = testTimeSource)
        limiter.acquire(1_000_000)
        assertEquals(0, currentTime)
        limiter.bytesPerSecond = 100
        limiter.acquire(100)
        assertEquals(1000, currentTime)
        limiter.bytesPerSecond = null
        limiter.acquire(1_000_000)
        assertEquals(1000, currentTime)
        assertFailsWith<IllegalArgumentException> { limiter.bytesPerSecond = 0 }
    }

    @Test
    fun knowsWhichNetworkFits() {
        assertTrue(NetworkStatus.Metered.satisfies(NetworkRequirement.Any))
        assertTrue(NetworkStatus.Unmetered.satisfies(NetworkRequirement.Any))
        assertTrue(NetworkStatus.Unmetered.satisfies(NetworkRequirement.Unmetered))
        assertTrue(!NetworkStatus.Metered.satisfies(NetworkRequirement.Unmetered))
        assertTrue(!NetworkStatus.Offline.satisfies(NetworkRequirement.Any))
    }
}
