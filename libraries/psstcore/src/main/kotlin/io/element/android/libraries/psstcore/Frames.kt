/*
 * PSST (LORA-CORE): companion protocol frames — commands the app writes and responses / pushes the radio notifies.
 * Every layout follows the handler in examples/companion_radio/MyMesh.cpp of the psstCore firmware (handleCmdFrame,
 * writeContactRespFrame, queueMessage, onChannelMessageRecv, processAck, logRxRaw). Over BLE one write / notification
 * is exactly one frame.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstcore

data class RadioParams(
    /** kHz (MyMesh: `_prefs.freq * 1000`, prefs in MHz). */
    val freqKhz: Long,
    /** Hz (MyMesh: `_prefs.bw * 1000`, prefs in kHz). */
    val bwHz: Long,
    val sf: Int,
    val cr: Int,
)

data class SelfInfo(
    val advType: Int,
    val txPowerDbm: Int,
    val maxTxPowerDbm: Int,
    val publicKey: ByteArray,
    val radio: RadioParams,
    val name: String,
) {
    val publicKeyHex: String get() = Hex.encode(publicKey)

    override fun equals(other: Any?): Boolean = other is SelfInfo && other.advType == advType && other.txPowerDbm == txPowerDbm &&
        other.maxTxPowerDbm == maxTxPowerDbm && other.publicKey.contentEquals(publicKey) && other.radio == radio && other.name == name

    override fun hashCode(): Int = publicKey.contentHashCode() * 31 + name.hashCode()
}

/** RESP_CODE_DEVICE_INFO without the BLE PIN (bytes 4…7 are skipped on purpose and never kept). */
data class DeviceInfo(
    val firmwareVerCode: Int,
    val maxContacts: Int,
    val maxChannels: Int,
    val buildDate: String,
    val manufacturer: String,
    val firmwareVersion: String,
)

data class RadioContact(
    val publicKey: ByteArray,
    val type: Int,
    val flags: Int,
    /** -1 = flood / unknown route (0xFF), else number of hops. */
    val outPathLen: Int,
    val name: String,
    val lastAdvert: Long,
    val lastMod: Long,
) {
    val publicKeyHex: String get() = Hex.encode(publicKey)

    override fun equals(other: Any?): Boolean = other is RadioContact && other.publicKey.contentEquals(publicKey) && other.type == type &&
        other.flags == flags && other.outPathLen == outPathLen && other.name == name && other.lastAdvert == lastAdvert && other.lastMod == lastMod

    override fun hashCode(): Int = publicKey.contentHashCode()
}

data class ChannelSlot(
    val index: Int,
    val name: String,
    val secret: ByteArray,
) {
    val secretHex: String get() = Hex.encode(secret)
    val isEmpty: Boolean get() = name.isEmpty() && secret.all { it == 0.toByte() }

    override fun equals(other: Any?): Boolean = other is ChannelSlot && other.index == index && other.name == name && other.secret.contentEquals(secret)

    override fun hashCode(): Int = index * 31 + secret.contentHashCode()
}

/** Commands (app → radio). */
object Commands {
    /** `01` + 7 reserved bytes + app name (MyMesh: len ≥ 8, name from byte 8). */
    fun appStart(appName: String = PsstCoreProtocol.APP_NAME): ByteArray =
        FrameWriter(Cmd.APP_START).zeros(7).bytes(appName.toByteArray(Charsets.UTF_8)).build()

    fun deviceQuery(appTargetVer: Int = PsstCoreProtocol.APP_TARGET_VER): ByteArray = FrameWriter(Cmd.DEVICE_QUERY).u8(appTargetVer).build()

    fun setDeviceTime(epochSeconds: Long): ByteArray = FrameWriter(Cmd.SET_DEVICE_TIME).u32(epochSeconds).build()

    fun getBattAndStorage(): ByteArray = FrameWriter(Cmd.GET_BATT_AND_STORAGE).build()

    fun getContacts(): ByteArray = FrameWriter(Cmd.GET_CONTACTS).build()

    fun getChannel(index: Int): ByteArray = FrameWriter(Cmd.GET_CHANNEL).u8(index).build()

    /** `20 idx name[32] secret[16]` = 50 bytes (a 66-byte frame means a 256-bit key, which the firmware refuses). */
    fun setChannel(index: Int, name: String, secret: ByteArray): ByteArray {
        require(secret.size == PsstCoreProtocol.CHANNEL_SECRET_SIZE)
        return FrameWriter(Cmd.SET_CHANNEL).u8(index).fixedString(name, PsstCoreProtocol.NAME_FIELD_SIZE).bytes(secret).build()
    }

