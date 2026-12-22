// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.BackupResult
import com.serigalan.sotto.core.BackupTrouble
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.CloudBackups
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.Power
import com.serigalan.sotto.core.RestoreResult
import com.serigalan.sotto.core.RestoreStep
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.store.Store
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.buffer
import okio.source
import org.signal.libsignal.messagebackup.AccountEntropyPool
import org.signal.libsignal.messagebackup.BackupKey
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.net.BackupAuth
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.GenericServerPublicParams
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.VerificationFailedException
import org.signal.libsignal.zkgroup.backups.BackupAuthCredentialRequestContext
import org.signal.libsignal.zkgroup.backups.BackupAuthCredentialResponse
import org.signal.libsignal.zkgroup.backups.BackupCredentialType

/**
 * The backup an account can have with Signal: the messages without their files, written and encrypted the way Signal's
 * own apps do it. The key follows from the recovery key and from a secret that Signal keeps in a vault and changes with
 * every backup, so that one that was got hold of once cannot be opened later on.
 */
internal class SignalCloud(
    private val service: Service, private val server: BackupServer, private val files: Files, private val archiver: Archiver, private val restorer: Restorer,
    private val store: Store, private val clock: Clock, private val power: Power, private val work: File, private val parameters: GenericServerPublicParams = Servers.backups,
) : CloudBackups {
    private class Own(val key: BackupKey, val aci: ServiceId.Aci, val main: Boolean, val mediaKey: Bytes?)

    private suspend fun own(): Own? = store.read {
        val pool = this[Account.POOL]?.takeIf(AccountEntropyPool::isValid) ?: return@read null
        Own(AccountEntropyPool.deriveBackupKey(pool), ServiceId.Aci.parseFromString(this[Account.ACI]!!), this[Account.DEVICE] == 1L, this[Account.MEDIA_KEY])
    }

    @Serializable
    private class Pass(val credential: String, val redemptionTime: Long)

    @Serializable
    private class Passes(val credentials: Map<String, List<Pass>>)

    @Serializable
    private class Request(val messagesBackupAuthCredentialRequest: String, val mediaBackupAuthCredentialRequest: String? = null)

    /**
     * The pass of today. Signal hands them out for a week to whoever asks in their own name, and does not recognise them
     * when they are used. For that the account has to have named its backup once, which only its main device can do.
     */
    private suspend fun pass(own: Own): Reply<BackupAuth> {
        val context = BackupAuthCredentialRequestContext.create(own.key.serialize(), own.aci.rawUUID)
        val today = Math.floorDiv(clock.now(), DAY) * DAY / 1000
        fun auth(passes: Passes): BackupAuth? = try {
            passes.credentials["messages"]?.find { it.redemptionTime == today }?.let {
                val answer = BackupAuthCredentialResponse(Base64.getDecoder().decode(it.credential))
                BackupAuth(context.receiveResponse(answer, Instant.ofEpochSecond(today), BackupCredentialType.MESSAGES, parameters), parameters, own.key.deriveEcKey(own.aci))
            }
        } catch (_: VerificationFailedException) {
            // Meant for another recovery key.
            null
        } catch (_: InvalidInputException) {
            null
        }
        store.read { this[PASSES] }?.let { kept -> auth(JSON.decodeFromString(Passes.serializer(), kept))?.let { return Reply.Ok(it) } }
        repeat(2) { round ->
            when (val reply = service.ask("GET", "/v1/archives/auth?redemptionStartSeconds=$today&redemptionEndSeconds=${today + 7 * DAY / 1000}")) {
                is Reply.Ok -> auth(JSON.decodeFromString(Passes.serializer(), reply.value.text))?.let {
                    store.write { this[PASSES] = reply.value.text }
                    return Reply.Ok(it)
                }
                is Reply.Later -> return reply
                is Reply.No -> if (reply.status != 404) return reply
            }
            if (round > 0 || !own.main) return Reply.No(0, "no pass")
            fun ask(key: ByteArray) = Base64.getEncoder().encodeToString(BackupAuthCredentialRequestContext.create(key, own.aci.rawUUID).request.serialize())
            service.ask("PUT", "/v1/archives/backupid", Json.encodeToString(Request.serializer(), Request(ask(own.key.serialize()), own.mediaKey?.let { ask(it.array) }))).or { return it }
        }
        return Reply.No(0, "no pass")
    }

    /** Asks for something about the backup. One that was never used has to be opened first; only the main device does that. */
    private suspend fun <T> ask(own: Own, auth: BackupAuth, what: suspend (BackupAuth) -> Reply<T>): Reply<T> {
        val reply = what(auth)
        if (reply !is Reply.No || reply.status != LibsignalBackups.UNKNOWN || !own.main) return reply
        server.open(auth).or { return it }
        return what(auth)
    }

    private fun Reply<kotlin.Nothing>.trouble(): BackupTrouble = when (this) {
        is Reply.Later -> if (millis != null) BackupTrouble.TOO_OFTEN else BackupTrouble.OFFLINE
        is Reply.No -> if (status == LibsignalBackups.TOO_LARGE) BackupTrouble.TOO_LARGE else BackupTrouble.FAILED
        is Reply.Ok -> error("no trouble")
    }

    override suspend fun write(): BackupResult {
        val own = own() ?: return BackupResult.Not(BackupTrouble.NO_KEY)
        fun not(reply: Reply<kotlin.Nothing>) = BackupResult.Not(reply.trouble())
        val auth = pass(own).or { return not(it) }
        val file = File(work.apply { mkdirs() }, "backup")
        try {
            // The vault passes on a chain of secrets. Whoever comes to it anew, such as after another device had been the
            // main one, takes it up where the backup that is there ends.
            val before = store.read { this[CHAIN] }?.array ?: when (val last = chain(own, auth)) {
                is Reply.Ok -> last.value
                is Reply.Later -> return not(last)
                is Reply.No -> null
            }
            var locked = ask(own, auth) { server.lock(it, own.key, before) }
            if (locked is Reply.No && locked.status == LibsignalBackups.INVALID && before != null) locked = server.lock(auth, own.key, null)
            val secret = locked.or { return not(it) }
            val out = file.outputStream().buffered()
            out.write(MAGIC)
            out.write(LocalBackups.size(secret.note!!.size))
            out.write(secret.note)
            archiver.write(out, MessageBackupKey(own.key, own.key.deriveBackupId(own.aci), secret.token), ArchiveFor.CLOUD, clock.now())
            val place = ask(own, auth) { server.upload(it, file.length()) }.or { return not(it) }
            power.awake { files.store(place, file) }.or { return not(it) }
            store.write { this[CHAIN] = Bytes(secret.next) }
            return BackupResult.Done(file.length())
        } catch (_: IOException) {
            return BackupResult.Not(BackupTrouble.FAILED)
        } finally {
            file.delete()
        }
    }

    /** What the backup that lies with Signal says about the secret of the next one; null if there is none. */
    private suspend fun chain(own: Own, auth: BackupAuth): Reply<ByteArray?> {
        val file = File(work, "backup-head")
        try {
            val loaded = load(auth, file, HEAD) { _, _ -> }
            if (loaded is Reply.Later) return loaded
            if (loaded is Reply.No) return Reply.Ok(null)
            val note = note(file)?.first ?: return Reply.Ok(null)
            return when (val unlocked = server.unlock(auth, own.key, note)) {
                is Reply.Ok -> Reply.Ok(unlocked.value.next)
                is Reply.Later -> unlocked
                is Reply.No -> Reply.Ok(null)
            }
        } finally {
            file.delete()
        }
    }

    /** Loads the backup, or only its beginning. */
    private suspend fun load(auth: BackupAuth, into: File, first: Long?, progress: (Long, Long) -> Unit): Reply<Unit> {
        val path = server.path(auth).or { return it }
        val headers = server.reading(auth, path.cdn).or { return it }
        return files.load(path.cdn, path.path, into, MOST, headers, first, progress)
    }

    /** What stands before the encrypted part for the vault, and where that part begins. Null in what is no backup. */
    private fun note(file: File): Pair<ByteArray, Long>? = try {
        file.source().buffer().use { from ->
            if (!from.readByteArray(MAGIC.size.toLong()).contentEquals(MAGIC)) return null
            val size = ArchiveFile.size(from)
            from.readByteArray(size.toLong()) to MAGIC.size + LocalBackups.size(size).size + size.toLong()
        }
    } catch (_: IOException) {
        null
    }

    override suspend fun stillNeeded() {
        val own = own() ?: return
        server.keep(pass(own).or { return })
    }

    override suspend fun delete(): BackupTrouble? {
        val own = own() ?: return BackupTrouble.NO_KEY
        return when (val reply = server.delete(pass(own).or { return it.trouble() })) {
            is Reply.Ok -> null
            // One that was never there is gone as well.
            is Reply.No -> if (reply.status == LibsignalBackups.UNKNOWN) null else reply.trouble()
            is Reply.Later -> reply.trouble()
        }
    }

    override suspend fun read(step: (RestoreStep) -> Unit): RestoreResult {
        val own = own() ?: return RestoreResult.Not.NO_KEY
        fun not(reply: Reply<kotlin.Nothing>) = if (reply is Reply.Later) RestoreResult.Not.OFFLINE else RestoreResult.Not.NONE_THERE
        val auth = pass(own).or { return not(it) }
        val file = File(work.apply { mkdirs() }, "backup")
        file.delete()
        try {
            power.awake { load(auth, file, null) { have, all -> if (all > 0) step(RestoreStep.Loading((have * 100 / all).toInt())) } }.or { return not(it) }
            val (note, start) = note(file) ?: return RestoreResult.Not.DAMAGED
            val secret = when (val reply = server.unlock(auth, own.key, note)) {
                is Reply.Ok -> reply.value
                is Reply.Later -> return RestoreResult.Not.OFFLINE
                is Reply.No -> return if (reply.status == LibsignalBackups.MISSING) RestoreResult.Not.WRONG_KEY else RestoreResult.Not.DAMAGED
            }
            val archive = ArchiveFile(file.length() - start, { file.inputStream().also { it.channel.position(start) } }, MessageBackupKey(own.key, own.key.deriveBackupId(own.aci), secret.token))
            if (!power.awake { archive.isGenuine() }) return RestoreResult.Not.DAMAGED
            val messages = restorer.read(archive) { step(RestoreStep.Messages(it)) }
            restorer.fetchFiles()
            store.write { this[CHAIN] = Bytes(secret.next) }
            return RestoreResult.Done(messages, 0)
        } catch (_: IOException) {
            return RestoreResult.Not.DAMAGED
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val DAY = 24 * 3_600_000L
        val JSON = Json { ignoreUnknownKeys = true }

        /** The first bytes of every backup with Signal. */
        val MAGIC: ByteArray = ByteArrayOutputStream().apply { write("SBACKUP".encodeToByteArray()); write(1) }.toByteArray()

        /** Enough to hold what stands before the encrypted part. */
        const val HEAD = 4096L
        const val MOST = 2L * 1024 * 1024 * 1024
        val PASSES = Key.text("signal.backup.passes")
        val CHAIN = Key.bytes("signal.backup.chain")
    }
}
