package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.internal.isRunningInApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

/**
 * For what iOS only does for an app. `./gradlew :kdor:iosAppTest` puts the tests into one. The usual test run has none, so
 * there [block] is skipped.
 */
internal fun testInApp(block: suspend () -> Unit) {
    if (!isRunningInApp) return println("Skipped, because this needs an app: ./gradlew :kdor:iosAppTest")
    runBlocking(Dispatchers.Default) { withTimeout(20.seconds) { block() } }
}