    /** Clears a slot: empty name + zero secret. */
    fun clearChannel(index: Int): ByteArray = setChannel(index, "", ByteArray(PsstCoreProtocol.CHANNEL_SECRET_SIZE))

    fun syncNextMessage(): ByteArray = FrameWriter(Cmd.SYNC_NEXT_MESSAGE).build()

    /** `02 txt_type attempt ts[4] pubkey_prefix[6] text` (MyMesh: len ≥ 14). */
    fun sendTxtMsg(epochSeconds: Long, pubKeyPrefix: ByteArray, text: String, attempt: Int = 0): ByteArray {
        require(pubKeyPrefix.size >= PsstCoreProtocol.PUB_KEY_PREFIX_SIZE)
        return FrameWriter(Cmd.SEND_TXT_MSG)
            .u8(PsstCoreProtocol.TXT_TYPE_PLAIN)
            .u8(attempt)
            .u32(epochSeconds)
            .bytes(pubKeyPrefix.copyOf(PsstCoreProtocol.PUB_KEY_PREFIX_SIZE))
            .bytes(text.toByteArray(Charsets.UTF_8))
            .build()
    }

    /** `03 txt_type channel_idx ts[4] text` (MyMesh: len ≥ 7). */
    fun sendChannelTxtMsg(channelIndex: Int, epochSeconds: Long, text: String): ByteArray =
        FrameWriter(Cmd.SEND_CHANNEL_TXT_MSG)
            .u8(PsstCoreProtocol.TXT_TYPE_PLAIN)
            .u8(channelIndex)
            .u32(epochSeconds)
            .bytes(text.toByteArray(Charsets.UTF_8))
            .build()

    /**
     * `09 pubkey[32] type flags out_path_len out_path[64] name[32] last_advert[4]` = 136 bytes (updateContactFromFrame;
     * the optional lat/lon/lastmod are left out, the radio then uses its clock for lastmod).
     */
    fun addUpdateContact(
        publicKey: ByteArray,
        name: String,
        lastAdvertEpochSeconds: Long,
        type: Int = PsstCoreProtocol.ADV_TYPE_CHAT,
        flags: Int = 0,
        outPathLen: Int = PsstCoreProtocol.OUT_PATH_UNKNOWN,
    ): ByteArray {
        require(publicKey.size == PsstCoreProtocol.PUB_KEY_SIZE)
        return FrameWriter(Cmd.ADD_UPDATE_CONTACT)
            .bytes(publicKey)
            .u8(type)
            .u8(flags)
            .u8(outPathLen)
            .zeros(PsstCoreProtocol.MAX_PATH_SIZE)
            .fixedString(name, PsstCoreProtocol.NAME_FIELD_SIZE)
            .u32(lastAdvertEpochSeconds)
            .build()
    }

    /**
     * `0B freq[4] bw[4] sf cr` = 11 bytes: freq in kHz, bw in Hz (same units as SELF_INFO). The optional repeat byte
     * is left out (= client repeat off; the firmware allows repeat only on 433 / 869.495 / 918 MHz anyway).
     */
    fun setRadioParams(params: RadioParams): ByteArray =
        FrameWriter(Cmd.SET_RADIO_PARAMS).u32(params.freqKhz).u32(params.bwHz).u8(params.sf).u8(params.cr).build()
}

/** Everything the radio sends. Codes < 0x80 answer the request in flight, codes ≥ 0x80 are pushes. */
sealed interface Frame {
    data object Ok : Frame

    data class Err(val code: Int) : Frame

    data object Disabled : Frame

    data class SelfInfoFrame(val info: SelfInfo) : Frame

    data class DeviceInfoFrame(val info: DeviceInfo) : Frame

    data class ContactsStart(val count: Long) : Frame

    data class Contact(val contact: RadioContact) : Frame

    data class EndOfContacts(val mostRecentLastMod: Long) : Frame

    data class Sent(val flood: Boolean, val expectedAck: Long, val estTimeoutMs: Long) : Frame

    data class ContactMessage(
        /** SNR in dB (V3 only). */
        val snr: Float?,
        val pubKeyPrefix: ByteArray,
        /** 0xFF = direct route, else hops of the flood path. */
        val pathLen: Int,
        val txtType: Int,
        val senderTimestamp: Long,
        val text: String,
    ) : Frame {
        val pubKeyPrefixHex: String get() = Hex.encode(pubKeyPrefix)

        override fun equals(other: Any?): Boolean = other is ContactMessage && other.snr == snr && other.pubKeyPrefix.contentEquals(pubKeyPrefix) &&
            other.pathLen == pathLen && other.txtType == txtType && other.senderTimestamp == senderTimestamp && other.text == text

        override fun hashCode(): Int = pubKeyPrefix.contentHashCode() * 31 + text.hashCode()
    }

