package io.github.saifullah.nurani.kdor.core.engine

import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.HttpResponse

/**
 * Gets the bytes of a download into its file. This is the part of Kdor that knows the network.
 *
 * There are two ways to make one:
 * - Inherit from [StreamingDownloadEngine] to use another HTTP client. You only send a request and read the answer.
 *   Continuing, splitting and everything else is done for you.
 * - Implement this interface when something else does the whole transfer, for example a system service or another
 *   protocol such as FTP.
 */
public interface DownloadEngine {

    /** For logs, for example "OkHttp". */
    public val name: String

    /**
     * True when the system does the transfers, even while the app is not running, and gives us its files in the end
     * ([DownloadJob.importFile]). Kdor then starts all downloads at once, because it cannot start the next one while the app
     * sleeps, and reserves no space for them.
     */
    public val runsOutsideApp: Boolean get() = false

    /**
     * Downloads [job] and returns when its file is complete.
     *
     * Kdor cancels the coroutine when the download has to stop. The engine then lets go of the connection. What it
     * wrote down in [DownloadJob.state] is there again when the download continues, also after a restart of the app.
     *
     * @throws Exception when it does not work. Kdor decides if and when it tries again, so an engine does not have to.
     */
    public suspend fun download(job: DownloadJob)

    /** The download with this [id] is cancelled or removed. Delete what the engine keeps for it outside of [DownloadJob.state]. */
    public suspend fun discard(id: String) {}

    /**
     * The device has lost its network or is in another one. Open new connections from now on, because those that are kept
     * for later are probably dead, and a request on them gets no answer. Leave the running downloads alone, they may still
     * work. When they do not, Kdor starts them again.
     */
    public fun networkChanged() {}

    /** Kdor is closed. Let go of connections and threads. */
    public fun close() {}
}

/**
 * Base class for engines on top of an HTTP client. You implement [execute]. In return you get downloads that continue
 * where they stopped, use several connections, notice when the file on the server has changed, and respect the speed limit.
 */
public abstract class StreamingDownloadEngine : DownloadEngine {

    /**
     * Whether the server has to wait when the body is not read fast enough. That is how a speed limit works.
     *
     * Return false for a client that keeps everything that arrives in memory. When there is a speed limit, Kdor then asks
     * for small pieces of the file, one after the other. This needs a server that can send parts.
     */
    public open val slowsServerDown: Boolean get() = true

    /**
     * Sends [request] and calls [block] as soon as the status and the headers are there. The body is read inside [block].
     * After [block], also when it fails or is cancelled, the connection has to be closed or given back.
     *
     * - Follow redirects, and leave out `Authorization` and `Cookie` when they lead to another server.
     * - Do not throw for a status like 404. [block] looks at it.
     * - Reading has to stop when the coroutine is cancelled, even when no data arrives.
     * - Throw when the body ends too early.
     */
    public abstract suspend fun <T> execute(request: HttpRequest, block: suspend (HttpResponse) -> T): T

    override suspend fun download(job: DownloadJob) {
        SegmentedTransfer(this, job).run()
    }
}
