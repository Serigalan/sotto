// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import java.io.File
import org.junit.Rule
import org.robolectric.Shadows.shadowOf

/** How long to wait for something before it counts as not happening: long, because a machine that builds may be slow. */
internal const val LONG = 30_000L

/** The whole app as a finger uses it: activity, navigation, pages and database, but no connection. */
@OptIn(ExperimentalTestApi::class)
abstract class WholeApp {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    protected val parts get() = (rule.activity.application as App).let { (it.opening.value as App.Opening.Done).parts }

    /** If it does not come, a picture tells what was there instead. */
    protected fun waitFor(text: String) = try {
        rule.waitUntilAtLeastOneExists(hasText(text, substring = true), LONG)
    } catch (e: ComposeTimeoutException) {
        shot("failed-" + text.filter(Char::isLetterOrDigit))
        throw e
    }

    protected fun tap(text: String) {
        waitFor(text)
        // What just came may still move the rest.
        rule.waitForIdle()
        rule.onNodeWithText(text, substring = true).performClick()
    }

    protected fun tapOn(description: String) {
        rule.waitUntilAtLeastOneExists(hasContentDescription(description), LONG)
        rule.onNodeWithContentDescription(description).performClick()
    }

    protected fun press(text: String) {
        waitFor(text)
        rule.onNodeWithText(text, substring = true).performTouchInput { longClick() }
    }

    protected fun shot(name: String) {
        rule.waitForIdle()
        val picture = rule.onRoot().captureToImage().asAndroidBitmap()
        File("build/shots").apply { mkdirs() }.resolve("$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    protected fun type(text: String, field: Int = 0) = rule.onAllNodes(hasSetTextAction())[field].performTextInput(text)

    protected fun retype(text: String, field: Int = 0) = rule.onAllNodes(hasSetTextAction())[field].run {
        performTextClearance()
        performTextInput(text)
    }

    /** Waits for something that is not on the display. Meanwhile the main thread has to go on with what others leave to it. */
    protected fun until(done: () -> Boolean) = rule.waitUntil(LONG) {
        shadowOf(Looper.getMainLooper()).idle()
        done()
    }

    /** Turns to the next page of a list. */
    protected fun turn() {
        rule.onAllNodesWithContentDescription("Nächste Seite").onFirst().performClick()
        rule.waitForIdle()
    }
}
