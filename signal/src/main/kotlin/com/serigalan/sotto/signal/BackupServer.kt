// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.io.IOException
import kotlinx.coroutines.TimeoutCancellationException
import org.signal.libsignal.internal.CompletableFuture
import org.signal.libsignal.internal.await
import org.signal.libsignal.messagebackup.BackupForwardSecrecyToken
import org.signal.libsignal.messagebackup.BackupKey
import org.signal.libsignal.net.BackupAuth
import org.signal.libsignal.net.BadRequestError
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.RequestUnauthorizedException
import org.signal.libsignal.net.RetryLaterException
import org.signal.libsignal.net.SvrB
import org.signal.libsignal.net.UnauthBackupsService
import org.signal.libsignal.svr.DataMissingException
import org.signal.libsignal.svr.InvalidSvrBDataException

/** Where a backup lies on the file server [cdn]. */
internal class BackupPath(val cdn: Int, val path: String)

/** What the vault gave out: [token] goes into the key of a backup, [note] into its file, and [next] is needed the next time. */
internal class Unlocked(val token: BackupForwardSecrecyToken, val note: ByteArray?, val next: ByteArray)

/**
 * What a backup with Signal takes: a place for it, and a vault that gives out a secret without which nobody can open it.
 * The server does not learn whose backup it is; the pass in [BackupAuth] only proves that somebody may have one.
 */
internal interface BackupServer {
    /** Refused with 401 as long as [open] was never called. */
    suspend fun path(auth: BackupAuth): Reply<BackupPath>
    suspend fun open(auth: BackupAuth): Reply<Unit>
    suspend fun upload(auth: BackupAuth, size: Long): Reply<UploadPlace>

    /** What the file server wants to see before it hands out the backup. */
    suspend fun reading(auth: BackupAuth, cdn: Int): Reply<Map<String, String>>
    suspend fun keep(auth: BackupAuth): Reply<Unit>
    suspend fun delete(auth: BackupAuth): Reply<Unit>

    /** Puts a new secret into the vault. [before] is what came out of the last time; without it a new chain begins. */
    suspend fun lock(auth: BackupAuth, key: BackupKey, before: ByteArray?): Reply<Unlocked>

    /** Gets the secret of the backup that has this [note] in it. */
    suspend fun unlock(auth: BackupAuth, key: BackupKey, note: ByteArray): Reply<Unlocked>
}

internal class LibsignalBackups(private val connection: Connection, private val vault: (name: String, password: String) -> SvrB) : BackupServer {

    private suspend fun <T, E : BadRequestError> ask(request: (UnauthBackupsService) -> CompletableFuture<RequestResult<T, E>>): Reply<T> = try {
        when (val result = request(UnauthBackupsService(connection.nobody())).await()) {
            is RequestResult.Success -> Reply.Ok(result.result)
            is RequestResult.RetryableNetworkError -> Reply.Later(result.retryAfter?.toMillis())
            is RequestResult.ApplicationError -> Reply.No(0, result.cause.javaClass.simpleName)
            is RequestResult.NonSuccess -> if (result.error is RequestUnauthorizedException) Reply.No(UNKNOWN) else Reply.No(TOO_LARGE)
        }
    } catch (_: TimeoutCancellationException) {
        Reply.Later()
    } catch (_: IOException) {
        Reply.Later()
    }

    override suspend fun path(auth: BackupAuth) = ask { it.getMessageBackupInfo(auth) }.map { BackupPath(it.cdn, "backups/${it.backupDir}/${it.backupName}") }
    override suspend fun open(auth: BackupAuth) = ask { it.setPublicKey(auth) }
    override suspend fun upload(auth: BackupAuth, size: Long) = ask { it.getUploadForm(auth, size) }.map { UploadPlace(it.cdn, it.key, it.signedUploadUrl.toString(), it.headers) }
    override suspend fun reading(auth: BackupAuth, cdn: Int) = ask { it.getCdnCredentials(auth, cdn) }.map { it.headers }
    override suspend fun keep(auth: BackupAuth) = ask { it.refresh(auth) }
    override suspend fun delete(auth: BackupAuth) = ask { it.deleteAll(auth) }

    /** Runs something in the vault, which has a name and a password of its own for every backup. */
    private suspend fun <T, R> inside(auth: BackupAuth, run: (SvrB) -> CompletableFuture<Result<T>>, change: (T) -> R): Reply<R> {
        val (name, password) = ask { it.getSvrBCredentials(auth) }.or { return it }
        return run(vault(name, password)).await().fold({ Reply.Ok(change(it)) }) { failed ->
            when (failed) {
                is DataMissingException -> Reply.No(MISSING)
                is InvalidSvrBDataException -> Reply.No(INVALID)
                is RetryLaterException -> Reply.Later(failed.duration.toMillis())
                is IOException -> Reply.Later()
                else -> Reply.No(0, failed.javaClass.simpleName)
            }
        }
    }

    override suspend fun lock(auth: BackupAuth, key: BackupKey, before: ByteArray?): Reply<Unlocked> =
        inside(auth, { it.store(key, before ?: it.createNewBackupChain(key)) }) { Unlocked(it.forwardSecrecyToken, it.metadata, it.nextBackupSecretData) }

    override suspend fun unlock(auth: BackupAuth, key: BackupKey, note: ByteArray): Reply<Unlocked> =
        inside(auth, { it.restore(key, note) }) { Unlocked(it.forwardSecrecyToken, null, it.nextBackupSecretData) }

    companion object {
        const val UNKNOWN = 401
        const val TOO_LARGE = 413

        /** The vault does not know this backup, or cannot make sense of what it was given. */
        const val MISSING = 404
        const val INVALID = 422
    }
}
