/*
 * PSST (R-2701, F): walkie-talkie codecs against the exact JSON of the shared spec R-2701 F.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstptt

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.psstl2a.PsstJson
import org.junit.Test

class PsstPttTest {
    @Test
    fun `parent state matches the spec`() {
        assertThat(PsstPttState.on("!ptt:psst.pro").json).isEqualTo("""{"enabled":true,"room_id":"!ptt:psst.pro","version":1}""")
        assertThat(PsstPttState.Off.json).isEqualTo("""{"enabled":false,"version":1}""")
        // "off" never carries the room ID, even when one is known
        assertThat(PsstPttState(enabled = false, roomID = "!ptt:psst.pro").json).isEqualTo("""{"enabled":false,"version":1}""")
        assertThat(PsstPttState.fromJson("""{"enabled":true,"room_id":"!ptt:psst.pro","version":1}""")).isEqualTo(PsstPttState.on("!ptt:psst.pro"))
        assertThat(PsstPttState.fromJson("""{"enabled":true,"room_id":"!ptt:psst.pro","version":1}""")!!.isUsable).isTrue()
        assertThat(PsstPttState.fromJson("""{"enabled":false,"version":1}""")).isEqualTo(PsstPttState.Off)
        assertThat(PsstPttState.fromJson("""{"enabled":true,"version":1}""")!!.isUsable).isFalse()
        assertThat(PsstPttState.fromJson("{}")).isNull()
        assertThat(PsstPttState.fromJson("junk")).isNull()
        assertThat(PsstPttState.fromJson("""{"enabled":true,"room_id":"#alias:x","version":2,"new":1}""")).isEqualTo(PsstPttState(true, null, 2))
    }

    @Test
    fun `PTT room state and floor events match the spec`() {
        assertThat(PsstPttRoomState("!g:psst.pro").json).isEqualTo("""{"parent":"!g:psst.pro","version":1}""")
        assertThat(PsstPttRoomState.fromJson("""{"parent":"!g:psst.pro","version":1}""")).isEqualTo(PsstPttRoomState("!g:psst.pro"))
        assertThat(PsstPttRoomState.fromJson("{}")).isNull()
        assertThat(PsstPttFloorEvent.take(7).json).isEqualTo("""{"action":"take","seq":7,"version":1}""")
        assertThat(PsstPttFloorEvent.release(7).json).isEqualTo("""{"action":"release","seq":7,"version":1}""")
        assertThat(PsstPttFloorEvent.fromJson("""{"action":"take","seq":7,"version":1}""")).isEqualTo(PsstPttFloorEvent.take(7))
        assertThat(PsstPttFloorEvent.fromJson("""{"version":1,"seq":7,"action":"release"}""")).isEqualTo(PsstPttFloorEvent.release(7))
        assertThat(PsstPttFloorEvent.fromJson("""{"action":"talk","seq":7,"version":1}""")).isNull()
        assertThat(PsstPttFloorEvent.fromJson("""{"action":"take","version":1}""")).isNull()
        assertThat(PsstPttFloorEvent.fromJson("junk")).isNull()
    }

    @Test
    fun `PTT room createRoom body is the spec's, keys sorted`() {
        val spec = """
            {"creation_content":{"type":"eu.macet.psst.ptt"},"name":"Vysielačka","preset":"private_chat","visibility":"private",
             "initial_state":[
              {"type":"m.room.join_rules","state_key":"","content":{"allow":[{"room_id":"<parent>","type":"m.room_membership"}],"join_rule":"restricted"}},
              {"type":"m.room.history_visibility","state_key":"","content":{"history_visibility":"joined"}},
              {"type":"m.room.encryption","state_key":"","content":{"algorithm":"m.megolm.v1.aes-sha2"}},
              {"type":"eu.macet.psst.ptt_room","state_key":"","content":{"parent":"<parent>","version":1}}],
             "power_level_content_override":{"events_default":0,"state_default":50,"invite":50,
               "events":{"org.matrix.msc3401.call.member":0,"m.call.member":0}}}
        """.trimIndent().replace("<parent>", "!g:psst.pro")
        val body = PsstJson.string(PsstPttSpecs.createRoomBody("!g:psst.pro"))
        assertThat(body).isEqualTo(PsstJson.string(PsstJson.obj(spec)!!))
        assertThat(body).isEqualTo(
            """{"creation_content":{"type":"eu.macet.psst.ptt"},"initial_state":[""" +
                """{"content":{"allow":[{"room_id":"!g:psst.pro","type":"m.room_membership"}],"join_rule":"restricted"},"state_key":"","type":"m.room.join_rules"},""" +
                """{"content":{"history_visibility":"joined"},"state_key":"","type":"m.room.history_visibility"},""" +
                """{"content":{"algorithm":"m.megolm.v1.aes-sha2"},"state_key":"","type":"m.room.encryption"},""" +
                """{"content":{"parent":"!g:psst.pro","version":1},"state_key":"","type":"eu.macet.psst.ptt_room"}],""" +
                """"name":"Vysielačka","power_level_content_override":{"events":{"m.call.member":0,"org.matrix.msc3401.call.member":0},""" +
                """"events_default":0,"invite":50,"state_default":50},"preset":"private_chat","visibility":"private"}"""
        )
        // Room version 12 rejects the creator in "users"
        assertThat(body).doesNotContain("\"users\"")
    }

    @Test
    fun `push rule, wake and create type`() {
        assertThat(PsstPttSpecs.PUSH_RULE_JSON).isEqualTo("""{"actions":[]}""")
        assertThat(PsstPttSpecs.pushRulePath("!ptt:psst.pro")).isEqualTo("/_matrix/client/v3/pushrules/global/room/%21ptt%3Apsst.pro")
        assertThat(PsstPttSpecs.wakeBody("!ptt:psst.pro")).isEqualTo("""{"room_id":"!ptt:psst.pro"}""")
        assertThat(PsstPttSpecs.WAKE_PATH).isEqualTo("/_psst/ptt/wake")
        assertThat(PsstPttSpecs.isPttRoomCreate("""{"room_version":"12","type":"eu.macet.psst.ptt"}""")).isTrue()
        assertThat(PsstPttSpecs.isPttRoomCreate("""{"room_version":"12","type":"m.space"}""")).isFalse()
        assertThat(PsstPttSpecs.isPttRoomCreate("""{"room_version":"12"}""")).isFalse()
        assertThat(PsstPttSpecs.isPttRoomCreate(null)).isFalse()
    }

    @Test
    fun `hidden room candidates`() {
        assertThat(PsstPttRoomRules.looksLikePttRoom("Vysielačka", isDm = false, isSpace = false, isRestricted = true)).isTrue()
        assertThat(PsstPttRoomRules.looksLikePttRoom("Vysielačka", isDm = true, isSpace = false, isRestricted = true)).isFalse()
        assertThat(PsstPttRoomRules.looksLikePttRoom("Vysielačka", isDm = false, isSpace = false, isRestricted = false)).isFalse()
        assertThat(PsstPttRoomRules.looksLikePttRoom("Vysielačka", isDm = false, isSpace = true, isRestricted = true)).isFalse()
        assertThat(PsstPttRoomRules.looksLikePttRoom("Rodina", isDm = false, isSpace = false, isRestricted = true)).isFalse()
    }

    @Test
    fun `widget URL - fragment parameters are overridden and kept`() {
        val url = "https://appassets.androidplatform.net/element-call/index.html#?widgetId=w1&parentUrl=https%3A%2F%2Fx&intent=start_call" +
            "&skipLobby=false&roomId=%21ptt%3Apsst.pro&header=app_bar"
        val adapted = PsstPttWidgetUrl.adapt(url)
        assertThat(adapted).startsWith("https://appassets.androidplatform.net/element-call/index.html#?widgetId=w1&parentUrl=https%3A%2F%2Fx&roomId=%21ptt%3Apsst.pro&")
        assertThat(adapted).contains("&intent=join_existing_voice&skipLobby=true&preload=false&header=none&showControls=false")
        assertThat(adapted).doesNotContain("start_call")
        assertThat(adapted).doesNotContain("skipLobby=false")
        assertThat(adapted).doesNotContain("app_bar")
        assertThat(adapted.split('&').count { it.startsWith("intent=") }).isEqualTo(1)
    }

    @Test
    fun `widget URL - query parameters`() {
        val adapted = PsstPttWidgetUrl.adapt("https://call.example/room?widgetId=w1&intent=start_call")
        assertThat(adapted).startsWith("https://call.example/room?widgetId=w1&intent=join_existing_voice&skipLobby=true")
        assertThat(PsstPttWidgetUrl.adapt("https://call.example/room#/path?widgetId=w1")).startsWith("https://call.example/room#/path?widgetId=w1&intent=join_existing_voice")
    }
}
