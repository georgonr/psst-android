/*
 * PSST (R-2612): custom contact names — codec round trips with the iOS example JSON, the merge rule, name resolution
 * and the sync engine against a fake homeserver (two devices, fresh device without keys, races, privacy).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2b

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.psstl2b.common.PsstJson
import io.element.android.libraries.psstl2b.common.asObject
import io.element.android.libraries.psstl2b.common.asString
import io.element.android.libraries.psstl2b.contacts.PsstNameResolver
import io.element.android.libraries.psstl2b.contacts.PsstNicknameCodec
import io.element.android.libraries.psstl2b.contacts.PsstNicknameEntry
import io.element.android.libraries.psstl2b.contacts.PsstNicknameLocalCopy
import io.element.android.libraries.psstl2b.contacts.PsstNicknameMap
import io.element.android.libraries.psstl2b.contacts.PsstNicknameStore
import io.element.android.libraries.psstl2b.contacts.PsstNicknameSync
import io.element.android.libraries.psstl2b.contacts.PsstNicknameSyncStatus
import io.element.android.libraries.psstl2b.contacts.PsstNicknameValidation
import io.element.android.libraries.psstl2b.contacts.PsstPointerFetch
import io.element.android.libraries.psstl2b.contacts.PsstPrivateRoomState
import io.element.android.libraries.psstl2b.contacts.PsstPrivateStoreBackend
import io.element.android.libraries.psstl2b.contacts.PsstPrivateStoreRecord
import io.element.android.libraries.psstl2b.contacts.PsstPrivateStoreTexts
import io.element.android.libraries.psstl2b.contacts.PsstSnapshotLoad
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

private const val JAN = "@jan:psst.pro"
private const val EVA = "@eva:psst.pro"
private const val BODY = "psst: súkromné nastavenia (kontaktné mená). Táto šifrovaná správa je určená len pre vaše zariadenia."
private val TEXTS = PsstPrivateStoreTexts("psst: súkromné nastavenia", "Súkromná šifrovaná miestnosť aplikácie psst …", BODY)

private fun map(vararg pairs: Triple<String, String?, Long>) = PsstNicknameMap(pairs.associate { it.first to PsstNicknameEntry(it.second, it.third) })

class ContactsCodecTest {
    @Test
    fun messageContentRoundTrip() {
        val original = map(Triple(JAN, "Janko", 1000), Triple(EVA, null, 2000))
        val json = PsstNicknameCodec.messageContentJson(original, BODY)
        assertThat(PsstNicknameCodec.decode(json)).isEqualTo(original)
        val obj = PsstJson.obj(json)!!
        assertThat(obj["msgtype"].asString()).isEqualTo("m.notice")
        assertThat(obj["body"].asString()).isEqualTo(BODY)
        val payload = obj["eu.macet.psst.nicknames"].asObject()!!
        assertThat((payload["version"] as JsonPrimitive).content).isEqualTo("1")
        assertThat((payload["updated_ts"] as JsonPrimitive).content).isEqualTo("2000")
        val names = payload["names"].asObject()!!
        assertThat(names[JAN].asObject()!!["name"].asString()).isEqualTo("Janko")
        assertThat(names[EVA].asObject()!!.containsKey("name")).isFalse() // tombstone: restored
    }

    @Test
    fun decodesTheIosSnapshotExactly() {
        // As sent by psst lab on iOS (sorted keys).
        val ios = """{"body":"psst lab: súkromné nastavenia (kontaktné mená). Táto šifrovaná správa je určená len pre vaše zariadenia.",""" +
            """"eu.macet.psst.nicknames":{"names":{"@eva:psst.pro":{"ts":2000},"@jan:psst.pro":{"name":"Janko","ts":1000}},"updated_ts":2000,"version":1},""" +
            """"msgtype":"m.notice"}"""
        assertThat(PsstNicknameCodec.decode(ios)).isEqualTo(map(Triple(JAN, "Janko", 1000), Triple(EVA, null, 2000)))
        // And Android writes the same bytes for the same map (apart from the neutral body text).
        val android = PsstNicknameCodec.messageContentJson(map(Triple(JAN, "Janko", 1000), Triple(EVA, null, 2000)),
            "psst lab: súkromné nastavenia (kontaktné mená). Táto šifrovaná správa je určená len pre vaše zariadenia.")
        assertThat(android).isEqualTo(ios)
    }

    @Test
    fun decodesTheWholeEventFromTheTimeline() {
        val content = PsstNicknameCodec.messageContentJson(map(Triple(JAN, "Janko", 5)), BODY)
        val event = """{"type":"m.room.message","sender":"@me:psst.pro","event_id":"${'$'}x","content":$content}"""
        assertThat(PsstNicknameCodec.decode(event, "@me:psst.pro")?.nickname(JAN)).isEqualTo("Janko")
        assertThat(PsstNicknameCodec.decode(event, "@mallory:psst.pro")).isNull()
        val reaction = """{"type":"m.reaction","sender":"@me:psst.pro","content":$content}"""
        assertThat(PsstNicknameCodec.decode(reaction)).isNull()
    }

    @Test
    fun acceptsThePlainStringForm() {
        val json = """{"msgtype":"m.notice","body":"x","eu.macet.psst.nicknames":{"version":1,"names":{"@jan:psst.pro":"  Janko  "},"updated_ts":77}}"""
        assertThat(PsstNicknameCodec.decode(json)?.entries?.get(JAN)).isEqualTo(PsstNicknameEntry("Janko", 77))
    }

    @Test
    fun ignoresGarbage() {
        assertThat(PsstNicknameCodec.decode(null)).isNull()
        assertThat(PsstNicknameCodec.decode("not json")).isNull()
        assertThat(PsstNicknameCodec.decode("""{"msgtype":"m.text","body":"hi"}""")).isNull()
        val badIds = """{"eu.macet.psst.nicknames":{"names":{"jan":"X","@ok:psst.pro":"Ok"}}}"""
        assertThat(PsstNicknameCodec.decode(badIds)?.names).isEqualTo(mapOf("@ok:psst.pro" to "Ok"))
    }

    @Test
    fun pointerRoundTrip() {
        val record = PsstPrivateStoreRecord("!abc:psst.pro", 42)
        assertThat(record.encoded()).isEqualTo("""{"created_ts":42,"room_id":"!abc:psst.pro","version":1}""")
        assertThat(PsstPrivateStoreRecord.decode(record.encoded())).isEqualTo(record)
        assertThat(PsstPrivateStoreRecord.decode("""{"room_id":"nope"}""")).isNull()
        assertThat(PsstPrivateStoreRecord.decode("""{"version":1,"room_id":"!a:psst.pro"}""")?.createdTimestamp).isEqualTo(0)
    }

    @Test
    fun localCopyRoundTrip() {
        val copy = PsstNicknameLocalCopy(map(Triple(JAN, "Janko", 1), Triple(EVA, null, 2)), needsPublish = true, roomId = "!r:psst.pro")
        assertThat(PsstNicknameLocalCopy.decode(copy.encoded())).isEqualTo(copy)
    }
}

class ContactsMergeTest {
    @Test
    fun newerEntryWinsPerContact() {
        val a = map(Triple(JAN, "Janko", 10), Triple(EVA, "Evka", 1))
        val b = map(Triple(JAN, "Jano", 5), Triple(EVA, "Evička", 20))
        assertThat(a.merged(b).names).isEqualTo(mapOf(JAN to "Janko", EVA to "Evička"))
    }

    @Test
    fun mergeIsCommutativeAssociativeIdempotent() {
        val a = map(Triple(JAN, "A", 3), Triple(EVA, null, 9))
        val b = map(Triple(JAN, "B", 3), Triple(EVA, "E", 8))
        val c = map(Triple("@x:psst.pro", "X", 1), Triple(JAN, null, 2))
        assertThat(a.merged(b)).isEqualTo(b.merged(a))
        assertThat(a.merged(b).merged(c)).isEqualTo(a.merged(b.merged(c)))
        assertThat(a.merged(a)).isEqualTo(a)
        assertThat(a.merged(b).nickname(JAN)).isEqualTo("B")
    }

    @Test
    fun restoreWinsOverAnOlderName() {
        val phone = map(Triple(JAN, null, 50))
        val tablet = map(Triple(JAN, "Janko", 40))
        assertThat(phone.merged(tablet).nickname(JAN)).isNull()
        assertThat(tablet.merged(phone).nickname(JAN)).isNull()
    }

    @Test
    fun localEditBeatsWhatIsKnownEvenWithASkewedClock() {
        var m = map(Triple(JAN, "Janko", 1_000))
        m = m.set("Jano", JAN, now = 10)
        assertThat(m.entries[JAN]?.timestamp).isEqualTo(1_001)
        assertThat(m.nickname(JAN)).isEqualTo("Jano")
        m = m.set("   ", JAN, now = 10)
        assertThat(m.nickname(JAN)).isNull()
        assertThat(m.entries[JAN]).isNotNull()
    }

    @Test
    fun hasNews() {
        val remote = map(Triple(JAN, "Janko", 10))
        assertThat(remote.hasNews(remote)).isFalse()
        assertThat(map(Triple(JAN, "Janko", 10), Triple(EVA, "E", 1)).hasNews(remote)).isTrue()
        assertThat(map(Triple(JAN, "Old", 5)).hasNews(remote)).isFalse()
    }

    @Test
    fun validation() {
        assertThat(PsstNicknameValidation.normalized("  Jan \n  Novák ")).isEqualTo("Jan Novák")
        assertThat(PsstNicknameValidation.normalized("\u0007")).isNull()
        assertThat(PsstNicknameValidation.normalized("a".repeat(100))?.length).isEqualTo(PsstNicknameValidation.MAX_LENGTH)
        assertThat(PsstNicknameValidation.isTooLong("a".repeat(65))).isTrue()
        assertThat(PsstNicknameValidation.isTooLong("a".repeat(64))).isFalse()
    }
}

class ContactsResolutionTest {
    private val names = map(Triple(JAN, "Janko", 1), Triple(EVA, null, 2))

    @Test
    fun personNamePrecedence() {
        assertThat(PsstNameResolver.personName(JAN, "Ján Novák", names)).isEqualTo("Janko")
        assertThat(PsstNameResolver.personName(EVA, "Eva", names)).isEqualTo("Eva")
        assertThat(PsstNameResolver.personName("@x:psst.pro", "", names)).isEqualTo("@x:psst.pro")
    }

    @Test
    fun dmNamePrecedence() {
        assertThat(PsstNameResolver.roomName(true, null, listOf(JAN), "Ján Novák", names)).isEqualTo("Janko")
        assertThat(PsstNameResolver.roomName(true, "", listOf(JAN), "Ján Novák", names)).isEqualTo("Janko")
        assertThat(PsstNameResolver.roomName(true, "Projekt", listOf(JAN), "Projekt", names)).isEqualTo("Projekt")
        assertThat(PsstNameResolver.roomName(false, null, listOf(JAN), "Ján Novák", names)).isEqualTo("Ján Novák")
        assertThat(PsstNameResolver.roomName(true, null, listOf(JAN, EVA), "Ján a Eva", names)).isEqualTo("Ján a Eva")
        assertThat(PsstNameResolver.roomName(true, null, listOf(EVA), "Eva", names)).isEqualTo("Eva")
    }

    @Test
    fun matchingIsCaseAndDiacriticsInsensitive() {
        assertThat(PsstNameResolver.matches("Janko", "jank")).isTrue()
        assertThat(PsstNameResolver.matches("Jánko", "JANK")).isTrue()
        assertThat(PsstNameResolver.matches("Janko", "JÁNK")).isTrue()
        assertThat(PsstNameResolver.matches("Janko", " ")).isFalse()
    }

    @Test
    fun storeHooks() {
        val store = PsstNicknameStore(PsstNicknameLocalCopy(names, roomId = "!private:psst.pro"))
        assertThat(store.displayName(JAN, "Ján Novák")).isEqualTo("Janko")
        assertThat(store.originalName(JAN)).isEqualTo("Ján Novák")
        assertThat(store.displayName(EVA, "Eva")).isEqualTo("Eva")
        assertThat(store.displayName("@x:psst.pro", null)).isNull()
        assertThat(store.isPrivateStoreRoom("!private:psst.pro")).isTrue()
        assertThat(store.isPrivateStoreRoom("!dm:psst.pro")).isFalse()
    }

    @Test
    fun storePersists() {
        var saved: PsstNicknameLocalCopy? = null
        val store = PsstNicknameStore(persist = { saved = it })
        store.setLocal("Janko", JAN, now = 5)
        assertThat(saved?.needsPublish).isTrue()
        val again = PsstNicknameStore(PsstNicknameLocalCopy.decode(saved!!.encoded())!!)
        assertThat(again.nickname(JAN)).isEqualTo("Janko")
    }
}

/** One account on a fake homeserver: account data + rooms. Shared by the "devices". */
private class FakeServer {
    var accountData: String? = null
    val rooms = mutableMapOf<String, MutableList<String>>()
    val encrypted = mutableSetOf<String>()
    val createdRooms = mutableListOf<Pair<String, String>>()
    var nextRoom = 1
    val plaintextSeen = mutableListOf<String>()
}

