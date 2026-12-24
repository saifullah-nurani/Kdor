package io.github.saifullah.nurani.kdor

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadController
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.internal.BackgroundWork
import io.github.saifullah.nurani.kdor.internal.Notifications

public actual open class SystemBackgroundExecution actual constructor(protected val texts: NotificationTexts) : BackgroundExecution {

    protected open val context: Context get() = KdorInitializer.context

    private var name = ""

    /**
     * Whether there is a foreground service, too, on Android 14 and later. It only starts if your manifest has the permission
     * `FOREGROUND_SERVICE_DATA_SYNC`. Then downloads also go on without breaks on phones that freeze apps to save power, for
     * example from OPPO. Google Play wants to know why an app needs this permission.
     *
     * Before Android 14, there is always a service.
     */
    public open val usesForegroundService: Boolean get() = true

    override fun attach(controller: DownloadController) {
        name = controller.name
        Notifications.createChannels(context, texts)
    }

    actual override fun start(active: List<Download>, network: NetworkRequirement) {
        BackgroundWork.update(context, name, BackgroundWork.Need(active, network, this))
    }

    actual override fun stop() {
        BackgroundWork.update(context, name, null)
    }

    /**
     * Android wants to see this while the app works in the background. With several downloads it is the title of their
     * group. With a single one, only the notification of that download is visible.
     */
    public open fun notification(active: List<Download>): Notification = NotificationCompat.Builder(context, Notifications.PROGRESS_CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(texts.summary(active))
        // This is what Android shows of the title when the group is open.
        .setSubText(if (active.count { it.status.isWorking } > 1) texts.summary(active) else null)
        .setContentIntent(Notifications.openApp(context))
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setGroup(NotificationGroup.RUNNING)
        .setGroupSummary(true)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        // Otherwise Android 12 and 13 wait ten seconds before they show it.
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .also { customize(it, active) }
        .build()

    /** The last step before the [notification] is shown. Override this to change its icon, its color or anything else. */
    protected open fun customize(builder: NotificationCompat.Builder, active: List<Download>) {}
}
