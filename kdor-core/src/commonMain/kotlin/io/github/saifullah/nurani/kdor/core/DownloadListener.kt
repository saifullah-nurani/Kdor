package io.github.saifullah.nurani.kdor.core

/**
 * Tells you what happens, on the main thread. In Kotlin the flows of Kdor are often more convenient. This is for code
 * that cannot use them, such as Swift and Java.
 */
public interface DownloadListener {
    /** Something about a download is different, for example its progress. Also called before the other functions. */
    public fun onChanged(download: Download) {}

    public fun onCompleted(download: Download) {}

    public fun onFailed(download: Download, error: DownloadError) {}

    /** The download was taken out of the list. */
    public fun onRemoved(id: String) {}
}

/**
 * A [DownloadListener] that does nothing. Swift has no default functions in protocols that come from Kotlin, so there
 * you inherit from this class and override only what you need.
 */
public open class DownloadListenerAdapter : DownloadListener {
    override fun onChanged(download: Download) {}
    override fun onCompleted(download: Download) {}
    override fun onFailed(download: Download, error: DownloadError) {}
    override fun onRemoved(id: String) {}
}
