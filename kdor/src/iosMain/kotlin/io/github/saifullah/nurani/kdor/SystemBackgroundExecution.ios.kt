package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadController
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.internal.isRunningInApp
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

public actual open class SystemBackgroundExecution actual constructor(protected val texts: NotificationTexts) : BackgroundExecution {

    // All of this is only used on the main thread.
    private var isNeeded = false
    private var task = UIBackgroundTaskInvalid
    private val observers = mutableListOf<NSObjectProtocol>()

    override fun attach(controller: DownloadController): Unit = onMain {
        observe(UIApplicationDidEnterBackgroundNotification) { if (isNeeded) begin() }
        // Downloads that iOS has interrupted meanwhile notice it by themselves and go on.
        observe(UIApplicationWillEnterForegroundNotification) { end() }
    }

    actual override fun start(active: List<Download>, network: NetworkRequirement): Unit = onMain {
        isNeeded = true
        // iOS can also start the app without the user seeing it.
        if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground) begin()
    }

    actual override fun stop(): Unit = onMain {
        isNeeded = false
        end()
    }

    override fun close(): Unit = onMain {
        isNeeded = false
        end()
        observers.forEach(NSNotificationCenter.defaultCenter::removeObserver)
        observers.clear()
    }

    private fun begin() {
        if (task != UIBackgroundTaskInvalid) return
        // When the time is over and the task has not ended, iOS ends the whole app.
        task = UIApplication.sharedApplication.beginBackgroundTaskWithName("Kdor") { end() }
    }

    private fun end() {
        if (task == UIBackgroundTaskInvalid) return
        UIApplication.sharedApplication.endBackgroundTask(task)
        task = UIBackgroundTaskInvalid
    }

    private fun observe(name: String?, action: () -> Unit) {
        observers += NSNotificationCenter.defaultCenter.addObserverForName(name, `object` = null, queue = null) { action() }
    }

    private fun onMain(action: () -> Unit) {
        if (isRunningInApp) dispatch_async(dispatch_get_main_queue(), action)
    }
}
