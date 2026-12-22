// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.whispersystems.signalservice.internal.storage.protos.ManifestRecord
import org.whispersystems.signalservice.internal.storage.protos.ReadOperation
import org.whispersystems.signalservice.internal.storage.protos.StorageItem
import org.whispersystems.signalservice.internal.storage.protos.StorageItems
import org.whispersystems.signalservice.internal.storage.protos.StorageManifest
import org.whispersystems.signalservice.internal.storage.protos.StorageRecord
import org.whispersystems.signalservice.internal.storage.protos.WriteOperation

/** The server that keeps the storage of an account. It sees nothing but encrypted records and a version. */
internal class FakeStorage(pool: String, private val secret: ByteString = ByteArray(32) { 4 }.toByteString()) {
    private val keys = StorageKeys(pool)
    private var manifest = StorageManifest()
    private val items = LinkedHashMap<ByteString, ByteString>()

    /** Done once before the next write is looked at, as if another device had been faster. */
    var meanwhile: (() -> Unit)? = null
    var writes = 0

    private val web = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(items) { answer(request) }
        }
        start()
    }
    val address: String get() = web.url("/").toString().removeSuffix("/")

    private fun answer(request: RecordedRequest): MockResponse {
        fun ok(bytes: ByteArray) = MockResponse.Builder().body(Buffer().write(bytes)).build()
        return when (request.url.encodedPath) {
            "/v1/storage/manifest" -> ok(manifest.encode())
            "/v1/storage/manifest/version/${manifest.version}" -> MockResponse(code = 204)
            "/v1/storage/read" -> ReadOperation.ADAPTER.decode(request.body!!).readKey.let { asked -> ok(StorageItems(asked.mapNotNull { id -> items[id]?.let { StorageItem(id, it) } }).encode()) }
            "/v1/storage" -> {
                meanwhile?.let { it.also { meanwhile = null }() }
                val operation = WriteOperation.ADAPTER.decode(request.body!!)
                if (operation.manifest!!.version != manifest.version + 1) return MockResponse(code = 409)
                writes++
                manifest = operation.manifest!!
                operation.deleteKey.forEach(items::remove)
                for (item in operation.insertItem) items[item.key] = item.value_
                MockResponse(code = 200)
            }
            else -> if (request.url.encodedPath.startsWith("/v1/storage/manifest/version/")) ok(manifest.encode()) else MockResponse(code = 404)
        }
    }

    /** Everything that stands there, as whoever knows the recovery key reads it. */
    fun records(): List<StorageRecord> = synchronized(items) { items.map { (id, value) -> StorageRecord.ADAPTER.decode(Gcm.decrypt(keys.item(id, secret), value.toByteArray())) } }

    fun identifiers(): List<ManifestRecord.Identifier> = ManifestRecord.ADAPTER.decode(Gcm.decrypt(keys.manifest(manifest.version), manifest.value_.toByteArray())).identifiers

    /** Puts records there as the main device would. */
    fun put(vararg records: StorageRecord) = synchronized(items) {
        items.clear()
        val identifiers = records.map { record ->
            val type = when {
                record.contact != null -> ManifestRecord.Identifier.Type.CONTACT
                record.groupV2 != null -> ManifestRecord.Identifier.Type.GROUPV2
                record.account != null -> ManifestRecord.Identifier.Type.ACCOUNT
                record.callLink != null -> ManifestRecord.Identifier.Type.CALL_LINK
                else -> ManifestRecord.Identifier.Type.STICKER_PACK
            }
            val id = ByteArray(16).also(kotlin.random.Random::nextBytes).toByteString()
            items[id] = Gcm.encrypt(keys.item(id, secret), record.encode()).toByteString()
            ManifestRecord.Identifier(id, type)
        }
        val version = manifest.version + 1
        manifest = StorageManifest(version, Gcm.encrypt(keys.manifest(version), ManifestRecord(version, 1, identifiers, secret).encode()).toByteString())
    }
}
