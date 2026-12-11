/*
 * PSST (A-PUSH)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.api

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PsstPttPushMarkersTest {
    @Test
    fun `a normal push has no marker`() {
        assertThat(PsstPttPushMarkers.fromMap("\$event", mapOf("event_id" to "\$event", "room_id" to "!r:d", "type" to "m.room.message"))).isNull()
        val body = """{"notification":{"event_id":"${'$'}e","room_id":"!r:d","type":"m.room.message","counts":{"unread":1}}}"""
        assertThat(PsstPttPushMarkers.fromGatewayBody("\$e", body)).isNull()
    }

    @Test
    fun `FCM invite with the marker object as a JSON string`() {
        val marker = PsstPttPushMarkers.fromMap(
            "\$psst_ptt_invite_123",
            mapOf("psst_ptt_invite" to """{"room_id":"!walkie:d","sender":"@alice:d"}"""),
        )
        assertThat(marker).isEqualTo(PsstPttPushMarker(roomId = "!walkie:d", sender = "@alice:d", isInvite = true))
    }

    @Test
    fun `FCM wake marked only by the event id`() {
        assertThat(PsstPttPushMarkers.fromMap("\$psst_ptt_wake_1", emptyMap()))
            .isEqualTo(PsstPttPushMarker(roomId = null, sender = null, isInvite = false))
    }

    @Test
    fun `FCM invite marked by the type, sender from the data`() {
        assertThat(PsstPttPushMarkers.fromMap(null, mapOf("type" to "eu.macet.psst.ptt_invite", "sender" to "@bob:d")))
            .isEqualTo(PsstPttPushMarker(roomId = null, sender = "@bob:d", isInvite = true))
    }

    @Test
    fun `gateway body invite in the default payload (psst server D156)`() {
        val body = """
            {"notification":{"room_id":"!ptt:d","type":"eu.macet.psst.ptt_invite","sender":"@alice:d","prio":"high",
            "devices":[{"app_id":"eu.macet.psst","pushkey":"https://chat.psst.pro/_psst/up/upX","data":{
            "default_payload":{"cs":"secret","psst_ptt_invite":{"room_id":"!walkie:d","sender":"@alice:d"}}}}]}}
        """.trimIndent()
        assertThat(PsstPttPushMarkers.fromGatewayBody(null, body))
            .isEqualTo(PsstPttPushMarker(roomId = "!walkie:d", sender = "@alice:d", isInvite = true))
    }

    @Test
    fun `gateway body wake at the top level, object as a string`() {
        val body = """{"notification":{"event_id":"${'$'}psst_ptt_wake_9","room_id":"!ptt:d"},"psst_ptt":"{\"room_id\":\"!w:d\",\"sender\":\"Eva\"}"}"""
        assertThat(PsstPttPushMarkers.fromGatewayBody("\$psst_ptt_wake_9", body))
            .isEqualTo(PsstPttPushMarker(roomId = "!w:d", sender = "Eva", isInvite = false))
    }

    @Test
    fun `gateway body invite names the walkie room (parent_room_id)`() {
        val body = """
            {"notification":{"room_id":"!ptt:d","type":"eu.macet.psst.ptt_invite","sender":"@alice:d",
            "devices":[{"app_id":"eu.macet.psst","pushkey":"https://chat.psst.pro/_psst/up/upX","data":{
            "url":"https://psst.pro/_matrix/push/v1/notify",
            "default_payload":{"psst_ptt_invite":{"room_id":"!ptt:d","sender":"@alice:d","parent_room_id":"!walkie:d"}}}}]}}
        """.trimIndent()
        assertThat(PsstPttPushMarkers.fromGatewayBody(null, body))
            .isEqualTo(PsstPttPushMarker(roomId = "!ptt:d", sender = "@alice:d", isInvite = true, parentRoomId = "!walkie:d"))
    }

    @Test
    fun `invalid json is no marker`() {
        assertThat(PsstPttPushMarkers.fromGatewayBody(null, "not json")).isNull()
    }
}
