package io.github.saifullah.nurani.kdor.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadTest {

    private val download = Download("1", DownloadRequest("https://example.com/files/a.zip?token=secret"), DownloadStatus.Downloading)

    @Test
    fun calculatesProgress() {
        assertNull(download.progress)
        assertNull(download.percent)
        val half = download.copy(downloadedBytes = 50, totalBytes = 100, bytesPerSecond = 25)
        assertEquals(0.5f, half.progress)
        assertEquals(50, half.percent)
        assertEquals(2000, half.remainingMillis)
        assertNull(half.copy(bytesPerSecond = 0).remainingMillis)
        assertNull(half.copy(status = DownloadStatus.Paused).remainingMillis)
    }

    @Test
    fun says100OnlyAtTheEnd() {
        val almost = download.copy(downloadedBytes = 9_999_999_999, totalBytes = 10_000_000_000)
        assertEquals(99, almost.percent)
        assertEquals(100, almost.copy(downloadedBytes = 10_000_000_000).percent)
        assertEquals(1f, download.copy(status = DownloadStatus.Completed).progress)
    }

    @Test
    fun hasNameToShow() {
        assertEquals("a.zip", download.displayName)
        assertEquals("b.zip", download.copy(fileName = "b.zip").displayName)
        assertEquals("Title", Download("1", DownloadRequest("https://example.com") { title = "Title" }, fileName = "b.zip").displayName)
    }

    @Test
    fun hidesTokenOfAddressInLogs() {
        assertTrue("secret" !in download.request.toString(), download.request.toString())
    }

    @Test
    fun refusesWrongRequests() {
        assertFailsWith<IllegalArgumentException> { DownloadRequest(" ") }
        assertFailsWith<IllegalArgumentException> { DownloadRequest("https://example.com") { connections = 0 } }
        assertFailsWith<IllegalArgumentException> { DownloadRequest("https://example.com") { id = " " } }
        assertFailsWith<IllegalArgumentException> { DownloadRequest("https://example.com") { body = ByteArray(1) } }
    }

    @Test
    fun copiesRequest() {
        val request = DownloadRequest("https://example.com") {
            id = "7"
            header("A", "1")
            metadata["b"] = "2"
            tag = "t"
        }
        val copy = request.newBuilder().apply { url = "https://example.com/new" }.header("C", "3").build()
        assertEquals("https://example.com/new", copy.url)
        assertEquals("7", copy.id)
        assertEquals("1", copy.headers["A"])
        assertEquals("3", copy.headers["C"])
        assertNull(request.headers["C"])
        assertEquals(mapOf("b" to "2"), copy.metadata)
        assertEquals("t", copy.tag)
    }

    @Test
    fun keepsCodeOfWrappedErrors() {
        val inner = KdorException(DownloadErrorCode.NoSpace, "full")
        assertEquals(inner, inner.asKdorException())
        assertEquals(inner, RuntimeException("a", RuntimeException("b", inner)).asKdorException())
        assertEquals(DownloadErrorCode.Unknown, RuntimeException("a").asKdorException().error.code)
    }

    @Test
    fun endsForErrorsThatPointToThemselves() {
        class Endless : Exception("endless") {
            override val cause: Throwable get() = this
        }
        assertEquals(DownloadErrorCode.Unknown, Endless().asKdorException().error.code)
    }
}
