package io.github.saifullah.nurani.kdor.core.store

import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadError
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadPriority
import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.FileConflict
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.core.engine.Segment
import io.github.saifullah.nurani.kdor.core.engine.TransferState
import io.github.saifullah.nurani.kdor.core.hash.Checksum
import io.github.saifullah.nurani.kdor.core.http.HttpMethod
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DownloadRecordTest {

    @Test
    fun savesEverything() {
        val request = DownloadRequest("https://example.com/a.zip") {
            id = "my id"
            fileName = "ü \"1\".zip"
            destination = Destination.PublicDownloads("Folder")
            ifFileExists = FileConflict.Overwrite
            method = HttpMethod.POST
            header("X-A", "1")
            body = byteArrayOf(0, -1, 5)
            connections = 3
            priority = DownloadPriority.High
            network = NetworkRequirement.Unmetered
            checksum = Checksum.md5("900150983cd24fb0d6963f7d28e17f72")
            title = "Title\nwith two lines"
            tag = "tag"
            metadata["key"] = "value"
            showNotification = false
        }
        val transfer = TransferState(
            listOf(Segment(0, 100, 40), Segment(100, null, 5)), 200, true, "\"etag\"", "yesterday", "resume",
        )
        val download = Download(
            "my id", request, DownloadStatus.Retrying, "ü.zip", "application/zip", file = "/path", downloadedBytes = 45, totalBytes = 200,
            bytesPerSecond = 10, error = DownloadError(DownloadErrorCode.HttpStatus, "busy", 503, 1000), attempt = 2,
            createdAtMillis = 5, finishedAtMillis = 6,
        )
        val text = DownloadRecord(download, transfer, "address").encode()
        assertEquals(1, text.lines().size)

        val loaded = assertNotNull(DownloadRecord.decodeOrNull(text))
        // The path can change and the speed and the attempts are over, so they are not saved. The request has no equals().
        val expected = download.copy(file = null, bytesPerSecond = 0, attempt = 0, request = loaded.download.request)
        assertEquals(expected, loaded.download)
        assertEquals("address", loaded.address)
        assertEquals("Segment(0..<100, 40), Segment(100..<, 5)", loaded.transfer.segments.joinToString())
        assertEquals(200, loaded.transfer.totalBytes)
        assertEquals(true, loaded.transfer.acceptsRanges)
        assertEquals("\"etag\"", loaded.transfer.etag)
        assertEquals("yesterday", loaded.transfer.lastModified)
        assertEquals("resume", loaded.transfer.engineData)

        val copy = loaded.download.request
        assertEquals(request.url, copy.url)
        assertEquals(request.id, copy.id)
        assertEquals(request.fileName, copy.fileName)
        assertEquals(request.destination, copy.destination)
        assertEquals(request.ifFileExists, copy.ifFileExists)
        assertEquals(request.method, copy.method)
        assertEquals(request.headers, copy.headers)
        assertContentEquals(request.body, copy.body)
        assertEquals(request.connections, copy.connections)
        assertEquals(request.priority, copy.priority)
        assertEquals(request.network, copy.network)
        assertEquals(request.checksum, copy.checksum)
        assertEquals(request.title, copy.title)
        assertEquals(request.tag, copy.tag)
        assertEquals(request.metadata, copy.metadata)
        assertEquals(request.showNotification, copy.showNotification)
    }

    @Test
    fun readsOlderAndNewerVersions() {
        val old = DownloadRecord.decodeOrNull("""{"id":"1","request":{"url":"https://example.com"}}""")
        assertEquals(DownloadStatus.Paused, old?.download?.status)
        val new = DownloadRecord.decodeOrNull(
            """{"id":"1","request":{"url":"https://example.com","priority":"Extreme","new":1},"status":"Dreaming","new":{"a":[]}}""",
        )
        assertEquals(DownloadStatus.Paused, new?.download?.status)
        assertEquals(DownloadPriority.Normal, new?.download?.request?.priority)
    }

    @Test
    fun ignoresBrokenText() {
        val broken = listOf(
            "", "nonsense", "{", "{}", "[]", """{"id":"1"}""", """{"id":"1","request":{"url":""}}""",
            """{"id":"1","request":{"url":"https://example.com"},"transfer":{"segments":[{"start":5,"end":2}]}}""",
            """{"id":"1","request":{"url":"https://example.com","checksum":{"algorithm":"MD5","value":"1"}}}""",
        )
        for (text in broken) assertNull(DownloadRecord.decodeOrNull(text), text)
    }
}
