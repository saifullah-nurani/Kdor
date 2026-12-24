package io.github.saifullah.nurani.kdor.internal

import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.NetworkStatus
import io.github.saifullah.nurani.kdor.core.engine.TransferState
import io.github.saifullah.nurani.kdor.core.file.WritableFile
import io.github.saifullah.nurani.kdor.core.store.DownloadRecord
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.concurrent.Volatile
import kotlin.time.ComparableTimeMark
import kotlin.time.TimeSource

/**
 * A download inside of [DefaultKdor]. Only its command loop changes an entry. What is volatile is also used by the
 * coroutine that downloads and by the [RecordWriter].
 */
internal class Entry(
    download: Download,
    val transfer: TransferState,
    address: String?,
    timeSource: TimeSource.WithComparableMarks,
) {
    val id: String = download.id

    val state = MutableStateFlow(download)

    /** The states of tasks that were created with an id that existed already. They show the same. */
    val mirrors = mutableListOf<MutableStateFlow<Download>>()

    @Volatile
    var address: String? = address

    /** The file while an engine writes to it. */
    @Volatile
    var openFile: WritableFile? = null

    @Volatile
    var isRemoved = false

    @Volatile
    var isSaveWaiting = false

    /** Not null from the start of a run until everything of it has ended, which can be a moment after a pause. */
    var run: Run? = null

    var retryTimer: Job? = null

    /** To find out whether a run has brought something new. */
    var bytesAtLastError = 0L

    val speed = SpeedMeter(timeSource)

    val download: Download get() = state.value

    fun toRecord() = DownloadRecord(download, transfer.snapshot(), address)

    /** One try to download. */
    class Run {
        lateinit var job: Job

        /** We have stopped it, so its end is not an error. */
        @Volatile
        var isStopped = false

        /** The last network that we know of. */
        var network: NetworkStatus? = null

        /** Not null after the network has changed, until we know that the connection has survived it. */
        var doubt: Doubt? = null
    }

    /** What has arrived when. */
    class Doubt(val since: ComparableTimeMark, var bytes: Long, var lastArrival: ComparableTimeMark = since)
}
