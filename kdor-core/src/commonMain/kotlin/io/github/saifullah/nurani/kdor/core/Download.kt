package io.github.saifullah.nurani.kdor.core

/**
 * What is known about a download at one moment. It never changes: for the next moment there is a new one.
 *
 * @property fileName Known from the beginning when the request has it, otherwise after the server answered.
 * @property file The finished file. It is a path, or on Android a `content://` address when the file is not in a
 * folder of the app. Null until the download is [Completed][DownloadStatus.Completed]. Do not save it on iOS: the
 * folder of an app moves with each update. Save the [id] and ask Kdor again.
 * @property totalBytes Null when the server does not say how big the file is.
 * @property bytesPerSecond The current speed. 0 when no data arrives.
 * @property error Why the download [failed][DownloadStatus.Failed], or what it is waiting for to be over while it is
 * [Retrying][DownloadStatus.Retrying].
 * @property attempt How often Kdor has tried again since the last progress.
 */
public data class Download(
    public val id: String,
    public val request: DownloadRequest,
    public val status: DownloadStatus = DownloadStatus.Queued,
    public val fileName: String? = request.fileName,
    public val mimeType: String? = null,
    public val file: String? = null,
    public val downloadedBytes: Long = 0,
    public val totalBytes: Long? = null,
    public val bytesPerSecond: Long = 0,
    public val error: DownloadError? = null,
    public val attempt: Int = 0,
    public val createdAtMillis: Long = 0,
    public val finishedAtMillis: Long? = null,
) {
    public val url: String get() = request.url

    /** What to show as the name: the title, the file name or the end of the address. */
    public val displayName: String
        get() = request.title ?: fileName ?: url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')

    /** From 0 to 1, or null when the size is unknown. */
    public val progress: Float?
        get() = when {
            status == DownloadStatus.Completed -> 1f
            totalBytes == null -> null
            totalBytes == 0L -> 0f
            else -> (downloadedBytes.toDouble() / totalBytes).coerceIn(0.0, 1.0).toFloat()
        }

    /** From 0 to 100, or null when the size is unknown. It only says 100 when nothing is missing. */
    public val percent: Int?
        get() = when {
            status == DownloadStatus.Completed -> 100
            totalBytes == null -> null
            totalBytes == 0L -> 0
            else -> (downloadedBytes * 100 / totalBytes).coerceIn(0, 100).toInt()
        }

    /** The time that is left at the current speed, or null when that cannot be said. */
    public val remainingMillis: Long?
        get() {
            if (status != DownloadStatus.Downloading || totalBytes == null || bytesPerSecond <= 0) return null
            return ((totalBytes - downloadedBytes).coerceAtLeast(0).toDouble() / bytesPerSecond * 1000).toLong()
        }
}

public enum class DownloadStatus {
    /** Waits until other downloads are finished. */
    Queued,

    /** Waits for a network, or for one that fits [DownloadRequest.network]. Continues by itself. */
    WaitingForNetwork,

    /** Asks the server for the file. */
    Connecting,
    Downloading,

    /** Waits a moment after an error, then continues by itself. */
    Retrying,

    /** Has all bytes. Checks the file and puts it into its place. */
    Finishing,
    Paused,
    Completed,
    Failed,

    /** Stopped by the user. The part that was downloaded is deleted. */
    Cancelled;

    /** Uses the network or the disk right now. */
    public val isRunning: Boolean get() = this == Connecting || this == Downloading || this == Finishing

    /** Runs, or will run without anybody doing something. */
    public val isActive: Boolean get() = isRunning || this == Queued || this == WaitingForNetwork || this == Retrying

    /** Nothing more happens, unless somebody starts it again. */
    public val isFinished: Boolean get() = this == Completed || this == Failed || this == Cancelled

    public val canPause: Boolean get() = isActive && this != Finishing

    /** [DownloadController.resume] does something. */
    public val canResume: Boolean get() = this == Paused || this == Failed || this == Cancelled
}
