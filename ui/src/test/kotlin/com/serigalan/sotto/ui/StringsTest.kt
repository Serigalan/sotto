// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** English and German say the same things, with the same gaps to fill. */
class StringsTest {
    private val gap = Regex("""%\d+\$[ds]""")

    private fun texts(folder: String): Map<String, String> = buildMap {
        for (file in File("src/main/res/$folder").listFiles().orEmpty().sorted()) {
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
            for (tag in listOf("string", "plurals")) {
                val found = root.getElementsByTagName(tag)
                for (i in 0 until found.length) (found.item(i) as Element).let { e -> check(put("$tag ${e.getAttribute("name")}", e.textContent) == null) { "twice: ${e.getAttribute("name")}" } }
            }
        }
    }

    @Test fun bothLanguagesHaveTheSameTexts() {
        val english = texts("values")
        val german = texts("values-de")
        assertEquals(english.keys, german.keys)
        for ((name, text) in english) assertEquals(name, gaps(text), gaps(german.getValue(name)))
    }

    private fun gaps(text: String) = gap.findAll(text).map { it.value }.toSortedSet()

    @Test fun noTextIsLeftUnused() {
        val source = File("src/main/kotlin").walk().plus(File("../app/src/main").walk()).filter { it.extension == "kt" || it.extension == "xml" }.joinToString("\n") { it.readText() }
        val unused = texts("values").keys.map { it.substringAfter(' ') }.filter { "string.$it" !in source && "plurals.$it" !in source && "@string/$it" !in source }
        assertTrue("unused: $unused", unused.isEmpty())
    }
}
