package io.github.saifullah.nurani.kdor

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import io.github.saifullah.nurani.kdor.internal.numberedNames
import java.io.File
import java.io.FileNotFoundException

/**
 * Folders like those that a user can pick, without the picker. What goes wrong here goes wrong in the same way as in the folders
 * of Android. There are four kinds:
 * - [DISK]: like the memory of a phone, files can be written anywhere
 * - [CLOUD]: like most clouds, refuses to open a file for reading and writing
 * - [PIPE]: like some clouds, opens it, but then only accepts everything in its order
 * - [FIXED]: files keep their first name
 */
class TestDocumentsProvider : DocumentsProvider() {

    private fun file(documentId: String) = File(context!!.cacheDir, "test documents/$documentId")

    override fun onCreate() = true

    override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(projection ?: arrayOf(Root.COLUMN_ROOT_ID))

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        require(file(documentId).exists()) { "Failed to determine if $documentId is child of $parentDocumentId" }
        return documentId.startsWith("$parentDocumentId/")
    }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor {
        if (!file(documentId).exists()) throw FileNotFoundException(documentId)
        return cursor(projection).also { it.add(documentId) }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<String>?, sortOrder: String?): Cursor =
        cursor(projection).also { cursor -> file(parentDocumentId).list().orEmpty().forEach { cursor.add("$parentDocumentId/$it") } }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val folder = file(parentDocumentId)
        folder.mkdirs()
        val name = freeName(folder, displayName)
        check(File(folder, name).createNewFile()) { "Failed to touch $name" }
        return "$parentDocumentId/$name"
    }

    override fun renameDocument(documentId: String, displayName: String): String? {
        if (documentId.startsWith(FIXED)) return super.renameDocument(documentId, displayName)
        val file = file(documentId)
        val name = freeName(file.parentFile!!, displayName)
        check(file.renameTo(File(file.parentFile, name))) { "Failed to rename to $name" }
        return "${documentId.substringBeforeLast('/')}/$name"
    }

    private fun freeName(folder: File, displayName: String): String =
        numberedNames(displayName).take(32).firstOrNull { !File(folder, it).exists() } ?: throw FileNotFoundException("Failed to create unique file")

    override fun deleteDocument(documentId: String) {
        if (!file(documentId).delete()) throw FileNotFoundException(documentId)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode == "rw" && documentId.startsWith(CLOUD)) throw UnsupportedOperationException("Not in a cloud")
        if (mode == "rw" && documentId.startsWith(PIPE)) return ParcelFileDescriptor.createPipe()[1]
        return ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
    }

    private fun cursor(projection: Array<String>?) = MatrixCursor(
        projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_FLAGS),
    )

    private fun MatrixCursor.add(documentId: String) {
        val flags = Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE
        newRow()
            .add(Document.COLUMN_DOCUMENT_ID, documentId)
            .add(Document.COLUMN_DISPLAY_NAME, documentId.substringAfterLast('/'))
            .add(Document.COLUMN_SIZE, file(documentId).length())
            .add(Document.COLUMN_FLAGS, if (documentId.startsWith(FIXED)) flags else flags or Document.FLAG_SUPPORTS_RENAME)
    }

    companion object {
        const val DISK = "disk"
        const val CLOUD = "cloud"
        const val PIPE = "pipe"
        const val FIXED = "fixed"

        fun folder(context: Context, kind: String): Uri =
            DocumentsContract.buildTreeDocumentUri("${context.packageName}.documents", kind)
    }
}
