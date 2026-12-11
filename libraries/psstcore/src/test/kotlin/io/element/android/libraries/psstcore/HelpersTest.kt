/*
 * PSST (LORA-CORE): preset check, hashtag / public keys, slot choice, battery %, "name: text", routing by key prefix,
 * UTF-8 truncation (SPEC §10).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HelpersTest {
    @Test
    fun `preset check tolerates the float rounding of the firmware`() {
        assertThat(SlovakPreset.matches(RadioParams(869_618, 62_500, 7, 5))).isTrue()
        assertThat(SlovakPreset.matches(RadioParams(869_617, 62_500, 7, 5))).isTrue()
        assertThat(SlovakPreset.matches(RadioParams(869_525, 250_000, 11, 5))).isFalse()
        assertThat(SlovakPreset.matches(RadioParams(869_618, 62_500, 8, 5))).isFalse()
        assertThat(SlovakPreset.matches(RadioParams(869_618, 62_500, 7, 8))).isFalse()
    }

    @Test
    fun `hashtag key is the first 16 bytes of sha256 of the lowercase name with hash`() {
        assertThat(Hex.encode(PsstChannels.hashtagSecret("#test"))).isEqualTo("9cd8fcf22a47333b591d96a2b848b73f")
        assertThat(Hex.encode(PsstChannels.hashtagSecret("Test"))).isEqualTo("9cd8fcf22a47333b591d96a2b848b73f")
        assertThat(PsstChannels.normalizeHashtag(" #Slovensko ")).isEqualTo("#slovensko")
        assertThat(PsstChannels.normalizeHashtag("#")).isNull()
        assertThat(PsstChannels.normalizeHashtag("two words")).isNull()
    }

    @Test
    fun `channel kinds`() {
        assertThat(PsstChannels.kind(ChannelSlot(0, "Public", Hex.decode("8b3387e9c5cdea6ac9e5edbaa115cd72")))).isEqualTo(ChannelKind.Public)
        assertThat(PsstChannels.kind(ChannelSlot(1, "#test", PsstChannels.hashtagSecret("#test")))).isEqualTo(ChannelKind.Hashtag)
        assertThat(PsstChannels.kind(ChannelSlot(2, "#test", ByteArray(16) { 7 }))).isEqualTo(ChannelKind.Private)
        assertThat(PsstChannels.kind(ChannelSlot(3, "Rodina", ByteArray(16) { 7 }))).isEqualTo(ChannelKind.Private)
        assertThat(PsstChannels.kind(ChannelSlot(4, "", ByteArray(16)))).isEqualTo(ChannelKind.Empty)
    }

    @Test
    fun `slot choice reuses the same secret, else the first free slot`() {
        val secret = ByteArray(16) { 9 }
        val slots = listOf(
            ChannelSlot(0, "Public", PsstChannels.publicSecret),
            ChannelSlot(1, "", ByteArray(16)),
            ChannelSlot(2, "Old", secret),
            ChannelSlot(3, "", ByteArray(16)),
        )
        assertThat(PsstChannels.chooseSlot(slots, secret)).isEqualTo(SlotChoice.Existing(2))
        assertThat(PsstChannels.chooseSlot(slots, ByteArray(16) { 1 })).isEqualTo(SlotChoice.Free(1))
        // a slot with a name but a zero secret is not free
        val full = listOf(ChannelSlot(0, "Public", PsstChannels.publicSecret), ChannelSlot(1, "x", ByteArray(16)))
        assertThat(PsstChannels.chooseSlot(full, secret)).isEqualTo(SlotChoice.NoFreeSlot)
    }

    @Test
    fun `private channel name is the room name cut to 31 bytes`() {
        assertThat(PsstChannels.privateChannelName("Rodina")).isEqualTo("Rodina")
        val name = PsstChannels.privateChannelName("Čarovné šťastné ľudia z Ďumbiera a Žiaru")
        assertThat(name.toByteArray().size).isAtMost(31)
        assertThat("Čarovné šťastné ľudia z Ďumbiera a Žiaru").startsWith(name)
    }

    @Test
    fun `battery percent is linear between 3,3 and 4,2 V`() {
        assertThat(Battery.percent(4200)).isEqualTo(100)
        assertThat(Battery.percent(3300)).isEqualTo(0)
        assertThat(Battery.percent(3750)).isEqualTo(50)
        assertThat(Battery.percent(4500)).isEqualTo(100)
        assertThat(Battery.percent(3000)).isEqualTo(0)
        assertThat(Battery.percent(0)).isNull()
    }

    @Test
    fun `channel text name colon text split`() {
        assertThat(ChannelText.split("Jana: ahoj: ako?")).isEqualTo(ChannelText.Parts("Jana", "ahoj: ako?"))
        assertThat(ChannelText.split("bez mena")).isEqualTo(ChannelText.Parts(null, "bez mena"))
        assertThat(ChannelText.split(": x")).isEqualTo(ChannelText.Parts(null, ": x"))
        assertThat(ChannelText.maxTextBytes("Jana")).isEqualTo(160 - 6)
    }

    @Test
    fun `routing by the 6-byte pubkey prefix and by node name`() {
        val keys = mapOf(
            "@jana:psst.pro" to "a0a1a2a3a4a5" + "00".repeat(26),
            "@peter:psst.pro" to "b0b1b2b3b4b5" + "00".repeat(26),
        )
        assertThat(Routing.ownerOfPrefix(Hex.decode("b0b1b2b3b4b5"), keys)).isEqualTo("@peter:psst.pro")
        assertThat(Routing.ownerOfPrefix(Hex.decode("b0b1b2b3b4ff"), keys)).isNull()
        assertThat(Routing.ownerOfName("Jana", mapOf("@jana:psst.pro" to "Jana"))).isEqualTo("@jana:psst.pro")
        assertThat(Routing.ownerOfName(null, mapOf("@jana:psst.pro" to "Jana"))).isNull()
    }

    @Test
    fun `utf8 truncation never splits a character`() {
        assertThat(Utf8.truncate("žžž", 5)).isEqualTo("žž")
        assertThat(Utf8.truncate("a📡b", 4)).isEqualTo("a")
        assertThat(Utf8.truncate("abc", 10)).isEqualTo("abc")
    }
}
