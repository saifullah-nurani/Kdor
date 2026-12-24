package io.github.saifullah.nurani.kdor.core.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class SegmentsTest {

    @Test
    fun segmentsCoverWholeFile() {
        for (total in listOf(0L, 1, 99, 100, 101, 399, 400, 401, 1000, 10_000_000_019)) {
            for (connections in listOf(1, 2, 3, 7, 16)) {
                val segments = planSegments(total, connections, minSegmentBytes = 100)
                assertEquals(0, segments.first().start)
                assertEquals(total, segments.last().end)
                segments.zipWithNext { a, b -> assertEquals(a.end, b.start) }
                assertEquals((total / 100).coerceIn(1, connections.toLong()), segments.size.toLong(), "$total bytes, $connections connections")
            }
        }
    }

    @Test
    fun doesNotSplitUnknownSize() {
        assertEquals("[Segment(0..<, 0)]", planSegments(null, 8, 1).toString())
    }

    @Test
    fun snapshotDoesNotChange() {
        val state = TransferState(listOf(Segment(0, 10)), totalBytes = 10)
        val snapshot = state.snapshot()
        state.segments.single().downloadedBytes = 10
        state.totalBytes = 11
        assertEquals(0, snapshot.downloadedBytes)
        assertEquals(10, snapshot.totalBytes)
        assertEquals(10, state.downloadedBytes)
        assertEquals(true, state.segments.single().isComplete)
    }
}
