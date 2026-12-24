package io.github.saifullah.nurani.kdor.internal

import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.hash.HashAlgorithm
import io.github.saifullah.nurani.kdor.core.hash.hash

/**
 * An id as a file name. An app can use any text as an id, but not any text can be a file name. Some file systems do not
 * tell "A" and "a" apart either.
 */
internal fun fileKey(id: String): String {
    val isSafe = id.length in 1..64 && id.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }
    return if (isSafe) id else id.encodeToByteArray().hash(HashAlgorithm.SHA256)
}

/** The name of a file while it is incomplete. The dot hides it from users and galleries. */
internal fun partialFileName(id: String): String = ".kdor-${fileKey(id)}.part"

/** "photo.jpg", "photo (1).jpg", "photo (2).jpg" and so on. */
internal fun numberedNames(fileName: String): Sequence<String> {
    var dot = fileName.lastIndexOf('.')
    if (dot > 0 && fileName.substring(0, dot).endsWith(".tar", ignoreCase = true)) dot -= ".tar".length
    val name = if (dot > 0) fileName.substring(0, dot) else fileName
    val extension = if (dot > 0) fileName.substring(dot) else ""
    return sequenceOf(fileName) + generateSequence(1) { it + 1 }.map { "$name ($it)$extension" }
}

/** "a//b/../c" as "a", "b", "c". A subfolder must not lead out of its folder. */
internal fun folderNames(subfolder: String): List<String> =
    subfolder.split('/', '\\').map { it.trim() }.filter { it.isNotEmpty() && it != "." && it != ".." }

internal fun fileExists(fileName: String) =
    KdorException(DownloadErrorCode.FileExists, "There is a file with the name $fileName already")
