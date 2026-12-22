// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.How
import com.serigalan.sotto.core.get
import com.serigalan.sotto.store.Store
import java.io.IOException
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.signal.libsignal.internal.CompletableFuture
import org.signal.libsignal.internal.await
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.net.AuthCredentialsService
import org.signal.libsignal.net.AuthAccountsService
import org.signal.libsignal.net.AuthDevicesService
import org.signal.libsignal.net.AuthKeysService
import org.signal.libsignal.net.AuthMessagesService
import org.signal.libsignal.net.AuthProfilesService
import org.signal.libsignal.net.AuthUsernamesService
import org.signal.libsignal.net.AuthenticatedChatConnection
import org.signal.libsignal.net.AvatarCdnUrlValidationConfig
import org.signal.libsignal.net.BadRequestError
import org.signal.libsignal.net.CdsiLookupRequest
import org.signal.libsignal.net.CdsiLookupResponse
import org.signal.libsignal.net.ChatConnection
import org.signal.libsignal.net.DeviceSpecifier
import org.signal.libsignal.net.FetchedProfile
import org.signal.libsignal.net.MismatchedDeviceException
import org.signal.libsignal.net.MultiRecipientSendAuthorization
import org.signal.libsignal.net.Profile
import org.signal.libsignal.net.PublicEcPreKey
import org.signal.libsignal.net.PublicKemPreKey
import org.signal.libsignal.net.PublicSignedEcPreKey
import org.signal.libsignal.net.RateLimitChallengeException
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.RequestUnauthorizedException
import org.signal.libsignal.net.RetryLaterException
import org.signal.libsignal.net.ServiceIdNotFoundException
import org.signal.libsignal.net.SetProfileException
import org.signal.libsignal.net.SingleOutboundMessage
import org.signal.libsignal.net.SvrKey
import org.signal.libsignal.net.UnauthKeysService
import org.signal.libsignal.net.UnauthMessagesService
import org.signal.libsignal.net.UnauthProfileAuthorization
import org.signal.libsignal.net.UnauthProfilesService
import org.signal.libsignal.net.UnauthUsernamesService
import org.signal.libsignal.net.UserBasedAuthorization
import org.signal.libsignal.net.UsernameNotAvailableException
import org.signal.libsignal.net.UsernameReservationNotFoundException
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.usernames.Username
import org.signal.libsignal.zkgroup.groupsend.GroupSendFullToken
import org.signal.libsignal.zkgroup.ServerPublicParams
import org.signal.libsignal.zkgroup.profiles.ClientZkProfileOperations
import org.signal.libsignal.zkgroup.profiles.ExpiringProfileKeyCredential
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.libsignal.zkgroup.profiles.ProfileKeyVersion

