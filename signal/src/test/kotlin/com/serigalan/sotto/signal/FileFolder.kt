// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Folder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A folder of this computer in place of one that a user chose on the phone. */
internal class FileFolder(private val file: File) : Folder {
    override val name: String get() = file.name
    private fun File.checked() = if (exists()) this else throw IOException("no $this")
    override fun list() = file.checked().listFiles()!!.map { Folder.Entry(it.path, it.name, it.isDirectory, it.length()) }
    override fun open(entry: Folder.Entry): Folder = FileFolder(File(entry.id).checked())
    override fun read(entry: Folder.Entry): InputStream = File(entry.id).checked().inputStream()
    override fun write(name: String): OutputStream = File(file.checked(), name).also { if (it.exists()) throw IOException("$it is there") }.outputStream()
    override fun make(name: String): Folder = FileFolder(File(file.checked(), name).also { if (!it.mkdir()) throw IOException("cannot make $it") })
    override fun rename(entry: Folder.Entry, name: String) { if (!File(entry.id).checked().renameTo(File(file, name))) throw IOException("cannot rename") }
    override fun delete(entry: Folder.Entry) { if (!File(entry.id).checked().deleteRecursively()) throw IOException("cannot delete") }
}
