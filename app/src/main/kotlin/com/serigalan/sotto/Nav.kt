// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import com.serigalan.kompakt.kit.NavStack
import com.serigalan.sotto.pages.ChatListPage
import com.serigalan.sotto.pages.ChatPage
import com.serigalan.sotto.pages.WelcomePage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A page of the app. It holds what its screen shows for as long as it can be gone back to, so that it is there at
 * once then, and outlives the activity.
 */
@Stable
abstract class Page(protected val parts: Parts) {
    /** Tells pages apart, also two of the same kind. */
    val id: Int = numbers.incrementAndGet()
    protected val nav get() = parts.nav
    protected val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Composable abstract fun Show()

    /** Waits for what has to be there first: on e-ink it shows when a page is drawn twice. */
    open suspend fun ready() = Unit

    /** Whether it must not be left now, because half of what goes on would be lost. */
    open val holds: Boolean get() = false

    /** It cannot be gone back to any more. */
    open fun close() = scope.cancel()

    /** Follows a flow while the page is in view, and keeps what came last for when it is again. */
    protected fun <T> Flow<T>.held(): StateFlow<T?> = stateIn(scope, SharingStarted.WhileSubscribed(), null)
}

private val numbers = AtomicInteger()

/** The activity a page is shown in. */
@Composable
fun activity(): Activity = checkNotNull(LocalActivity.current)

/** The pages on the way to the one in view. All of it happens on the main thread. */
class Nav(private val parts: Parts) {
    private lateinit var pages: NavStack<Page>
    private val main = MainScope()
    private var opening = false

    val top: Page get() = pages.top
    val all: List<Page> get() = pages.stack

    /** Whether the way begins at the chats, and not where the phone is to be linked. */
    val isLinked: Boolean get() = pages.root is ChatListPage

    internal fun begin(linked: Boolean) {
        pages = NavStack(first(linked))
    }

    private fun first(linked: Boolean): Page = if (linked) ChatListPage(parts) else WelcomePage(parts)

    /** Shows [page] once it is ready. A second tap in the meantime counts for nothing. */
    fun open(page: Page, replace: Boolean = false) {
        if (opening) return page.close()
        opening = true
        main.launch {
            withTimeoutOrNull(READY) { page.ready() }
            opening = false
            if (replace) top.close().also { pages.replace(page) } else pages.open(page)
        }
    }

    /** False on the first page, from where there is no way back but out of the app. */
    fun back(): Boolean {
        val left = top
        if (left.holds) return true
        return pages.back().also { if (it) left.close() }
    }

    fun toFirst() = backTo(pages.root)

    /** Goes back to [page], or to the first page if it is gone. */
    fun backTo(page: Page) {
        while (top !== page && !top.holds && back()) Unit
    }

    /** Starts over with the first page, for example once the phone is linked, and shows [then] above it. */
    fun reset(linked: Boolean, then: Page? = null) {
        val first = first(linked)
        main.launch {
            withTimeoutOrNull(READY) { first.ready() }
            val left = pages.stack.toList()
            pages.reset(first)
            if (then != null) pages.open(then)
            left.forEach { it.close() }
        }
    }

    /** A short message, and what can be done about it if there is an [action]. */
    class News(val text: String, val action: String?, val act: () -> Unit)

    private val news = MutableSharedFlow<News>(extraBufferCapacity = 4)

    /** Short messages for the foot of the screen, whichever page is there by then. */
    val said: SharedFlow<News> = news

    fun say(text: String, action: String? = null, act: () -> Unit = {}) {
        news.tryEmit(News(text, action, act))
    }

    /** Opens a chat right above the list, whatever led to it: a notification, or a few pages that are done with. */
    fun openChat(chat: Long) {
        if ((top as? ChatPage)?.chat == chat || !isLinked) return
        main.launch {
            val page = ChatPage(parts, chat)
            withTimeoutOrNull(READY) { page.ready() }
            toFirst()
            pages.open(page)
        }
    }

    private companion object {
        const val READY = 1_500L
    }
}
