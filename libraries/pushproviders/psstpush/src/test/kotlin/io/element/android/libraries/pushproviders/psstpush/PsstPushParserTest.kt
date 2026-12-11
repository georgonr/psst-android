/*
 * PSST (A-PUSH)
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.pushproviders.api.PsstPttPushMarker
import io.element.android.libraries.pushproviders.api.PushData
import org.junit.Test

class PsstPushParserTest {
    private val parser = PsstPushParser()

    @Test
    fun `a Matrix push-gateway body gives the same PushData as UnifiedPush`() {
        val body = """
            {"notification":{"event_id":"${'$'}Rqnc-F-dvnEYJTyHq_iKxU2bZ1CI92-kuZq3a5lr5Zg","room_id":"!aRoomId:domain",
            "counts":{"unread":3},"prio":"high","devices":[{"app_id":"eu.macet.psst","pushkey":"k","data":{}}]}}
        """.trimIndent()
        assertThat(parser.parse(body, "cs")).isEqualTo(
            PushData(
                eventId = EventId("\$Rqnc-F-dvnEYJTyHq_iKxU2bZ1CI92-kuZq3a5lr5Zg"),
                roomId = RoomId("!aRoomId:domain"),
                unread = 3,
                clientSecret = "cs",
            )
        )
    }

    @Test
    fun `the diagnostic push of the troubleshooter is parsed`() {
        val body = """{"notification":{"event_id":"${'$'}THIS_IS_A_FAKE_EVENT_ID","room_id":"!room:domain","devices":[]}}"""
        assertThat(parser.parse(body, "cs")?.eventId?.value).isEqualTo("\$THIS_IS_A_FAKE_EVENT_ID")
    }

    @Test
    fun `a walkie-talkie invite without event id`() {
        val body = """
            {"notification":{"room_id":"!ptt:domain","type":"eu.macet.psst.ptt_invite","sender":"@alice:domain",
            "devices":[{"data":{"default_payload":{"psst_ptt_invite":{"room_id":"!walkie:domain","sender":"@alice:domain"}}}}]}}
        """.trimIndent()
        val pushData = parser.parse(body, "cs")
        assertThat(pushData?.roomId?.value).isEqualTo("!ptt:domain")
        assertThat(pushData?.eventId?.value).startsWith("\$psst_ptt_invite_")
        assertThat(pushData?.psstPtt).isEqualTo(PsstPttPushMarker("!walkie:domain", "@alice:domain", isInvite = true))
    }

    @Test
    fun `invalid bodies give null`() {
        assertThat(parser.parse("", "cs")).isNull()
        assertThat(parser.parse("{}", "cs")).isNull()
        assertThat(parser.parse("""{"notification":{"room_id":"!r:d"}}""", "cs")).isNull()
    }
}
