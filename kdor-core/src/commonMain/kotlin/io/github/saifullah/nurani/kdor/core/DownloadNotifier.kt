package io.github.saifullah.nurani.kdor.core

/**
 * Shows downloads outside of the app. Kdor has one for each platform that can be changed in many ways. Implement this
 * interface to do something else, for example to update a Live Activity or a widget.
 *
 * The functions are called in the background, one after the other.
 */
public interface DownloadNotifier {

    /** Called once, before the other functions. [controller] carries out what the user taps. */
    public fun attach(controller: DownloadController) {}

    /** A download is new or has changed. Also called for each step of its progress. */
    public fun update(download: Download)

    /** The download was taken out of the list. */
    public fun remove(id: String) {}

    public fun close() {}

    public companion object {
        /** Shows nothing. */
        public val None: DownloadNotifier = object : DownloadNotifier {
            override fun update(download: Download) = Unit
        }
    }
}
