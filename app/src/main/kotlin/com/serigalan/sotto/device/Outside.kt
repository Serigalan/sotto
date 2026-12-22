// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.core.NewFile
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.store.Attachment
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/** Brings files into the app from the rest of the phone, and out of it again. */
class Outside(private val context: Context, private val media: MediaFiles) {
    private val shared = File(context.cacheDir, "shared")

    /** What a file is called. One without a name gets one from its kind and time. */
    fun nameOf(row: Attachment): String = row.name?.substringAfterLast('/')?.ifBlank { null } ?: run {
        val ending = MimeTypeMap.getSingleton().getExtensionFromMimeType(row.content_type)
        "Sotto-${row.id}" + if (ending != null) ".$ending" else ""
    }

    /** Puts a copy into the folder "Download". */
    @Throws(IOException::class)
    fun save(row: Attachment) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, nameOf(row))
            put(MediaStore.MediaColumns.MIME_TYPE, row.content_type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val place = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("no place in Download")
        val out = context.contentResolver.openOutputStream(place) ?: throw IOException("cannot write to Download")
        out.use { from(row).use { it.copyTo(out) } }
    }

    private fun from(row: Attachment) = media.open(row.file_ ?: throw IOException("not here"), row.file_key!!, row.size)

    /** Lets another app show a file. It gets a copy that is removed the next time the app starts. */
    @Throws(IOException::class)
    fun open(activity: Activity, row: Attachment) {
        val copy = File(shared, "${row.id}/${nameOf(row)}")
        copy.parentFile!!.mkdirs()
        copy.outputStream().use { out -> from(row).use { it.copyTo(out) } }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, row.content_type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.startActivity(Intent.createChooser(view, null))
    }

    fun forgetShared() {
        shared.deleteRecursively()
    }

    /** A file as Android's own readers want it, but in memory instead of on the disk. */
    @Throws(IOException::class)
    fun inMemory(row: Attachment): ParcelFileDescriptor {
        val memory = Os.memfd_create("sotto", 0)
        try {
            from(row).use { it.copyTo(FileOutputStream(memory)) }
            Os.lseek(memory, 0, OsConstants.SEEK_SET)
            return ParcelFileDescriptor.dup(memory)
        } finally {
            Os.close(memory)
        }
    }

    /**
     * Makes a photo ready to be sent: turned the right way up, no larger than needed, and without what the camera wrote
     * into it, such as the place where it was taken.
     */
    @Throws(IOException::class)
    fun photo(uri: Uri): NewFile {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val scale = (LONGEST.toFloat() / maxOf(info.size.width, info.size.height)).coerceAtMost(1f)
            decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        // JPEG knows no transparency; what was clear becomes white and not black.
        val flat = if (picture.hasAlpha()) Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawColor(Color.WHITE)
                drawBitmap(picture, 0f, 0f, null)
            }
        } else picture
        val out = ByteArrayOutputStream()
        flat.compress(Bitmap.CompressFormat.JPEG, 82, out)
        return NewFile(media.keep(out.toByteArray().inputStream()), AttachmentKind.PHOTO, "image/jpeg", null, flat.width.toLong(), flat.height.toLong())
    }

    /** Takes any file in as it is. Null when it is larger than Signal takes. */
    @Throws(IOException::class)
    fun file(uri: Uri): NewFile? {
        val resolver = context.contentResolver
        val (name, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) to (if (it.isNull(1)) 0L else it.getLong(1)) else null
        } ?: (null to 0L)
        if (size > LARGEST) return null
        val from = resolver.openInputStream(uri) ?: throw IOException("cannot read")
        val kept = from.use(media::keep)
        if (kept.size > LARGEST) {
            media.file(kept.name).delete()
            return null
        }
        return NewFile(kept, AttachmentKind.FILE, resolver.getType(uri) ?: "application/octet-stream", name)
    }

    /** Offers a contact card to the phone book. */
    fun toPhoneBook(name: String, numbers: List<String>): Boolean {
        val keys = listOf(ContactsContract.Intents.Insert.PHONE, ContactsContract.Intents.Insert.SECONDARY_PHONE, ContactsContract.Intents.Insert.TERTIARY_PHONE)
        val add = Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(ContactsContract.Intents.Insert.NAME, name)
        for ((key, number) in keys.zip(numbers)) add.putExtra(key, number)
        return try {
            context.startActivity(add)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    private companion object {
        /** The longer side of a photo; as in Signal's own apps. */
        const val LONGEST = 2048
        const val LARGEST = 100L * 1024 * 1024
    }
}
