package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.internal.isRunningInApp
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter

/**
 * Tells the user when a download is complete or has failed. iOS does not show it while the user looks at the app. The delegate
 * of `UNUserNotificationCenter` can change that. It also learns when the user taps on a notification: the id of the download is
 * in its `userInfo`, see [DOWNLOAD_ID].
 */
public actual open class SystemDownloadNotifier actual constructor(texts: NotificationTexts) : AbstractDownloadNotifier(texts) {

    private val center by lazy { if (isRunningInApp) UNUserNotificationCenter.currentNotificationCenter() else null }
    private var hasAsked = false

    /**
     * Whether Kdor asks the user to allow notifications when the first download starts. Set it to false to ask at a better
     * moment. Without permission, downloads work the same but show nothing.
     */
    protected open val asksForPermission: Boolean get() = true

    /** The last step before a notification is shown. Override this to change it, for example its sound. */
    protected open fun customize(content: UNMutableNotificationContent, download: Download) {}

    actual override fun showProgress(download: Download) {
        if (download.status != DownloadStatus.Connecting) return
        // It may have failed before.
        dismiss(download.id)
        if (hasAsked || !asksForPermission) return
        hasAsked = true
        center?.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> }
    }

    // If both had the same name, iOS would sometimes keep the old text when the new one follows quickly.
    actual override fun showCompleted(download: Download): Unit = show(download, COMPLETED)

    actual override fun showFailed(download: Download): Unit = show(download, FAILED)

    actual override fun dismiss(id: String) {
        center?.removeDeliveredNotificationsWithIdentifiers(listOf(identifier(id, COMPLETED), identifier(id, FAILED)))
    }

    actual override fun shownBefore(): Set<String> = emptySet()

    protected actual open fun group(download: Download): String? = NotificationGroup.of(download)

    private fun show(download: Download, kind: String) {
        val content = UNMutableNotificationContent()
        content.setTitle(texts.title(download))
        content.setBody(texts.text(download))
        content.setSound(UNNotificationSound.defaultSound)
        // Without any, iOS would put it together with other notifications of the app.
        content.setThreadIdentifier(group(download) ?: identifier(download.id, kind))
        content.setUserInfo(mapOf(DOWNLOAD_ID to download.id))
        customize(content, download)
        // Without a trigger, it appears at once.
        val request = UNNotificationRequest.requestWithIdentifier(identifier(download.id, kind), content, trigger = null)
        center?.addNotificationRequest(request, null)
    }

    private fun identifier(id: String, kind: String) = "kdor/${controller?.name}/$id/$kind"

    public companion object {
        /** The key for the id of the download in the `userInfo` of a notification. */
        public const val DOWNLOAD_ID: String = "kdor.download"

        private const val COMPLETED = "completed"
        private const val FAILED = "failed"
    }
}
