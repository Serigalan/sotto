// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.serigalan.sotto.Parts
import com.serigalan.sotto.device.KompaktGallery
import com.serigalan.sotto.ui.R

/**
 * Lets photos be chosen: one in the Kompakt's own gallery, or where there is none, or Sotto may not read what lies there,
 * any number in Android's list of files.
 */
@Composable
internal fun rememberPhotoPicker(parts: Parts, onPicked: (List<Uri>) -> Unit): () -> Unit {
    val context = LocalContext.current
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) onPicked(it) }
    val gallery = rememberLauncherForActivityResult(KompaktGallery) { if (it != null) onPicked(listOf(it)) }

    fun openFiles() = try {
        files.launch(arrayOf("image/*"))
    } catch (_: ActivityNotFoundException) {
        parts.nav.say(parts.words.text(R.string.no_picker))
    }

    fun openGallery() = try {
        gallery.launch(Unit)
    } catch (_: ActivityNotFoundException) {
        openFiles()
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) openGallery() else openFiles() }
    return {
        when {
            !KompaktGallery.isHere(context) -> openFiles()
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED -> openGallery()
            else -> permission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
}
