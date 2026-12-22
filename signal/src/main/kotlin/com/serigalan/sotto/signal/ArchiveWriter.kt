// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.io.Closeable
import java.io.FilterOutputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import org.signal.archive.proto.BackupInfo
import org.signal.archive.proto.Frame
import org.signal.libsignal.messagebackup.MessageBackupKey

/** Writes a history the way [ArchiveFile] reads it. The code at the end is only there once it was closed. */
internal class ArchiveWriter(private val out: OutputStream, key: MessageBackupKey, info: BackupInfo) : Closeable {
    private val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.hmacKey, "HmacSHA256")) }

    /** Everything that is written goes through the code as well. */
    private val signed = object : FilterOutputStream(out) {
        override fun write(byte: Int) = throw UnsupportedOperationException()
        override fun write(bytes: ByteArray, at: Int, length: Int) {
            mac.update(bytes, at, length)
            out.write(bytes, at, length)
        }

        override fun close() = Unit
    }
    private val encrypted: CipherOutputStream
    private var zippedSize = 0L
    private val zipped: GZIPOutputStream

    init {
        val iv = ByteArray(16).also(SecureRandom()::nextBytes)
        signed.write(iv, 0, iv.size)
        encrypted = CipherOutputStream(signed, Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.aesKey, "AES"), IvParameterSpec(iv)) })
        zipped = GZIPOutputStream(object : FilterOutputStream(encrypted) {
            override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)
            override fun write(bytes: ByteArray, at: Int, length: Int) {
                zippedSize += length
                encrypted.write(bytes, at, length)
            }
        }, 64 * 1024)
        entry(info.encode())
    }

    fun write(frame: Frame) = entry(frame.encode())

    private fun entry(bytes: ByteArray) {
        var length = bytes.size
        while (length > 127) {
            zipped.write(length and 127 or 128)
            length = length ushr 7
        }
        zipped.write(length)
        zipped.write(bytes)
    }

    override fun close() {
        zipped.finish()
        val zeros = ByteArray(64 * 1024)
        var left = padded(zippedSize) - zippedSize
        while (left > 0) {
            val part = minOf(left, zeros.size.toLong()).toInt()
            encrypted.write(zeros, 0, part)
            left -= part
        }
        encrypted.close()
        out.write(mac.doFinal())
        out.close()
    }
}

/** Files are filled up to one of few sizes, so that their size does not tell what is in them. */
internal fun padded(size: Long): Long = maxOf(541, floor(1.05.pow(ceil(ln(size.toDouble()) / ln(1.05)))).toLong()).coerceAtLeast(size)