/** Signal's server through libsignal. Where that has a method for something, it is used. */
internal class LibsignalService(
    private val connection: Connection, private val store: Store,
    /** Asks the enclave that knows who has which phone number; the first two are the name and password for it. */
    private val directory: suspend (String, String, CdsiLookupRequest) -> CdsiLookupResponse,
) : Service {

    /** Runs a request on our own connection; without one everything has to wait. */
    private suspend fun <T, E : BadRequestError> ours(request: (AuthenticatedChatConnection) -> CompletableFuture<RequestResult<T, E>>): RequestResult<T, E> {
        val chat = connection.ours ?: return RequestResult.RetryableNetworkError(IOException("no connection"))
        return request(chat).await()
    }

    /** Runs a request on the connection that does not say who we are. */
    private suspend fun <T> nobody(request: suspend (org.signal.libsignal.net.UnauthenticatedChatConnection) -> T, failed: (Throwable) -> T): T = try {
        request(connection.nobody())
    } catch (e: TimeoutCancellationException) {
        failed(e)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        failed(e)
    }

    private fun Access.wire(): UserBasedAuthorization = when (this) {
        is Access.Key -> UserBasedAuthorization.AccessKey(bytes)
        is Access.Group -> UserBasedAuthorization.GroupSend(token)
    }

    private fun <T, R> RequestResult<T, *>.reply(change: (T) -> R): Reply<R> = when (this) {
        is RequestResult.Success -> Reply.Ok(change(result))
        is RequestResult.RetryableNetworkError -> Reply.Later(retryAfter?.toMillis())
        is RequestResult.ApplicationError -> Reply.No(0, cause.javaClass.simpleName)
        is RequestResult.NonSuccess -> when (error) {
            is ServiceIdNotFoundException -> Reply.No(404)
            is RequestUnauthorizedException -> Reply.No(401)
            is UsernameNotAvailableException, is UsernameReservationNotFoundException -> Reply.No(409)
            else -> Reply.No(400, error.javaClass.simpleName)
        }
    }

    override suspend fun bundles(of: ServiceId, device: Int?, access: Access?): Reply<Bundles> {
        val which = if (device == null) DeviceSpecifier.AllDevices else DeviceSpecifier.SpecificDevice(device)
        if (access != null) {
            val reply = nobody({ UnauthKeysService(it).getPreKeys(of, which, access.wire()).await().reply { r -> Bundles(r.identityKey, r.preKeyBundles) } }, { Reply.Later() })
            // Without access it is asked for openly.
            if (reply !is Reply.No || reply.status != 401) return reply
        }
        return ours { AuthKeysService(it).getPreKeys(of, which) }.reply { Bundles(it.identityKey, it.preKeyBundles) }
    }

    private fun RequestResult<*, *>.handed(): Handed = when (this) {
        is RequestResult.Success -> Handed.Ok
        is RequestResult.RetryableNetworkError -> Handed.Later(retryAfter?.toMillis())
        is RequestResult.ApplicationError -> Handed.No(cause.javaClass.simpleName)
        is RequestResult.NonSuccess -> when (val error = error) {
            is MismatchedDeviceException -> Handed.Devices(
                error.entries.map { Handed.Devices.Change(it.account, it.missingDevices.toList(), it.extraDevices.toList(), it.staleDevices.toList()) },
            )
            is ServiceIdNotFoundException -> Handed.Gone
            is RequestUnauthorizedException -> Handed.NoAccess
            // Signal wants to see a human. That passes by itself after a while, too.
            is RateLimitChallengeException -> Handed.Later(error.retryLater?.toMillis() ?: CHALLENGE)
            else -> Handed.No(error.javaClass.simpleName)
        }
    }

    override suspend fun sealed(to: ServiceId, sentAt: Long, messages: List<ForDevice<ByteArray>>, access: Access, how: How): Handed = nobody({ chat ->
        val list = messages.map { SingleOutboundMessage(it.device, it.registration, it.message) }
        UnauthMessagesService(chat).sendMessage(to, sentAt, list, access.wire(), how.onlineOnly, how.urgent).await().handed()
    }, { Handed.Later() })

    override suspend fun openly(to: ServiceId, sentAt: Long, messages: List<ForDevice<CiphertextMessage>>, how: How): Handed = ours { chat ->
        AuthMessagesService(chat).sendMessage(to, sentAt, messages.map { SingleOutboundMessage(it.device, it.registration, it.message) }, how.onlineOnly, how.urgent)
    }.handed()

    override suspend fun toOwnDevices(sentAt: Long, messages: List<ForDevice<CiphertextMessage>>): Handed = ours { chat ->
        AuthMessagesService(chat).sendSyncMessage(sentAt, messages.map { SingleOutboundMessage(it.device, it.registration, it.message) }, urgent = false)
    }.handed()

    override suspend fun toMany(message: ByteArray, sentAt: Long, token: GroupSendFullToken, how: How): Pair<Handed, List<ServiceId>> = nobody({ chat ->
        val result = UnauthMessagesService(chat)
            .sendMultiRecipientMessage(message, sentAt, MultiRecipientSendAuthorization.GroupSend(token), how.onlineOnly, how.urgent).await()
        result.handed() to ((result as? RequestResult.Success)?.result?.unregisteredIds.orEmpty())
    }, { Handed.Later() to emptyList() })

    override suspend fun certificate(): Reply<SenderCertificate> {
        class Who(val aci: String, val device: Int, val number: String?)

        val who = store.read { Who(this[Account.ACI]!!, this[Account.DEVICE]!!.toInt(), this[Account.NUMBER]) }
        return ours {
            AuthCredentialsService(it).getSenderCertificates(ServiceId.Aci.parseFromString(who.aci), who.device, who.number, Servers.senderRoots)
        }.reply { it.withoutE164 }
    }

    override suspend fun keyCounts(kind: ServiceId.Kind): Reply<KeyCounts> = ours { AuthKeysService(it).getPreKeyCount() }.reply {
        if (kind == ServiceId.Kind.ACI) KeyCounts(it.aciEcPreKeyCount, it.aciKemPreKeyCount) else KeyCounts(it.pniEcPreKeyCount, it.pniKemPreKeyCount)
    }

    override suspend fun leaveKeys(kind: ServiceId.Kind, plain: List<PreKeyRecord>, quantum: List<KyberPreKeyRecord>): Reply<Unit> {
        if (plain.isNotEmpty()) {
            val reply = ours { AuthKeysService(it).setOneTimeEcPreKeys(kind, plain.map(::PublicEcPreKey)) }.reply { }
            if (reply !is Reply.Ok) return reply
        }
        if (quantum.isEmpty()) return Reply.Ok(Unit)
        return ours { AuthKeysService(it).setOneTimeKemPreKeys(kind, quantum.map(::PublicKemPreKey)) }.reply { }
    }

    override suspend fun leaveLastingKeys(kind: ServiceId.Kind, signed: SignedPreKeyRecord, lastResort: KyberPreKeyRecord): Reply<Unit> {
        val reply = ours { AuthKeysService(it).setSignedEcPreKey(kind, PublicSignedEcPreKey(signed)) }.reply { }
        if (reply !is Reply.Ok) return reply
        return ours { AuthKeysService(it).setLastResortKemPreKey(kind, PublicKemPreKey(lastResort)) }.reply { }
    }

    override suspend fun leaveRecovery(key: SvrKey): Reply<Unit> = ours { AuthAccountsService(it).setRegistrationRecoveryPassword(key) }.reply { }

    override suspend fun ownDevices(): Reply<List<Int>> {
        val own = store.read { this[Account.DEVICE]!!.toInt() }
        return ours { AuthDevicesService(it).getDevices() }.reply { devices -> devices.map { it.id }.filter { it != own } }
    }

    override suspend fun devices(): Reply<List<Known>> =
        ours { AuthDevicesService(it).getDevices() }.reply { devices -> devices.map { Known(it.id, it.encryptedName.takeIf { name -> name.isNotEmpty() }, it.lastSeen.toEpochMilli()) } }

    private val pictures by lazy { AvatarCdnUrlValidationConfig.fromUrlPrefixes(listOf("https://cdn.signal.org/", "https://cdn2.signal.org/", "https://cdn3.signal.org/")) }

    override suspend fun profile(of: ServiceId.Aci, key: ProfileKey, access: Access?): Reply<Told> {
        fun told(fetched: FetchedProfile?): Told? = fetched?.let { Told(it.profile.givenName, it.profile.familyName, it.profile.about, it.identityKey) }
        val auth = when (access) {
            is Access.Key -> UnauthProfileAuthorization.AccessKey(access.bytes)
            is Access.Group -> UnauthProfileAuthorization.GroupSend(access.token)
            null -> null
        }
        if (auth != null) {
            val reply = nobody({ UnauthProfilesService(it).getProfile(of, key, auth, null, pictures).await().profile(::told) }, { Reply.Later() })
            if (reply !is Reply.No || reply.status != 401) return reply
        }
        val chat = connection.ours ?: return Reply.Later()
        return AuthProfilesService(chat).getProfile(of, key, null, pictures).await().profile(::told)
    }

    override suspend fun credential(of: ServiceId.Aci, key: ProfileKey, parameters: ServerPublicParams): Reply<ExpiringProfileKeyCredential> {
        val request = ClientZkProfileOperations(parameters).createProfileKeyCredentialRequestContext(of, key)
        return nobody({ chat ->
            when (val result = UnauthProfilesService(chat).getProfileKeyCredential(request, parameters).await()) {
                is RequestResult.Success -> Reply.Ok(result.result)
                is RequestResult.RetryableNetworkError -> Reply.Later(result.retryAfter?.toMillis())
                is RequestResult.ApplicationError -> Reply.No(0, result.cause.javaClass.simpleName)
                is RequestResult.NonSuccess -> Reply.No(if (result.error is RequestUnauthorizedException) 401 else 404)
            }
        }, { Reply.Later() })
    }

    @Serializable
    private class Login(val username: String, val password: String)

    override suspend fun byNumber(number: String, known: Map<ServiceId.Aci, ProfileKey>): Reply<Pair<ServiceId.Aci?, ServiceId.Pni?>> {
        val login = ask("GET", "/v2/directory/auth").or { return it }.let { JSON.decodeFromString(Login.serializer(), it.text) }
        return try {
            val entry = directory(login.username, login.password, CdsiLookupRequest(emptySet(), setOf(number), known.mapKeys { (aci, _) -> aci }, Optional.empty())).entries()[number]
            Reply.Ok(entry?.aci to entry?.pni)
        } catch (e: RetryLaterException) {
            Reply.Later(e.duration.toMillis())
        } catch (_: IOException) {
            Reply.Later()
        }
    }

    override suspend fun byUsername(name: Username): Reply<ServiceId.Aci?> =
        nobody({ UnauthUsernamesService(it).lookUpUsernameHash(name.hash).await().reply { aci -> aci } }, { Reply.Later() })

    override suspend fun byUsernameLink(handle: UUID, entropy: ByteArray): Reply<Username?> {
        val reply = nobody({ UnauthUsernamesService(it).lookUpUsernameLink(handle, entropy).await().reply { name -> name } }, { Reply.Later() })
        // What cannot be opened leads to nobody either.
        return if (reply is Reply.No && reply.status == 400) Reply.Ok(null) else reply
    }

    override suspend fun wholeProfile(key: ProfileKey): Reply<Profile?> {
        val me = ServiceId.Aci.parseFromString(store.read { this[Account.ACI]!! })
        return when (val result = ours { AuthProfilesService(it).getProfile(me, key, null, pictures) }) {
            is RequestResult.Success -> Reply.Ok(result.result?.profile)
            is RequestResult.RetryableNetworkError -> Reply.Later(result.retryAfter?.toMillis())
            is RequestResult.ApplicationError -> Reply.No(0, result.cause.javaClass.simpleName)
            is RequestResult.NonSuccess -> Reply.Ok(null)
        }
    }

    override suspend fun changeProfile(key: ProfileKey, edit: (Profile) -> Profile): Reply<Profile> {
        val me = ServiceId.Aci.parseFromString(store.read { this[Account.ACI]!! })
        val service = AuthProfilesService(connection.ours ?: return Reply.Later())
        var version: ProfileKeyVersion? = key.getProfileKeyVersion(me)
        repeat(TRIES) {
            val now = when (val result = service.getProfile(me, key, null, pictures).await()) {
                is RequestResult.Success -> result.result
                is RequestResult.RetryableNetworkError -> return Reply.Later(result.retryAfter?.toMillis())
                is RequestResult.ApplicationError -> return Reply.No(0, result.cause.javaClass.simpleName)
                // Whoever never had a profile gets one now.
                is RequestResult.NonSuccess -> null
            }
            val new = edit(now?.profile ?: Profile("", "", "", "", null, false, null, emptyList())).let { it.copy(phoneNumberSharing = it.phoneNumberSharing ?: false) }
            when (val result = service.setProfile(me, key, new, now?.v2DataHash, version, pictures).await()) {
                is RequestResult.Success -> return Reply.Ok(new)
                is RequestResult.RetryableNetworkError -> return Reply.Later(result.retryAfter?.toMillis())
                is RequestResult.ApplicationError -> return Reply.No(0, result.cause.javaClass.simpleName)
                is RequestResult.NonSuccess -> when (val error = result.error) {
                    // Another device was faster.
                    is SetProfileException.ExpectedDataWriteConflict -> Unit
                    // The account has another profile key by now, and the server would lose the profile that goes with it.
                    is SetProfileException.ExpectedVersionWriteConflict -> if (error.currentProfileVersion == null) version = null else return Reply.No(409, "old profile key")
                    else -> return Reply.No(400, error.javaClass.simpleName)
                }
            }
        }
        return Reply.Later()
    }

    override suspend fun reserveUsername(names: List<Username>): Reply<Username> =
        ours { AuthUsernamesService(it).reserveUsernameHash(names.map { name -> name.hash }) }.reply { hash -> names.first { it.hash == hash } }

    override suspend fun takeUsername(name: Username, link: ByteArray): Reply<UUID> = ours { AuthUsernamesService(it).confirmUsername(name, link) }.reply { it }

    override suspend fun dropUsername(): Reply<Unit> = ours { AuthUsernamesService(it).deleteUsernameHash() }.reply { }

    override suspend fun uploadPlace(size: Long): Reply<UploadPlace> {
        val chat = connection.ours ?: return Reply.Later()
        return when (val result = AuthMessagesService(chat).getUploadForm(size).await()) {
            is RequestResult.Success -> result.result.run { Reply.Ok(UploadPlace(cdn, key, signedUploadUrl.toString(), headers)) }
            is RequestResult.RetryableNetworkError -> Reply.Later(result.retryAfter?.toMillis())
            is RequestResult.ApplicationError -> Reply.No(0, result.cause.javaClass.simpleName)
            is RequestResult.NonSuccess -> Reply.No(413, "too large")
        }
    }

    /** A profile nobody can read is as good as none. */
    private fun RequestResult<FetchedProfile?, *>.profile(change: (FetchedProfile?) -> Told?): Reply<Told> = when (this) {
        is RequestResult.Success -> change(result)?.let { Reply.Ok(it) } ?: Reply.No(404)
        is RequestResult.RetryableNetworkError -> Reply.Later(retryAfter?.toMillis())
        is RequestResult.ApplicationError -> Reply.No(0, cause.javaClass.simpleName)
        is RequestResult.NonSuccess -> Reply.No(if (error is RequestUnauthorizedException) 401 else 404)
    }

    override suspend fun ask(method: String, path: String, json: String?, asOurselves: Boolean, headers: Map<String, String>, timeout: Int): Reply<Raw> {
        val all = headers + if (json != null) mapOf("content-type" to "application/json") else emptyMap()
        val request = ChatConnection.Request(method, path, all, json?.encodeToByteArray() ?: ByteArray(0), timeout)
        return try {
            val chat: ChatConnection = if (asOurselves) connection.ours ?: return Reply.Later() else connection.nobody()
            val answer = chat.send(request).await()
            when (answer.status()) {
                in 200..299 -> Reply.Ok(Raw(answer.status(), answer.body(), answer.headers()))
                429 -> Reply.Later(answer.headers()["retry-after"]?.toLongOrNull()?.times(1000))
                in 500..599 -> Reply.Later()
                else -> Reply.No(answer.status(), answer.message().orEmpty())
            }
        } catch (e: RetryLaterException) {
            Reply.Later(e.duration.toMillis())
        } catch (_: TimeoutCancellationException) {
            Reply.Later()
        } catch (_: IOException) {
            Reply.Later()
        }
    }

    private companion object {
        const val CHALLENGE = 3_600_000L
        const val TRIES = 4
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