private class FakeDevice(val server: FakeServer) : PsstPrivateStoreBackend {
    override val ownUserId = "@me:psst.pro"
    val knownRooms = mutableSetOf<String>()
    var canDecrypt = true
    var offline = false
    val observers = mutableMapOf<String, (String) -> Unit>()
    var afterCreate: (() -> Unit)? = null

    override suspend fun fetchPointer(): PsstPointerFetch =
        if (offline) PsstPointerFetch.Failed else server.accountData?.let { PsstPointerFetch.Content(it) } ?: PsstPointerFetch.NotSet

    override suspend fun localPointer() = server.accountData
    override suspend fun writePointer(contentJson: String): Boolean {
        if (offline) return false
        server.accountData = contentJson
        server.plaintextSeen += contentJson
        return true
    }

    override suspend fun createPrivateRoom(name: String, topic: String): String? {
        if (offline) return null
        val id = "!private${server.nextRoom++}:psst.pro"
        server.rooms[id] = mutableListOf()
        server.encrypted += id
        server.createdRooms += name to topic
        server.plaintextSeen += listOf(name, topic)
        knownRooms += id
        afterCreate?.invoke()
        return id
    }

    override suspend fun state(roomId: String): PsstPrivateRoomState = when {
        roomId !in knownRooms -> PsstPrivateRoomState.UNKNOWN
        roomId in server.encrypted -> PsstPrivateRoomState.USABLE
        else -> PsstPrivateRoomState.UNUSABLE
    }

