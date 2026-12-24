package io.github.saifullah.nurani.kdor

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.FileConflict
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.file.FileTarget
import io.github.saifullah.nurani.kdor.testkit.EngineContractTest
import io.github.saifullah.nurani.kdor.testkit.StorageContractTest
import io.github.saifullah.nurani.kdor.testkit.StoreContractTest
import io.github.saifullah.nurani.kdor.testkit.SystemKdorTest
import io.github.saifullah.nurani.kdor.testkit.testBytes
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

/** Runs a command like `adb shell`. */
internal fun shell(command: String): String {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString().trim() }
}

/** Before Android 10, an app needs a permission for the public folder. */
private fun allowPublicFolder() {
    if (Build.VERSION.SDK_INT >= 29) return
    // A person who taps on "Allow" gives both.
    for (permission in listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
        shell("pm grant ${context.packageName} $permission")
    }
}

class AndroidHttpUrlConnectionEngineTest : EngineContractTest() {
    override fun createEngine() = HttpUrlConnectionEngine()
}

class AppFolderTest : StorageContractTest() {
    override val destination = Destination.AppFolder("kdor tests/app")
}

/** Since Android 10 this is the media store. */
class PublicFolderTest : StorageContractTest() {
    @BeforeTest
    fun allow() = allowPublicFolder()

    override val destination = Destination.PublicDownloads("kdor tests")

    @Test
    fun galleriesAndPlayersFindFiles() = test {
        val types = mapOf(
            "photo.jpg" to MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "film.mp4" to MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "song.mp3" to MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        )
        for ((name, collection) in types) {
            val file = save(target(name), testBytes(5_000))
            // These are no real films and songs. Android 10 does not look at the size of a file that it cannot read.
            val size = if (Build.VERSION.SDK_INT == 29 && name != "photo.jpg") 0 else 5000
            val expected = "$size ${collection.pathSegments[1].replace("images", "image")}"
            var found = "nothing"
            val columns = arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE)
            // Android looks at a new file in the background.
            withTimeoutOrNull(10.seconds) {
                while (found != expected) {
                    context.contentResolver
                        .query(collection, columns, "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(file.fileName), null)!!
                        .use { if (it.moveToFirst()) found = "${it.getInt(0)} ${it.getString(1).substringBefore('/')}" }
                    delay(100.milliseconds)
                }
            }
            assertEquals(expected, found, file.toString())
        }
    }

    /** An app only sees its own files here. The others are still in the way. */
    @Test
    fun doesNotTouchFilesOfOtherApps() = test {
        if (Build.VERSION.SDK_INT < 29) return@test
        val downloads = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        val folder = "$downloads/kdor-tests"
        shell("mkdir -p $folder")
        try {
            for ((index, conflict) in FileConflict.entries.withIndex()) {
                val target = FileTarget(Destination.PublicDownloads("kdor-tests"), "$index.txt", null, conflict)
                shell("touch $folder/$index.txt")
                val result = runCatching { save(target, testBytes(10)) }
                when (conflict) {
                    FileConflict.Fail -> assertEquals(DownloadErrorCode.FileExists, (result.exceptionOrNull() as? KdorException)?.error?.code, "$result")
                    else -> assertEquals("$index (1).txt", result.getOrThrow().fileName)
                }
                assertEquals("0", shell("stat -c %s $folder/$index.txt"))
            }
        } finally {
            shell("rm -r $folder")
        }
    }

    /** The app can end between giving the file its name and writing that down. Then it does it again after the next start. */
    @Test
    fun givesNameOnlyOnce() = test {
        if (Build.VERSION.SDK_INT < 29) return@test
        for (conflict in FileConflict.entries) {
            val target = target("$conflict.txt", conflict)
            val address = create(target)
            write(address, testBytes(10))
            val file = publish(address, target)
            assertEquals(name("$conflict.txt"), file.fileName)
            assertEquals(file, publish(address, target))
            assertContentEquals(testBytes(10), read(address))
        }
    }

    @Test
    fun hasNoHiddenFiles() = test {
        if (Build.VERSION.SDK_INT < 29) return@test
        for (conflict in FileConflict.entries) {
            val target = FileTarget(destination, ".${name("$conflict.txt")}", null, conflict)
            assertEquals("_${target.fileName}", save(target, testBytes(10)).fileName)
        }
    }
}

class OtherFolderTest : StorageContractTest() {
    override val destination = Destination.Folder(context.cacheDir.path + "/kdor tests")
}

class PickedFolderTest : StorageContractTest() {
    override val destination = Destination.Folder(TestDocumentsProvider.folder(context, TestDocumentsProvider.DISK).toString())
}

class PickedCloudFolderTest : StorageContractTest() {
    override val destination = Destination.Folder(TestDocumentsProvider.folder(context, TestDocumentsProvider.CLOUD).toString())
}

class PickedPipeFolderTest : StorageContractTest() {
    override val destination = Destination.Folder(TestDocumentsProvider.folder(context, TestDocumentsProvider.PIPE).toString())
}

class PickedFixedFolderTest : StorageContractTest() {
    override val destination = Destination.Folder(TestDocumentsProvider.folder(context, TestDocumentsProvider.FIXED).toString())
}

class FileDownloadStoreTest : StoreContractTest()

class AndroidKdorTest : SystemKdorTest()

class OpenFileTest {
    @BeforeTest
    fun allow() = allowPublicFolder()

    private val storage = SystemDownloadStorage()

    private suspend fun save(destination: Destination): Download {
        val target = FileTarget(destination, "open me.txt", "text/plain", FileConflict.Rename)
        val address = storage.create("open", target)
        storage.open(address).use { it.write(0, "Hello".encodeToByteArray(), 0, 5) }
        val file = storage.publish(address, target)
        return Download(
            "open", DownloadRequest("https://example.com"), DownloadStatus.Completed, file.fileName, "text/plain", storage.locate(file.address),
        )
    }

    @Test
    fun givesFilesToOtherApps() = runTest {
        val destinations = listOf(
            Destination.AppFolder("kdor tests"), Destination.PublicDownloads("kdor tests"),
            Destination.Folder("${context.filesDir}/kdor tests"), Destination.Folder("${context.cacheDir}/kdor tests"),
            Destination.Folder("${context.getExternalFilesDir(null)}/kdor tests"),
            Destination.Folder(TestDocumentsProvider.folder(context, TestDocumentsProvider.DISK).toString()),
        )
        for (destination in destinations) {
            val download = save(destination)
            val uri = assertNotNull(download.contentUri(context), "$destination")
            assertEquals("content", uri.scheme)
            val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            assertContentEquals("Hello".encodeToByteArray(), text, "$destination")

            val intent = assertNotNull(download.openIntent(context))
            assertEquals(uri, intent.data)
            assertEquals("text/plain", intent.type)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            storage.delete(download.file!!)
        }
    }

    @Test
    fun givesNothingElse() {
        val download = Download("a", DownloadRequest("https://example.com"), DownloadStatus.Completed)
        assertNull(download.contentUri(context))
        assertNull(download.copy(file = "/data/local/tmp/a.txt").contentUri(context))
        // The list of downloads can contain tokens in headers.
        assertNull(download.copy(file = "${context.noBackupFilesDir}/kdor/default/a.json").contentUri(context))
        assertNull(download.copy(file = "${context.noBackupFilesDir}/downloads/../kdor/default/a.json").contentUri(context))
    }
}
