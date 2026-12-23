// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

/** A web address in a text and where it stands. */
data class Link(val start: Int, val end: Int, val url: String)

private val ADDRESS = Regex("""(?i)\b(?:https?://|www\.)[^\s<>"„“”«»]+""")
private const val AFTER = ".,;:!?'’…"
private val PAIRS = mapOf(')' to '(', ']' to '[', '}' to '{')

/** The web addresses in [text]. What closes the sentence around one, such as a full stop or a bracket, is not part of it. */
fun findLinks(text: String): List<Link> = ADDRESS.findAll(text).mapNotNull { found ->
    var address = found.value
    while (address.isNotEmpty()) {
        val last = address.last()
        val opened = PAIRS[last]
        val loose = if (opened != null) address.count { it == last } > address.count { it == opened } else last in AFTER
        if (!loose) break
        address = address.dropLast(1)
    }
    val host = address.substringAfter("://").removePrefix("www.").substringBefore('/')
    if (host.isEmpty()) null
    else Link(found.range.first, found.range.first + address.length, if ("://" in address) address else "https://$address")
}.toList()

/** The address of a call in [text] that whoever has it can join. */
fun findCallLink(text: String): String? = findLinks(text).firstOrNull { it.url.startsWith("https://signal.link/call/#") }?.url
