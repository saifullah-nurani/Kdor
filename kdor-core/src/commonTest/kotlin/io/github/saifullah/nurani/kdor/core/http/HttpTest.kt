package io.github.saifullah.nurani.kdor.core.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class FakeResponse(
    override val status: Int,
    vararg headers: Pair<String, String>,
    override val url: String = "https://example.com/a.bin",
) : ResponseHead {
    override val headers = HttpHeaders.of(*headers)
}

class HttpTest {

    @Test
    fun headersIgnoreCase() {
        val headers = HttpHeaders.of("Content-Type" to "text/plain", "X-A" to "1")
        assertEquals("text/plain", headers["content-type"])
        assertTrue("CONTENT-TYPE" in headers)
        assertNull(headers["X-B"])
        assertEquals(headers, HttpHeaders.of("content-type" to "text/plain", "x-a" to "1"))
        assertEquals(headers.hashCode(), HttpHeaders.of("content-type" to "text/plain", "x-a" to "1").hashCode())
        assertNotEquals(headers, HttpHeaders.of("content-type" to "text/plain", "x-a" to "2"))
    }

    @Test
    fun headersCanHaveSeveralValues() {
        val headers = HttpHeaders.Builder().add("Link", "1").add("link", "2").add("Other", "3").build()
        assertEquals(listOf("1", "2"), headers.getAll("LINK"))
        assertEquals(listOf("4"), headers.with("link", "4").getAll("Link"))
        assertEquals(1, headers.without("LINK").size)
        assertEquals(3, headers.size)
        assertEquals(listOf("5"), (headers + HttpHeaders.of("LINK" to "5")).getAll("link"))
        assertEquals("3", (headers + HttpHeaders.of("LINK" to "5"))["Other"])
    }

    @Test
    fun headersBecomeMap() {
        val headers = HttpHeaders.Builder().add("Accept", "image/png").add("X-Id", "7").add("accept", "image/webp").build()
        assertEquals(mapOf("Accept" to "image/png, image/webp", "X-Id" to "7"), headers.toMap())
        assertEquals(emptyMap(), HttpHeaders.Empty.toMap())
    }

    @Test
    fun headersHideSecretsInLogs() {
        val headers = HttpHeaders.of("Authorization" to "Bearer abc", "cookie" to "id=abc", "Accept" to "*/*")
        assertFalse("abc" in headers.toString(), headers.toString())
        assertTrue("*/*" in headers.toString())
    }

    @Test
    fun readsContentRange() {
        assertEquals(ContentRange(0, 500, 1234), ContentRange.parse("bytes 0-499/1234"))
        assertEquals(ContentRange(5, 6, null), ContentRange.parse("bytes 5-5/*"))
        assertEquals(ContentRange(null, null, 1234), ContentRange.parse("bytes */1234"))
        // Some servers write it a little wrong.
        assertEquals(ContentRange(0, 500, 1234), ContentRange.parse(" Bytes=0-499/1234 "))
        for (wrong in listOf("", "bytes", "bytes 0-499", "bytes 5-4/10", "bytes 0-10/10", "bytes a-b/c", "items 0-1/2", "bytes -5/10")) {
            assertNull(ContentRange.parse(wrong), wrong)
        }
    }

    @Test
    fun knowsSize() {
        assertEquals(5, FakeResponse(200, "Content-Length" to "5").fileSize)
        assertEquals(50, FakeResponse(206, "Content-Length" to "5", "Content-Range" to "bytes 0-4/50").fileSize)
        assertNull(FakeResponse(200).fileSize)
        assertNull(FakeResponse(200, "Content-Length" to "-1").fileSize)
        // This would be the size of the compressed form.
        assertNull(FakeResponse(200, "Content-Length" to "5", "Content-Encoding" to "gzip").fileSize)
        assertEquals(5, FakeResponse(200, "Content-Length" to "5", "Content-Encoding" to "identity").fileSize)
    }

    @Test
    fun knowsWhetherServerCanSendParts() {
        assertTrue(FakeResponse(206).acceptsRanges)
        assertTrue(FakeResponse(200, "Accept-Ranges" to "bytes").acceptsRanges)
        assertFalse(FakeResponse(200, "Accept-Ranges" to "none").acceptsRanges)
        assertFalse(FakeResponse(200).acceptsRanges)
        assertFalse(FakeResponse(206, "Content-Encoding" to "br").acceptsRanges)
    }

    @Test
    fun readsType() {
        assertEquals("text/plain", FakeResponse(200, "Content-Type" to "Text/Plain; charset=utf-8").mimeType)
        assertNull(FakeResponse(200, "Content-Type" to "nonsense").mimeType)
        assertNull(FakeResponse(200).mimeType)
    }

    @Test
    fun describesError() {
        val error = FakeResponse(503, "Retry-After" to "7").asKdorException().error
        assertEquals(503, error.httpStatus)
        assertEquals(7000, error.retryAfterMillis)
        assertNull(FakeResponse(503, "Retry-After" to "Wed, 21 Oct 2025 07:28:00 GMT").retryAfterMillis)
        assertNull(FakeResponse(503, "Retry-After" to "-5").retryAfterMillis)
    }

    @Test
    fun encodesAddresses() {
        assertEquals("https://example.com/a%20b/%C3%BC.txt?q=%C3%A4%20b#top", encodeUrl("https://example.com/a b/ü.txt?q=ä b#top"))
        assertEquals("https://example.com/a%20b%2Fc", encodeUrl("https://example.com/a%20b%2Fc"))
        assertEquals("https://example.com/100%25", encodeUrl("https://example.com/100%"))
        assertEquals("https://example.com/%25zz", encodeUrl("https://example.com/%zz"))
        assertEquals("https://example.com/a+b&c=d;e,f(1)", encodeUrl("https://example.com/a+b&c=d;e,f(1)"))
        assertEquals("https://example.com", encodeUrl("https://example.com"))
        assertEquals("https://example.com?q=%22", encodeUrl("https://example.com?q=\""))
        assertEquals("https://[::1]:80/%5B1%5D%F0%9F%98%80", encodeUrl("https://[::1]:80/[1]😀"))
        assertEquals("https://bücher.example/a", encodeUrl("https://bücher.example/a"))
    }

    @Test
    fun copiesRequest() {
        val request = HttpRequest("https://example.com").withHeader("Range", "bytes=0-").withHeader("range", "bytes=5-")
        assertEquals(listOf("bytes=5-"), request.headers.getAll("Range"))
        assertEquals("https://example.com/2", request.copy(url = "https://example.com/2").url)
        assertEquals(request.headers, request.copy(url = "https://example.com/2").headers)
    }
}
