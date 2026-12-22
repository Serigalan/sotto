// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.model

/** What someone is in a group, or on the way to being. */
enum class Role {
    MEMBER, ADMIN, INVITED, ASKING, BANNED;

    val isIn: Boolean get() = this == MEMBER || this == ADMIN
}

/** Where this account stands in a group. [UNKNOWN] until the group was read from the server. */
enum class Standing {
    UNKNOWN, MEMBER, ADMIN, INVITED, ASKING, GONE;

    val isIn: Boolean get() = this == MEMBER || this == ADMIN
}

enum class MessageKind {
    /** Something written, with or without files. */
    TEXT,
    POLL,

    /** News of the chat, such as a missed call. */
    EVENT,
}

/** How far a message of ours got; what others sent is [RECEIVED]. */
enum class MessageState { WAITING, SENT, DELIVERED, READ, FAILED, RECEIVED }

enum class AttachmentKind { PHOTO, VOICE, FILE }

enum class AttachmentState {
    /** Known, but not on the phone. */
    OFFERED,
    LOADING,
    HERE,

    /** Neither here nor on Signal's servers any more. */
    GONE,
}

/** The two identities of an account: the ACI it is known by, and the PNI behind its phone number. */
enum class Owner { ACI, PNI }

enum class KeyKind { ONE_TIME, SIGNED, KYBER, LAST_RESORT }

/** Work that is kept until it is done; see the module `core`. */
enum class JobKind {
    SEND_MESSAGE, SEND_CHANGE, SEND_RECEIPT, SEND_SYNC, RESEND,
    READ_PROFILE, READ_GROUP, READ_STORAGE, WRITE_STORAGE, CHANGE_GROUP,
    LOAD_FILE, KEEP_KEYS, READ_HISTORY, READ_LINK, BACK_UP, WRITE_PROFILE,
}
