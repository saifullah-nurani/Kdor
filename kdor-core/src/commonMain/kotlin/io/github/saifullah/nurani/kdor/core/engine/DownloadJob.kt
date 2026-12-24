package io.github.saifullah.nurani.kdor.core.engine

import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.KdorLogger
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.core.file.WritableFile
import io.github.saifullah.nurani.kdor.core.http.HttpHeader
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import io.github.saifullah.nurani.kdor.core.http.Timeouts
import io.github.saifullah.nurani.kdor.core.http.encodeUrl

/**
 * One run of a download, as an engine sees it. Kdor implements this.
 *
 * An engine that starts from the beginning goes through these steps: [httpRequest], [prepare], [inspect], [begin],
 * [openFile]. While it writes, it keeps [state] up to date.
 */
public interface DownloadJob {

    /** The download as it was when this run started. */
    public val download: Download

    public val options: TransferOptions

    /**
     * How far the download is. In the beginning it contains what the last run left, or nothing. Kdor saves it from time
     * to time and shows it as progress.
     *
     * The last run can also have been one of another engine, when an app changes its engine. Call [startOver] when you
     * cannot use what is in here.
     */
    public val state: TransferState

    public val logger: KdorLogger

    /** Lets the interceptors change [request]. Call this for each request. */
    public suspend fun prepare(request: HttpRequest): HttpRequest

    /** Shows an answer to the interceptors, which can refuse it. Call this for each answer, before reading the body. */
    public suspend fun inspect(response: ResponseHead)

    /**
     * Call this once for a download that starts from the beginning, when the server has accepted it. Kdor then chooses
     * the file name, checks the free space and creates the file.
     *
     * @param totalBytes The size of the whole file, or null when the server does not say it.
     */
    public suspend fun begin(response: ResponseHead, totalBytes: Long?)

    /** Opens the file that [begin] has created, in this run or in an earlier one. The engine closes it. */
    public suspend fun openFile(): WritableFile

    /** Whether there is a speed limit at the moment. */
    public val hasSpeedLimit: Boolean

    /** Waits when a speed limit is set. Call this after [byteCount] bytes have arrived. */
    public suspend fun throttle(byteCount: Int)

    /** Deletes what was downloaded and clears [state], because it is of no use any more. Then [begin] again. */
    public suspend fun startOver()

    /**
     * For engines that download into a file of their own: takes over the complete file at [path]. Call [begin] before.
     */
    public suspend fun importFile(path: String)
}

/**
 * How a download is done.
 *
 * @property connections Into how many parts a file may be split.
 * @property minSegmentBytes A file is not split into parts that are smaller than this.
 * @property bufferBytes How much is read at once.
 * @property headers Sent with every download. The headers of a request win.
 * @property network Which network may be used. Kdor takes care of it, unless the engine
 * [runs outside of the app][DownloadEngine.runsOutsideApp].
 */
public class TransferOptions(
    public val connections: Int = 1,
    public val minSegmentBytes: Long = 1024 * 1024,
    public val bufferBytes: Int = 64 * 1024,
    public val timeouts: Timeouts = Timeouts(),
    public val headers: HttpHeaders = HttpHeaders.Empty,
    public val network: NetworkRequirement = NetworkRequirement.Any,
) {
    init {
        require(connections >= 1) { "A download needs at least one connection" }
        require(minSegmentBytes >= 1) { "minSegmentBytes must be positive" }
        require(bufferBytes >= 1024) { "The buffer needs at least 1024 bytes" }
    }
}

/** The request for the whole file of this download, with all headers that were set for it. */
public fun DownloadJob.httpRequest(): HttpRequest {
    val request = download.request
    return HttpRequest(
        url = encodeUrl(request.url),
        method = request.method,
        // A compressed answer has another size than the file, and it cannot be continued in the middle.
        headers = HttpHeaders.of(HttpHeader.ACCEPT_ENCODING to "identity") + options.headers + request.headers,
        body = request.body,
        timeouts = options.timeouts,
    )
}
