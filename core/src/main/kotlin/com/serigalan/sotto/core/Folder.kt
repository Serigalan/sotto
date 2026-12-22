// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A folder outside the app that the user chose for backups, or one inside it. Whatever does not work is an [IOException]. */
interface Folder {
    val name: String

    /** What is in it now. */
    @Throws(IOException::class)
    fun list(): List<Entry>

    @Throws(IOException::class)
    fun open(entry: Entry): Folder

    @Throws(IOException::class)
    fun read(entry: Entry): InputStream

    /** A new file in it. */
    @Throws(IOException::class)
    fun write(name: String): OutputStream

    /** A new folder in it. */
    @Throws(IOException::class)
    fun make(name: String): Folder

    @Throws(IOException::class)
    fun rename(entry: Entry, name: String)

    /** Removes a file, or a folder with all that is in it. */
    @Throws(IOException::class)
    fun delete(entry: Entry)

    /** [id] is what the folder knows it by. */
    class Entry(val id: String, val name: String, val isFolder: Boolean, val size: Long)

    fun find(name: String): Entry? = list().find { it.name == name }

    /** The folder of this name in it, made if need be. */
    fun folder(name: String): Folder = find(name)?.let(::open) ?: make(name)
}
