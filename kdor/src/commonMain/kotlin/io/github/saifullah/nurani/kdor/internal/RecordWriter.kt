package io.github.saifullah.nurani.kdor.internal

import io.github.saifullah.nurani.kdor.core.KdorLogger
import io.github.saifullah.nurani.kdor.core.store.DownloadStore
import io.github.saifullah.nurani.kdor.core.warning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel

/**
 * Writes to the store, one thing after the other and away from the threads that download. When a download changes again
 * before it was written, it is written only once.
 */
internal class RecordWriter(private val store: DownloadStore, private val logger: KdorLogger) {

    private sealed interface Task {
        class Save(val entry: Entry) : Task
        class Delete(val id: String) : Task
        class Flush(val done: CompletableDeferred<Unit>) : Task
    }

    private val tasks = Channel<Task>(Channel.UNLIMITED)

    fun save(entry: Entry) {
        if (entry.isSaveWaiting) return
        entry.isSaveWaiting = true
        tasks.trySend(Task.Save(entry))
    }

    fun delete(id: String) {
        tasks.trySend(Task.Delete(id))
    }

    /** Waits until everything so far is written. */
    suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        if (tasks.trySend(Task.Flush(done)).isSuccess) done.await()
    }

    suspend fun run() {
        for (task in tasks) {
            try {
                when (task) {
                    is Task.Save -> save(task)
                    is Task.Delete -> store.delete(task.id)
                    is Task.Flush -> task.done.complete(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warning("The state of a download could not be saved", e)
            }
        }
    }

    private suspend fun save(task: Task.Save) {
        val entry = task.entry
        entry.isSaveWaiting = false
        if (entry.isRemoved) return
        // First look how much there is, then make sure that this much is really on the disk, and only then write it down.
        // In another order, a device that turns off could leave a hole in the file that nobody knows about.
        val record = entry.toRecord()
        try {
            entry.openFile?.sync()
        } catch (_: Exception) {
            // The engine has closed the file just now. That has brought everything to the disk as well.
        }
        store.save(record)
    }
}
