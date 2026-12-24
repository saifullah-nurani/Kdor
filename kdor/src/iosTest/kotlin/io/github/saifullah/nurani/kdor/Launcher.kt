package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.internal.isRunningInApp
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import platform.Foundation.NSStringFromClass
import platform.UIKit.UIApplicationMain
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.native.internal.test.testLauncherEntryPoint
import kotlin.system.exitProcess

/**
 * The first function of the test program. When it runs as an app (`./gradlew :kdor:iosAppTest`), the main thread belongs to iOS
 * and the tests get another one. When iOS itself starts the app, there are no arguments.
 */
@OptIn(ExperimentalNativeApi::class, ObsoleteWorkersApi::class, ExperimentalForeignApi::class, BetaInteropApi::class)
fun runTests(args: Array<String>) {
    if ("--server" in args) runServerOfRelaunchTest()
    if (!isRunningInApp) exitProcess(testLauncherEntryPoint(args))
    if (args.isEmpty()) autoreleasepool { UIApplicationMain(0, null, null, NSStringFromClass(WokenApp)) }
    Worker.start().executeAfter { exitProcess(testLauncherEntryPoint(args)) }
    autoreleasepool { UIApplicationMain(0, null, null, null) }
}