    override suspend fun loadSnapshots(roomId: String): PsstSnapshotLoad {
        val contents = server.rooms[roomId]
        if (offline || contents == null) return PsstSnapshotLoad.Failed
        if (!canDecrypt && contents.isNotEmpty()) return PsstSnapshotLoad.Undecryptable
        return PsstSnapshotLoad.Loaded(contents.toList())
    }

    override suspend fun send(roomId: String, contentJson: String): Boolean {
        if (offline || roomId !in server.encrypted) return false
        server.rooms.getOrPut(roomId) { mutableListOf() } += contentJson
        return true
    }

    override fun observe(roomId: String, onSnapshot: (String) -> Unit): AutoCloseable {
        observers[roomId] = onSnapshot
        return AutoCloseable { }
    }
}

private fun makeDevice(server: FakeServer): Pair<PsstNicknameSync, FakeDevice> {
    var now = 1_000L
    val sync = PsstNicknameSync(PsstNicknameStore(), TEXTS, clock = { ++now })
    val device = FakeDevice(server)
    sync.attach(device)
    return sync to device
}

class ContactsSyncTest {
    @Test
    fun firstEditCreatesAnEncryptedRoomAndPublishes() = runTest {
        val server = FakeServer()
        val (sync, _) = makeDevice(server)
        sync.refresh()
        assertThat(server.rooms).isEmpty()
        sync.setNickname("Janko", JAN)
        assertThat(server.createdRooms).hasSize(1)
        assertThat(server.createdRooms[0].first).isEqualTo("psst: súkromné nastavenia")
        val roomId = PsstPrivateStoreRecord.decode(server.accountData)?.roomId
        assertThat(roomId).isEqualTo(sync.roomId)
        assertThat(server.encrypted).contains(roomId)
        assertThat(PsstNicknameCodec.decode(server.rooms[roomId]!!.last())?.nickname(JAN)).isEqualTo("Janko")
        assertThat(sync.status.value).isEqualTo(PsstNicknameSyncStatus.SYNCED)
        assertThat(sync.store.localCopy.needsPublish).isFalse()
        assertThat(sync.store.isPrivateStoreRoom(roomId!!)).isTrue()
    }

