package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.internal.HomePath
import io.github.saifullah.nurani.kdor.testkit.StorageContractTest
import io.github.saifullah.nurani.kdor.testkit.StoreContractTest
import io.github.saifullah.nurani.kdor.testkit.SystemKdorTest
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSTemporaryDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class AppFolderTest : StorageContractTest() {
    override val destination = Destination.AppFolder("kdor tests/app")
}

class PublicFolderTest : StorageContractTest() {
    override val destination = Destination.PublicDownloads("kdor tests")
}

class OtherFolderTest : StorageContractTest() {
    override val destination = Destination.Folder(NSTemporaryDirectory() + "kdor tests")
}

class FileDownloadStoreTest : StoreContractTest()

class IosKdorTest : SystemKdorTest()

class HomePathTest {

    @Test
    fun survivesUpdateOfApp() {
        val home = NSHomeDirectory()
        assertEquals("~/Documents/a.pdf", HomePath.shorten("$home/Documents/a.pdf"))
        assertEquals("$home/Documents/a.pdf", HomePath.expand("~/Documents/a.pdf"))
        assertEquals("$home/Documents/a.pdf", HomePath.expand("/var/mobile/Containers/Data/Application/0A1B-2C3D/Documents/a.pdf"))
        for (path in listOf("/private/var/tmp/a", "/var/mobile/Containers/Shared/AppGroup/0A1B/a", "${home}2/a")) {
            assertEquals(path, HomePath.shorten(path))
            assertEquals(path, HomePath.expand(path))
        }
    }
}
