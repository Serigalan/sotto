// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.CallLine
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.CloudBackups
import com.serigalan.sotto.core.Devices
import com.serigalan.sotto.core.Finding
import com.serigalan.sotto.core.FolderBackups
import com.serigalan.sotto.core.GroupEditing
import com.serigalan.sotto.core.HistoryStep
import com.serigalan.sotto.core.Line
import com.serigalan.sotto.core.Linking
import com.serigalan.sotto.core.MainResult
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.core.Notices
import com.serigalan.sotto.core.Opener
import com.serigalan.sotto.core.Outcome
import com.serigalan.sotto.core.Post
import com.serigalan.sotto.core.Power
import com.serigalan.sotto.core.ProfileEditing
import com.serigalan.sotto.core.SafetyNumbers
import com.serigalan.sotto.core.Uploads
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.store.Store
import java.io.File
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.signal.libsignal.internal.await
import org.signal.libsignal.metadata.certificate.CertificateValidator
import org.signal.libsignal.net.AuthenticatedChatConnection
import org.signal.libsignal.net.ChatConnectionListener
import org.signal.libsignal.net.Network
import org.signal.libsignal.net.UnauthenticatedChatConnection

/**
 * Signal, as the rest of the app sees it: this module put together, for its real servers.
 *
 * @param folder for files that are only needed for a while.
 */
class Signal(private val store: Store, media: MediaFiles, private val clock: Clock, power: Power, notices: Notices, version: String, folder: File) {
    private val network by lazy { Network(Network.Environment.PRODUCTION, Servers.userAgent(version), emptyMap(), Network.BuildVariant.PRODUCTION) }
    private val dialer = object : Dialer {
        override suspend fun asOurselves(listener: ChatConnectionListener): AuthenticatedChatConnection {
            val (user, password) = store.read { "${this[Account.ACI]}.${this[Account.DEVICE]}" to this[Account.PASSWORD].orEmpty() }
            return network.connectAuthChat(user, password, false, Locale.getDefault(), listener).await().also { it.start() }
        }

        override suspend fun asNobody(listener: ChatConnectionListener): UnauthenticatedChatConnection =
            network.connectUnauthChat(Locale.getDefault(), listener).await().also { it.start() }

        override fun networkChanged() = network.onNetworkChange()
    }

    /** Set once the core is there; before that nothing is received. */
    private var keep: suspend (ByteArray, Long) -> Unit = { _, _ -> error("nobody keeps messages yet") }

    /** Something was put on the list of the core. */
    private var worked: () -> Unit = {}
    private val connection = Connection(
        dialer, power, clock, { envelope, at -> keep(envelope, at) }, {},
        // Signal does not take the device back, so nobody has to ask again. But the user has to be told, today as well.
        before = if (store.db[Account.SIGNED_OUT] == true) Line.SIGNED_OUT else Line.OFF,
    )
    private val service = LibsignalService(connection, store) { user, password, request -> network.cdsiLookup(user, password, request) {}.await() }
    private val http = Http(Servers.userAgent(version))
    private val keeper = KeyKeeper(service, store, clock)
    private val profiles = Profiles(service, store, clock)
    private val storage = AccountStorage(service, http, store, clock)
    private val server = GroupServer(service, http, store, clock, arrived = notices::arrived)
    private val files = Files(http)
    private val restorer = Restorer(store, clock, power) { worked() }
    private val old = History(service, files, restorer, store, clock, folder)
    private val loader = Loader(service, files, media, store, clock, folder)

    val line: StateFlow<Line> get() = connection.line

    /** When Signal last gave a sign of life. */
    val heard: StateFlow<Long> get() = connection.heard
    /** How far taking over the messages of the main device is; null when there is nothing to take over. */
    val history: StateFlow<HistoryStep?> get() = old.step
    val opener: Opener = EnvelopeOpener(clock, CertificateValidator(Servers.senderRoots))
    private val office = PostOffice(service, store, Certificate(service, store, clock), clock, server)
    val post: Post get() = office

