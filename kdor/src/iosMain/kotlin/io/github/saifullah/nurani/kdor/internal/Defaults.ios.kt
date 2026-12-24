package io.github.saifullah.nurani.kdor.internal

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import platform.Foundation.NSBundle
import platform.Foundation.NSLock

internal actual val ioDispatcher: CoroutineDispatcher = Dispatchers.IO

/** False in tests and in extensions of an app. There, some functions of iOS end the process instead of failing. */
internal val isRunningInApp: Boolean get() = NSBundle.mainBundle.bundlePath.endsWith(".app")

internal inline fun <T> NSLock.use(action: () -> T): T {
    lock()
    try {
        return action()
    } finally {
        unlock()
    }
}
