// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import java.io.File

/**
 * The Kompakt's own gallery, made for its display. It is a part of the camera app and is asked for a type of its own. It
 * gives one photo at a time, and no more of it than where it lies: to read it there takes a permission.
 */
object KompaktGallery : ActivityResultContract<Unit, Uri?>() {
    private fun ask() = Intent(Intent.ACTION_GET_CONTENT).setPackage("com.mudita.camera").setType("kompaktImage/*")

    /** Whether this phone has it. */
    fun isHere(context: Context): Boolean = ask().resolveActivity(context.packageManager) != null

    override fun createIntent(context: Context, input: Unit): Intent = ask()

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        val answer = intent?.data?.takeIf { resultCode == Activity.RESULT_OK } ?: return null
        // A bare path, in which signs such as # stand for themselves.
        return if (answer.scheme == null) Uri.fromFile(File(answer.toString())) else answer
    }
}
