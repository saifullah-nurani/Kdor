package io.github.saifullah.nurani.kdor.core.file

/** The usual file types. Kdor downloads files of any type: this is only for finding names and for opening files. */
public object MimeTypes {
    public const val UNKNOWN: String = "application/octet-stream"

    /** The ending for [mimeType] without a dot, for example "pdf", or null when there is no usual one. */
    public fun extension(mimeType: String?): String? = extensions[mimeType?.substringBefore(';')?.trim()?.lowercase()]

    /** The type of a file with this name, or null when the ending is not known. */
    public fun fromFileName(fileName: String): String? = types[fileName.substringAfterLast('.', "").lowercase()]

    // The first type of an ending and the first ending of a type count.
    private val known = listOf(
        // Documents
        "pdf" to "application/pdf",
        "epub" to "application/epub+zip",
        "txt" to "text/plain",
        "csv" to "text/csv",
        "html" to "text/html",
        "htm" to "text/html",
        "xml" to "application/xml",
        "xml" to "text/xml",
        "json" to "application/json",
        "md" to "text/markdown",
        "rtf" to "application/rtf",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "odt" to "application/vnd.oasis.opendocument.text",
        "ods" to "application/vnd.oasis.opendocument.spreadsheet",
        "odp" to "application/vnd.oasis.opendocument.presentation",
        "ics" to "text/calendar",
        "vcf" to "text/vcard",
        // Pictures
        "jpg" to "image/jpeg",
        "jpg" to "image/jpg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "avif" to "image/avif",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "bmp" to "image/bmp",
        "svg" to "image/svg+xml",
        "tiff" to "image/tiff",
        "tif" to "image/tiff",
        "ico" to "image/x-icon",
        "psd" to "image/vnd.adobe.photoshop",
        // Sound
        "mp3" to "audio/mpeg",
        "mp3" to "audio/mp3",
        "m4a" to "audio/mp4",
        "m4a" to "audio/x-m4a",
        "aac" to "audio/aac",
        "ogg" to "audio/ogg",
        "opus" to "audio/opus",
        "flac" to "audio/flac",
        "flac" to "audio/x-flac",
        "wav" to "audio/wav",
        "wav" to "audio/x-wav",
        "mid" to "audio/midi",
        // Video
        "mp4" to "video/mp4",
        "m4v" to "video/x-m4v",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "mov" to "video/quicktime",
        "avi" to "video/x-msvideo",
        "3gp" to "video/3gpp",
        "ts" to "video/mp2t",
        "mpg" to "video/mpeg",
        "mpeg" to "video/mpeg",
        "m3u8" to "application/vnd.apple.mpegurl",
        "mpd" to "application/dash+xml",
        "srt" to "application/x-subrip",
        "vtt" to "text/vtt",
        // Archives and programs
        "zip" to "application/zip",
        "zip" to "application/x-zip-compressed",
        "rar" to "application/vnd.rar",
        "rar" to "application/x-rar-compressed",
        "7z" to "application/x-7z-compressed",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
        "gz" to "application/x-gzip",
        "bz2" to "application/x-bzip2",
        "xz" to "application/x-xz",
        "zst" to "application/zstd",
        "apk" to "application/vnd.android.package-archive",
        "jar" to "application/java-archive",
        "dmg" to "application/x-apple-diskimage",
        "iso" to "application/x-iso9660-image",
        "torrent" to "application/x-bittorrent",
        "sqlite" to "application/vnd.sqlite3",
        "wasm" to "application/wasm",
        // Fonts
        "ttf" to "font/ttf",
        "otf" to "font/otf",
        "woff" to "font/woff",
        "woff2" to "font/woff2",
    )

    private val types = known.reversed().toMap()
    private val extensions = known.reversed().associate { (extension, type) -> type to extension }
}
