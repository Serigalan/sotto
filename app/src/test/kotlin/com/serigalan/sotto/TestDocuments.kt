// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/** What offers the folders of the phone to other apps, with a folder of this computer behind it. */
class TestDocuments : DocumentsProvider() {
    private fun file(id: String) = if (id == TOP) root else File(root, id.removePrefix("$TOP/")).also { if (!it.exists()) throw FileNotFoundException(id) }
    private fun id(file: File) = if (file == root) TOP else "$TOP/${file.relativeTo(root).path}"
    private fun table(columns: Array<out String>?) = MatrixCursor(columns ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_FLAGS))

    private fun MatrixCursor.add(file: File) {
        newRow().add(Document.COLUMN_DOCUMENT_ID, id(file)).add(Document.COLUMN_DISPLAY_NAME, file.name).add(Document.COLUMN_SIZE, file.length())
            .add(Document.COLUMN_MIME_TYPE, if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream")
    }

    override fun onCreate() = true
    override fun queryRoots(columns: Array<out String>?): Cursor = table(columns)
    override fun queryDocument(id: String, columns: Array<out String>?): Cursor = table(columns).apply { add(file(id)) }
    override fun queryChildDocuments(parent: String, columns: Array<out String>?, order: String?): Cursor = table(columns).apply { file(parent).listFiles()!!.forEach { add(it) } }
    override fun openDocument(id: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor = ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode))
    override fun isChildDocument(parent: String, id: String) = id.startsWith(parent)
    override fun deleteDocument(id: String) { file(id).deleteRecursively() }

    override fun createDocument(parent: String, type: String, name: String): String = id(File(file(parent), name).also { if (type == Document.MIME_TYPE_DIR) it.mkdir() else it.createNewFile() })
    override fun renameDocument(id: String, name: String): String = file(id).let { old -> File(old.parentFile, name).also { old.renameTo(it) } }.let(::id)

    companion object {
        private const val AUTHORITY = "test.documents"
        private const val TOP = "primary:Documents"
        lateinit var root: File

        /** Starts it for [folder], and names that folder as the picker would. */
        fun offer(folder: File): Uri {
            root = folder
            val info = ProviderInfo().apply {
                authority = AUTHORITY
                exported = true
                grantUriPermissions = true
                readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                writePermission = readPermission
            }
            Robolectric.buildContentProvider(TestDocuments::class.java).create(info)
            return DocumentsContract.buildTreeDocumentUri(AUTHORITY, TOP)
        }

        fun answer(folder: Uri): Intent = Intent().setData(folder).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }
}
