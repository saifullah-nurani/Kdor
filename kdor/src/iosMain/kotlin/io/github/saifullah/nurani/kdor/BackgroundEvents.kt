package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.internal.SessionEvents
import platform.darwin.dispatch_get_main_queue
import kotlin.time.Duration.Companion.seconds

/**
 * Tells iOS when Kdor has handled the end of downloads that ran while the app was closed. Only needed with
 * [BackgroundUrlSessionEngine]. Create your [Kdor] when the app starts, and add this to the app delegate:
 *
 * ```swift
 * func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
 *                  completionHandler: @escaping () -> Void) {
 *     BackgroundEvents.shared.handle(identifier: identifier, completionHandler: completionHandler)
 * }
 * ```
 */
public object BackgroundEvents {
    // iOS gives an app about 30 seconds.
    private val events = SessionEvents(patience = 20.seconds, dispatch_get_main_queue())

    /**
     * [completionHandler] is called on the main thread as soon as nothing is left to do for the session [identifier], and
     * after 20 seconds in any case.
     */
    public fun handle(identifier: String, completionHandler: () -> Unit): Unit = events.ask(identifier, completionHandler)

    internal fun finish(identifier: String): Unit = events.finish(identifier)
}
