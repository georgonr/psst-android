/*
 * PSST (D99): Meshtastic BLE protocol logic, independent of the Android Bluetooth stack (unit-tested with a fake link).
 * https://meshtastic.org/docs/development/device/client-api/ — service 6ba1b218-…; ToRadio (write), FromRadio (read,
 * one FromRadio per read, empty value = queue drained), FromNum (notify: new packets waiting).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh

object MeshtasticBle {
    const val SERVICE = "6ba1b218-15a8-461f-9fa8-5dcae273eafd"
    const val TO_RADIO = "f75c76d2-129e-4dad-a1dd-7866124401e7"
    const val FROM_RADIO = "2c55e69e-4993-11ed-b878-0242ac120002"
    const val FROM_NUM = "ed9da18c-a800-4f66-a670-aa7547e34453"
    const val LOG_RECORD = "5a3d6e49-06e6-4423-9944-e9de8cdf9547"
    const val BATTERY_SERVICE = "0000180f-0000-1000-8000-00805f9b34fb"
    const val BATTERY_LEVEL = "00002a19-0000-1000-8000-00805f9b34fb"

    /** Client Characteristic Configuration descriptor (enables notifications). */
    const val CCCD = "00002902-0000-1000-8000-00805f9b34fb"

    /** MTU the official clients request (one FromRadio fits into one read). */
    const val MTU = 512
}

/** What the session needs from a connected peripheral. */
interface BleLink {
    fun readFromRadio()
    fun writeToRadio(data: ByteArray)
    fun subscribeFromNum()
}

/**
 * Drives the read/write cycle. Rules: never more than one FromRadio read in flight; after every write and every
 * FromNum notification read FromRadio until it returns an empty value; writes are serialized (write-with-response).
 * Not thread-safe: the Android transport calls it from one thread.
 */
class BleSession {
    var link: BleLink? = null
    var onFromRadio: ((ByteArray) -> Unit)? = null
    var reading = false
        private set
    private var readAgain = false
    private val writeQueue = ArrayDeque<ByteArray>()
    private var writing = false
    var ready = false
        private set

    /** All three characteristics found (and FromRadio is readable — i.e. pairing done). */
    fun linkReady() {
        ready = true
        link?.subscribeFromNum()
        pumpWrites()
        drain()
    }

    fun reset() {
        ready = false
        reading = false
        readAgain = false
        writing = false
        writeQueue.clear()
    }

    fun send(toRadio: ByteArray) {
        writeQueue.addLast(toRadio)
        pumpWrites()
    }

    private fun pumpWrites() {
        if (!ready || writing || writeQueue.isEmpty()) return
        writing = true
        link?.writeToRadio(writeQueue.removeFirst())
    }

    /** Write-with-response completed. */
    fun didWrite(error: Throwable?) {
        writing = false
        pumpWrites()
        drain()
    }

    fun didNotifyFromNum() = drain()

    /** Value of a FromRadio read (empty = nothing more waiting). */
    fun didRead(value: ByteArray?, error: Throwable?) {
        reading = false
        if (error == null && value != null && value.isNotEmpty()) {
            onFromRadio?.invoke(value)
            drain()
        } else if (readAgain) {
            readAgain = false
            drain()
        }
    }

    fun drain() {
        if (!ready) return
        if (reading) {
            readAgain = true
            return
        }
        reading = true
        link?.readFromRadio()
    }
}
