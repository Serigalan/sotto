// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.CallSignals
import com.serigalan.sotto.core.Notices
import com.serigalan.sotto.core.Sender

internal object NoNotices : Notices {
    override fun arrived(message: Long) = Unit
    override fun readElsewhere(chat: Long) = Unit
    override fun typing(chat: Long, person: Long, started: Boolean) = Unit
    override fun calling(from: Sender, person: Long, signals: CallSignals, sentAt: Long, serverAt: Long) = Unit
    override fun groupCall(chat: Long, era: String?) = Unit
    override fun filesGone() = Unit
}
