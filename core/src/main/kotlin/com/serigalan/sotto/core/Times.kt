// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import java.util.concurrent.atomic.AtomicLong

/** Times for what we send. A message is named by its time, so none is given out twice. */
class Times(private val clock: Clock) {
    private val last = AtomicLong(0)

    fun next(): Long = last.updateAndGet { maxOf(it + 1, clock.now()) }
}
