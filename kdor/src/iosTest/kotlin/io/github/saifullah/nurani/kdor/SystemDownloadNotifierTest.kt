package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.RetryPolicy
import io.github.saifullah.nurani.kdor.core.store.InMemoryDownloadStore
import io.github.saifullah.nurani.kdor.testkit.MemoryStorage
import io.github.saifullah.nurani.kdor.testkit.ServedFile
import io.github.saifullah.nurani.kdor.testkit.TestServer
import io.github.saifullah.nurani.kdor.testkit.serve
import io.github.saifullah.nurani.kdor.testkit.testBytes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** iOS does not hold it, so it must not be a local variable. */
private val showAlways = SystemDownloadNotifierTest.ShowAlways()

class SystemDownloadNotifierTest {

    /** Without this, iOS shows nothing while the app is open. */
    internal class ShowAlways : NSObject(), UNUserNotificationCenterDelegateProtocol {
        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            willPresentNotification: UNNotification,
            withCompletionHandler: (ULong) -> Unit,
        ) {
            withCompletionHandler(UNNotificationPresentationOptionList)
        }
    }

    private class NotifierWithSubtitle : SystemDownloadNotifier(NotificationTexts()) {
        // Otherwise a question would be in the way.
        override val asksForPermission: Boolean get() = false

        override fun customize(content: UNMutableNotificationContent, download: Download) {
            content.setSubtitle(download.request.tag.orEmpty())
        }

        override fun group(download: Download) = download.request.tag
    }

    private suspend fun shown(): Set<List<String>> = suspendCoroutine { continuation ->
        UNUserNotificationCenter.currentNotificationCenter().getDeliveredNotificationsWithCompletionHandler { notifications ->
            val contents = notifications.orEmpty().filterIsInstance<UNNotification>().map { it.request.content }
            contents.forEach {
                assertTrue(it.title in it.userInfo[SystemDownloadNotifier.DOWNLOAD_ID].toString())
                // What has no group is on its own.
                assertTrue(it.threadIdentifier == it.subtitle || it.subtitle.isEmpty() && it.title in it.threadIdentifier, it.threadIdentifier)
            }
            continuation.resume(contents.map { listOf(it.title, it.subtitle, it.body) }.toSet())
        }
    }

    private suspend fun assertShown(vararg expected: List<String>) {
        withTimeoutOrNull(10.seconds) { while (shown() != expected.toSet()) delay(100) }
        assertEquals(expected.toSet(), shown())
    }

    @Test
    fun showsResults() = testInApp {
        val center = UNUserNotificationCenter.currentNotificationCenter()
        center.setDelegate(showAlways)
        // iOS allows provisional notifications without asking the user.
        val isAllowed = suspendCoroutine { continuation ->
            center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionProvisional) { isAllowed, error ->
                if (error != null) println(error)
                continuation.resume(isAllowed)
            }
        }
        assertTrue(isAllowed)
        center.removeAllDeliveredNotifications()

        val server = TestServer.start()
        val kdor = Kdor {
            name = "notifications"
            engine = UrlSessionEngine()
            storage = MemoryStorage()
            store = InMemoryDownloadStore()
            notifier = NotifierWithSubtitle()
            background = BackgroundExecution.None
            retryPolicy = RetryPolicy.Never
        }
        try {
            val film = kdor.enqueue(server.serve("/film.mp4", ServedFile(testBytes(2_000_000)))) {
                id = "The film 1"
                title = "The film"
                tag = "Season 1"
            }
            val report = kdor.enqueue("${server.url}/report.pdf") { id = "report.pdf 1" }
            kdor.enqueue(server.serve("/secret.bin", ServedFile(testBytes(10)))) { showNotification = false }.await()
            val complete = listOf("The film", "Season 1", "Download complete · 2 MB")
            assertShown(complete, listOf("report.pdf", "", "Download failed · the file does not exist"))

            // The file is there now. The old notification must not stay next to the new one.
            server.serve("/report.pdf", ServedFile(testBytes(1500)))
            report.resume()
            report.state.first { it.status == DownloadStatus.Completed }
            assertShown(complete, listOf("report.pdf", "", "Download complete · 1.5 kB"))

            film.remove()
            assertShown(listOf("report.pdf", "", "Download complete · 1.5 kB"))
        } finally {
            kdor.close()
            server.close()
            center.setDelegate(null)
        }
    }
}