    data class ChannelMessage(
        val snr: Float?,
        val channelIndex: Int,
        val pathLen: Int,
        val txtType: Int,
        val senderTimestamp: Long,
        /** "<node name>: <text>" as sent by sendGroupMessage. */
        val text: String,
    ) : Frame

    data class CurrTime(val epochSeconds: Long) : Frame

    data object NoMoreMessages : Frame

    data class BattAndStorage(val milliVolts: Int, val usedKb: Long?, val totalKb: Long?) : Frame

    data class ChannelInfo(val slot: ChannelSlot) : Frame

    /** RESP_CODE_CHANNEL_DATA_RECV and anything else this app does not use. */
    data class OtherResponse(val code: Int) : Frame

    // pushes

    data class Advert(val publicKey: ByteArray) : Frame {
        override fun equals(other: Any?): Boolean = other is Advert && other.publicKey.contentEquals(publicKey)
        override fun hashCode(): Int = publicKey.contentHashCode()
    }

    data class PathUpdated(val publicKey: ByteArray) : Frame {
        override fun equals(other: Any?): Boolean = other is PathUpdated && other.publicKey.contentEquals(publicKey)
        override fun hashCode(): Int = publicKey.contentHashCode()
    }

    data class SendConfirmed(val ack: Long, val roundTripMs: Long) : Frame

    data object MsgWaiting : Frame

    data class LogRxData(val snr: Float, val rssi: Int) : Frame

    data class NewAdvert(val contact: RadioContact) : Frame

    data class ContactDeleted(val publicKey: ByteArray) : Frame {
        override fun equals(other: Any?): Boolean = other is ContactDeleted && other.publicKey.contentEquals(publicKey)
        override fun hashCode(): Int = publicKey.contentHashCode()
    }

    data object ContactsFull : Frame

    data class OtherPush(val code: Int) : Frame

    data class Malformed(val code: Int, val length: Int) : Frame
}

val Frame.isPush: Boolean
    get() = when (this) {
        is Frame.Advert, is Frame.PathUpdated, is Frame.SendConfirmed, Frame.MsgWaiting, is Frame.LogRxData, is Frame.NewAdvert,
        is Frame.ContactDeleted, Frame.ContactsFull, is Frame.OtherPush -> true
        is Frame.Malformed -> code >= 0x80
        else -> false
    }

object FrameDecoder {
    fun decode(bytes: ByteArray): Frame {
        if (bytes.isEmpty()) return Frame.Malformed(-1, 0)
        val code = bytes[0].toInt() and 0xFF
        return try {
            decode(code, FrameReader(bytes, 1))
        } catch (e: IndexOutOfBoundsException) {
            Frame.Malformed(code, bytes.size)
        }
    }

