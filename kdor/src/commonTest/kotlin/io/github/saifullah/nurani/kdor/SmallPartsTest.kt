package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.DownloadController
import io.github.saifullah.nurani.kdor.internal.SpeedMeter
import io.github.saifullah.nurani.kdor.internal.fileKey
import io.github.saifullah.nurani.kdor.internal.folderNames
import io.github.saifullah.nurani.kdor.internal.numberedNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

object NoController : DownloadController {
    override val name = "none"
    override fun find(id: String) = null
    override fun pause(id: String) = Unit
    override fun resume(id: String) = Unit
    override fun cancel(id: String) = Unit
    override fun remove(id: String, deleteFile: Boolean) = Unit
}

class SmallPartsTest {

    @Test
    fun measuresSpeed() {
        val time = TestTimeSource()
        val meter = SpeedMeter(time)
        meter.reset(1000)
        var bytes = 1000L
        repeat(10) {
            time += 500.milliseconds
            bytes += 500
            assertEquals(1000, meter.update(bytes))
        }
        // Three times as fast. After three seconds the old speed is forgotten.
        repeat(6) {
            time += 500.milliseconds
            bytes += 1500
            assertTrue(meter.update(bytes) in 1000..3000)
        }
        assertEquals(3000, meter.update(bytes))
        repeat(7) {
            time += 500.milliseconds
            meter.update(bytes)
        }
        assertEquals(0, meter.update(bytes))
        // It starts from the beginning.
        assertEquals(0, meter.update(10))
    }

    @Test
    fun numbersNames() {
        assertEquals(listOf("a.jpg", "a (1).jpg", "a (2).jpg"), numberedNames("a.jpg").take(3).toList())
        assertEquals("a (1).tar.gz", numberedNames("a.tar.gz").elementAt(1))
        assertEquals("a (1)", numberedNames("a").elementAt(1))
        assertEquals(".hidden (1)", numberedNames(".hidden").elementAt(1))
        assertEquals("a.b (1).c", numberedNames("a.b.c").elementAt(1))
    }

    @Test
    fun foldersStayInside() {
        assertEquals(listOf("a", "b", "c"), folderNames("/a//b/../c/"))
        assertEquals(listOf("a", "b"), folderNames("..\\a\\.\\b"))
        assertEquals(emptyList(), folderNames("../.."))
        assertEquals(emptyList(), folderNames(""))
    }

    @Test
    fun anyIdCanBeFileName() {
        assertEquals("episode-5_a", fileKey("episode-5_a"))
        for (id in listOf("A", "a/b", "../a", "ü", "a.b", " ", "a".repeat(65))) {
            val key = fileKey(id)
            assertTrue(key.length == 64 && key.all { it in "0123456789abcdef" }, "$id: $key")
        }
        // Some file systems see no difference between these two.
        assertNotEquals(fileKey("a").lowercase(), fileKey("A").lowercase())
    }
}
