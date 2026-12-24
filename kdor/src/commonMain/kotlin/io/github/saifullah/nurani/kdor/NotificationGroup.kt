package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadStatus

/** The groups that notifications have when an app does not say something else. See `SystemDownloadNotifier.group`. */
public object NotificationGroup {

    /**
     * Downloads that run. On Android its title is the notification of [SystemBackgroundExecution]. When the work ends, Android
     * takes away this title together with everything in the group, so do not put anything here that has to stay.
     */
    public const val RUNNING: String = "kdor"

    /** Downloads that wait for a network, are paused, are complete or have failed. */
    public const val OTHERS: String = "kdor.others"

    internal fun of(download: Download): String = if (download.status.isWorking) RUNNING else OTHERS
}

/** The background work exists because of these downloads. */
internal val DownloadStatus.isWorking: Boolean get() = isActive && this != DownloadStatus.WaitingForNetwork
