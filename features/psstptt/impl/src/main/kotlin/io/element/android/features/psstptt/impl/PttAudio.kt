/*
 * PSST (R-2701, F): the audio of a connected walkie-talkie — communication mode routed to the loudspeaker (or the
 * headset / Bluetooth device when one is connected), the short start / end / busy tones (ToneGenerator), and the
 * system microphone mute that guarantees nothing is sent before the first press: Element Call joins with the
 * microphone on, so the microphone stays muted system-wide until the widget confirmed it is muted.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import io.element.android.libraries.core.extensions.runCatchingExceptions
import timber.log.Timber

class PttAudio(context: Context) : PttTones {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var toneGenerator: ToneGenerator? = null
    private var previousMode = AudioManager.MODE_NORMAL
    private var previousMicMute = false
    private var holdsMicMute = false
    private var started = false

    fun activate() {
        if (started) return
        started = true
        previousMode = audioManager.mode
        previousMicMute = audioManager.isMicrophoneMute
        runCatchingExceptions { audioManager.mode = AudioManager.MODE_IN_COMMUNICATION }
        route()
        toneGenerator = runCatchingExceptions { ToneGenerator(AudioManager.STREAM_VOICE_CALL, TONE_VOLUME) }.getOrNull()
        holdSystemMicMute(true)
    }

    /** Loudspeaker unless a headset or a Bluetooth device is connected (re-applied after the WebRTC audio started). */
    @Suppress("DEPRECATION")
    fun route() {
        if (!started) return
        runCatchingExceptions {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = audioManager.availableCommunicationDevices
                val device = PREFERRED_TYPES.firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } }
                    ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                device?.let { audioManager.setCommunicationDevice(it) }
            } else {
                val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                audioManager.isSpeakerphoneOn = outputs.none { it.type in PREFERRED_TYPES }
            }
        }.onFailure { Timber.w(it, "PSST: walkie-talkie audio route") }
    }

    /** The system-wide microphone mute until the widget confirmed its own mute. */
    fun holdSystemMicMute(hold: Boolean) {
        if (holdsMicMute == hold) return
        holdsMicMute = hold
        runCatchingExceptions { audioManager.isMicrophoneMute = if (hold) true else previousMicMute }
    }

    fun deactivate() {
        if (!started) return
        started = false
        holdSystemMicMute(false)
        toneGenerator?.release()
        toneGenerator = null
        runCatchingExceptions {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.mode = previousMode
        }
    }

    override fun start() = tone(ToneGenerator.TONE_PROP_BEEP, 120)

    override fun end() = tone(ToneGenerator.TONE_PROP_BEEP2, 160)

    override fun busy() = tone(ToneGenerator.TONE_PROP_NACK, 300)

    private fun tone(type: Int, durationMs: Int) {
        runCatchingExceptions { toneGenerator?.startTone(type, durationMs) }
    }

    private companion object {
        const val TONE_VOLUME = 80
        val PREFERRED_TYPES = listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        )
    }
}
