package io.github.saifullah.nurani.kdor.core.store

import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadError
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadPriority
import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.FileConflict
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.core.engine.Segment
import io.github.saifullah.nurani.kdor.core.engine.TransferState
import io.github.saifullah.nurani.kdor.core.hash.Checksum
import io.github.saifullah.nurani.kdor.core.hash.HashAlgorithm
import io.github.saifullah.nurani.kdor.core.http.HttpMethod
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64

/**
 * Everything that has to be saved to continue a download later.
 *
 * @property download What the app sees. [Download.file] is not saved, because Kdor finds it with [address].
 * @property transfer What the engine needs to continue.
 * @property address Where the storage keeps the file, complete or not. Null when there is none yet.
 */
public class DownloadRecord(
    public val download: Download,
    public val transfer: TransferState,
    public val address: String?,
) {
    public val id: String get() = download.id

    /** The record as one line of text, for stores that do not want to know what is in it. */
    public fun encode(): String = json.encodeToString(SavedDownload.serializer(), toSaved())

    public companion object {
        /** Reads what [encode] has written, also with an older version of Kdor. Returns null when that is not possible. */
        public fun decodeOrNull(text: String): DownloadRecord? = try {
            json.decodeFromString(SavedDownload.serializer(), text).toRecord()
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

private val json = Json {
    ignoreUnknownKeys = true
    // An unknown name in an enum becomes the default value.
    coerceInputValues = true
}

// These classes are the format on the disk. A new property needs a default value, and names must not change.

@Serializable
private class SavedDownload(
    val id: String,
    val request: SavedRequest,
    val status: DownloadStatus = DownloadStatus.Paused,
    val fileName: String? = null,
    val mimeType: String? = null,
    val totalBytes: Long? = null,
    val error: SavedError? = null,
    val createdAt: Long = 0,
    val finishedAt: Long? = null,
    val address: String? = null,
    val transfer: SavedTransfer = SavedTransfer(),
)

@Serializable
private class SavedRequest(
    val url: String,
    val id: String? = null,
    val fileName: String? = null,
    val destination: SavedDestination = SavedDestination(),
    val ifFileExists: FileConflict = FileConflict.Rename,
    val method: HttpMethod = HttpMethod.GET,
    val headers: List<List<String>> = emptyList(),
    val body: String? = null,
    val connections: Int? = null,
    val priority: DownloadPriority = DownloadPriority.Normal,
    val network: NetworkRequirement? = null,
    val checksum: SavedChecksum? = null,
    val title: String? = null,
    val tag: String? = null,
    val metadata: Map<String, String> = emptyMap(),
    val showNotification: Boolean = true,
)

@Serializable
private class SavedDestination(val kind: Kind = Kind.AppFolder, val path: String = "") {
    @Serializable
    enum class Kind {
        @SerialName("app")
        AppFolder,

        @SerialName("downloads")
        PublicDownloads,

        @SerialName("folder")
        Folder,
    }
}

@Serializable
private class SavedChecksum(val algorithm: HashAlgorithm, val value: String)

@Serializable
private class SavedError(
    val code: DownloadErrorCode = DownloadErrorCode.Unknown,
    val message: String = "",
    val httpStatus: Int? = null,
    val retryAfterMillis: Long? = null,
)

@Serializable
private class SavedTransfer(
    val segments: List<SavedSegment> = emptyList(),
    val totalBytes: Long? = null,
    val acceptsRanges: Boolean = false,
    val etag: String? = null,
    val lastModified: String? = null,
    val engineData: String? = null,
)

@Serializable
private class SavedSegment(val start: Long, val end: Long? = null, val downloaded: Long = 0)

private fun DownloadRecord.toSaved() = SavedDownload(
    id = id,
    request = download.request.toSaved(),
    status = download.status,
    fileName = download.fileName,
    mimeType = download.mimeType,
    totalBytes = download.totalBytes,
    error = download.error?.let { SavedError(it.code, it.message, it.httpStatus, it.retryAfterMillis) },
    createdAt = download.createdAtMillis,
    finishedAt = download.finishedAtMillis,
    address = address,
    transfer = SavedTransfer(
        segments = transfer.segments.map { SavedSegment(it.start, it.end, it.downloadedBytes) },
        totalBytes = transfer.totalBytes,
        acceptsRanges = transfer.acceptsRanges,
        etag = transfer.etag,
        lastModified = transfer.lastModified,
        engineData = transfer.engineData,
    ),
)

private fun DownloadRequest.toSaved() = SavedRequest(
    url = url,
    id = id,
    fileName = fileName,
    destination = when (val destination = destination) {
        is Destination.AppFolder -> SavedDestination(SavedDestination.Kind.AppFolder, destination.subfolder)
        is Destination.PublicDownloads -> SavedDestination(SavedDestination.Kind.PublicDownloads, destination.subfolder)
        is Destination.Folder -> SavedDestination(SavedDestination.Kind.Folder, destination.path)
    },
    ifFileExists = ifFileExists,
    method = method,
    headers = headers.map { listOf(it.name, it.value) },
    body = body?.let(Base64::encode),
    connections = connections,
    priority = priority,
    network = network,
    checksum = checksum?.let { SavedChecksum(it.algorithm, it.value) },
    title = title,
    tag = tag,
    metadata = metadata,
    showNotification = showNotification,
)

private fun SavedDownload.toRecord(): DownloadRecord {
    val state = TransferState(
        segments = transfer.segments.map { Segment(it.start, it.end, it.downloaded) },
        totalBytes = transfer.totalBytes,
        acceptsRanges = transfer.acceptsRanges,
        etag = transfer.etag,
        lastModified = transfer.lastModified,
        engineData = transfer.engineData,
    )
    val download = Download(
        id = id,
        request = request.toRequest(),
        status = status,
        fileName = fileName,
        mimeType = mimeType,
        downloadedBytes = state.downloadedBytes,
        totalBytes = totalBytes,
        error = error?.let { DownloadError(it.code, it.message, it.httpStatus, it.retryAfterMillis) },
        createdAtMillis = createdAt,
        finishedAtMillis = finishedAt,
    )
    return DownloadRecord(download, state, address)
}

private fun SavedRequest.toRequest(): DownloadRequest {
    val saved = this
    return DownloadRequest(url) {
        id = saved.id
        fileName = saved.fileName
        destination = when (saved.destination.kind) {
            SavedDestination.Kind.AppFolder -> Destination.AppFolder(saved.destination.path)
            SavedDestination.Kind.PublicDownloads -> Destination.PublicDownloads(saved.destination.path)
            SavedDestination.Kind.Folder -> Destination.Folder(saved.destination.path)
        }
        ifFileExists = saved.ifFileExists
        method = saved.method
        saved.headers.forEach { (name, value) -> headers.add(name, value) }
        body = saved.body?.let(Base64::decode)
        connections = saved.connections
        priority = saved.priority
        network = saved.network
        checksum = saved.checksum?.let { Checksum(it.algorithm, it.value) }
        title = saved.title
        tag = saved.tag
        metadata += saved.metadata
        showNotification = saved.showNotification
    }
}
