// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import java.io.File
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val media by lazy { MediaFiles(folder.newFolder("media")) }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    @Test fun whatIsKeptCanBeOpenedAgain() {
        for (size in listOf(0, 1, 540, 541, 542, 65_535, 65_536, 300_000)) {
            val content = Random(size).nextBytes(size)
            val kept = media.keep(content.inputStream())
            assertEquals(size.toLong(), kept.size)
            assertArrayEquals(sha(content), kept.hash.array)
            val file = media.file(kept.name)
            assertArrayEquals(content, media.open(kept.name, kept.key.array, kept.size).use { it.readBytes() })
            // Only one of few sizes: IV, whole blocks of the filled up file, and the code.
            assertEquals(16 + (MediaFiles.padded(size.toLong()) / 16 + 1) * 16 + 32, file.length())
        }
    }

    @Test fun sizesAreRoundedUpALittle() {
        assertEquals(541, MediaFiles.padded(0))
        assertEquals(541, MediaFiles.padded(541))
        for (size in listOf(542L, 1_000L, 123_456L, 10_000_000L)) assertTrue("$size", MediaFiles.padded(size).let { it >= size && it <= size * 1.06 })
    }

    /** As if it had been loaded from Signal. */
    private fun arrived(kept: MediaFiles.Kept): File = media.file(kept.name).copyTo(File(folder.root, "arrived"), overwrite = true)

    @Test fun whatArrivesIsOnlyTakenWhenItIsWhatWasAnnounced() {
        val content = Random(1).nextBytes(100_000)
        val kept = media.keep(content.inputStream())
        val digest = sha(arrived(kept).readBytes())
        val key = kept.key.array

        val taken = media.take(arrived(kept), key, kept.size, digest, null)
        assertNotNull(taken)
        assertArrayEquals(content, media.open(taken!!.name, key, kept.size).use { it.readBytes() })
        assertFalse("moved, not copied", File(folder.root, "arrived").exists())
        assertNotNull(media.take(arrived(kept), key, kept.size, null, kept.hash.array))

        assertNull("another file", media.take(arrived(kept), key, kept.size, sha(ByteArray(3)), null))
        assertNull("another content", media.take(arrived(kept), key, kept.size, null, sha(ByteArray(3))))
        assertNull("nothing announced", media.take(arrived(kept), key, kept.size, null, null))
        assertNull("another key", media.take(arrived(kept), ByteArray(64), kept.size, digest, null))
        assertNull("longer than it is", media.take(arrived(kept), key, 200_000, digest, null))
        val changed = arrived(kept).also { file -> file.writeBytes(file.readBytes().also { it[5_000] = (it[5_000] + 1).toByte() }) }
        assertNull("changed on the way", media.take(changed, key, kept.size, sha(changed.readBytes()), null))
    }

    @Test fun whatNobodyKnowsGoes() {
        val now = System.currentTimeMillis()
        val (known, forgotten, new) = List(3) { media.keep(ByteArray(10).inputStream()) }
        media.file(forgotten.name).setLastModified(now - 3_600_000)
        media.file(known.name).setLastModified(now - 3_600_000)
        media.sweep(setOf(known.name), now)
        assertTrue(media.file(known.name).exists())
        assertFalse(media.file(forgotten.name).exists())
        assertTrue(media.file(new.name).exists())
    }
}
