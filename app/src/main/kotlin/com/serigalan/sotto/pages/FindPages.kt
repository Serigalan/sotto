// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.FindResult
import com.serigalan.sotto.core.Wanted
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.ui.Country
import com.serigalan.sotto.ui.CountryScreen
import com.serigalan.sotto.ui.CreateScreen
import com.serigalan.sotto.ui.FindNumberScreen
import com.serigalan.sotto.ui.FindUsernameScreen
import com.serigalan.sotto.ui.NoticeScreen
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.countryOf
import com.serigalan.sotto.ui.internationalNumber
import com.serigalan.sotto.ui.systemCountry
import com.serigalan.sotto.ui.withoutCallingCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the plus above the list of chats offers. */
class CreatePage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() = CreateScreen(
        onBack = { nav.back() },
        onContacts = { nav.open(ContactsPage(parts)) },
        onUsername = { nav.open(FindUsernamePage(parts)) },
        onNumber = { nav.open(FindNumberPage(parts)) },
        onGroup = { nav.open(NewGroupPage(parts)) },
        onLink = { nav.open(NewCallLinkPage(parts)) },
        onScan = ::scan,
    )

    /** For the codes of people, groups and calls, which are all links. */
    private fun scan() = nav.open(
        ScanPage(parts, parts.words.text(R.string.scan_code)) { code ->
            val page = pageOf(parts, code)
            if (page != null) nav.open(page, replace = true)
            if (page == null) parts.words.text(R.string.no_signal_code) else null
        },
    )
}

/** Looks for someone, and opens the chat with whoever is found; the way there is of no interest afterwards. */
private suspend fun Page.findAndOpen(parts: Parts, wanted: Wanted, typed: String): String? = when (val result = parts.finding.find(wanted)) {
    is FindResult.Found -> {
        val chat = parts.store.write { chatWith(result.person) }
        parts.nav.openChat(chat)
        null
    }
    is FindResult.Not -> result.trouble(parts.words, typed, wanted is Wanted.Number)
}

class FindUsernamePage(parts: Parts) : Page(parts) {
    private val name = MutableStateFlow("")
    private val saving = Saving(parts, scope)

    private fun find() {
        val typed = name.value.trim().removePrefix("@")
        if (typed.isNotEmpty()) saving.start({ findAndOpen(parts, Wanted.Username(typed), typed) }) {}
    }

    @Composable
    override fun Show() {
        val text by name.collectAsStateWithLifecycle()
        val state by saving.ui.collectAsStateWithLifecycle()
        FindUsernameScreen(text, state, { name.value = it; saving.forget() }, { nav.back() }, ::find)
    }
}

class FindNumberPage(parts: Parts) : Page(parts) {
    private val number = MutableStateFlow("")
    private val picked = MutableStateFlow(systemCountry())
    private val saving = Saving(parts, scope)

    private fun find() {
        val typed = number.value.trim()
        if (typed.isEmpty()) return
        val wanted = internationalNumber(typed, countryOf(typed, picked.value) ?: picked.value) ?: return saving.failed(parts.words.text(R.string.no_number))
        saving.start({ findAndOpen(parts, Wanted.Number(wanted), parts.words.number(wanted)) }) {}
    }

    @Composable
    override fun Show() {
        val text by number.collectAsStateWithLifecycle()
        val chosen by picked.collectAsStateWithLifecycle()
        val state by saving.ui.collectAsStateWithLifecycle()
        val country = countryOf(text, chosen) ?: chosen
        FindNumberScreen(text, country, state, { number.value = it; saving.forget() }, { nav.back() }, {
            nav.open(CountryPage(parts, country) { new ->
                // A code typed with the number gives way to the one picked.
                number.update(::withoutCallingCode)
                picked.value = new
                saving.forget()
            })
        }, ::find)
    }
}

class CountryPage(parts: Parts, private val chosen: Country, private val onChoose: (Country) -> Unit) : Page(parts) {
    private val search = MutableStateFlow("")

    @Composable
    override fun Show() {
        val text by search.collectAsStateWithLifecycle()
        CountryScreen(chosen, text, { search.value = it }, { nav.back() }) {
            onChoose(it)
            nav.back()
        }
    }
}

/** Looks for someone and leads to the chat with them: from a link such as https://signal.me/#eu/…, or from a search. */
class SomeonePage(parts: Parts, private val wanted: Wanted) : Page(parts) {
    private val trouble = MutableStateFlow<String?>(null)

    init {
        scope.launch {
            val called = wanted.called(parts.words)
            trouble.value = when (val result = parts.through { parts.finding.find(wanted) }) {
                is FindResult.Found -> {
                    nav.open(ChatPage(parts, parts.store.write { chatWith(result.person) }), replace = true)
                    null
                }
                is FindResult.Not ->
                    if (called == null && result in setOf(FindResult.Not.NOBODY, FindResult.Not.WRONG)) parts.words.text(R.string.nobody_there)
                    else result.trouble(parts.words, called.orEmpty(), wanted is Wanted.Number)
            }
        }
    }

    @Composable
    override fun Show() {
        val why by trouble.collectAsStateWithLifecycle()
        NoticeScreen(parts.words.text(R.string.contact), why ?: parts.words.text(R.string.searching)) { nav.back() }
    }
}

/** The page of the app a link to something of Signal's leads to; null for all other links. */
internal fun pageOf(parts: Parts, url: String): Page? {
    val rest = url.removePrefix("https://").removePrefix("http://")
    val code = rest.substringAfter('#', "")
    return when {
        code.isEmpty() -> null
        rest.startsWith("signal.group/") -> JoinPage(parts, url)
        rest.startsWith("signal.link/call/") -> CallLinkPage.of(parts, url)
        !rest.startsWith("signal.me/") -> null
        code.startsWith("eu/") -> SomeonePage(parts, Wanted.Link(code.removePrefix("eu/")))
        code.startsWith("p/") -> SomeonePage(parts, Wanted.Number(code.removePrefix("p/")))
        else -> null
    }
}
