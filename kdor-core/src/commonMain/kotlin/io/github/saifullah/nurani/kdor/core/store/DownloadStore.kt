package io.github.saifullah.nurani.kdor.core.store

/**
 * Remembers downloads, so that they are still there after a restart of the app. By default Kdor keeps one small file for
 * each download. Implement this to use the database of your app, or inherit from [TextDownloadStore], which is less work.
 *
 * Kdor calls the functions one after the other, never at the same time.
 */
public interface DownloadStore {
    public suspend fun load(): List<DownloadRecord>

    /** Adds a record, or replaces the one with the same id. */
    public suspend fun save(record: DownloadRecord)

    public suspend fun delete(id: String)
}

/** A store that only has to keep texts, for example in a table with the columns `id` and `text`. */
public abstract class TextDownloadStore : DownloadStore {

    protected abstract suspend fun readAll(): List<String>

    protected abstract suspend fun write(id: String, text: String)

    protected abstract suspend fun remove(id: String)

    // A text that cannot be read must not take the other downloads with it.
    override suspend fun load(): List<DownloadRecord> = readAll().mapNotNull(DownloadRecord::decodeOrNull)

    override suspend fun save(record: DownloadRecord): Unit = write(record.id, record.encode())

    override suspend fun delete(id: String): Unit = remove(id)
}

/** Forgets everything when the app ends. */
public class InMemoryDownloadStore : DownloadStore {
    private val records = mutableMapOf<String, String>()

    override suspend fun load(): List<DownloadRecord> = records.values.mapNotNull(DownloadRecord::decodeOrNull)

    override suspend fun save(record: DownloadRecord) {
        records[record.id] = record.encode()
    }

    override suspend fun delete(id: String) {
        records -= id
    }
}
