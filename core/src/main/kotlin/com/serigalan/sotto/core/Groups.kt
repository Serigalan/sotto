// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

/** Something to be changed in a group. People are rows of the database. */
sealed interface GroupEdit {
    data class Rename(val title: String) : GroupEdit
    data class Describe(val text: String) : GroupEdit

    /** Messages disappear after [seconds]; 0 turns that off. */
    data class Timer(val seconds: Long) : GroupEdit

    /** Whoever cannot be added at once, because their profile is not known, is invited. */
    data class Add(val people: List<Long>) : GroupEdit

    /** Members, or those who were only invited or ask to join. */
    data class Remove(val person: Long) : GroupEdit
    data class SetAdmin(val person: Long, val admin: Boolean) : GroupEdit
    data class OnlyAdminsWrite(val on: Boolean) : GroupEdit

    /** Lets someone in who asks to join. */
    data class Approve(val person: Long) : GroupEdit

    /** With [open] whoever has the link can join, or with [asks] ask an admin to. */
    data class Link(val open: Boolean, val asks: Boolean) : GroupEdit

    /** The link so far leads nowhere from then on. */
    data object NewLink : GroupEdit

    /** The only admin names [heir] as the next one. */
    data class Leave(val heir: Long? = null) : GroupEdit
    data object AcceptInvitation : GroupEdit

    /** Declines an invitation, or takes back that one wanted to join. */
    data object Withdraw : GroupEdit
}

/** How changing a group went. */
enum class GroupResult { DONE, OFFLINE, NOT_ALLOWED, FAILED }

/** What a group link tells before one joins. */
class GroupPreview(val title: String, val about: String, val members: Int, /** An admin has to agree. */ val asks: Boolean, /** Asked already. */ val waiting: Boolean, /** The chat, if we are in it. */ val chat: Long?)

sealed interface GroupLinkResult {
    class Found(val preview: GroupPreview) : GroupLinkResult

    /** In the group now, or waiting to be let in. */
    class Joined(val chat: Long) : GroupLinkResult
    enum class Not : GroupLinkResult { NO_LINK, NOT_ACTIVE, BANNED, OFFLINE }
}

/** Groups are kept on Signal's servers, so unlike a message a change either works now or not at all. */
interface GroupEditing {
    suspend fun edit(group: String, edit: GroupEdit): GroupResult

    /** Makes a group; tells its chat, or null when that did not work. */
    suspend fun create(title: String, people: List<Long>, timer: Long = 0): Long?

    /** The link to a group, if it has one and it is active. */
    suspend fun link(group: String): String?
    suspend fun look(link: String): GroupLinkResult
    suspend fun join(link: String): GroupLinkResult
}
