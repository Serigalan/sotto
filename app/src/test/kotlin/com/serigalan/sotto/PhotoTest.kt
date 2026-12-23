// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Photos come from the Kompakt's own gallery, and where that cannot be had from Android's files. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class PhotoTest : WholeApp() {
    @get:Rule val temporary = TemporaryFolder()

    private fun install() = shadowOf(rule.activity.packageManager).run {
        val gallery = ComponentName("com.mudita.camera", "com.mudita.camera.Gallery")
        addActivityIfNotPresent(gallery)
        addIntentFilterForActivity(gallery, IntentFilter(Intent.ACTION_GET_CONTENT, "kompaktImage/*").apply { addCategory(Intent.CATEGORY_DEFAULT) })
    }

    private fun photo(name: String, color: Int): File = temporary.newFile(name).apply {
        val picture = Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    /** What Sotto asked another app for. */
    private fun asked(): Intent {
        rule.waitForIdle()
        return shadowOf(rule.activity).peekNextStartedActivityForResult().intent
    }

    private fun answer(data: Uri) {
        rule.waitForIdle()
        rule.runOnUiThread { shadowOf(rule.activity).run { receiveResult(nextStartedActivityForResult.intent, Activity.RESULT_OK, Intent().setData(data)) } }
    }

    private fun attach() {
        tap("Ada Lovelace")
        waitFor("Neue Nachrichten")
        tapOn("Anhängen")
        tap("Foto auswählen")
    }

    @Test fun theGalleryOfTheKompaktGivesOnePhotoAfterAnother() {
        waitFor("Ada Lovelace")
        install()
        shadowOf(rule.activity.application as App).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
        attach()
        assertEquals("com.mudita.camera" to "kompaktImage/*", asked().run { `package` to type })
        // It answers with a bare path, whatever signs are in it.
        answer(Uri.parse(photo("Am See #1.jpg", Color.GRAY).path))
        waitFor("Nur einmal ansehen")
        shot("o1-photo")
        tapOn("Foto hinzufügen")
        assertEquals("kompaktImage/*", asked().type)
        answer(Uri.parse(photo("Am See #2.jpg", Color.LTGRAY).path))
        waitFor("2 Fotos")
        shot("o2-photos")
        type("Am See")
        rule.onNodeWithText("Senden").performClick()
        until { files("Am See") == 2 }
        waitFor("Am See")
    }

    @Test fun withoutLeaveToReadThemAndroidsFilesAreOpened() {
        waitFor("Ada Lovelace")
        install()
        attach()
        rule.waitForIdle()
        val request = shadowOf(rule.activity).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.READ_EXTERNAL_STORAGE), request.requestedPermissions.toList())
        rule.runOnUiThread { rule.activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED)) }
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked().action)
    }

    @Test fun otherPhonesAreNotAskedForAnything() {
        waitFor("Ada Lovelace")
        attach()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked().action)
        answer(Uri.fromFile(temporary.newFile("Notizen.txt").apply { writeText("kein Bild") }))
        waitFor("Diese Datei kann nicht gelesen werden")
    }

    private fun files(text: String) = runBlocking {
        parts.store.read {
            val message = messageQueries.newest(chatQueries.byPerson(personQueries.byAci(TestApp.ADA).executeAsOne().id).executeAsOne().id, 1).executeAsOne()
            if (message.body == text) attachmentQueries.of(message.id).executeAsList().size else 0
        }
    }
}