    // Each of these works while there is a connection, or not at all.
    val groups: GroupEditing = GroupEditor(service, server, store, clock) { worked() }
    val finding: Finding = Finder(service, store)
    val profile: ProfileEditing = ProfileEditor(service, store, clock) { worked() }
    val safety: SafetyNumbers = Fingerprints(store, profiles)
    val calls: CallLine = CallPost(service, http, server, store, office)
    val uploads: Uploads get() = loader
    private val archiver = Archiver(store, power, "Sotto $version")
    private val main = MainDevice(service, LibsignalRegistrar { network }, store, clock, { connection.away(it) }) { worked() }
    private val others = OtherDevices(service, main::become, archiver, loader, office, store, media, clock, power, folder) { office.notAlone() }
    val devices: Devices get() = others
    val folderBackups: FolderBackups = LocalBackups(archiver, restorer, store, media, clock, power, folder)
    val cloudBackups: CloudBackups =
        SignalCloud(service, LibsignalBackups(connection) { name, password -> network.svrB(name, password) }, files, archiver, restorer, store, clock, power, folder)
    val linking: Linking = Provisioning(
        connect = { listener -> network.connectProvisioning(listener).await().also { it.start() } },
        ask = ::register, store = store, clock = clock, away = { connection.away(it) }, leave = ::leave,
    )

    /** Keeps the connection open until the device is no longer linked. */
    suspend fun run(keep: suspend (ByteArray, Long) -> Unit, worked: () -> Unit) {
        this.keep = keep
        this.worked = worked
        do connection.run() while (line.value == Line.SIGNED_OUT && wasItUs())
        if (line.value == Line.SIGNED_OUT) store.write { this[Account.SIGNED_OUT] = true }
    }

    /** Signal does not know the device any more. Perhaps this phone is the main device by now, and only the answer got lost. */
    private suspend fun wasItUs(): Boolean = main.isUnderWay() && main.register(null) == MainResult.DONE

    fun networkChanged() = connection.networkChanged()

    /** Someone looks at the app: the connection had better stand. */
    fun check() = connection.check()

    /** Registers a device over the connection without a name, and if the server will not have it that way, over HTTPS. */
    private suspend fun register(path: String, json: String, authorization: String): Reply<Raw> {
        val reply = service.ask("PUT", path, json, asOurselves = false, headers = mapOf("authorization" to authorization))
        if (reply !is Reply.No || reply.status in setOf(403, 409, 411, 422)) return reply
        return web(path, authorization) { put(json.toRequestBody("application/json".toMediaType())) }
    }

    /** Takes a device off the account that this phone was until now. If that fails it stays in the list, where the main device can remove it. */
    private suspend fun leave(device: Long, authorization: String) {
        web("/v1/devices/$device", authorization) { delete() }
    }

    /** Asks the chat server without a connection, as whoever [authorization] tells. */
    private suspend fun web(path: String, authorization: String, method: Request.Builder.() -> Unit): Reply<Raw> = try {
        http.call(Request.Builder().url("https://chat.signal.org$path").header("Authorization", authorization).apply(method).build()).reply { Raw(it.code, it.body.bytes(), emptyMap()) }
    } catch (_: java.io.IOException) {
        Reply.Later()
    }

    /** Takes this device off the account. That it could not be told is no reason to keep it. */
    suspend fun unlink() {
        val device = store.read { this[Account.DEVICE] } ?: return
        withTimeoutOrNull(10_000) { service.ask("DELETE", "/v1/devices/$device") }
    }

    /** Does the work of the core that needs more than handing over messages. */
    suspend fun work(work: Work): Outcome = when (work) {
        Work.KeepKeys -> outcome(keeper.check().let { if (it is Reply.Later) it else main.keepRecoverable() })
        is Work.ReadProfile -> outcome(profiles.read(work.person))
        Work.ReadStorage -> outcome(storage.read()).also { profiles.refresh() }
        Work.WriteStorage -> outcome(storage.write())
        is Work.ReadGroup -> outcome(server.read(work.group, work.told))
        Work.ReadHistory -> old.run()
        is Work.LoadFile -> outcome(loader.load(work.attachment))
        Work.TellContacts -> others.tellContacts(clock.now())
        Work.TellProfile -> outcome(main.tellProfile())
        else -> Outcome.Done
    }

    private fun outcome(reply: Reply<Unit>): Outcome = if (reply is Reply.Later) Outcome.Again(reply.millis) else Outcome.Done
}
