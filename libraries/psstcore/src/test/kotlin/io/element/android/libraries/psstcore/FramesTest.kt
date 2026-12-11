/*
 * PSST (LORA-CORE): frame encode / decode, byte-exact against the layouts of examples/companion_radio/MyMesh.cpp
 * (psstCore firmware). The expected bytes are written out by hand from the handlers, not produced by the encoder.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FramesTest {
    private fun hex(s: String) = Hex.decode(s.replace(" ", ""))

    private val pk = ByteArray(32) { (0xA0 + it).toByte() }

    @Test
    fun `APP_START is 01, 7 reserved bytes and the app name`() {
        assertThat(Hex.encode(Commands.appStart())).isEqualTo("01" + "00".repeat(7) + Hex.encode("psst".toByteArray()))
    }

    @Test
    fun `simple commands`() {
        assertThat(Commands.deviceQuery()).isEqualTo(hex("16 03"))
        assertThat(Commands.setDeviceTime(0x01020304)).isEqualTo(hex("06 04 03 02 01"))
        assertThat(Commands.getBattAndStorage()).isEqualTo(hex("14"))
        assertThat(Commands.getContacts()).isEqualTo(hex("04"))
        assertThat(Commands.getChannel(2)).isEqualTo(hex("1f 02"))
        assertThat(Commands.syncNextMessage()).isEqualTo(hex("0a"))
    }

    @Test
    fun `SET_CHANNEL is 50 bytes - idx, name 32 NUL padded, secret 16`() {
        val secret = ByteArray(16) { it.toByte() }
        val f = Commands.setChannel(3, "Rodina", secret)
        assertThat(f.size).isEqualTo(2 + 32 + 16)
        assertThat(f[0]).isEqualTo(0x20.toByte())
        assertThat(f[1]).isEqualTo(3.toByte())
        assertThat(String(f, 2, 6)).isEqualTo("Rodina")
        assertThat(f.copyOfRange(8, 34).all { it == 0.toByte() }).isTrue()
        assertThat(f.copyOfRange(34, 50)).isEqualTo(secret)
        // a 40-byte name is cut to 31 bytes so the field stays NUL terminated
        val long = Commands.setChannel(0, "x".repeat(40), secret)
        assertThat(long.size).isEqualTo(50)
        assertThat(long[2 + 31]).isEqualTo(0.toByte())
        assertThat(Commands.clearChannel(5)).isEqualTo(hex("20 05") + ByteArray(48))
    }

    @Test
    fun `SEND_TXT_MSG - type plain, attempt, ts LE, 6-byte prefix, UTF-8 text`() {
        val f = Commands.sendTxtMsg(0x11223344, pk, "Ahoj ž")
        assertThat(Hex.encode(f.copyOfRange(0, 13))).isEqualTo("02" + "00" + "00" + "44332211" + "a0a1a2a3a4a5")
        assertThat(String(f, 13, f.size - 13, Charsets.UTF_8)).isEqualTo("Ahoj ž")
        assertThat(f.size).isEqualTo(13 + "Ahoj ž".toByteArray().size)
    }

    @Test
    fun `SEND_CHANNEL_TXT_MSG - type plain, idx, ts, text`() {
        assertThat(Commands.sendChannelTxtMsg(1, 0x0A0B0C0D, "hi")).isEqualTo(hex("03 00 01 0d 0c 0b 0a 68 69"))
    }

    @Test
    fun `ADD_UPDATE_CONTACT is 136 bytes with flood path and name`() {
        val f = Commands.addUpdateContact(pk, "Jana", 0x01020304)
        assertThat(f.size).isEqualTo(1 + 32 + 1 + 1 + 1 + 64 + 32 + 4)
        assertThat(f[0]).isEqualTo(9.toByte())
        assertThat(f.copyOfRange(1, 33)).isEqualTo(pk)
        assertThat(f[33]).isEqualTo(1.toByte()) // ADV_TYPE_CHAT
        assertThat(f[34]).isEqualTo(0.toByte()) // flags
        assertThat(f[35]).isEqualTo(0xFF.toByte()) // out_path_len unknown = flood
        assertThat(f.copyOfRange(36, 100).all { it == 0.toByte() }).isTrue()
        assertThat(String(f, 100, 4)).isEqualTo("Jana")
        assertThat(f[104]).isEqualTo(0.toByte())
        assertThat(f.copyOfRange(132, 136)).isEqualTo(hex("04 03 02 01"))
    }

    @Test
    fun `SET_RADIO_PARAMS with the Slovak preset - freq kHz, bw Hz, sf, cr`() {
        assertThat(Commands.setRadioParams(SlovakPreset.params)).isEqualTo(hex("0b f2 44 0d 00 24 f4 00 00 07 05"))
    }

    @Test
    fun `SELF_INFO decodes key, radio params and name`() {
        val frame = hex("05 01 16 1e") + pk + hex("00000000 00000000") + hex("00 00 00 00") +
            hex("f1 44 0d 00") + hex("24 f4 00 00") + hex("07 05") + "SK Geo Blue".toByteArray()
        val info = (FrameDecoder.decode(frame) as Frame.SelfInfoFrame).info
        assertThat(info.publicKey).isEqualTo(pk)
        assertThat(info.txPowerDbm).isEqualTo(22)
        assertThat(info.maxTxPowerDbm).isEqualTo(30)
        assertThat(info.radio).isEqualTo(RadioParams(869_617, 62_500, 7, 5))
        assertThat(info.name).isEqualTo("SK Geo Blue")
        assertThat(SlovakPreset.matches(info.radio)).isTrue()
    }

    @Test
    fun `DEVICE_INFO decodes the firmware version and never keeps the PIN`() {
        val frame = hex("0d 0e 32 28") + hex("40 e2 01 00") + // PIN 123456
            "11 Dec 2026".toByteArray().copyOf(12) + "Heltec".toByteArray().copyOf(40) + "v1.19.0-psstcore.1".toByteArray().copyOf(20) + hex("00 00")
        val info = (FrameDecoder.decode(frame) as Frame.DeviceInfoFrame).info
        assertThat(info.firmwareVerCode).isEqualTo(14)
        assertThat(info.maxContacts).isEqualTo(100)
        assertThat(info.maxChannels).isEqualTo(40)
        assertThat(info.firmwareVersion).isEqualTo("v1.19.0-psstcore.1")
        assertThat(info.manufacturer).isEqualTo("Heltec")
        assertThat(info.toString()).doesNotContain("123456")
    }

    @Test
    fun `CONTACT and NEW_ADVERT decode the 148-byte contact`() {
        val body = pk + hex("01 00 ff") + ByteArray(64) + "Jana".toByteArray().copyOf(32) + hex("10 00 00 00") + ByteArray(8) + hex("20 00 00 00")
        val c = (FrameDecoder.decode(hex("03") + body) as Frame.Contact).contact
        assertThat(c.publicKeyHex).isEqualTo(Hex.encode(pk))
        assertThat(c.outPathLen).isEqualTo(-1)
        assertThat(c.name).isEqualTo("Jana")
        assertThat(c.lastAdvert).isEqualTo(16)
        assertThat(c.lastMod).isEqualTo(32)
        assertThat((FrameDecoder.decode(hex("8a") + body) as Frame.NewAdvert).contact).isEqualTo(c)
        val twoHops = pk + hex("01 00 02") + ByteArray(64) + ByteArray(32) + ByteArray(16)
        assertThat((FrameDecoder.decode(hex("03") + twoHops) as Frame.Contact).contact.outPathLen).isEqualTo(2)
    }

    @Test
    fun `contacts list framing`() {
        assertThat(FrameDecoder.decode(hex("02 05 00 00 00"))).isEqualTo(Frame.ContactsStart(5))
        assertThat(FrameDecoder.decode(hex("04 09 00 00 00"))).isEqualTo(Frame.EndOfContacts(9))
    }

    @Test
    fun `SENT carries flood flag, expected ack and timeout`() {
        assertThat(FrameDecoder.decode(hex("06 01 78 56 34 12 88 13 00 00"))).isEqualTo(Frame.Sent(true, 0x12345678, 5000))
    }

    @Test
    fun `CONTACT_MSG_RECV_V3 - snr x4, prefix, path, type, ts, text`() {
        val text = "Ahoj, ako sa máš?"
        val f = hex("10 e6 00 00 a0 a1 a2 a3 a4 a5 ff 00 04 03 02 01") + text.toByteArray()
        val m = FrameDecoder.decode(f) as Frame.ContactMessage
        assertThat(m.snr).isEqualTo(-6.5f)
        assertThat(m.pubKeyPrefixHex).isEqualTo("a0a1a2a3a4a5")
        assertThat(m.pathLen).isEqualTo(0xFF)
        assertThat(m.senderTimestamp).isEqualTo(0x01020304)
        assertThat(m.text).isEqualTo(text)
    }

    @Test
    fun `CONTACT_MSG_RECV (v1) and signed text skip`() {
        val v1 = FrameDecoder.decode(hex("07 a0 a1 a2 a3 a4 a5 02 00 01 00 00 00") + "x".toByteArray()) as Frame.ContactMessage
        assertThat(v1.snr).isNull()
        assertThat(v1.pathLen).isEqualTo(2)
        assertThat(v1.text).isEqualTo("x")
        val signed = FrameDecoder.decode(hex("10 08 00 00 a0 a1 a2 a3 a4 a5 ff 02 01 00 00 00 de ad be ef") + "y".toByteArray()) as Frame.ContactMessage
        assertThat(signed.text).isEqualTo("y")
        assertThat(signed.snr).isEqualTo(2f)
    }

    @Test
    fun `CHANNEL_MSG_RECV_V3 - snr, channel idx, path, type, ts, text`() {
        val f = hex("11 14 00 00 02 01 00 05 00 00 00") + "Jana: ahoj".toByteArray()
        assertThat(FrameDecoder.decode(f)).isEqualTo(Frame.ChannelMessage(5f, 2, 1, 0, 5, "Jana: ahoj"))
    }

    @Test
    fun `pushes`() {
        assertThat(FrameDecoder.decode(hex("82 78 56 34 12 e8 03 00 00"))).isEqualTo(Frame.SendConfirmed(0x12345678, 1000))
        assertThat(FrameDecoder.decode(hex("83"))).isEqualTo(Frame.MsgWaiting)
        assertThat(FrameDecoder.decode(hex("88 28 b5 01 02 03"))).isEqualTo(Frame.LogRxData(10f, -75))
        assertThat(FrameDecoder.decode(hex("80") + pk)).isEqualTo(Frame.Advert(pk))
        assertThat(FrameDecoder.decode(hex("83")).isPush).isTrue()
        assertThat(FrameDecoder.decode(hex("00")).isPush).isFalse()
    }

    @Test
    fun `other responses`() {
        assertThat(FrameDecoder.decode(hex("00"))).isEqualTo(Frame.Ok)
        assertThat(FrameDecoder.decode(hex("01 02"))).isEqualTo(Frame.Err(ErrCode.NOT_FOUND))
        assertThat(FrameDecoder.decode(hex("0a"))).isEqualTo(Frame.NoMoreMessages)
        assertThat(FrameDecoder.decode(hex("0c 68 10 01 00 00 00 02 00 00 00"))).isEqualTo(Frame.BattAndStorage(4200, 1, 2))
        val secret = Hex.decode(PsstChannels.PUBLIC_SECRET_HEX)
        val ch = FrameDecoder.decode(hex("12 00") + "Public".toByteArray().copyOf(32) + secret) as Frame.ChannelInfo
        assertThat(ch.slot.name).isEqualTo("Public")
        assertThat(ch.slot.secret).isEqualTo(secret)
        assertThat(FrameDecoder.decode(hex("05 01"))).isInstanceOf(Frame.Malformed::class.java)
    }
}
