package io.github.saifullah.nurani.kdor

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import io.github.saifullah.nurani.kdor.core.Download
import java.io.File

/** Lets other apps read the file of a download, after the user has chosen to open it with them. See [contentUri]. */
public class KdorFileProvider : FileProvider()

/**
 * The address of the completed file for other apps, for example to share it. Null when the download is not complete, or when
 * its file is in a folder of your own that [KdorFileProvider] does not know.
 */
public fun Download.contentUri(context: Context): Uri? {
    val file = file ?: return null
    if (file.startsWith("content://")) return Uri.parse(file)
    return try {
        FileProvider.getUriForFile(context, "${context.packageName}.kdor.files", File(file))
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * Opens the completed file with another app. Null in the same cases as [contentUri]. Starting it throws an
 * `ActivityNotFoundException` when there is no app for this type of file.
 */
public fun Download.openIntent(context: Context): Intent? {
    val uri = contentUri(context) ?: return null
    return Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}
