/*
 * PSST (LORA-CORE): card / channel events (SPEC §3, §5) — exact content JSON, parsing of full timeline events,
 * acceptance rules, the per-account store.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoomEventsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val key = "0123456789abcdef".repeat(4)

    @Test
    fun `card content is the spec JSON`() {
        val json = PsstLoRaEvents.cardContent(MeshCoreCard(key.uppercase(), "SK Geo Blue", "@geo:psst.pro"))
        assertThat(json).isEqualTo(
            """{"msgtype":"m.notice","body":"📡 psst LoRa (psstCore)","eu.macet.psst.meshcore_card":""" +
                """{"v":1,"pubkey":"$key","name":"SK Geo Blue","user_id":"@geo:psst.pro"}}"""
        )
    }

    @Test
    fun `channel content is the spec JSON`() {
        val secret = "00112233445566778899aabbccddeeff"
        assertThat(PsstLoRaEvents.channelContent(MeshCoreChannel("Rodina", secret))).isEqualTo(
            """{"msgtype":"m.notice","body":"📡 psst LoRa kanál / channel: Rodina","eu.macet.psst.meshcore_channel":""" +
                """{"v":1,"name":"Rodina","secret":"$secret"}}"""
        )
    }

    @Test
    fun `cards are parsed from full timeline events and from content`() {
        val content = PsstLoRaEvents.cardContent(MeshCoreCard(key, "Jana", "@jana:psst.pro"))
        val event = """{"type":"m.room.message","sender":"@jana:psst.pro","origin_server_ts":1234,"content":$content}"""
        assertThat(PsstLoRaEvents.mayContainLoRaKey(event)).isTrue()
        assertThat(PsstLoRaEvents.parseCard(event)).isEqualTo(MeshCoreCard(key, "Jana", "@jana:psst.pro"))
        assertThat(PsstLoRaEvents.parseCard(content)).isEqualTo(MeshCoreCard(key, "Jana", "@jana:psst.pro"))
        assertThat(PsstLoRaEvents.eventInfo(event)).isEqualTo(RoomEventInfo("@jana:psst.pro", 1234))
    }

    @Test
    fun `invalid cards are ignored`() {
        fun card(inner: String) = """{"content":{"msgtype":"m.notice","body":"x","eu.macet.psst.meshcore_card":$inner}}"""
        assertThat(PsstLoRaEvents.parseCard(card("""{"v":2,"pubkey":"$key","name":"a","user_id":"@a:b"}"""))).isNull()
        assertThat(PsstLoRaEvents.parseCard(card("""{"v":1,"pubkey":"${key.dropLast(2)}","name":"a","user_id":"@a:b"}"""))).isNull()
        assertThat(PsstLoRaEvents.parseCard(card("""{"v":1,"pubkey":"${key.dropLast(1)}g","name":"a","user_id":"@a:b"}"""))).isNull()
        assertThat(PsstLoRaEvents.parseCard(card("""{"v":1,"pubkey":"$key","name":"a"}"""))).isNull()
        assertThat(PsstLoRaEvents.parseCard("""{"content":{"msgtype":"m.text","body":"psstlab1:abc"}}""")).isNull()
        assertThat(PsstLoRaEvents.parseCard("not json")).isNull()
    }

    @Test
    fun `card acceptance rules`() {
        val card = MeshCoreCard(key, "Jana", "@jana:psst.pro")
        assertThat(LoRaEventRules.acceptCard(card, "@jana:psst.pro", "@me:psst.pro", true, 10, null)).isTrue()
        // only in encrypted rooms
        assertThat(LoRaEventRules.acceptCard(card, "@jana:psst.pro", "@me:psst.pro", false, 10, null)).isFalse()
        // only the user's own card
        assertThat(LoRaEventRules.acceptCard(card, "@mallory:psst.pro", "@me:psst.pro", true, 10, null)).isFalse()
        // never my own
        assertThat(LoRaEventRules.acceptCard(MeshCoreCard(key, "Me", "@me:psst.pro"), "@me:psst.pro", "@me:psst.pro", true, 10, null)).isFalse()
        // newest by origin_server_ts wins
        assertThat(LoRaEventRules.acceptCard(card, "@jana:psst.pro", "@me:psst.pro", true, 10, 20)).isFalse()
        assertThat(LoRaEventRules.acceptCard(card, "@jana:psst.pro", "@me:psst.pro", true, 30, 20)).isTrue()
    }

    @Test
    fun `channel parse and acceptance`() {
        val secret = "00112233445566778899aabbccddeeff"
        val event = """{"sender":"@jana:psst.pro","origin_server_ts":5,"content":${PsstLoRaEvents.channelContent(MeshCoreChannel("Rodina", secret))}}"""
        val ch = PsstLoRaEvents.parseChannel(event)!!
        assertThat(ch).isEqualTo(MeshCoreChannel("Rodina", secret))
        assertThat(LoRaEventRules.acceptChannel(ch, "@jana:psst.pro", "@me:psst.pro", true)).isTrue()
        assertThat(LoRaEventRules.acceptChannel(ch, "@me:psst.pro", "@me:psst.pro", true)).isFalse()
        assertThat(LoRaEventRules.acceptChannel(ch, "@jana:psst.pro", "@me:psst.pro", false)).isFalse()
        val bad = """{"content":{"eu.macet.psst.meshcore_channel":{"v":1,"name":"x","secret":"0011"}}}"""
        assertThat(PsstLoRaEvents.parseChannel(bad)).isNull()
    }

    @Test
    fun `account store round trip and routing helpers`() {
        val store = LoRaAccountStore(tmp.root.resolve("a/acc.json"))
        store.update {
            it.copy(contacts = mapOf("@jana:psst.pro" to PsstLoRaContact("@jana:psst.pro", key, "Jana", "!dm:psst.pro", 1)))
                .withMessage(StoredLoRaMessage("1", "!dm:psst.pro", null, true, null, null, "x", 5, LoRaMessageStatus.Sending))
        }
        val reloaded = LoRaAccountStore(tmp.root.resolve("a/acc.json")).load()
        assertThat(reloaded.contactByPrefix(Hex.decode(key.take(12)))?.userId).isEqualTo("@jana:psst.pro")
        assertThat(reloaded.contactByName("Jana")?.userId).isEqualTo("@jana:psst.pro")
        assertThat(reloaded.hasLink("!dm:psst.pro")).isTrue()
        assertThat(reloaded.hasLink("!other:psst.pro")).isFalse()
        assertThat(reloaded.messages.single().status).isEqualTo(LoRaMessageStatus.Sending)
        store.delete()
        assertThat(tmp.root.resolve("a/acc.json").exists()).isFalse()
    }
}
