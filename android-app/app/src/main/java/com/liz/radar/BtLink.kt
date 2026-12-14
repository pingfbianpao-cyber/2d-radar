package com.liz.radar

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.concurrent.thread

/**
 * SPP (RFCOMM) Bluetooth link. One instance shared by radar + serial pages.
 * Callbacks fire on background threads; the Activity posts them to the UI.
 */
class BtLink(
    private val onState: (State, String) -> Unit,
    private val onLine: (ByteArray) -> Unit,
) {
    enum class State { DISCONNECTED, CONNECTING, CONNECTED }

    @Volatile var state: State = State.DISCONNECTED
        private set
    @Volatile var deviceName: String = ""
        private set
    @Volatile var deviceAddress: String = ""
        private set

    @Volatile private var wantConnected = false
    @Volatile private var generation = 0
    private var lastAdapter: BluetoothAdapter? = null
    private var lastDevice: BluetoothDevice? = null
    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    @Volatile private var running = false

    fun connect(adapter: BluetoothAdapter, device: BluetoothDevice) {
        disconnect(silent = true)
        wantConnected = true
        lastAdapter = adapter
        lastDevice = device
        deviceName = try { device.name ?: device.address } catch (e: SecurityException) { device.address }
        deviceAddress = device.address
        val gen = ++generation
        attemptConnect(gen, attempt = 0)
    }

    /** One connect attempt; on failure/drop, auto-reconnect with backoff while wantConnected. */
    private fun attemptConnect(gen: Int, attempt: Int) {
        val adapter = lastAdapter ?: return
        val device = lastDevice ?: return
        state = State.CONNECTING
        onState(state, if (attempt == 0) "正在连接 $deviceName …"
                       else "连接已断开，正在重连 $deviceName（第 $attempt 次）…")
        thread(name = "bt-connect") {
            var wasConnected = false
            try {
                try { adapter.cancelDiscovery() } catch (e: SecurityException) { /* ignore */ }
                val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
                s.connect()
                if (gen != generation || !wantConnected) { try { s.close() } catch (e: Exception) {} ; return@thread }
                socket = s
                input = s.inputStream
                output = s.outputStream
                running = true
                wasConnected = true
                state = State.CONNECTED
                onState(state, "已连接 $deviceName")
                readLoop()
            } catch (e: Exception) {
                // fall through to reconnect handling
            }
            if (gen != generation) return@thread
            cleanup()
            if (wantConnected && attempt < MAX_RECONNECT) {
                state = State.CONNECTING
                val delayMs = when {
                    attempt < 1 -> 2_000L
                    attempt < 3 -> 5_000L
                    attempt < 6 -> 10_000L
                    else -> 15_000L
                }
                onState(state, "连接已断开，${delayMs / 1000} 秒后自动重连…")
                try { Thread.sleep(delayMs) } catch (e: InterruptedException) { return@thread }
                if (gen == generation && wantConnected) attemptConnect(gen, attempt + 1)
            } else {
                state = State.DISCONNECTED
                onState(state, if (wasConnected || attempt > 0) "连接已断开（自动重连已停止）" else "连接失败")
            }
        }
    }

    /** Reader: split stream into lines on \n, strip trailing \r. */
    private fun readLoop() {
        val buf = ByteArray(1024)
        val line = ArrayList<Byte>(128)
        try {
            while (running) {
                val n = input?.read(buf) ?: -1
                if (n < 0) break
                for (i in 0 until n) {
                    val b = buf[i]
                    if (b == '\n'.code.toByte()) {
                        var bytes = line.toByteArray()
                        if (bytes.isNotEmpty() && bytes[bytes.size - 1] == '\r'.code.toByte()) {
                            bytes = bytes.copyOf(bytes.size - 1)
                        }
                        line.clear()
                        if (bytes.isNotEmpty()) onLine(bytes)
                    } else {
                        line.add(b)
                        if (line.size > 4096) { // runaway line without terminator: flush
                            onLine(line.toByteArray())
                            line.clear()
                        }
                    }
                }
            }
        } catch (e: IOException) {
            // fall through to disconnect handling below
        }
        if (running) { // remote closed / read error, not a local disconnect
            running = false
            // cleanup + auto-reconnect handled by attemptConnect after readLoop returns
        }
    }

    /** Returns true if bytes were handed to the socket. */
    fun send(bytes: ByteArray): Boolean {
        val out = output ?: return false
        if (state != State.CONNECTED) return false
        return try {
            thread(name = "bt-send") {
                try {
                    out.write(bytes)
                    out.flush()
                } catch (e: IOException) { /* read loop will report disconnect */ }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun disconnect(silent: Boolean = false) {
        val wasActive = state != State.DISCONNECTED
        wantConnected = false
        generation++
        running = false
        cleanup()
        state = State.DISCONNECTED
        if (wasActive && !silent) onState(state, "已断开")
    }

    private fun cleanup() {
        try { input?.close() } catch (e: Exception) { /* ignore */ }
        try { output?.close() } catch (e: Exception) { /* ignore */ }
        try { socket?.close() } catch (e: Exception) { /* ignore */ }
        input = null
        output = null
        socket = null
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        const val MAX_RECONNECT = 20
    }
}

private fun ArrayList<Byte>.toByteArray(): ByteArray {
    val out = ByteArray(size)
    for (i in indices) out[i] = this[i]
    return out
}
