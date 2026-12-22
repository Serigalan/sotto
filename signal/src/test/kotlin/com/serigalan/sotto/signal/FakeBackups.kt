// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Clock
import java.time.Instant
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.signal.libsignal.messagebackup.BackupForwardSecrecyToken
import org.signal.libsignal.messagebackup.BackupKey
import org.signal.libsignal.net.BackupAuth
import org.signal.libsignal.zkgroup.GenericServerSecretParams
import org.signal.libsignal.zkgroup.backups.BackupAuthCredentialRequest
import org.signal.libsignal.zkgroup.backups.BackupCredentialType
import org.signal.libsignal.zkgroup.backups.BackupLevel

/** Keeps a backup for every account without knowing whose it is, and the vault with their secrets. */
internal class FakeBackups(private val clock: Clock, private val files: FakeFiles) : BackupServer {
    private val secret = GenericServerSecretParams.generate()
    val parameters = secret.publicParams

    /** What accounts asked passes with, by their ACI. */
    private val named = HashMap<String, BackupAuthCredentialRequest>()
    private val open = HashSet<String>()
    private val vault = HashMap<String, Pair<ByteArray, ByteArray>>()
    private val next = HashMap<String, ByteArray>()
    val secrets get() = vault.values.map { BackupForwardSecrecyToken(it.second) }
    var kept = 0
    var passes = 0
    var trouble: Reply<kotlin.Nothing>? = null

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    /** The two requests an account makes in its own name. */
    fun answer(aci: String, device: Int, method: String, path: String, json: String?): Reply<Raw> {
        trouble?.let { return it }
        if (method == "PUT") {
            if (device != 1) return Reply.No(403)
            named[aci] = BackupAuthCredentialRequest(Base64.getDecoder().decode(Json.parseToJsonElement(json!!).jsonObject.getValue("messagesBackupAuthCredentialRequest").jsonPrimitive.content))
            return Reply.Ok(Raw(204, ByteArray(0), emptyMap()))
        }
        val request = named[aci] ?: return Reply.No(404)
        passes++
        val from = path.substringAfter("StartSeconds=").substringBefore('&').toLong()
        val until = path.substringAfter("EndSeconds=").toLong()
        check(from % 86_400 == 0L && until - from <= 7 * 86_400)
        val list = (from..until step 86_400).joinToString(",") {
            val credential = request.issueCredential(Instant.ofEpochSecond(it), BackupLevel.FREE, BackupCredentialType.MESSAGES, secret)
            """{"credential":"${Base64.getEncoder().encodeToString(credential.serialize())}","redemptionTime":$it}"""
        }
        return Reply.Ok(Raw(200, """{"credentials":{"messages":[$list],"media":[]}}""".encodeToByteArray(), emptyMap()))
    }

    /** The name of the backup a pass is for; the pass has to be a good one, and the backup known. */
    private fun <T> of(auth: BackupAuth, needsOpen: Boolean = true, then: (String) -> T): Reply<T> {
        trouble?.let { return it }
        auth.credential.present(parameters).verify(Instant.ofEpochMilli(clock.now()), secret)
        val id = hex(auth.credential.backupId)
        return if (needsOpen && id !in open) Reply.No(401) else Reply.Ok(then(id))
    }

    override suspend fun open(auth: BackupAuth) = of(auth, needsOpen = false) { open += it }
    override suspend fun path(auth: BackupAuth) = of(auth) { BackupPath(3, "backups/some/$it") }
    override suspend fun upload(auth: BackupAuth, size: Long): Reply<UploadPlace> = if (size > 100_000) Reply.No(413) else of(auth) { files.place(it) }
    override suspend fun reading(auth: BackupAuth, cdn: Int) = of(auth) { mapOf("reading" to it) }
    override suspend fun keep(auth: BackupAuth) = of(auth) { kept++; Unit }
    override suspend fun delete(auth: BackupAuth) = of(auth) { files.kept.remove(it); open -= it }

    override suspend fun lock(auth: BackupAuth, key: BackupKey, before: ByteArray?): Reply<Unlocked> = of(auth) { id ->
        check(before.contentEquals(next[id])) { "the chain is broken" }
        val token = kotlin.random.Random.nextBytes(32)
        val note = kotlin.random.Random.nextBytes(180)
        vault[id] = note to token
        Unlocked(BackupForwardSecrecyToken(token), note, kotlin.random.Random.nextBytes(100).also { next[id] = it })
    }

    override suspend fun unlock(auth: BackupAuth, key: BackupKey, note: ByteArray): Reply<Unlocked> {
        val id = (of(auth) { it }.or { return it })
        val (known, token) = vault[id] ?: return Reply.No(404)
        if (!known.contentEquals(note)) return Reply.No(404)
        return Reply.Ok(Unlocked(BackupForwardSecrecyToken(token), null, kotlin.random.Random.nextBytes(100).also { next[id] = it }))
    }
}
