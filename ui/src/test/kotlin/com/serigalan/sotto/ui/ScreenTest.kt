// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.serigalan.kompakt.kit.AppFrame
import com.serigalan.kompakt.kit.KompaktTheme
import java.io.File
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Shows screens as large as the Kompakt's, 480 × 800 pixels, in German, and keeps pictures of them in
 * `ui/build/shots`, so that every change can be looked at.
 */
@RunWith(RobolectricTestRunner::class)
abstract class ScreenTest {
    @get:Rule val rule = createComposeRule()

    private var content by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var started = false

    /** Puts a screen on the display in place of the one before. */
    protected fun show(screen: @Composable () -> Unit) {
        content = null
        if (!started) {
            started = true
            rule.setContent { KompaktTheme { AppFrame { content?.invoke() } } }
        }
        rule.waitForIdle()
        content = screen
        rule.waitForIdle()
    }

    protected fun shot(name: String, screen: (@Composable () -> Unit)? = null) {
        if (screen != null) show(screen)
        rule.waitForIdle()
        val picture = rule.onRoot().captureToImage().asAndroidBitmap()
        val folder = File("build/shots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    protected fun tap(text: String) {
        rule.onNodeWithText(text).performClick()
        rule.waitForIdle()
    }

    /** Turns to the next page with the arrow of the page bar. */
    protected fun turn() {
        rule.onAllNodesWithContentDescription("Nächste Seite").onFirst().performClick()
        rule.waitForIdle()
    }
}