    @Test
    fun secondDeviceReadsAndConcurrentEditsMerge() = runTest {
        val server = FakeServer()
        val (phone, phoneDevice) = makeDevice(server)
        phone.setNickname("Janko", JAN)
        val roomId = phone.roomId!!
        val (tablet, tabletDevice) = makeDevice(server)
        tabletDevice.knownRooms += roomId
        tablet.refresh()
        assertThat(tablet.store.nickname(JAN)).isEqualTo("Janko")
        phone.setNickname("Jano", JAN)
        val phoneSnapshot = server.rooms[roomId]!!.last()
        tabletDevice.offline = true
        tablet.setNickname("Evka", EVA)
        assertThat(tablet.status.value).isEqualTo(PsstNicknameSyncStatus.PENDING)
        tabletDevice.offline = false
        tablet.receive(phoneSnapshot)
        tablet.refresh()
        val latest = PsstNicknameCodec.decode(server.rooms[roomId]!!.last())!!
        assertThat(latest.names).isEqualTo(mapOf(JAN to "Jano", EVA to "Evka"))
        phone.receive(server.rooms[roomId]!!.last())
        phone.refresh()
        assertThat(phone.store.map.names).isEqualTo(tablet.store.map.names)
        val count = server.rooms[roomId]!!.size
        phone.receive(server.rooms[roomId]!!.last())
        phone.refresh()
        assertThat(server.rooms[roomId]!!.size).isEqualTo(count) // converged: no ping-pong
        assertThat(phoneDevice.observers).containsKey(roomId)
    }

