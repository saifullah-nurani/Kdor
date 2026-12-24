@file:OptIn(ExperimentalForeignApi::class)

package io.github.saifullah.nurani.kdor.internal

import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSData
import platform.Foundation.NSDictionary
import platform.Foundation.NSFileHandle
import platform.Foundation.closeFile
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.dictionaryWithContentsOfFile
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.seekToEndOfFile
import platform.Foundation.writeToFile

/** Keeps what iOS has downloaded until Kdor needs it. In between, the app can end and start again. */
internal class Inbox(private val folder: String) {

    class File(val path: String, val size: Long, val head: ResponseHead)

    private class Head(override val status: Int, override val headers: HttpHeaders, override val url: String) : ResponseHead

    fun putFile(id: String, path: String, head: ResponseHead) {
        createFolder()
        val values = mapOf<Any?, Any>(
            "status" to head.status,
            "url" to head.url,
            "names" to head.headers.map { it.name },
            "values" to head.headers.map { it.value },
        )
        @Suppress("CAST_NEVER_SUCCEEDS")
        (values as NSDictionary).writeToFile(path(id, HEAD), atomically = true)
        Files.move(path, path(id, FILE))
        Files.delete(path(id, RESUME))
    }

    fun file(id: String): File? {
        val values = NSDictionary.dictionaryWithContentsOfFile(path(id, HEAD)) ?: return null
        val handle = NSFileHandle.fileHandleForReadingAtPath(path(id, FILE)) ?: return null
        val size = handle.seekToEndOfFile().toLong()
        handle.closeFile()

        val headers = HttpHeaders.Builder()
        val names = values["names"] as? List<*> ?: return null
        val texts = values["values"] as? List<*> ?: return null
        names.zip(texts).forEach { (name, value) -> headers.add(name.toString(), value.toString()) }
        return File(path(id, FILE), size, Head((values["status"] as Number).toInt(), headers.build(), values["url"].toString()))
    }

    fun putResumeData(id: String, data: NSData) {
        createFolder()
        data.writeToFile(path(id, RESUME), atomically = true)
    }

    /** What iOS needs to continue. It is of use only once. */
    fun takeResumeData(id: String): NSData? {
        val data = NSData.dataWithContentsOfFile(path(id, RESUME))
        Files.delete(path(id, RESUME))
        return data
    }

    fun clear(id: String) {
        listOf(FILE, HEAD, RESUME).forEach { Files.delete(path(id, it)) }
    }

    private fun createFolder() {
        if (Files.exists(folder)) return
        Files.createFolder(folder)
        Files.excludeFromBackup(folder)
    }

    private fun path(id: String, kind: String) = "$folder/${fileKey(id)}.$kind"

    private companion object {
        const val FILE = "file"
        const val HEAD = "head"
        const val RESUME = "resume"
    }
}
