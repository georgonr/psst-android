/*
 * PSST (R-2701-UX, A0): the walkie-talkie marker, the createRoom bodies (exact JSON of the shared spec, keys sorted) and
 * the list filter / sort / reuse rules.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstptt

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.psstl2a.PsstJson
import kotlinx.serialization.json.JsonObject
import org.junit.Test

class PsstWalkieTest {
    /** The spec's example, as written there (unsorted), in the compact sorted form all platforms send. */
    private fun specJson(json: String): String = PsstJson.string(PsstJson.obj(json) as JsonObject)

    @Test
    fun `marker matches the spec`() {
        assertThat(PsstWalkieMarker.of(PsstWalkieKind.DIRECT).json).isEqualTo("""{"kind":"direct","version":1}""")
        assertThat(PsstWalkieMarker.of(PsstWalkieKind.GROUP).json).isEqualTo("""{"kind":"group","version":1}""")
        assertThat(PsstWalkieMarker.of(PsstWalkieKind.COMMUNITY).json).isEqualTo("""{"kind":"community","version":1}""")
        assertThat(PsstWalkieMarker.fromJson("""{"kind":"community","version":1}""")).isEqualTo(PsstWalkieMarker.of(PsstWalkieKind.COMMUNITY))
        assertThat(PsstWalkieMarker.fromJson("""{"version":1,"kind":"direct"}""")!!.kind).isEqualTo(PsstWalkieKind.DIRECT)
        // A newer kind still marks a walkie room.
        assertThat(PsstWalkieMarker.fromJson("""{"kind":"radio","version":2}""")).isEqualTo(PsstWalkieMarker(null, 2))
        assertThat(PsstWalkieMarker.fromJson("{}")).isNull()
        assertThat(PsstWalkieMarker.fromJson("""{"kind":"group"}""")).isNull()
        assertThat(PsstWalkieMarker.fromJson("junk")).isNull()
        assertThat(PsstWalkieMarker.fromJson(null)).isNull()
    }

    @Test
    fun `direct createRoom body matches the spec`() {
        val spec = specJson(
            """{"preset":"trusted_private_chat","is_direct":true,"invite":["@b:psst.pro"],"visibility":"private",
               "initial_state":[{"type":"m.room.encryption","state_key":"","content":{"algorithm":"m.megolm.v1.aes-sha2"}},
                                {"type":"eu.macet.psst.walkie","state_key":"","content":{"kind":"direct","version":1}}]}"""
        )
        assertThat(PsstJson.string(PsstWalkieSpecs.directBody("@b:psst.pro"))).isEqualTo(spec)
        assertThat(PsstJson.string(PsstWalkieSpecs.directBody("@b:psst.pro"))).isEqualTo(
            """{"initial_state":[{"content":{"algorithm":"m.megolm.v1.aes-sha2"},"state_key":"","type":"m.room.encryption"},""" +
                """{"content":{"kind":"direct","version":1},"state_key":"","type":"eu.macet.psst.walkie"}],""" +
                """"invite":["@b:psst.pro"],"is_direct":true,"preset":"trusted_private_chat","visibility":"private"}"""
        )
    }

    @Test
    fun `group createRoom body matches the spec`() {
        val spec = specJson(
            """{"preset":"private_chat","name":"Vysielačka","invite":["@b:psst.pro","@c:psst.pro"],"visibility":"private",
               "initial_state":[{"type":"m.room.encryption","state_key":"","content":{"algorithm":"m.megolm.v1.aes-sha2"}},
                                {"type":"eu.macet.psst.walkie","state_key":"","content":{"kind":"group","version":1}}]}"""
        )
        assertThat(PsstJson.string(PsstWalkieSpecs.groupBody("Vysielačka", listOf("@b:psst.pro", "@c:psst.pro")))).isEqualTo(spec)
    }

    @Test
    fun `community createRoom body, space parent and child match the spec`() {
        val spec = specJson(
            """{"name":"Hasiči","visibility":"private","initial_state":[
                {"type":"m.room.encryption","state_key":"","content":{"algorithm":"m.megolm.v1.aes-sha2"}},
                {"type":"eu.macet.psst.walkie","state_key":"","content":{"kind":"community","version":1}},
                {"type":"m.room.join_rules","state_key":"","content":{"allow":[{"room_id":"!space:psst.pro","type":"m.room_membership"}],"join_rule":"restricted"}},
                {"type":"m.space.parent","state_key":"!space:psst.pro","content":{"canonical":true,"via":["psst.pro"]}}]}"""
        )
        assertThat(PsstJson.string(PsstWalkieSpecs.communityBody("Hasiči", "!space:psst.pro"))).isEqualTo(spec)
        assertThat(PsstJson.string(PsstWalkieSpecs.spaceChildContent())).isEqualTo("""{"via":["psst.pro"]}""")
        assertThat(PsstJson.string(PsstWalkieSpecs.spaceParentContent())).isEqualTo("""{"canonical":true,"via":["psst.pro"]}""")
    }

    private fun room(
        id: String,
        ptt: PsstPttState? = PsstPttState.on("!ptt$id"),
        marker: Boolean = false,
        invite: Boolean = false,
        pttRoom: Boolean = false,
        activity: Long = 0,
        me: Boolean = false,
        connected: Int = 0,
    ) = PsstWalkieListRoom(id, pttRoom, invite, marker, ptt, activity, me, connected)

    @Test
    fun `the list shows rooms with the walkie-talkie on, marked invites and unfinished marked rooms`() {
        assertThat(PsstWalkieList.isListed(room("!on"))).isTrue()
        assertThat(PsstWalkieList.isListed(room("!off", ptt = PsstPttState.Off))).isFalse()
        assertThat(PsstWalkieList.isListed(room("!none", ptt = null))).isFalse()
        // Turned off on a walkie room: no longer listed.
        assertThat(PsstWalkieList.isListed(room("!markedOff", ptt = PsstPttState.Off, marker = true))).isFalse()
        // Created, but step 2 failed: listed so it can be finished.
        assertThat(PsstWalkieList.isListed(room("!unfinished", ptt = null, marker = true))).isTrue()
        assertThat(PsstWalkieList.isListed(room("!inv", ptt = null, marker = true, invite = true))).isTrue()
        assertThat(PsstWalkieList.isListed(room("!invPlain", ptt = null, invite = true))).isFalse()
        // Never the hidden PTT rooms.
        assertThat(PsstWalkieList.isListed(room("!ptt", pttRoom = true))).isFalse()
        assertThat(PsstWalkieList.needsSetup(true, null)).isTrue()
        assertThat(PsstWalkieList.needsSetup(true, PsstPttState.Off)).isFalse()
        assertThat(PsstWalkieList.needsSetup(false, null)).isFalse()
    }

    @Test
    fun `the list sorts connected here, then anyone connected, then by last activity`() {
        val rooms = listOf(
            room("!old", activity = 1),
            room("!new", activity = 9),
            room("!busy", activity = 2, connected = 2),
            room("!mine", activity = 0, me = true, connected = 1),
            room("!off", ptt = PsstPttState.Off, activity = 99),
            room("!busier", activity = 3, connected = 1),
        )
        assertThat(PsstWalkieList.build(rooms).map { it.roomId }).containsExactly("!mine", "!busier", "!busy", "!new", "!old").inOrder()
    }

    @Test
    fun `an existing 1-1 walkie room is reused`() {
        val candidates = listOf(
            PsstWalkieDirectCandidate("!group", PsstWalkieKind.GROUP, setOf("@b:x")),
            PsstWalkieDirectCandidate("!three", PsstWalkieKind.DIRECT, setOf("@b:x", "@c:x")),
            PsstWalkieDirectCandidate("!plainDm", null, setOf("@b:x")),
            PsstWalkieDirectCandidate("!direct", PsstWalkieKind.DIRECT, setOf("@b:x")),
        )
        assertThat(PsstWalkieList.reusableDirect(candidates, "@b:x")).isEqualTo("!direct")
        assertThat(PsstWalkieList.reusableDirect(candidates, "@c:x")).isNull()
    }

    @Test
    fun `the row status prefers the speaker, then the connected people`() {
        assertThat(PsstWalkieStatus.of(false, listOf("Ana"), "Ana")).isEqualTo(PsstWalkieStatus.Unknown)
        assertThat(PsstWalkieStatus.of(true, listOf("Ana", "Ben"), "Ben")).isEqualTo(PsstWalkieStatus.Speaking("Ben"))
        assertThat(PsstWalkieStatus.of(true, listOf("Ana", "Ben"), null)).isEqualTo(PsstWalkieStatus.Connected(listOf("Ana", "Ben")))
        assertThat(PsstWalkieStatus.of(true, emptyList(), null)).isEqualTo(PsstWalkieStatus.Nobody)
    }
}
