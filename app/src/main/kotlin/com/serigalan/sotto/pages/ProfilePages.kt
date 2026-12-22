// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.app.Activity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.self
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.BlockedScreen
import com.serigalan.sotto.ui.CodeScreen
import com.serigalan.sotto.ui.ContactUi
import com.serigalan.sotto.ui.EditTextScreen
import com.serigalan.sotto.ui.LONGEST_ABOUT
import com.serigalan.sotto.ui.NameScreen
import com.serigalan.sotto.ui.ProfileScreen
import com.serigalan.sotto.ui.ProfileUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.UsernameScreen
import com.serigalan.sotto.words.Names
import java.util.Base64
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What we show of ourselves, as this phone knows it. */
private class Myself(val given: String, val family: String, val about: String, val username: String?, val link: String?)

private fun myself(parts: Parts): Flow<Myself> = parts.live(Table.SETTING, Table.PERSON) {
    val me = personQueries.byId(self).executeAsOne()
    // A phone that was linked before the account's storage was read knows only the whole name.
    val given = this[Account.GIVEN_NAME] ?: me.profile_name.orEmpty()
    val link = this[Account.USERNAME_LINK]?.let { "https://signal.me/#eu/" + Base64.getUrlEncoder().withoutPadding().encodeToString(it.array) }
    Myself(given, this[Account.FAMILY_NAME].orEmpty(), me.about.orEmpty(), this[Account.USERNAME]?.ifEmpty { null }, link)
}

class ProfilePage(parts: Parts) : Page(parts) {
    private val me = myself(parts).held()

    override suspend fun ready() {
        me.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by me.collectAsStateWithLifecycle()
        val it = now ?: return
        ProfileScreen(
            ProfileUi(listOf(it.given, it.family).filter { name -> name.isNotEmpty() }.joinToString(" "), it.about, it.username, it.username != null && it.link != null),
            { nav.back() }, { nav.open(NamePage(parts)) }, { nav.open(AboutMePage(parts)) }, { nav.open(UsernamePage(parts)) }, { nav.open(UsernameCodePage(parts)) },
        )
    }
}

class NamePage(parts: Parts) : Page(parts) {
    private val me = myself(parts).held()
    private val saving = Saving(parts, scope)

    override suspend fun ready() {
        me.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by me.collectAsStateWithLifecycle()
        val state by saving.ui.collectAsStateWithLifecycle()
        val it = now ?: return
        NameScreen(it.given, it.family, state, { nav.back() }) { given, family -> saving.start({ parts.profile.rename(given, family).trouble(parts.words) }) { nav.back() } }
    }
}

class AboutMePage(parts: Parts) : Page(parts) {
    private val me = myself(parts).held()
    private val saving = Saving(parts, scope)

    override suspend fun ready() {
        me.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by me.collectAsStateWithLifecycle()
        val state by saving.ui.collectAsStateWithLifecycle()
        val words = parts.words
        EditTextScreen(
            words.text(R.string.about_me), null, now?.about ?: return, LONGEST_ABOUT, state, { nav.back() },
            { text -> saving.start({ parts.profile.describe(text).trouble(words) }) { nav.back() } }, hint = words.text(R.string.about_me_hint), long = true,
        )
    }
}

class UsernamePage(parts: Parts) : Page(parts) {
    private val me = myself(parts).held()
    private val saving = Saving(parts, scope)

    override suspend fun ready() {
        me.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by me.collectAsStateWithLifecycle()
        val state by saving.ui.collectAsStateWithLifecycle()
        val it = now ?: return
        val words = parts.words
        val ask = rememberAsk()
        UsernameScreen(it.username, state, { nav.back() }, { name, number -> saving.start({ parts.profile.setUsername(name, number).trouble(words) }) { nav.back() } }) {
            ask(words.text(R.string.ask_username_delete), words.text(R.string.delete), it.username) { saving.start({ parts.profile.dropUsername().trouble(words) }) { nav.back() } }
        }
    }
}

/** The way to us for whoever scans it, or gets it as a link. */
class UsernameCodePage(parts: Parts) : Page(parts) {
    private val me = myself(parts).held()

    override suspend fun ready() {
        me.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by me.collectAsStateWithLifecycle()
        val link = now?.link ?: return
        val activity = LocalContext.current as Activity
        CodeScreen(parts.words.text(R.string.username_code), now?.username, link, { nav.back() }, foot = {
            PrimaryButton(parts.words.text(R.string.share_link), { activity.shareText(link) }, Modifier.fillMaxWidth().padding(16.dp))
        })
    }
}

/** Whoever is blocked, and the way to let them write again. */
class BlockedPage(parts: Parts) : Page(parts) {
    /** The rows stand for people by their id, and for groups by the id of their chat, taken negative. */
    private val blocked = parts.live(Table.PERSON, Table.GRP, Table.CHAT) { words ->
        val names = Names(this, words)
        val people = personQueries.blocked().executeAsList().map { ContactUi(it, names.of(it), personQueries.byId(it).executeAsOne().run { detail(number, username, words) }) }
        val groups = grpQueries.blocked().executeAsList().mapNotNull { id ->
            chatQueries.byGroup(id).executeAsOneOrNull()?.let { ContactUi(-it.id, names.chat(null, grpQueries.byId(id).executeAsOne().title), words.text(R.string.group)) }
        }
        (people + groups).sortedBy { it.name.lowercase() }
    }.held()

    override suspend fun ready() {
        blocked.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by blocked.collectAsStateWithLifecycle()
        val ask = rememberAsk()
        BlockedScreen(now ?: return, { nav.back() }) { one ->
            ask(parts.words.text(R.string.ask_unblock, one.name), parts.words.text(R.string.unblock)) {
                parts.app.scope.launch { if (one.id < 0) parts.engine.chatting.block(-one.id, false) else parts.engine.chatting.unblock(one.id) }
            }
        }
    }
}
