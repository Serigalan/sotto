// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.ui.FactUi
import com.serigalan.sotto.ui.LicencesScreen
import com.serigalan.sotto.ui.TextScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the app is made of, and under which licence each part is. The same as in the file NOTICE. */
private val PARTS = listOf(
    FactUi("Sotto", "Apache-2.0"),
    FactUi("libsignal", "AGPL-3.0"),
    FactUi("RingRTC", "AGPL-3.0"),
    FactUi("Signal-Android (protos)", "AGPL-3.0"),
    FactUi("Kompakt Kit", "Apache-2.0"),
    FactUi("Mudita Mindful Design", "Apache-2.0"),
    FactUi("SQLCipher", "BSD-3-Clause"),
    FactUi("SQLDelight, Wire, OkHttp", "Apache-2.0"),
    FactUi("CompactCalendar", "MIT"),
    FactUi("ZXing", "Apache-2.0"),
    FactUi("libphonenumber", "Apache-2.0"),
    FactUi("Kotlin, kotlinx", "Apache-2.0"),
    FactUi("AndroidX, Compose", "Apache-2.0"),
)

class LicencesPage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() = LicencesScreen(PARTS, { nav.back() }) { i -> nav.open(LicencePage(parts, PARTS[i].value)) }
}

class LicencePage(parts: Parts, private val licence: String) : Page(parts) {
    private var paragraphs = emptyList<String>()

    override suspend fun ready() {
        paragraphs = withContext(Dispatchers.IO) {
            val text = parts.app.assets.open("licences/$licence.txt").use { it.readBytes().decodeToString() }
            // The files break their lines for a wider page than this one.
            text.split(Regex("\n\\s*\n")).map { it.trim().replace(Regex("\\s*\n\\s*"), " ") }.filter { it.isNotEmpty() }
        }
    }

    @Composable
    override fun Show() = TextScreen(licence, paragraphs, { nav.back() })
}
