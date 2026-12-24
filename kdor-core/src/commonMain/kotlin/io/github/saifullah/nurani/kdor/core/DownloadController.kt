package io.github.saifullah.nurani.kdor.core

/**
 * Controls downloads by their id. None of these functions wait: the result is visible in the status of the download.
 * An id that is not known, or a status in which a function makes no sense, is ignored.
 */
public interface DownloadController {
    /** The name of this instance of Kdor. */
    public val name: String

    /** The download with this [id] as it is now, or null. */
    public fun find(id: String): Download?

    /** Stops a download and keeps what it has, so that [resume] continues at the same place. */
    public fun pause(id: String)

    /** Continues a download that is paused, has failed or was cancelled. */
    public fun resume(id: String)

    /** Stops a download and deletes what it has. It stays in the list as [DownloadStatus.Cancelled]. */
    public fun cancel(id: String)

    /**
     * Takes a download out of the list, and stops it when it is running.
     *
     * @param deleteFile Also deletes the file of a completed download. What is incomplete is always deleted.
     */
    public fun remove(id: String, deleteFile: Boolean = false)
}
