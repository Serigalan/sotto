// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

/**
 * The files of messages on this phone. They lie encrypted, each with a key of its own, in the form in which Signal
 * sends files: what was loaded stays as it came, what is sent goes as it is, and a backup only has to copy it.
 *
 * That form is an IV of 16 bytes, the file encrypted with AES-256-CBC and filled up with zeros to one of few sizes,
 * and an HMAC-SHA256 over both. The key is 32 bytes for the one and 32 for the other.
 */
class MediaFiles(private val folder: File) {

    /** A file that is here: its name in the folder, its key, and hash and size of what is in it. */
    class Kept(val name: String, val key: Bytes, val hash: Bytes, val size: Long)

    fun file(name: String): File = File(File(folder, name.take(2)), name)

    /** Encrypts what [from] holds with a new key. */
    @Throws(IOException::class)
    fun keep(from: InputStream): Kept {
        val random = SecureRandom()
        val key = ByteArray(KEY).also(random::nextBytes)
        val iv = ByteArray(IV).also(random::nextBytes)
        val name = newName()
        val into = file(name)
        into.parentFile!!.mkdirs()
        val hash = MessageDigest.getInstance("SHA-256")
        val mac = macOf(key)
        val cipher = cipher(Cipher.ENCRYPT_MODE, key, iv)
        var size = 0L
        FileOutputStream(into).use { out ->
            fun write(bytes: ByteArray?) {
                if (bytes == null) return
                mac.update(bytes)
                out.write(bytes)
            }
            write(iv)
            val part = ByteArray(PART)
            while (true) {
                val read = from.read(part)
                if (read < 0) break
                size += read
                hash.update(part, 0, read)
                write(cipher.update(part, 0, read))
            }
            part.fill(0)
            var left = padded(size) - size
            while (left > 0) {
                val some = minOf(left, PART.toLong()).toInt()
                write(cipher.update(part, 0, some))
                left -= some
            }
            write(cipher.doFinal())
            out.write(mac.doFinal())
            out.fd.sync()
        }
        return Kept(name, Bytes(key), Bytes(hash.digest()), size)
    }

    /**
     * Takes a [file] in that came encrypted already, if it is what the sender announced: [digest] is that of the whole
     * encrypted file, [hash] that of what is in it, and one of them has to be known. Null when it is something else.
     */
    @Throws(IOException::class)
    fun take(file: File, key: ByteArray, size: Long, digest: ByteArray?, hash: ByteArray?): Kept? {
        if (key.size != KEY || (digest == null && hash == null) || file.length() < IV + BLOCK + MAC) return null
        if (!isGenuine(file, key, digest)) return null
        val inside = MessageDigest.getInstance("SHA-256")
        var found = 0L
        try {
            open(file, key, size).use { from ->
                val part = ByteArray(PART)
                while (true) {
                    val read = from.read(part)
                    if (read < 0) break
                    inside.update(part, 0, read)
                    found += read
                }
            }
        } catch (_: IOException) {
            return null
        }
        val real = inside.digest()
        if (found != size || (hash != null && !MessageDigest.isEqual(hash, real))) return null
        val name = newName()
        val into = file(name)
        into.parentFile!!.mkdirs()
        if (!file.renameTo(into)) {
            file.copyTo(into, overwrite = true)
            file.delete()
        }
        return Kept(name, Bytes(key), Bytes(real), size)
    }

    private fun isGenuine(file: File, key: ByteArray, digest: ByteArray?): Boolean {
        val mac = macOf(key)
        val whole = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { from ->
            val part = ByteArray(PART)
            var left = file.length() - MAC
            while (left > 0) {
                val read = from.read(part, 0, minOf(left, PART.toLong()).toInt())
                if (read < 0) return false
                mac.update(part, 0, read)
                whole.update(part, 0, read)
                left -= read
            }
            val end = from.readExactly(MAC)
            whole.update(end)
            return MessageDigest.isEqual(mac.doFinal(), end) && (digest == null || MessageDigest.isEqual(whole.digest(), digest))
        }
    }

    /** What is in a file that is here. */
    @Throws(IOException::class)
    fun open(name: String, key: ByteArray, size: Long): InputStream = open(file(name), key, size)

    private fun open(file: File, key: ByteArray, size: Long): InputStream {
        val raw = FileInputStream(file)
        val iv = raw.readExactly(IV)
        val encrypted = First(raw.buffered(PART), file.length() - IV - MAC)
        return First(CipherInputStream(encrypted, cipher(Cipher.DECRYPT_MODE, key, iv)), size)
    }

    /** Removes every file no message knows any more. Those of the last minutes may belong to one just being written. */
    fun sweep(known: Set<String>, now: Long) {
        for (file in folder.walkBottomUp()) if (file.isFile && file.name !in known && file.lastModified() < now - GRACE) file.delete()
    }

    private fun newName() = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

    /** No more than the first [left] bytes of a stream. */
    private class First(from: InputStream, private var left: Long) : FilterInputStream(from) {
        override fun read(): Int = if (left <= 0) -1 else super.read().also { if (it >= 0) left-- }
        override fun read(into: ByteArray, at: Int, length: Int): Int =
            if (left <= 0) -1 else super.read(into, at, minOf(length.toLong(), left).toInt()).also { if (it > 0) left -= it }
        override fun available(): Int = minOf(super.available().toLong(), left).toInt()
        override fun skip(count: Long): Long = super.skip(minOf(count, left)).also { left -= it }
        override fun markSupported() = false
    }

    companion object {
        const val KEY = 64
        private const val IV = 16
        private const val BLOCK = 16
        private const val MAC = 32
        private const val PART = 64 * 1024
        private const val GRACE = 10 * 60_000L

        private fun cipher(mode: Int, key: ByteArray, iv: ByteArray) =
            Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(mode, SecretKeySpec(key, 0, 32, "AES"), IvParameterSpec(iv)) }

        private fun macOf(key: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, 32, 32, "HmacSHA256")) }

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

        /** Files are filled up to one of few sizes, so that their size does not tell what is in them. */
        fun padded(size: Long): Long = if (size <= 541) 541 else maxOf(size, floor(1.05.pow(ceil(ln(size.toDouble()) / ln(1.05)))).toLong())
    }
}
