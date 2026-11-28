/*
 * PSST (D99): Meshtastic serial (USB) transport for the JVM — streaming protocol with the 4-byte header, 115200 8N1.
 * Used only by the opt-in device test (SerialDeviceTest.kt) to run the same communication layer the app uses against
 * a real radio. No serial library: the port is opened as a file and configured with stty (macOS: `stty -f`, Linux:
 * `stty -F`) while it is open (settings of a tty revert when the last descriptor closes).
 * DTR/RTS are not toggled after opening: on ESP32 boards (Heltec) they drive EN/IO0 and could reset the radio.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstmesh.serial

import io.element.android.libraries.psstmesh.MeshTransport
import io.element.android.libraries.psstmesh.StreamDeframer
import io.element.android.libraries.psstmesh.StreamFraming
import io.element.android.libraries.psstmesh.TransportState
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.concurrent.thread

class SerialTransport(val path: String) : MeshTransport {
    override var onFromRadio: ((ByteArray) -> Unit)? = null
    override var onStateChange: ((TransportState) -> Unit)? = null
    var onDebugLine: ((String) -> Unit)? = null

    private var port: RandomAccessFile? = null
    private var input: FileInputStream? = null
    private var output: FileOutputStream? = null
    private val deframer = StreamDeframer()
    @Volatile private var running = false

    override fun start() {
        onStateChange?.invoke(TransportState.Connecting)
        try {
            val f = RandomAccessFile(path, "rw")
            port = f
            configure()
            input = FileInputStream(f.fd)
            output = FileOutputStream(f.fd)
        } catch (e: IOException) {
            onStateChange?.invoke(TransportState.Disconnected("open $path: ${e.message}"))
            return
        }
        running = true
        thread(name = "psst-serial-reader", isDaemon = true) { readLoop() }
        write(StreamFraming.wakeSequence)
        thread(isDaemon = true) {
            Thread.sleep(100)
            onStateChange?.invoke(TransportState.Connected)
        }
    }

    private fun configure() {
        val flag = if (System.getProperty("os.name").lowercase().contains("mac")) "-f" else "-F"
        val p = ProcessBuilder("stty", flag, path, "115200", "raw", "-echo", "cs8", "-cstopb", "-parenb", "clocal", "-crtscts")
            .redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        if (p.waitFor() != 0) throw IOException("stty failed: $out")
    }

    private fun readLoop() {
        val buf = ByteArray(4096)
        val inp = input ?: return
        while (running) {
            val n = try {
                inp.read(buf)
            } catch (e: IOException) {
                -1
            }
            if (n < 0) {
                if (running) {
                    running = false
                    onStateChange?.invoke(TransportState.Disconnected("serial port closed"))
                }
                return
            }
            if (n == 0) continue
            val frames = synchronized(deframer) { deframer.feed(buf.copyOf(n)) }
            for (frame in frames) onFromRadio?.invoke(frame)
            val lines = synchronized(deframer) { deframer.takeDebugLines() }
            for (line in lines) onDebugLine?.invoke(line)
        }
    }

    override fun send(toRadio: ByteArray) = write(StreamFraming.frame(toRadio))

    @Synchronized
    private fun write(d: ByteArray) {
        val out = output ?: return
        try {
            out.write(d)
            out.flush()
        } catch (e: IOException) {
            onDebugLine?.invoke("write failed: ${e.message}")
        }
    }

    override fun stop() {
        running = false
        try {
            port?.close()
        } catch (_: IOException) {
        }
        port = null
        input = null
        output = null
    }
}
