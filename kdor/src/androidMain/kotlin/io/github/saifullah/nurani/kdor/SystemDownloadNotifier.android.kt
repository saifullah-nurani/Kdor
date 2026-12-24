package io.github.saifullah.nurani.kdor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadController
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.file.MimeTypes
import io.github.saifullah.nurani.kdor.internal.KdorActionReceiver
import io.github.saifullah.nurani.kdor.internal.Notifications
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// Since Android 13 the app has to ask the user for POST_NOTIFICATIONS. Without it, downloads work the same but show nothing.
public actual open class SystemDownloadNotifier actual constructor(texts: NotificationTexts) : AbstractDownloadNotifier(texts) {

    protected open val context: Context get() = KdorInitializer.context

    private val manager by lazy { NotificationManagerCompat.from(context) }

    /**
     * The notification of a download.
     *
     * @param key The group, when it needs a title of ours.
     * @param download Null when it was shown by the last run of the app.
     * @param since When this status was shown for the first time.
     */
    private class Shown(val key: String?, val download: Download?, val since: TimeMark = now(), val time: TimeMark = now())

    /** By the id of the download. */
    private val shown = ConcurrentHashMap<String, Shown>()

    /** The groups whose title is shown. */
    private val titles: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The last step before a notification is shown. Override this to change its icon, its color or anything else. */
    protected open fun customize(builder: NotificationCompat.Builder, download: Download) {}

    /**
     * The same for the title of a [group]. Android shows its icon and its `subText` above the group.
     *
     * The title of [NotificationGroup.RUNNING] belongs to [SystemBackgroundExecution], which has a function like this one.
     */
    protected open fun customizeTitle(builder: NotificationCompat.Builder, group: String, downloads: List<Download>) {}

    protected actual open fun group(download: Download): String? = NotificationGroup.of(download)

    /** What a tap on the notification does. By default it opens the completed file, and otherwise the app. */
    protected open fun contentIntent(download: Download): PendingIntent? {
        val open = if (download.mimeType == MimeTypes.UNKNOWN) null else download.openIntent(context)
        if (open == null) return Notifications.openApp(context)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return PendingIntent.getActivity(context, 0, open, flags)
    }

    override fun attach(controller: DownloadController) {
        Notifications.createChannels(context, texts)
        super.attach(controller)
        for (old in manager.activeNotifications) {
            val key = old.notification.titleKey ?: continue
            if (old.id == Notifications.TITLE_ID) titles += key
            if (old.id == Notifications.ID) shown[old.tag.removePrefix(tag(""))] = Shown(key, download = null)
        }
    }

    actual override fun showProgress(download: Download) {
        val status = download.status
        val runs = status.isWorking
        val builder = builder(download, Notifications.PROGRESS_CHANNEL)
            .setSmallIcon(if (runs) android.R.drawable.stat_sys_download else android.R.drawable.ic_media_pause)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            // Since Android 14 the user can take it away in any case. And some phones, for example from OPPO, do not put what is
            // ongoing into a group.
            .setOngoing(status != DownloadStatus.Paused && Build.VERSION.SDK_INT < 34)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSortKey(download.createdAtMillis.toString())
            .setProgress(100, download.percent ?: 0, runs && download.percent == null)
        if (status.canPause) {
            builder.addAction(action(download, KdorActionReceiver.PAUSE, android.R.drawable.ic_media_pause, texts.pause))
        }
        if (status.canResume) {
            builder.addAction(action(download, KdorActionReceiver.RESUME, android.R.drawable.ic_media_play, texts.resume))
        }
        builder.addAction(action(download, KdorActionReceiver.CANCEL, android.R.drawable.ic_menu_close_clear_cancel, texts.cancel))
        show(builder, download)
    }

    actual override fun showCompleted(download: Download) {
        val builder = builder(download, Notifications.RESULT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
        show(builder, download)
    }

    actual override fun showFailed(download: Download) {
        val builder = builder(download, Notifications.RESULT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
            .addAction(action(download, KdorActionReceiver.RESUME, android.R.drawable.ic_menu_rotate, texts.retry))
        show(builder, download)
    }

    actual override fun dismiss(id: String) {
        Notifications.queue.hide(tag(id)) {
            manager.cancel(tag(id), Notifications.ID)
            shown.remove(id)?.key?.let(::updateTitle)
        }
    }

    actual override fun shownBefore(): Set<String> {
        val prefix = tag("")
        return manager.activeNotifications
            .filter { it.id == Notifications.ID }
            .mapNotNull { it.tag }
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .toSet()
    }

    private fun builder(download: Download, channel: String) = NotificationCompat.Builder(context, channel)
        .setContentTitle(texts.title(download))
        .setContentText(texts.text(download))
        .setContentIntent(contentIntent(download))
        .setGroup(group(download)?.let { if (it == NotificationGroup.RUNNING) it else keyPrefix + it })

    private fun action(download: Download, action: String, icon: Int, title: String): NotificationCompat.Action {
        val intent = KdorActionReceiver.intent(context, controller?.name.orEmpty(), download.id, action)
        return NotificationCompat.Action(icon, title, intent)
    }

    @SuppressLint("MissingPermission") // Lint does not understand the check, because it depends on the version.
    private fun show(builder: NotificationCompat.Builder, download: Download) {
        val isAllowed = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!isAllowed) return
        customize(builder, download)
        val notification = builder.build()
        val status = download.status
        if (status.isFinished) notification.extras.putBoolean(IS_RESULT, true)
        Notifications.queue.show(tag(download.id), state = status.takeUnless { it.isFinished }) {
            val old = shown[download.id]
            val isSameStatus = old?.download?.status == status
            if (old != null && isSameStatus && !status.isFinished) {
                val isGone = old.since.elapsedNow() > LISTED_AFTER && tag(download.id) !in listed()
                val isInWork = NotificationCompat.getGroup(notification) == NotificationGroup.RUNNING
                // The user has taken it away, so it only comes back when there is more to say than progress.
                if (isGone && !(isInWork && Notifications.mayBeRemovedByAndroid(old.time))) return@show
            }
            if (status.isFinished) makeRoom()
            manager.notify(tag(download.id), Notifications.ID, notification)
            val key = notification.titleKey
            if (key == null && status.isFinished) {
                shown -= download.id
            } else {
                shown[download.id] = Shown(key, download, since = if (old != null && isSameStatus) old.since else now())
            }
            if (isSameStatus && old?.key == key) return@show
            if (key != null) updateTitle(key)
            if (old?.key != null && old.key != key) updateTitle(old.key)
        }
    }

    /** Null when the group has no title, or when the app has chosen it in [customize] and takes care of the title itself. */
    private val Notification.titleKey get() = NotificationCompat.getGroup(this)?.takeIf { it.startsWith(keyPrefix) }

    /** The tags of what the user can see. Android needs a moment until a new one is in this list. */
    private fun listed(): Set<String> =
        manager.activeNotifications.filter { it.id == Notifications.ID }.mapNotNull { it.tag }.toSet()

    private fun updateTitle(key: String) {
        // A group with a single notification looks the same without a title.
        if (key !in titles && shown.values.count { it.key == key } < 2) return
        Notifications.queue.show("title of $key", state = null) { showTitle(key) }
    }

    @SuppressLint("MissingPermission") // Here something of the group has already been shown.
    private fun showTitle(key: String) {
        // The user may have taken some of them away.
        val listed = listed()
        fun isVisible(id: String, shown: Shown) = tag(id) in listed || shown.time.elapsedNow() < LISTED_AFTER
        shown.entries.removeAll { (id, it) -> it.download?.status?.isFinished != false && !isVisible(id, it) }

        val group = shown.filter { (id, it) -> it.key == key && isVisible(id, it) }
        if (group.isEmpty()) {
            titles -= key
            manager.cancel(key, Notifications.TITLE_ID)
            return
        }
        if (key !in titles && group.size < 2) return
        val downloads = group.mapNotNull { (id, it) -> it.download ?: controller?.find(id) }.sortedBy { it.createdAtMillis }
        val name = key.removePrefix(keyPrefix)
        val title = texts.groupTitle(name, downloads)
        val runs = downloads.any { it.status.isWorking }
        val hasResults = downloads.any { it.status.isFinished }
        val builder = NotificationCompat.Builder(context, if (hasResults) Notifications.RESULT_CHANNEL else Notifications.PROGRESS_CHANNEL)
            .setSmallIcon(if (runs) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setSubText(title)
            .setContentIntent(Notifications.openApp(context))
            .setGroup(key)
            .setGroupSummary(true)
            // Only the downloads themselves make a sound.
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setShowWhen(false)
        customizeTitle(builder, name, downloads)
        titles += key
        manager.notify(key, Notifications.TITLE_ID, builder.build())
    }

    /** An app can only have 50 notifications, on Android 10 and 11 only 25. Without this, there would be no new ones after that. */
    private fun makeRoom() {
        val results = manager.activeNotifications.filter { it.id == Notifications.ID && it.notification.extras.getBoolean(IS_RESULT) }
        val limit = if (Build.VERSION.SDK_INT in 29..30) 12 else 30
        if (results.size < limit) return
        results.sortedBy { it.postTime }.take(results.size - limit + 1).forEach { manager.cancel(it.tag, it.id) }
    }

    private fun tag(id: String) = "${controller?.name}/$id"

    /** Another Kdor of this app can have groups with the same names, and each needs its own title. */
    private val keyPrefix get() = "kdor/${controller?.name}/"

    private companion object {
        const val IS_RESULT = "kdor.isResult"
        val LISTED_AFTER = 2.seconds

        fun now(): TimeMark = TimeSource.Monotonic.markNow()
    }
}
