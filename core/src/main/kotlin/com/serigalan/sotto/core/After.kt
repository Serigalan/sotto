// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

/** What to tell the rest of the app once a transaction is through; nobody hears of what was taken back. */
class After {
    private val news = ArrayList<(Notices) -> Unit>()

    /** Work was added to the list. */
    var work = false

    fun tell(what: (Notices) -> Unit) {
        news += what
    }

    fun run(notices: Notices) = news.forEach { it(notices) }
}
