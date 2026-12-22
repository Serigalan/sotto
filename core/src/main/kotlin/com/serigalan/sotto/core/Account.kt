// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.SottoDb

/** A value kept under a name; see the companion for how each kind is written down. */
class Key<T>(val name: String, val read: (String) -> T, val write: (T) -> String) {
    companion object {
        fun text(name: String) = Key(name, { it }, { it })
        fun number(name: String) = Key(name, String::toLong, Long::toString)
        fun flag(name: String) = Key(name, String::toBoolean, Boolean::toString)
        fun bytes(name: String) = Key(name, Bytes::ofBase64, Bytes::base64)
    }
}

operator fun <T> SottoDb.get(key: Key<T>): T? = settingQueries.find(key.name).executeAsOneOrNull()?.let(key.read)

operator fun <T> SottoDb.set(key: Key<T>, value: T?) {
    if (value == null) settingQueries.drop(key.name) else settingQueries.put(key.name, key.write(value))
}

/** What makes this device a device of the account. Nothing of it leaves the phone. */
object Account {
    val ACI = Key.text("account.aci")
    val PNI = Key.text("account.pni")
    val NUMBER = Key.text("account.number")
    val DEVICE = Key.number("account.device")
    val PASSWORD = Key.text("account.password")

    /** The row of the account's owner among the people. */
    val SELF = Key.number("account.self")
    val ACI_KEYS = Key.bytes("account.aci.keys")
    val PNI_KEYS = Key.bytes("account.pni.keys")
    val ACI_REGISTRATION = Key.number("account.aci.registration")
    val PNI_REGISTRATION = Key.number("account.pni.registration")
    val PROFILE_KEY = Key.bytes("account.profile.key")
    val GIVEN_NAME = Key.text("account.name.given")
    val FAMILY_NAME = Key.text("account.name.family")

    /** Empty when there is none. */
    val USERNAME = Key.text("account.username")

    /** What a link to the username has behind the address; see `UsernameLinks`. */
    val USERNAME_LINK = Key.bytes("account.username.link")

    /** The recovery key, from which the keys of storage and backups follow. */
    val POOL = Key.text("account.pool")
    val MEDIA_KEY = Key.bytes("account.media.key")

    /** For accounts without a phone number: goes into what proves membership of groups. */
    val SALT = Key.bytes("account.salt")

    /** Set while the messages of the main device are still to be fetched. */
    val HISTORY_KEY = Key.bytes("account.history.key")

    /** The server no longer knows this device. */
    val SIGNED_OUT = Key.flag("account.signed.out")
}

/** The row of the account's owner; only while the device is linked. */
val SottoDb.self: Long get() = checkNotNull(this[Account.SELF]) { "not linked" }

/** Leaves nothing of the account that was here before. */
fun SottoDb.forgetEverything() = with(wipeQueries) {
    clearJobs()
    clearInbox()
    clearSent()
    clearChats()
    clearGroups()
    clearPeople()
    clearLinks()
    clearUnsaved()
    clearSettings()
}

val SottoDb.isLinked: Boolean get() = this[Account.PASSWORD] != null

/** What the user chose, with what holds until then. */
object Choice {
    val READ_RECEIPTS = Key.flag("choice.read.receipts")
    val TYPING = Key.flag("choice.typing")
    val BLOCK_UNKNOWN = Key.flag("choice.block.unknown")
}
