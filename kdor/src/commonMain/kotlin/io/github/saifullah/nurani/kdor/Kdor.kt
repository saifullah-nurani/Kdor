package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadController
import io.github.saifullah.nurani.kdor.core.DownloadListener
import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.internal.DefaultKdor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Creates a download manager. It works without any setting, and each part of it can be replaced:
 *
 * ```kotlin
 * val kdor = Kdor {
 *     engine = OkHttpEngine(client)
 *     settings = KdorSettings(maxConcurrentDownloads = 2)
 *     interceptors += TokenInterceptor(session)
 * }
 * ```
 *
 * Keep one for the whole app. Downloads from an earlier start of the app are loaded and continue by themselves.
 *
 * @throws IllegalStateException when there is one with the same [KdorConfig.name] already
 */
public fun Kdor(configure: KdorConfig.() -> Unit = {}): Kdor = DefaultKdor(KdorConfig().apply(configure))

/**
 * Downloads files, several at a time, and remembers them. Create one with the function of the same name.
 *
 * All functions can be called from any thread. They do not wait, except for those that are marked with `suspend`.
 */
public interface Kdor : DownloadController {

    /** All downloads, in the order in which they were added. Empty for a moment after the start, see [awaitLoaded]. */
    public val downloads: StateFlow<List<Download>>

    /** What users like to change. A new value counts at once. */
    public var settings: KdorSettings

    /**
     * Adds a download. It starts as soon as it is its turn.
     *
     * @throws IllegalStateException when this Kdor is closed
     */
    public fun enqueue(request: DownloadRequest): DownloadTask

    /** Adds a download of [url]. */
    public fun enqueue(url: String, configure: DownloadRequest.Builder.() -> Unit = {}): DownloadTask =
        enqueue(DownloadRequest(url, configure))

    /** Follows one download. The value is null while there is none with this [id]. */
    public fun observe(id: String): Flow<Download?>

    /** Waits until the downloads from the last start of the app are loaded, which usually takes some milliseconds. */
    public suspend fun awaitLoaded()

    /** Pauses all downloads, or those with this [tag]. */
    public fun pauseAll(tag: String? = null)

    /** Continues all downloads that are paused or have failed, or those of them with this [tag]. */
    public fun resumeAll(tag: String? = null)

    /** Cancels all downloads that are not finished, or those of them with this [tag]. */
    public fun cancelAll(tag: String? = null)

    /** Takes all finished downloads out of the list. The files stay, unless [deleteFiles] is set. */
    public fun removeFinished(deleteFiles: Boolean = false)

    public fun addListener(listener: DownloadListener)

    public fun removeListener(listener: DownloadListener)

    /**
     * Stops everything and lets go of all connections. Unfinished downloads continue with the next Kdor of this name.
     * An app that keeps its Kdor until the end does not have to call this.
     */
    public fun close()
}

/** One download that you have added. */
public interface DownloadTask {
    public val id: String

    public val state: StateFlow<Download>

    public fun pause()

    public fun resume()

    public fun cancel()

    /** See [Kdor.remove]. */
    public fun remove(deleteFile: Boolean = false)

    /**
     * Waits until the download is complete. While it is paused, this waits as well.
     *
     * @throws KdorException when it fails or is cancelled
     */
    public suspend fun await(): Download
}

/**
 * @property maxConcurrentDownloads How many files are downloaded at the same time. The others wait.
 * @property connectionsPerDownload Into how many parts a big file is split. More can be faster when a server limits the
 * speed of each connection.
 * @property network Which network downloads need when they do not say it themselves.
 * @property speedLimit Bytes per second for all downloads together, or null for no limit.
 */
public data class KdorSettings(
    public val maxConcurrentDownloads: Int = 3,
    public val connectionsPerDownload: Int = 4,
    public val network: NetworkRequirement = NetworkRequirement.Any,
    public val speedLimit: Long? = null,
) {
    init {
        require(maxConcurrentDownloads >= 1) { "At least one download has to run" }
        require(connectionsPerDownload >= 1) { "A download needs at least one connection" }
        require(speedLimit == null || speedLimit > 0) { "The speed limit must be positive, or null for none" }
    }
}