    private fun decode(code: Int, r: FrameReader): Frame = when (code) {
        Resp.OK -> Frame.Ok
        Resp.ERR -> Frame.Err(if (r.remaining > 0) r.u8() else 0)
        Resp.DISABLED -> Frame.Disabled
        Resp.SELF_INFO -> Frame.SelfInfoFrame(selfInfo(r))
        Resp.DEVICE_INFO -> Frame.DeviceInfoFrame(deviceInfo(r))
        Resp.CONTACTS_START -> Frame.ContactsStart(r.u32())
        Resp.CONTACT -> Frame.Contact(contact(r))
        Resp.END_OF_CONTACTS -> Frame.EndOfContacts(if (r.remaining >= 4) r.u32() else 0)
        Resp.SENT -> Frame.Sent(flood = r.u8() == 1, expectedAck = r.u32(), estTimeoutMs = r.u32())
        Resp.CONTACT_MSG_RECV_V3 -> {
            val snr = r.i8() / 4f
            r.skip(2)
            contactMessage(r, snr)
        }
        Resp.CONTACT_MSG_RECV -> contactMessage(r, null)
        Resp.CHANNEL_MSG_RECV_V3 -> {
            val snr = r.i8() / 4f
            r.skip(2)
            channelMessage(r, snr)
        }
        Resp.CHANNEL_MSG_RECV -> channelMessage(r, null)
        Resp.CURR_TIME -> Frame.CurrTime(r.u32())
        Resp.NO_MORE_MESSAGES -> Frame.NoMoreMessages
        Resp.BATT_AND_STORAGE -> {
            val mv = r.u16()
            val used = if (r.remaining >= 4) r.u32() else null
            val total = if (r.remaining >= 4) r.u32() else null
            Frame.BattAndStorage(mv, used, total)
        }
        Resp.CHANNEL_INFO -> {
            val idx = r.u8()
            val name = r.fixedString(PsstCoreProtocol.NAME_FIELD_SIZE)
            Frame.ChannelInfo(ChannelSlot(idx, name, r.bytes(PsstCoreProtocol.CHANNEL_SECRET_SIZE)))
        }
        Push.ADVERT -> Frame.Advert(r.bytes(PsstCoreProtocol.PUB_KEY_SIZE))
        Push.PATH_UPDATED -> Frame.PathUpdated(r.bytes(PsstCoreProtocol.PUB_KEY_SIZE))
        Push.SEND_CONFIRMED -> Frame.SendConfirmed(ack = r.u32(), roundTripMs = r.u32())
        Push.MSG_WAITING -> Frame.MsgWaiting
        Push.LOG_RX_DATA -> {
            val snr = r.i8() / 4f
            Frame.LogRxData(snr = snr, rssi = r.i8())
        }
        Push.NEW_ADVERT -> Frame.NewAdvert(contact(r))
        Push.CONTACT_DELETED -> Frame.ContactDeleted(r.bytes(PsstCoreProtocol.PUB_KEY_SIZE))
        Push.CONTACTS_FULL -> Frame.ContactsFull
        else -> if (code >= 0x80) Frame.OtherPush(code) else Frame.OtherResponse(code)
    }

    private fun selfInfo(r: FrameReader): SelfInfo {
        val advType = r.u8()
        val tx = r.i8()
        val maxTx = r.i8()
        val pk = r.bytes(PsstCoreProtocol.PUB_KEY_SIZE)
        r.skip(4 + 4) // lat, lon
        r.skip(4) // multi_acks, advert_loc_policy, telemetry modes, manual_add_contacts
        val freq = r.u32()
        val bw = r.u32()
        val sf = r.u8()
        val cr = r.u8()
        return SelfInfo(advType, tx, maxTx, pk, RadioParams(freq, bw, sf, cr), r.restString())
    }

    private fun deviceInfo(r: FrameReader): DeviceInfo {
        val ver = r.u8()
        if (r.remaining < 2) return DeviceInfo(ver, 0, 0, "", "", "")
        val maxContacts = r.u8() * 2
        val maxChannels = r.u8()
        r.skip(4) // BLE PIN: never read, kept or logged
        val date = r.fixedString(12)
        val manufacturer = r.fixedString(40)
        val version = r.fixedString(20)
        return DeviceInfo(ver, maxContacts, maxChannels, date, manufacturer, version)
    }

    private fun contact(r: FrameReader): RadioContact {
        val pk = r.bytes(PsstCoreProtocol.PUB_KEY_SIZE)
        val type = r.u8()
        val flags = r.u8()
        val outPathLen = r.u8().let { if (it == PsstCoreProtocol.OUT_PATH_UNKNOWN) -1 else it }
        r.skip(PsstCoreProtocol.MAX_PATH_SIZE)
        val name = r.fixedString(PsstCoreProtocol.NAME_FIELD_SIZE)
        val lastAdvert = r.u32()
        var lastMod = 0L
        if (r.remaining >= 12) {
            r.skip(8)
            lastMod = r.u32()
        }
        return RadioContact(pk, type, flags, outPathLen, name, lastAdvert, lastMod)
    }

    private fun contactMessage(r: FrameReader, snr: Float?): Frame.ContactMessage {
        val prefix = r.bytes(PsstCoreProtocol.PUB_KEY_PREFIX_SIZE)
        val pathLen = r.u8()
        val txtType = r.u8()
        val ts = r.u32()
        if (txtType == PsstCoreProtocol.TXT_TYPE_SIGNED_PLAIN) r.skip(4) // 4-byte sender prefix before the text
        return Frame.ContactMessage(snr, prefix, pathLen, txtType, ts, r.restString())
    }

    private fun channelMessage(r: FrameReader, snr: Float?): Frame.ChannelMessage {
        val idx = r.u8()
        val pathLen = r.u8()
        val txtType = r.u8()
        val ts = r.u32()
        return Frame.ChannelMessage(snr, idx, pathLen, txtType, ts, r.restString())
    }
}
