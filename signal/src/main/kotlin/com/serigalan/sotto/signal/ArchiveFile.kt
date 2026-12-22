// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.BufferedSource
import okio.buffer
import okio.source
import org.signal.archive.proto.BackupInfo
import org.signal.archive.proto.Frame
import org.signal.libsignal.messagebackup.MessageBackupKey

/**
 * The file a history comes in, from another device or as a backup: an IV, then encrypted and zipped entries, each with
 * its length before it, and at the end a code by which any change is noticed.
 */
internal class ArchiveFile(private val length: Long, private val from: () -> InputStream, private val key: MessageBackupKey) {
    constructor(file: File, key: MessageBackupKey) : this(file.length(), file::inputStream, key)

    /** Reads the whole file once. Nothing of it may be used before this was true. */
    fun isGenuine(): Boolean {
        val signed = length - MAC
        if (signed < IV) return false
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.hmacKey, "HmacSHA256")) }
        from().use { from ->
            val part = ByteArray(PART)
            var left = signed
            while (left > 0) {
                val read = from.read(part, 0, minOf(left, PART.toLong()).toInt())
                if (read < 0) return false
                mac.update(part, 0, read)
                left -= read
            }
            return MessageDigest.isEqual(mac.doFinal(), from.readExactly(MAC))
        }
    }

    fun open(): Frames {
        val raw = from()
        val iv = raw.readExactly(IV)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key.aesKey, "AES"), IvParameterSpec(iv)) }
        val encrypted = BufferedInputStream(Limited(raw, length - IV - MAC), PART)
        // Zeros fill the file up behind the zipped part; whoever unzips stops before them.
        return Frames(GZIPInputStream(CipherInputStream(encrypted, cipher), PART).source().buffer())
    }

    /** The entries, one after the other: a history may be larger than the memory of the phone. */
    class Frames(private val source: BufferedSource) : Closeable {
        val info: BackupInfo = BackupInfo.ADAPTER.decode(entry() ?: throw EOFException("empty archive"))

        fun next(): Frame? = entry()?.let(Frame.ADAPTER::decode)

        private fun entry(): ByteArray? = if (source.exhausted()) null else source.readByteArray(size(source).toLong())

        override fun close() = source.close()
    }

    /** Ends before the code at the end of the file. */
    private class Limited(from: InputStream, private var left: Long) : FilterInputStream(from) {
        override fun read(): Int = if (left <= 0) -1 else super.read().also { if (it >= 0) left-- }
        override fun read(into: ByteArray, at: Int, length: Int): Int =
            if (left <= 0) -1 else super.read(into, at, minOf(length.toLong(), left).toInt()).also { if (it > 0) left -= it }
        override fun available(): Int = minOf(super.available().toLong(), left).toInt()
        override fun markSupported() = false
    }

    companion object {
        private const val IV = 16
        private const val MAC = 32
        private const val PART = 64 * 1024

        /** Reads how long the next entry is: seven bits in a byte, the last ones first, and the eighth says that more follow. */
        fun size(source: BufferedSource): Int {
            var length = 0
            var shift = 0
            while (true) {
                val byte = source.readByte().toInt()
                length = length or ((byte and 127) shl shift)
                if (byte and 128 == 0) break
                shift += 7
                if (shift > 28) throw IOException("entry too long")
            }
            if (length < 0) throw IOException("entry too long")
            return length
        }

        private fun InputStream.readExactly(count: Int): ByteArray {
            val all = ByteArray(count)
            var at = 0
            while (at < count) {
                val read = read(all, at, count - at)
                if (read < 0) throw EOFException()
                at += read
            }
            return all
        }
    }
}
