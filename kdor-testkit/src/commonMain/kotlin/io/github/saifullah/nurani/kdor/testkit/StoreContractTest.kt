package io.github.saifullah.nurani.kdor.testkit

import io.github.saifullah.nurani.kdor.FileDownloadStore
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.engine.TransferState
import io.github.saifullah.nurani.kdor.core.store.DownloadRecord
import io.github.saifullah.nurani.kdor.core.store.DownloadStore
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** What every store has to do. */
abstract class StoreContractTest {

    open fun createStore(name: String): DownloadStore = FileDownloadStore(name)

    private fun record(id: String, title: String = "Title") =
        DownloadRecord(Download(id, DownloadRequest("https://example.com") { this.title = title }, DownloadStatus.Paused), TransferState(), "address")

    @Test
    fun keepsRecords() = runTest {
        val name = "Test ${Random.nextLong()}"
        val ids = listOf("a", "A", "../ü/\\:", "😀", "x".repeat(300), " ")
        val store = createStore(name)
        assertEquals(emptyList(), store.load())
        for (id in ids) store.save(record(id))
        for (id in ids) store.save(record(id, title = "New ü\n$id"))

        // As after a restart of the app.
        val loaded = createStore(name).load()
        assertEquals(ids.toSet(), loaded.map { it.id }.toSet())
        assertEquals(ids.size, loaded.size)
        for (record in loaded) assertEquals("New ü\n${record.id}", record.download.request.title)

        assertEquals(emptyList(), createStore("$name other").load())
        for (id in ids) {
            store.delete(id)
            store.delete(id)
        }
        assertEquals(emptyList(), createStore(name).load())
    }
}
