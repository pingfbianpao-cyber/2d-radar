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

    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    @Volatile private var running = false

    fun connect(adapter: BluetoothAdapter, device: BluetoothDevice) {
        disconnect(silent = true)
        state = State.CONNECTING
        deviceName = try { device.name ?: device.address } catch (e: SecurityException) { device.address }
        deviceAddress = device.address
        onState(state, "正在连接 $deviceName …")
        thread(name = "bt-connect") {
            try {
                try { adapter.cancelDiscovery() } catch (e: SecurityException) { /* ignore */ }
                val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
                s.connect()
                socket = s
                input = s.inputStream
                output = s.outputStream
                running = true
                state = State.CONNECTED
                onState(state, "已连接 $deviceName")
                readLoop()
            } catch (e: Exception) {
                val wasConnected = state == State.CONNECTED
                cleanup()
                state = State.DISCONNECTED
                onState(state, if (wasConnected) "连接已断开" else "连接失败：${e.message ?: e.javaClass.simpleName}")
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
            cleanup()
            state = State.DISCONNECTED
            onState(state, "连接已断开")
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
    }
}

private fun ArrayList<Byte>.toByteArray(): ByteArray {
    val out = ByteArray(size)
    for (i in indices) out[i] = this[i]
    return out
}
