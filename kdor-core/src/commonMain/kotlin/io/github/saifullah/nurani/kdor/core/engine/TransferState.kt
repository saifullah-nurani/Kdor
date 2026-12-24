package io.github.saifullah.nurani.kdor.core.engine

import kotlin.concurrent.Volatile

/**
 * How far a download is, and what is needed to continue it. The engine changes it while it works. Kdor reads it from
 * other threads.
 *
 * @param segments The parts of the file. One part is enough for engines that do not split.
 * @param totalBytes The size of the whole file, or null when it is unknown.
 * @param acceptsRanges Whether the server can send only a part of the file. Without this, a download cannot continue.
 * @param etag Identifies the version of the file on the server.
 * @param lastModified When the file on the server was changed.
 * @param engineData Whatever else an engine has to remember.
 */
public class TransferState(
    segments: List<Segment> = emptyList(),
    totalBytes: Long? = null,
    acceptsRanges: Boolean = false,
    etag: String? = null,
    lastModified: String? = null,
    engineData: String? = null,
) {
    @Volatile
    public var segments: List<Segment> = segments

    @Volatile
    public var totalBytes: Long? = totalBytes

    @Volatile
    public var acceptsRanges: Boolean = acceptsRanges

    @Volatile
    public var etag: String? = etag

    @Volatile
    public var lastModified: String? = lastModified

    @Volatile
    public var engineData: String? = engineData

    public val downloadedBytes: Long get() = segments.sumOf { it.downloadedBytes }

    /** A copy that does not change any more. */
    public fun snapshot(): TransferState =
        TransferState(segments.map { it.snapshot() }, totalBytes, acceptsRanges, etag, lastModified, engineData)

    public fun clear() {
        segments = emptyList()
        totalBytes = null
        acceptsRanges = false
        etag = null
        lastModified = null
        engineData = null
    }
}

/**
 * A part of a file. Only one connection at a time may work on it.
 *
 * @property start The position of the first byte in the file.
 * @param end The position after the last byte, or null when the size of the file is unknown.
 * @param downloadedBytes How much of this part is in the file already, counted from [start].
 */
public class Segment(
    public val start: Long,
    end: Long?,
    downloadedBytes: Long = 0,
) {
    init {
        require(start >= 0 && downloadedBytes >= 0 && (end == null || start + downloadedBytes <= end)) {
            "Not a valid part of a file: start $start, end $end, downloaded $downloadedBytes"
        }
    }

    @Volatile
    public var end: Long? = end

    @Volatile
    public var downloadedBytes: Long = downloadedBytes

    /** Where the next byte belongs. */
    public val position: Long get() = start + downloadedBytes

    public val isComplete: Boolean get() = position == end

    internal fun snapshot() = Segment(start, end, downloadedBytes)

    override fun toString(): String = "Segment($start..<${end ?: ""}, $downloadedBytes)"
}
