package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadInterceptor
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Completed
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Failed
import io.github.saifullah.nurani.kdor.core.FileConflict
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.file.FileNameResolver
import io.github.saifullah.nurani.kdor.core.hash.Checksum
import io.github.saifullah.nurani.kdor.core.hash.HashAlgorithm
import io.github.saifullah.nurani.kdor.core.hash.hash
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import io.github.saifullah.nurani.kdor.core.store.InMemoryDownloadStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Names, checks and problems of files. */
class FilesTest : KdorTest() {

    @Test
    fun takesNameAndTypeFromServer() = test {
        engine.headers = HttpHeaders.of("Content-Disposition" to "attachment; filename=\"Report 1.pdf\"", "Content-Type" to "application/pdf")
        add("a")
        assertEquals("Report 1.pdf", kdor.find("a")?.fileName)
        assertEquals("application/pdf", kdor.find("a")?.mimeType)
        finish("a")
        assertEquals("memory:/Report 1.pdf", kdor.find("a")?.file)
    }

    @Test
    fun guessesTypeWhenServerDoesNotKnowIt() = test {
        engine.headers = HttpHeaders.of("Content-Type" to "application/octet-stream")
        add("a") { fileName = "film.mp4" }
        add("b") { fileName = "film.unknown" }
        assertEquals("video/mp4", kdor.find("a")?.mimeType)
        assertEquals("application/octet-stream", kdor.find("b")?.mimeType)
    }

    @Test
    fun appCanChooseName() = test({ fileNameResolver = FileNameResolver { request, _ -> "${request.tag}.txt" } }) {
        add("a") { tag = "chosen" }
        finish("a")
        assertEquals("memory:/chosen.txt", kdor.find("a")?.file)
    }

    @Test
    fun severalKdorsCanUseSameIds() = test {
        add("a")
        val first = kdor
        engine = FakeEngine()
        store = InMemoryDownloadStore()
        start { name = "other" }
        add("a")
        assertEquals(setOf("test/a.part", "other/a.part"), storage.addresses)
        first.close()
        finish("a")
        assertComplete("a")
    }

    @Test
    fun treatsExistingFilesAsWanted() = test {
        fun file(id: String, conflict: FileConflict) {
            add(id) {
                fileName = "same.bin"
                destination = Destination.PublicDownloads("folder")
                ifFileExists = conflict
            }
        }
        file("first", FileConflict.Fail)
        finish("first")
        file("renamed", FileConflict.Rename)
        finish("renamed")
        file("overwritten", FileConflict.Overwrite)
        finish("overwritten")
        file("refused", FileConflict.Fail)
        assertStatus("first" to Completed, "renamed" to Completed, "overwritten" to Completed, "refused" to Failed)
        assertEquals("same.bin (1)", kdor.find("renamed")?.fileName)
        assertEquals("same.bin", kdor.find("overwritten")?.fileName)
        assertEquals(DownloadErrorCode.FileExists, kdor.find("refused")?.error?.code)
        assertEquals(setOf("public/folder/same.bin", "public/folder/same.bin (1)"), storage.addresses)
    }

    @Test
    fun acceptsRightChecksum() = test {
        for (algorithm in HashAlgorithm.entries) {
            add(algorithm.name) { checksum = Checksum(algorithm, FakeEngine.CONTENT.hash(algorithm)) }
            finish(algorithm.name)
            assertComplete(algorithm.name)
        }
    }

    @Test
    fun refusesWrongChecksum() = test {
        add("a") { checksum = Checksum.sha256("0".repeat(64)) }
        finish("a")
        assertEquals(DownloadErrorCode.ChecksumMismatch, kdor.find("a")?.error?.code)
        assertEquals(emptySet(), storage.addresses)
        // There is nothing worth keeping, so another try starts from the beginning.
        kdor.resume("a")
        work()
        assertEquals(listOf(0L, 0L), engine.starts)
    }

    private class Recorder : DownloadInterceptor {
        val files = mutableListOf<String>()
        val statuses = mutableListOf<Int>()
        var refuses = false

        override suspend fun onRequest(download: Download, request: HttpRequest) = request.withHeader("X-Name", download.displayName)

        override suspend fun onResponse(download: Download, response: ResponseHead) {
            statuses += response.status
        }

        override suspend fun onFileReady(download: Download, file: String) {
            files += "$file ${download.fileName} ${download.status} ${download.downloadedBytes}"
            if (refuses) throw KdorException(DownloadErrorCode.Rejected, "This is a virus")
        }
    }

    @Test
    fun interceptorsSeeEverything() {
        val recorder = Recorder()
        val second = object : DownloadInterceptor {
            override suspend fun onRequest(download: Download, request: HttpRequest) =
                request.withHeader("X-Name", request.headers["X-Name"] + "!")
        }
        test({
            interceptors += recorder
            interceptors += second
        }) {
            add("a")
            finish("a")
            assertEquals("a.bin!", engine.requests.single().headers["X-Name"])
            assertEquals(listOf(200), recorder.statuses)
            assertEquals(listOf("memory:test/a.part a.bin Finishing 100"), recorder.files)
            assertComplete("a")

            recorder.refuses = true
            add("b")
            finish("b")
            assertEquals(DownloadErrorCode.Rejected, kdor.find("b")?.error?.code)
            assertEquals(setOf("/a.bin"), storage.addresses)
        }
    }

    @Test
    fun reservesSpaceOnlyOnce() = test {
        add("a")
        assertEquals(listOf<Long?>(100L), storage.createdSizes)
        kdor.close()
        work()
        // This engine has a file of its own, so ours stays empty until the end.
        engine = FakeEngine(runsOutsideApp = true)
        start()
        add("b")
        assertEquals(listOf(100L, null), storage.createdSizes)
    }

    @Test
    fun checksFreeSpaceFirst() = test {
        storage.freeBytes = 99
        add("a")
        assertEquals(DownloadErrorCode.NoSpace, kdor.find("a")?.error?.code)
        assertEquals(emptySet(), storage.addresses)
        // The user has deleted something.
        storage.freeBytes = 100
        kdor.resume("a")
        work()
        finish("a")
        assertComplete("a")
    }

    @Test
    fun problemOfDiskIsNoProblemOfNetwork() = test {
        storage.error = RuntimeException("Input/output error")
        add("a")
        val error = kdor.find("a")?.error
        assertEquals(DownloadErrorCode.Storage, error?.code)
        assertEquals("RuntimeException: Input/output error", error?.message)
        passTime(100_000)
        assertEquals(listOf("a"), engine.runs)
    }

    @Test
    fun knowsSizeInTheEnd() = test {
        engine.totalBytes = null
        add("a")
        passTime(500)
        assertEquals(40, kdor.find("a")?.downloadedBytes)
        assertNull(kdor.find("a")?.totalBytes)
        assertNull(kdor.find("a")?.progress)
        finish("a")
        assertEquals(100, kdor.find("a")?.totalBytes)
        assertEquals(1f, kdor.find("a")?.progress)
    }
}
