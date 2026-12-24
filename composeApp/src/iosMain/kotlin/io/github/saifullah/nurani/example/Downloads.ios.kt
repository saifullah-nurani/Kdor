package io.github.saifullah.nurani.example

import io.github.saifullah.nurani.kdor.BackgroundUrlSessionEngine
import io.github.saifullah.nurani.kdor.KdorConfig
import io.github.saifullah.nurani.kdor.NotificationTexts
import io.github.saifullah.nurani.kdor.SystemDownloadNotifier
import io.github.saifullah.nurani.kdor.UrlSessionEngine
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.ktor.KtorEngine
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.QuickLook.QLPreviewController
import platform.QuickLook.QLPreviewControllerDataSourceProtocol
import platform.QuickLook.QLPreviewItemProtocol
import platform.UIKit.UIApplication
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationInterruptionLevel
import platform.darwin.NSInteger
import platform.darwin.NSObject

actual val engines = listOf(
    EngineChoice("URLSession", "Fast, with several connections for each file. Stops soon after you leave the app.") { UrlSessionEngine() },
    EngineChoice("In background", "iOS does the downloads, also while the app is closed.") { BackgroundUrlSessionEngine() },
    EngineChoice("Ktor", "Can use the HttpClient of your app. The same engine works on Android.") { KtorEngine() },
)

internal actual var savedEngine: String?
    get() = NSUserDefaults.standardUserDefaults.stringForKey("engine")
    set(value) = NSUserDefaults.standardUserDefaults.setObject(value, forKey = "engine")

internal actual fun KdorConfig.customize() {
    notifier = QuietNotifier(texts)
}

/** The notifications of Kdor. Only a problem lights up the screen. */
private class QuietNotifier(texts: NotificationTexts) : SystemDownloadNotifier(texts) {
    override fun customize(content: UNMutableNotificationContent, download: Download) {
        if (download.status == DownloadStatus.Failed) return
        content.setSound(null)
        content.setInterruptionLevel(UNNotificationInterruptionLevel.UNNotificationInterruptionLevelPassive)
    }
}

/** The preview does not keep its source itself. */
private var previewSource: PreviewSource? = null

actual fun openFile(download: Download) {
    val source = PreviewSource(NSURL.fileURLWithPath(download.file ?: return))
    val preview = QLPreviewController()
    previewSource = source
    preview.setDataSource(source)
    val scene = UIApplication.sharedApplication.connectedScenes.firstOrNull { it is UIWindowScene } as? UIWindowScene
    val window = scene?.windows?.firstOrNull() as? UIWindow
    window?.rootViewController?.presentViewController(preview, animated = true, completion = null)
}

private class PreviewSource(private val url: NSURL) : NSObject(), QLPreviewControllerDataSourceProtocol {
    override fun numberOfPreviewItemsInPreviewController(controller: QLPreviewController): NSInteger = 1

    override fun previewController(controller: QLPreviewController, previewItemAtIndex: NSInteger): QLPreviewItemProtocol =
        PreviewItem(url)
}

private class PreviewItem(private val url: NSURL) : NSObject(), QLPreviewItemProtocol {
    override fun previewItemURL(): NSURL = url
}