    @Test
    fun restoreOnOneDeviceRemovesEverywhere() = runTest {
        val server = FakeServer()
        val (phone, _) = makeDevice(server)
        phone.setNickname("Janko", JAN)
        val (tablet, tabletDevice) = makeDevice(server)
        tabletDevice.knownRooms += phone.roomId!!
        tablet.refresh()
        tablet.setNickname(null, JAN)
        phone.refresh()
        assertThat(phone.store.nickname(JAN)).isNull()
    }

    @Test
    fun freshDeviceWithoutKeysKeepsItsCopyAndRetries() = runTest {
        val server = FakeServer()
        val (phone, _) = makeDevice(server)
        phone.setNickname("Janko", JAN)
        val roomId = phone.roomId!!
        val (fresh, freshDevice) = makeDevice(server)
        fresh.setNickname("Evka", EVA)
        assertThat(server.createdRooms).hasSize(1)
        assertThat(fresh.status.value).isEqualTo(PsstNicknameSyncStatus.PENDING)
        assertThat(fresh.store.isPrivateStoreRoom(roomId)).isTrue()
        freshDevice.knownRooms += roomId
        freshDevice.canDecrypt = false
        fresh.refresh()
        assertThat(fresh.status.value).isEqualTo(PsstNicknameSyncStatus.WAITING_FOR_KEYS)
        assertThat(fresh.store.nickname(EVA)).isEqualTo("Evka")
        assertThat(PsstNicknameCodec.decode(server.rooms[roomId]!!.last())!!.names).isEqualTo(mapOf(EVA to "Evka"))
        phone.refresh()
        assertThat(phone.store.map.names).isEqualTo(mapOf(JAN to "Janko", EVA to "Evka"))
        freshDevice.canDecrypt = true
        fresh.refresh()
        assertThat(fresh.store.map.names).isEqualTo(mapOf(JAN to "Janko", EVA to "Evka"))
        assertThat(fresh.status.value).isEqualTo(PsstNicknameSyncStatus.SYNCED)
    }

    @Test
    fun offlineFirstEditDoesNotCreateADuplicateRoom() = runTest {
        val server = FakeServer()
        val (sync, device) = makeDevice(server)
        device.offline = true
        sync.setNickname("Janko", JAN)
        assertThat(server.createdRooms).isEmpty()
        assertThat(sync.status.value).isEqualTo(PsstNicknameSyncStatus.PENDING)
        device.offline = false
        sync.refresh()
        assertThat(server.createdRooms).isEmpty()
        sync.setNickname("Janko", EVA)
        assertThat(PsstNicknameCodec.decode(server.rooms[sync.roomId!!]!!.last())?.names?.size).isEqualTo(2)
    }

