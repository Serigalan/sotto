// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import com.serigalan.sotto.core.Folder
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A folder the user chose in Android's picker, or one in it. Its files are only reached through the app that offers them. */
class ChosenFolder private constructor(private val resolver: ContentResolver, private val tree: Uri, private val id: String, override val name: String) : Folder {
    private fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    /** Whatever that other app does wrong is trouble with the folder, and no reason to end this one. */
    private fun <T> asking(what: () -> T?): T = try {
        what()
    } catch (e: RuntimeException) {
        throw IOException(e)
    } ?: throw IOException("not possible in $name")

    override fun list(): List<Folder.Entry> = asking {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null)?.use { rows ->
            buildList { while (rows.moveToNext()) add(Folder.Entry(rows.getString(0), rows.getString(1).orEmpty(), rows.getString(2) == Document.MIME_TYPE_DIR, if (rows.isNull(3)) 0 else rows.getLong(3))) }
        }
    }

    override fun open(entry: Folder.Entry): Folder = ChosenFolder(resolver, tree, entry.id, entry.name)
    override fun read(entry: Folder.Entry): InputStream = asking { resolver.openInputStream(uri(entry.id)) }
    override fun write(name: String): OutputStream = asking { resolver.openOutputStream(create(name, "application/octet-stream"), "w") }
    override fun make(name: String): Folder = ChosenFolder(resolver, tree, DocumentsContract.getDocumentId(create(name, Document.MIME_TYPE_DIR)), name)
    private fun create(name: String, type: String): Uri = asking { DocumentsContract.createDocument(resolver, uri(id), type, name) }

    override fun rename(entry: Folder.Entry, name: String) {
        asking { DocumentsContract.renameDocument(resolver, uri(entry.id), name) }
    }

    override fun delete(entry: Folder.Entry) {
        if (!asking { DocumentsContract.deleteDocument(resolver, uri(entry.id)) }) throw IOException("cannot delete ${entry.name}")
    }

    companion object {
        /** The folder behind what the picker answered. Null when it is gone, or may not be used any more. */
        fun of(context: Context, chosen: String): ChosenFolder? = try {
            val tree = Uri.parse(chosen)
            val id = DocumentsContract.getTreeDocumentId(tree)
            context.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, id), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null)?.use {
                if (it.moveToFirst()) ChosenFolder(context.contentResolver, tree, id, it.getString(0).orEmpty()) else null
            }
        } catch (e: RuntimeException) {
            Log.w("Backup", "cannot use the folder", e)
            null
        }

        /** Where the folder is, from the top of the phone's storage on, as the picker shows it. */
        fun nameOf(chosen: String): String = try {
            DocumentsContract.getTreeDocumentId(Uri.parse(chosen)).let { it.substringAfter(':').ifEmpty { it.substringBefore(':') } }
        } catch (_: IllegalArgumentException) {
            chosen
        }

        /** Asks Android to let Sotto use the folder from now on, and gives back the one [before]. False when it may only be used this once. */
        fun keep(context: Context, chosen: Uri, before: String?): Boolean {
            val resolver = context.contentResolver
            try {
                resolver.takePersistableUriPermission(chosen, BOTH)
            } catch (_: SecurityException) {
                return false
            }
            if (before != null && before != chosen.toString()) try {
                resolver.releasePersistableUriPermission(Uri.parse(before), BOTH)
            } catch (_: SecurityException) {
                // It was taken back already.
            }
            return true
        }

        private const val BOTH = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
