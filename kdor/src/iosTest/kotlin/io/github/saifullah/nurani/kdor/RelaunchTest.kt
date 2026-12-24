@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.DownloadNotifier
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.RetryPolicy
import io.github.saifullah.nurani.kdor.internal.Files
import io.github.saifullah.nurani.kdor.testkit.ServedFile
import io.github.saifullah.nurani.kdor.testkit.TestServer
import io.github.saifullah.nurani.kdor.testkit.serve
import io.github.saifullah.nurani.kdor.testkit.testBytes
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectBase.OverrideInit
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.dataWithContentsOfURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDelegateProtocol
import platform.UIKit.UIApplicationDelegateProtocolMeta
import platform.UIKit.UIResponder
import platform.UIKit.UIResponderMeta
import platform.posix.getenv
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val FILE_BYTES = 3_000_000

/** It exists when iOS has started the app and Kdor has said that it is done. */
private val marker get() = "${Files.applicationSupport}/woken by iOS"

private fun createKdor() = Kdor {
    name = "relaunch"
    engine = BackgroundUrlSessionEngine("relaunch")
    notifier = DownloadNotifier.None
    retryPolicy = RetryPolicy.Never
}

/**
 * iOS goes on with a download while the app is gone, and starts the app when it is complete. To see this, run.sh starts the
 * app once for each of these tests. In between, iOS starts it as [WokenApp]. The server must survive the end of the app, so it
 * is another process of this test program.
 */
class RelaunchTest {
    private val server = getenv("KDOR_TEST_SERVER")?.toKString()

    @Test
    fun step1StartsDownload() = testInApp {
        if (server == null) return@testInApp
        Files.delete(marker)
        val kdor = createKdor()
        kdor.enqueue("$server/film.mp4") {
            id = "film"
            destination = Destination.AppFolder("relaunch")
        }
        kdor.observe("film").first { it != null && it.downloadedBytes in 1..<FILE_BYTES }
        // Nobody tells an app that it ends, so there is no close().
        exitProcess(0)
    }

    @Test
    fun step2FindsCompleteFile() = testInApp {
        if (server == null) return@testInApp
        assertTrue(Files.exists(marker), "iOS has not started the app, or Kdor has not answered")
        val kdor = createKdor()
        kdor.awaitLoaded()
        val film = kdor.find("film")!!
        assertEquals(DownloadStatus.Completed, film.status, film.toString())
        assertContentEquals(testBytes(FILE_BYTES), NSData.dataWithContentsOfFile(film.file!!)!!.toByteArray())
        // Kdor has not asked for the file again.
        val requests = NSData.dataWithContentsOfURL(NSURL(string = "$server/requests"))!!
        assertEquals("1", requests.toByteArray().decodeToString())
        kdor.close()
    }

    private fun NSData.toByteArray() = bytes!!.readBytes(length.toInt())
}

/** What every app with a [BackgroundUrlSessionEngine] does. */
internal class WokenApp @OverrideInit constructor() : UIResponder(), UIApplicationDelegateProtocol {
    companion object : UIResponderMeta(), UIApplicationDelegateProtocolMeta

    override fun application(application: UIApplication, didFinishLaunchingWithOptions: Map<Any?, *>?): Boolean {
        createKdor()
        return true
    }

    override fun application(application: UIApplication, handleEventsForBackgroundURLSession: String, completionHandler: () -> Unit) {
        BackgroundEvents.handle(handleEventsForBackgroundURLSession) {
            Files.createNew(marker)
            completionHandler()
        }
    }
}

/** The other process. It prints its address first. */
internal fun runServerOfRelaunchTest(): Nothing = runBlocking {
    val server = TestServer.start()
    server.serve("/film.mp4", ServedFile(testBytes(FILE_BYTES), beforePiece = { delay(5.milliseconds) }))
    server.on("/requests") { answer(200, body = server.requests("/film.mp4").size.toString().encodeToByteArray()) }
    println(server.url)
    delay(60.seconds)
    exitProcess(0)
}
