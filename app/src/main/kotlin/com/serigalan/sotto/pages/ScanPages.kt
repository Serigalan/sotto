// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.device.Look
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.ScanScreen
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Looks for a QR code with the camera. What it says goes to [onCode], which leads on from there or answers why it is not
 * the right one. With [paste] it may also be copied from somewhere, as text.
 */
class ScanPage(parts: Parts, private val title: String, private val paste: Boolean = false, private val onCode: suspend (String) -> String?) : Page(parts) {
    private val picture = MutableStateFlow<ImageBitmap?>(null)
    private val notice = MutableStateFlow<String?>(null)
    private val allowed = MutableStateFlow(false)

    /** The camera goes on seeing a code after it was refused; that is said once. */
    private var refused: String? = null
    private var busy = false

    private fun take(code: String) {
        if (busy || code == refused) return
        busy = true
        scope.launch {
            // The right one leads on from here, and nothing that comes after it counts.
            val wrong = onCode(code) ?: return@launch
            refused = code
            busy = false
            nav.say(wrong)
        }
    }

    private suspend fun look() {
        allowed.first { it }
        parts.look().collect { look ->
            when (look) {
                is Look.Picture -> picture.value = look.bitmap.asImageBitmap()
                is Look.Code -> take(look.text)
                Look.NoCamera -> {
                    picture.value = null
                    notice.value = parts.words.text(R.string.no_camera)
                }
            }
        }
    }

    @Composable
    override fun Show() {
        val seen by picture.collectAsStateWithLifecycle()
        val why by notice.collectAsStateWithLifecycle()
        val context = LocalContext.current
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { may ->
            if (may) allowed.value = true else notice.value = parts.words.text(R.string.camera_off)
        }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch {
                val code = try {
                    withContext(Dispatchers.IO) { parts.scanner.read(uri) }
                } catch (_: IOException) {
                    null
                }
                refused = null
                if (code != null) take(code) else nav.say(parts.words.text(R.string.no_code_in_picture))
            }
        }
        LaunchedEffect(Unit) {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) allowed.value = true
            else if (notice.value == null) ask.launch(Manifest.permission.CAMERA)
        }
        // The camera is only on while the page can be seen.
        val owner = LocalLifecycleOwner.current
        LaunchedEffect(owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { look() } }
        ScanScreen(title, seen, why, { nav.back() }, onPicture = {
            try {
                pick.launch(arrayOf("image/*"))
            } catch (_: ActivityNotFoundException) {
                nav.say(parts.words.text(R.string.no_picker))
            }
        }, onPaste = if (!paste) null else ({
            refused = null
            take(context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim())
        }))
    }
}
