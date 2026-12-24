package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.NetworkMonitor
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.core.NetworkStatus
import io.github.saifullah.nurani.kdor.core.engine.DownloadEngine
import io.github.saifullah.nurani.kdor.core.file.DownloadStorage
import io.github.saifullah.nurani.kdor.core.file.FileTarget
import io.github.saifullah.nurani.kdor.core.file.PublishedFile
import io.github.saifullah.nurani.kdor.core.file.ReadableFile
import io.github.saifullah.nurani.kdor.core.file.WritableFile
import io.github.saifullah.nurani.kdor.core.store.TextDownloadStore
import kotlinx.coroutines.flow.StateFlow

// The parts of Kdor that are different on each platform. All of them can be inherited from, also in common code.

/** The engine that needs no other library: HttpURLConnection on Android, URLSession on iOS. */
internal expect fun defaultEngine(): DownloadEngine

/** Writes to the file system, and on Android also to the media store and to folders that the user has picked. */
public expect open class SystemDownloadStorage() : DownloadStorage {
    override suspend fun create(id: String, target: FileTarget): String
    override suspend fun open(address: String): WritableFile
    override suspend fun openForReading(address: String): ReadableFile
    override suspend fun importFile(address: String, path: String)
    override suspend fun publish(address: String, target: FileTarget): PublishedFile
    override suspend fun delete(address: String)
    override suspend fun exists(address: String): Boolean
    override suspend fun freeBytes(target: FileTarget): Long?
    override fun locate(address: String): String
}

/** Keeps one small file for each download in a private folder of the app, which is not part of backups. */
public expect open class FileDownloadStore(name: String) : TextDownloadStore {
    override suspend fun readAll(): List<String>
    override suspend fun write(id: String, text: String)
    override suspend fun remove(id: String)
}

/** Asks the system for the current network. */
public expect open class SystemNetworkMonitor() : NetworkMonitor {
    override val status: StateFlow<NetworkStatus>
    override fun close()
}

/**
 * Notifications of the system.
 *
 * On Android each download has one with its progress and buttons to pause, continue and cancel. An app can only have 50 of
 * them, so when there are more than 30 results, the oldest disappear. Android 10 and 11 allow 25, so there it is 12. On iOS a
 * download has a notification when it is finished, because there is no progress in notifications.
 *
 * Several notifications are shown as a group, see [group]. Inherit from this class to change that, or more than the [texts].
 * On both systems you can change each notification before it is shown, on Android also the title of a group.
 */
public expect open class SystemDownloadNotifier(texts: NotificationTexts = NotificationTexts()) : AbstractDownloadNotifier {
    override fun showProgress(download: Download)
    override fun showCompleted(download: Download)
    override fun showFailed(download: Download)
    override fun dismiss(id: String)
    override fun shownBefore(): Set<String>

    /**
     * Notifications with the same group are shown together, for example all episodes of a season. With null, a notification is
     * on its own. By default there is one group for what runs and one for everything else, see [NotificationGroup].
     */
    protected open fun group(download: Download): String?
}

/**
 * Lets the app run while it downloads.
 *
 * On Android 14 and later this is a job for transfers that the user has started, together with a foreground service if the
 * app has the permission `FOREGROUND_SERVICE_DATA_SYNC`. Before that, it is only the service. On iOS it is the short time
 * that an app gets after the user has left it. For more, use `BackgroundUrlSessionEngine` on iOS.
 *
 * @param texts For the notification that Android wants to see while an app works in the background.
 */
public expect open class SystemBackgroundExecution(texts: NotificationTexts = NotificationTexts()) : BackgroundExecution {
    override fun start(active: List<Download>, network: NetworkRequirement)
    override fun stop()
}
