// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.SottoDb

/** How changing what others see of us went. */
enum class ProfileResult {
    DONE, OFFLINE, FAILED,

    /** Someone else has that username. */
    TAKEN,

    /** No username at all: wrong letters, or too short. */
    WRONG,
}

/** What others see of us. It is kept on Signal's servers, so a change either works now or not at all. */
interface ProfileEditing {
    suspend fun rename(given: String, family: String): ProfileResult
    suspend fun describe(about: String): ProfileResult

    /** A username is a name and a number; without a [number] a free one is taken. */
    suspend fun setUsername(name: String, number: String): ProfileResult
    suspend fun dropUsername(): ProfileResult
}

/** Our profile was changed here: takes it over, and has the other devices of the account follow. */
fun SottoDb.changedProfile(now: Long, given: String, family: String, about: String) {
    this[Account.GIVEN_NAME] = given
    this[Account.FAMILY_NAME] = family
    personQueries.setProfile(listOf(given, family).filter { it.isNotBlank() }.joinToString(" "), about.ifEmpty { null }, now, self)
    share(Shared.ACCOUNT, now)
    todo(Work.Tell(News.Changed(ReadAgain.What.PROFILE)), now)
}

/** The same for our username; [link] is what a link to it has behind the address. */
fun SottoDb.changedUsername(now: Long, name: String?, link: Bytes?) {
    this[Account.USERNAME] = name.orEmpty()
    this[Account.USERNAME_LINK] = link
    personQueries.setUsername(name, self)
    share(Shared.ACCOUNT, now)
    todo(Work.Tell(News.Changed(ReadAgain.What.PROFILE)), now)
}
