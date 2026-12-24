package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadController
import io.github.saifullah.nurani.kdor.core.DownloadNotifier
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Base class for notifiers. It sorts the changes of a download into a few functions. It leaves out progress that comes too
 * fast, because systems ignore apps that update their notifications all the time. It also leaves out downloads that have
 * not started yet, because a hundred waiting downloads must not become a hundred notifications.
 */
public abstract class AbstractDownloadNotifier(
    protected val texts: NotificationTexts,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) : DownloadNotifier {

    /** Null until Kdor has started. */
    protected var controller: DownloadController? = null
        private set

    private class Shown(val status: DownloadStatus?, val time: TimeMark)

    private val shown = mutableMapOf<String, Shown>()

    override fun attach(controller: DownloadController) {
        this.controller = controller
        shownBefore().forEach { shown[it] = Shown(status = null, timeSource.markNow()) }
    }

    override fun update(download: Download) {
        if (!download.request.showNotification) return
        val status = download.status
        val last = shown[download.id]
        if (last == null && status in NotStarted) return
        // Several downloads share what the system allows, so with more of them each is updated less often.
        val interval = maxOf(1_000, shown.values.count { it.status?.isRunning == true } * 300)
        if (last != null && last.status == status && last.time.elapsedNow().inWholeMilliseconds < interval) return

        if (status.isFinished) shown -= download.id else shown[download.id] = Shown(status, timeSource.markNow())
        when (status) {
            DownloadStatus.Completed -> showCompleted(download)
            DownloadStatus.Failed -> showFailed(download)
            DownloadStatus.Cancelled -> dismiss(download.id)
            else -> showProgress(download)
        }
    }

    override fun remove(id: String) {
        shown -= id
        dismiss(id)
    }

    /** The ids of downloads that still have a notification from the last time the app was running. */
    protected open fun shownBefore(): Set<String> = emptySet()

    /** The download runs, waits or is paused. See [Download.status]. */
    protected abstract fun showProgress(download: Download)

    protected abstract fun showCompleted(download: Download)

    protected abstract fun showFailed(download: Download)

    /** Takes away everything that is shown for this download. */
    protected abstract fun dismiss(id: String)

    private companion object {
        val NotStarted = setOf(DownloadStatus.Queued, DownloadStatus.WaitingForNetwork, DownloadStatus.Paused)
    }
}
