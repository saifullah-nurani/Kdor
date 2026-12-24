package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.BandwidthLimiter
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadInterceptor
import io.github.saifullah.nurani.kdor.core.DownloadNotifier
import io.github.saifullah.nurani.kdor.core.ExponentialBackoff
import io.github.saifullah.nurani.kdor.core.KdorDsl
import io.github.saifullah.nurani.kdor.core.KdorLogger
import io.github.saifullah.nurani.kdor.core.NetworkMonitor
import io.github.saifullah.nurani.kdor.core.RetryPolicy
import io.github.saifullah.nurani.kdor.core.SteadyBandwidthLimiter
import io.github.saifullah.nurani.kdor.core.engine.DownloadEngine
import io.github.saifullah.nurani.kdor.core.file.DefaultFileNameResolver
import io.github.saifullah.nurani.kdor.core.file.DownloadStorage
import io.github.saifullah.nurani.kdor.core.file.FileNameResolver
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.Timeouts
import io.github.saifullah.nurani.kdor.core.store.DownloadStore
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** The parts of a [Kdor]. Everything has a default, and everything can be replaced by a class of your own. */
@KdorDsl
public class KdorConfig internal constructor() {

    /** Only needed for more than one Kdor in an app. Each name has its own list of downloads. */
    public var name: String = "default"

    /** The settings at the start. They can change later, see [Kdor.settings]. */
    public var settings: KdorSettings = KdorSettings()

    /** Talks to the server. By default HttpURLConnection on Android and URLSession on iOS. */
    public var engine: DownloadEngine by default { defaultEngine() }

    /** Writes the files. */
    public var storage: DownloadStorage by default { SystemDownloadStorage() }

    /** Remembers the downloads. */
    public var store: DownloadStore by default { FileDownloadStore(name) }

    /** What notifications say. Only used by the default [notifier] and [background]. */
    public var texts: NotificationTexts = NotificationTexts()

    /** Shows the notifications. [DownloadNotifier.None] turns them off. */
    public var notifier: DownloadNotifier by default { SystemDownloadNotifier(texts) }

    /** Keeps the app alive while something is downloaded. */
    public var background: BackgroundExecution by default { SystemBackgroundExecution(texts) }

    /** Knows whether there is a network. */
    public var networkMonitor: NetworkMonitor by default { SystemNetworkMonitor() }

    /** Decides what happens after an error. */
    public var retryPolicy: RetryPolicy = ExponentialBackoff()

    /** Chooses the names of files. */
    public var fileNameResolver: FileNameResolver = DefaultFileNameResolver()

    /** Slows downloads down when [KdorSettings.speedLimit] is set. */
    public var bandwidthLimiter: BandwidthLimiter = SteadyBandwidthLimiter()

    /** See and change every request. They are called in this order. */
    public val interceptors: MutableList<DownloadInterceptor> = mutableListOf()

    /** Which waiting download is next: the smallest one. By default a high priority comes first, then the oldest. */
    public var queueOrder: Comparator<Download> = compareByDescending<Download> { it.request.priority }.thenBy { it.createdAtMillis }

    public var logger: KdorLogger = KdorLogger.None

    /** Sent with every request, for example a User-Agent. The headers of a request win. */
    public var headers: HttpHeaders = HttpHeaders.Empty

    public var timeouts: Timeouts = Timeouts()

    /** A file is not split into parts that are smaller than this. */
    public var minSegmentBytes: Long = 1024 * 1024

    /** How much is read at once. */
    public var bufferBytes: Int = 64 * 1024

    /** How often the progress is updated. */
    public var progressIntervalMillis: Long = 500

    /** Whether downloads that the end of the app has interrupted continue by themselves. Otherwise they are paused. */
    public var continueOnStart: Boolean = true
}

/** A default value that is only created when nobody sets another one. */
private fun <T : Any> default(create: () -> T) = object : ReadWriteProperty<Any?, T> {
    private var value: T? = null

    override fun getValue(thisRef: Any?, property: KProperty<*>): T = value ?: create().also { value = it }

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        this.value = value
    }
}