    @Test
    fun twoDevicesCreatingAtOnceConvergeOnTheOldestRoom() = runTest {
        val server = FakeServer()
        val (phone, phoneDevice) = makeDevice(server)
        val (tablet, tabletDevice) = makeDevice(server)
        phoneDevice.afterCreate = {
            phoneDevice.afterCreate = null
            val tabletRoom = "!private99:psst.pro"
            server.rooms[tabletRoom] = mutableListOf(PsstNicknameCodec.messageContentJson(map(Triple(EVA, "Evka", 1)), BODY))
            server.encrypted += tabletRoom
            server.accountData = PsstPrivateStoreRecord(tabletRoom, 1).encoded()
            phoneDevice.knownRooms += tabletRoom
            tabletDevice.knownRooms += tabletRoom
        }
        phone.setNickname("Janko", JAN)
        assertThat(phone.roomId).isEqualTo("!private99:psst.pro")
        assertThat(PsstPrivateStoreRecord.decode(server.accountData)?.roomId).isEqualTo("!private99:psst.pro")
        tablet.refresh()
        assertThat(tablet.store.map.names).isEqualTo(mapOf(JAN to "Janko", EVA to "Evka"))
    }

    @Test
    fun neverWritesToAnUnencryptedRoom() = runTest {
        val server = FakeServer()
        server.rooms["!plain:psst.pro"] = mutableListOf()
        server.accountData = PsstPrivateStoreRecord("!plain:psst.pro", 1).encoded()
        val (sync, device) = makeDevice(server)
        device.knownRooms += "!plain:psst.pro"
        sync.setNickname("Janko", JAN)
        assertThat(server.rooms["!plain:psst.pro"]).isEmpty()
        assertThat(sync.roomId).isNotEqualTo("!plain:psst.pro")
        assertThat(server.encrypted).contains(sync.roomId)
    }

    @Test
    fun redeliveredOldSnapshotsDoNotRepublish() = runTest {
        val server = FakeServer()
        val (sync, _) = makeDevice(server)
        sync.setNickname("Janko", JAN)
        sync.setNickname("Evka", EVA)
        val roomId = sync.roomId!!
        val count = server.rooms[roomId]!!.size
        repeat(3) { for (snapshot in server.rooms[roomId]!!.toList()) sync.receive(snapshot) }
        sync.refresh()
        assertThat(server.rooms[roomId]!!.size).isEqualTo(count)
        assertThat(sync.store.map.names).isEqualTo(mapOf(JAN to "Janko", EVA to "Evka"))
    }

    @Test
    fun ignoresSnapshotsFromOtherSenders() = runTest {
        val server = FakeServer()
        val (sync, _) = makeDevice(server)
        sync.setNickname("Janko", JAN)
        val content = PsstNicknameCodec.messageContentJson(map(Triple(JAN, "Evil", 9_999_999)), BODY)
        sync.receive("""{"type":"m.room.message","sender":"@mallory:psst.pro","content":$content}""")
        assertThat(sync.store.nickname(JAN)).isEqualTo("Janko")
    }

    @Test
    fun onlyTheRoomIdIsOutsideTheEncryptedPayload() = runTest {
        val server = FakeServer()
        val (sync, _) = makeDevice(server)
        sync.setNickname("Janko Hraško", JAN)
        sync.setNickname("Evka", EVA)
        val pointer = PsstJson.obj(server.accountData)!!
        assertThat(pointer.keys).containsExactly("version", "room_id", "created_ts")
        for (plaintext in server.plaintextSeen) {
            for (secret in listOf("Janko", "Hraško", "Evka", JAN, EVA)) assertThat(plaintext).doesNotContain(secret)
        }
        val body = PsstJson.obj(server.rooms[sync.roomId!!]!!.last())!!["body"].asString()!!
        assertThat(body).isEqualTo(BODY)
        assertThat(server.rooms.keys.all { it in server.encrypted }).isTrue()
    }
}
