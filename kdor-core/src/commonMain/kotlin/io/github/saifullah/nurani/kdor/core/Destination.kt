package io.github.saifullah.nurani.kdor.core

/** Where a file goes. */
public sealed interface Destination {

    /**
     * A folder of the app. Nobody else sees it, it needs no permission, and it is deleted together with the app.
     *
     * @property subfolder For example "podcasts/2025". Missing folders are created.
     */
    public data class AppFolder(public val subfolder: String = "") : Destination

    /**
     * A folder that the user can see. On Android this is *Download*, and the file stays when the app is deleted. On
     * iOS it is the folder of the app in the *Files* app, which needs `UIFileSharingEnabled` and
     * `LSSupportsOpeningDocumentsInPlace` in Info.plist.
     *
     * Android 9 and older need the permission `WRITE_EXTERNAL_STORAGE` for this. Newer versions need none.
     */
    public data class PublicDownloads(public val subfolder: String = "") : Destination

    /**
     * A folder of your choice.
     *
     * @property path An absolute path. On Android it can also be the `content://` address of a folder that the user
     * picked with `ACTION_OPEN_DOCUMENT_TREE`.
     */
    public data class Folder(public val path: String) : Destination
}

/** What happens when the folder already has a file with this name. */
public enum class FileConflict {
    /** The new file gets a number, for example "photo (1).jpg". */
    Rename,

    /** The new file replaces the old one, after the download is complete. */
    Overwrite,

    /** The download fails with [DownloadErrorCode.FileExists]. */
    Fail,
}
