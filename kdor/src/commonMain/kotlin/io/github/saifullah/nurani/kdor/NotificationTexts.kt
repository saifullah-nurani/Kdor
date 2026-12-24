package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import kotlin.math.roundToInt

/** Every text in notifications. Inherit from it to translate them or to say something else. */
public open class NotificationTexts {

    public open val pause: String = "Pause"
    public open val resume: String = "Resume"
    public open val cancel: String = "Cancel"
    public open val retry: String = "Try again"

    /** The names of the notification channels, which the user sees in the settings of Android. */
    public open val progressChannel: String = "Downloads in progress"
    public open val resultChannel: String = "Finished downloads"

    public open fun title(download: Download): String = download.displayName

    public open fun text(download: Download): String = when (download.status) {
        DownloadStatus.Queued -> "Waiting for other downloads"
        DownloadStatus.WaitingForNetwork ->
            if (download.request.network == NetworkRequirement.Unmetered) "Waiting for Wi-Fi" else "Waiting for a network"

        DownloadStatus.Connecting -> "Connecting"
        DownloadStatus.Downloading -> listOfNotNull(
            amount(download),
            download.bytesPerSecond.takeIf { it > 0 }?.let { "${size(it)}/s" },
            download.remainingMillis?.let { "${duration(it)} left" },
        ).joinToString(" · ")

        DownloadStatus.Retrying -> "Connection lost, trying again"
        DownloadStatus.Finishing -> "Finishing"
        DownloadStatus.Paused -> "Paused · ${amount(download)}"
        DownloadStatus.Completed -> "Download complete · ${size(download.downloadedBytes)}"
        DownloadStatus.Failed -> "Download failed · ${reason(download)}"
        DownloadStatus.Cancelled -> "Cancelled"
    }

    /**
     * The title of the group when several downloads run. Some of the [active] ones may be waiting for a network. The list is
     * empty when Android has started the app again and Kdor is still reading its list of downloads.
     */
    public open fun summary(active: List<Download>): String {
        val working = active.count { it.status.isWorking }
        return when {
            active.isEmpty() -> "Downloading"
            working == 0 -> text(active.first())
            working == 1 -> "Downloading 1 file"
            else -> "Downloading $working files"
        }
    }

    /**
     * The title of a [group] of notifications, but not of [NotificationGroup.RUNNING], which has the [summary]. Android asks for
     * it when one of the [downloads] gets another status, not when the user takes away a single notification. So do not count
     * what is complete.
     */
    public open fun groupTitle(group: String, downloads: List<Download>): String = when {
        downloads.any { it.status.isWorking } -> summary(downloads.filter { it.status.isActive })
        downloads.all { it.status.isFinished } -> resultChannel
        else -> "Downloads"
    }

    /** Why a download has failed, in words for users. */
    public open fun reason(download: Download): String = when (download.error?.code) {
        DownloadErrorCode.Network, DownloadErrorCode.Timeout -> "no connection to the server"
        DownloadErrorCode.HttpStatus -> if (download.error?.httpStatus in listOf(404, 410)) "the file does not exist" else "the server refused"
        DownloadErrorCode.NoSpace -> "not enough free space"
        DownloadErrorCode.FileExists -> "the file exists already"
        DownloadErrorCode.ChecksumMismatch -> "the file is damaged"
        DownloadErrorCode.Security -> "the connection is not secure"
        else -> "something went wrong"
    }

    protected fun amount(download: Download): String {
        val total = download.totalBytes ?: return size(download.downloadedBytes)
        return "${size(download.downloadedBytes)} of ${size(total)}"
    }

    /** For example "12.4 MB". */
    protected open fun size(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        var value = bytes / 1000.0
        val unit = listOf("kB", "MB", "GB", "TB").first { unit ->
            // 999.95 would become "1000.0"
            (value < 999.95 || unit == "TB").also { fits -> if (!fits) value /= 1000 }
        }
        val tenths = (value * 10).roundToInt()
        return if (tenths % 10 == 0 || tenths >= 1000) "${(value).roundToInt()} $unit" else "${tenths / 10}.${tenths % 10} $unit"
    }

    /** For example "2 min". */
    protected open fun duration(millis: Long): String {
        val seconds = (millis + 999) / 1000
        return when {
            seconds < 60 -> "$seconds s"
            seconds < 3600 -> "${(seconds + 30) / 60} min"
            else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
        }
    }
}
