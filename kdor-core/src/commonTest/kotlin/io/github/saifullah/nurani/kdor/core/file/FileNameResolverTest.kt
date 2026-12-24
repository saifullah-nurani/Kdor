package io.github.saifullah.nurani.kdor.core.file

import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.http.FakeResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileNameResolverTest {

    private fun resolve(url: String, disposition: String? = null, type: String? = null, answeredBy: String = url, fileName: String? = null): String {
        val headers = listOfNotNull(disposition?.let { "Content-Disposition" to it }, type?.let { "Content-Type" to it })
        val request = DownloadRequest(url) { this.fileName = fileName }
        return DefaultFileNameResolver().resolve(request, FakeResponse(200, *headers.toTypedArray(), url = answeredBy))
    }

    @Test
    fun takesNameFromAddress() {
        assertEquals("photo.jpg", resolve("https://example.com/files/photo.jpg"))
        assertEquals("my photo.jpg", resolve("https://example.com/my%20photo.jpg?size=big/small#top"))
        assertEquals("files", resolve("https://example.com/files/"))
        assertEquals("archive.tar.gz", resolve("https://example.com/archive.tar.gz", type = "application/gzip"))
        assertEquals("日本.txt", resolve("https://example.com/%E6%97%A5%E6%9C%AC.txt"))
        assertEquals("100%.txt", resolve("https://example.com/100%.txt"))
        assertEquals("download", resolve("https://example.com"))
        assertEquals("download", resolve("https://example.com/?file=5"))
    }

    @Test
    fun takesNameAfterRedirect() {
        assertEquals("real.zip", resolve("https://example.com/latest", answeredBy = "https://cdn.example.com/real.zip?token=a.b"))
        assertEquals("latest", resolve("https://example.com/latest", answeredBy = "https://cdn.example.com/"))
    }

    @Test
    fun addsMissingEnding() {
        assertEquals("report.pdf", resolve("https://example.com/report", type = "application/pdf"))
        assertEquals("report.pdf", resolve("https://example.com/report", type = "Application/PDF; charset=utf-8"))
        assertEquals("Version 2.0 of the plan.pdf", resolve("https://example.com/Version%202.0%20of%20the%20plan", type = "application/pdf"))
        assertEquals("export.csv", resolve("https://example.com/export.php?id=5", type = "text/csv"))
        assertEquals("export.php", resolve("https://example.com/export.php?id=5"))
        assertEquals("data", resolve("https://example.com/data", type = "application/octet-stream"))
        assertEquals("song.mp3", resolve("https://example.com/song.mp3", type = "audio/mpeg"))
    }

    @Test
    fun takesNameFromServer() {
        fun named(disposition: String) = resolve("https://example.com/address.bin", disposition)
        assertEquals("report.pdf", named("attachment; filename=\"report.pdf\""))
        assertEquals("report.pdf", named("attachment; filename=report.pdf"))
        assertEquals("report.pdf", named("attachment;FileName = \"report.pdf\" ; size=5"))
        assertEquals("a;b=c.txt", named("attachment; filename=\"a;b=c.txt\""))
        assertEquals("with _quotes_.txt", named("attachment; filename=\"with \\\"quotes\\\".txt\""))
        assertEquals("my file.txt", named("attachment; filename=\"my%20file.txt\""))
        assertEquals("€ rates.txt", named("attachment; filename=\"rates.txt\"; filename*=UTF-8''%e2%82%ac%20rates.txt"))
        assertEquals("£ rates.txt", named("attachment; filename*=iso-8859-1'en'%A3%20rates.txt"))
        // The bytes of "über" in UTF-8, read as Latin-1. This is how most servers send it.
        assertEquals("über.txt", named("attachment; filename=\"\u00c3\u00bcber.txt\""))
        assertEquals("café.txt", named("attachment; filename=\"caf\u00e9.txt\""))
    }

    @Test
    fun takesAddressWhenServerSendsNoName() {
        for (disposition in listOf("inline", "attachment", "attachment; filename=\"\"", "attachment; filename", ";", "")) {
            assertEquals("address.bin", resolve("https://example.com/address.bin", disposition), disposition)
        }
    }

    @Test
    fun neverLeavesFolder() {
        val names = listOf("../../etc/passwd", "/etc/passwd", "..\\..\\passwd", "C:\\temp\\passwd", "%2e%2e%2fpasswd", "a/../passwd")
        for (name in names) {
            assertEquals("passwd", resolve("https://example.com/a.bin", "attachment; filename=\"$name\""), name)
        }
        val others = listOf(
            resolve("https://example.com/%2e%2e%2f%2e%2e%2fpasswd"),
            resolve("https://example.com/a.bin", "attachment; filename=\"..\""),
            resolve("https://example.com/a.bin", "attachment; filename*=UTF-8''..%2F..%2Fpasswd"),
            resolve("https://example.com/a.bin", fileName = "../../passwd"),
            resolve("https://example.com/a.bin", fileName = ".."),
        )
        for (name in others) assertTrue('/' !in name && '\\' !in name && name != "..", name)
    }

    @Test
    fun ownNameWins() {
        val url = "https://example.com/a.bin"
        assertEquals("My name", resolve(url, "attachment; filename=\"b.bin\"", "text/plain", fileName = "My name"))
        assertEquals("a_b_c_.txt", resolve(url, fileName = "a/b:c?.txt"))
    }

    @Test
    fun cleansNames() {
        assertEquals("a_b.txt", cleanFileName("a\u0000b.txt"))
        assertEquals("name", cleanFileName("  name. . "))
        assertEquals("download", cleanFileName("???"))
        assertEquals("download", cleanFileName(" "))
        // A sign that turns the direction of the text around makes "exe.txt" out of "txt.exe".
        assertEquals("photo_gpj.exe", cleanFileName("photo\u202Egpj.exe"))
        assertEquals(".hidden", cleanFileName(".hidden"))
    }

    @Test
    fun shortensLongNames() {
        for (letter in listOf("a", "ä", "日", "😀")) {
            val name = cleanFileName(letter.repeat(300) + ".jpeg")
            assertTrue(name.encodeToByteArray().size in 190..200, "$letter: ${name.encodeToByteArray().size}")
            assertTrue(name.endsWith("$letter.jpeg"), name)
            assertEquals("", name.removeSuffix(".jpeg").replace(letter, ""))
        }
    }

    @Test
    fun knowsTypes() {
        assertEquals("video/mp4", MimeTypes.fromFileName("Film.MP4"))
        assertEquals(null, MimeTypes.fromFileName("file.unknown-type"))
        assertEquals(null, MimeTypes.fromFileName("mp4"))
        assertEquals("apk", MimeTypes.extension("application/vnd.android.package-archive"))
        assertEquals("jpg", MimeTypes.extension("image/jpeg"))
    }
}
