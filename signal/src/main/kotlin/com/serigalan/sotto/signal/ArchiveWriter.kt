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
import org.signal.archive.proto.BackupInfo
import org.signal.archive.proto.Frame
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.messagebackup.MessageBackupSizing

/** Writes a history the way [ArchiveFile] reads it. The code at the end is only there once it was closed. */
internal class ArchiveWriter(private val out: OutputStream, key: MessageBackupKey, info: ByteArray) : Closeable {
    constructor(out: OutputStream, key: MessageBackupKey, info: BackupInfo) : this(out, key, info.encode())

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

    // How well something is zipped tells of what is in it. So the messages are zipped in parts, and zeros at the end
    // hide how large all of it came out; libsignal knows how much of both it takes.
    private var written = 0L
    private var part = 0L
    private var longest = 0L
    private var inMessages = false

    init {
        val iv = ByteArray(16).also(SecureRandom()::nextBytes)
        signed.write(iv, 0, iv.size)
        encrypted = CipherOutputStream(signed, Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.aesKey, "AES"), IvParameterSpec(iv)) })
        val counted = object : FilterOutputStream(encrypted) {
            override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)
            override fun write(bytes: ByteArray, at: Int, length: Int) {
                zippedSize += length
                encrypted.write(bytes, at, length)
            }

            override fun flush() = Unit
        }
        zipped = GZIPOutputStream(counted, 64 * 1024, true)
        entry(info)
    }

    fun write(frame: Frame) = write(frame.encode(), frame.chatItem != null)

    /** An entry as it goes into the file; [message] tells those of messages from what comes before them. */
    fun write(frame: ByteArray, message: Boolean) {
        if (message && !inMessages) {
            inMessages = true
            endPart()
        }
        entry(frame)
        if (inMessages && part >= MessageBackupSizing.flushInterval(written)) endPart()
    }

    private fun endPart() {
        zipped.flush()
        if (inMessages) longest = maxOf(longest, part)
        part = 0
    }

    private fun entry(bytes: ByteArray) {
        var size = bytes.size
        var head = 0
        while (size > 127) {
            zipped.write(size and 127 or 128)
            size = size ushr 7
            head++
        }
        zipped.write(size)
        zipped.write(bytes)
        val length = bytes.size + head + 1L
        part += length
        if (inMessages) written += length
    }

    /** Also closes what it was written to, and that even if there was no room for the rest. */
    override fun close() = out.use {
        longest = maxOf(longest, part)
        zipped.finish()
        val zeros = ByteArray(64 * 1024)
        var left = MessageBackupSizing.paddingSize(longest, zippedSize)
        while (left > 0) {
            val some = minOf(left, zeros.size.toLong()).toInt()
            encrypted.write(zeros, 0, some)
            left -= some
        }
        encrypted.close()
        out.write(mac.doFinal())
    }
}
