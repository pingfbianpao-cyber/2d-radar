package com.liz.radar

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * SPP (RFCOMM) Bluetooth link. One instance shared by radar + serial pages.
 * Callbacks fire on background threads; the Activity posts them to the UI.
 */
class BtLink(
    private val onState: (State, String) -> Unit,
    private val onBytes: (ByteArray) -> Unit,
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
    private val sendQueue = LinkedBlockingQueue<Pair<ByteArray, (Boolean) -> Unit>>()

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
                startWriter(gen)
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

    /** Reader: hand raw chunks to the UI; line splitting happens there. */
    private fun readLoop() {
        val buf = ByteArray(1024)
        try {
            while (running) {
                val n = input?.read(buf) ?: -1
                if (n < 0) break
                if (n > 0) onBytes(buf.copyOf(n))
            }
        } catch (e: IOException) {
            // fall through to disconnect handling below
        }
        if (running) {
            running = false
        }
    }

    /** Single writer thread: sends are serialized, result reported truthfully. */
    private fun startWriter(gen: Int) {
        thread(name = "bt-writer") {
            while (gen == generation && running) {
                val item = try {
                    sendQueue.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) { null } ?: continue
                val out = output
                if (out == null || state != State.CONNECTED) {
                    item.second(false)
                    continue
                }
                try {
                    out.write(item.first)
                    out.flush()
                    item.second(true)
                } catch (e: IOException) {
                    item.second(false)
                    try { socket?.close() } catch (e2: Exception) { /* trigger reconnect */ }
                }
            }
        }
    }

    /** Queue bytes for the writer thread; onResult(false) if not written. */
    fun send(bytes: ByteArray, onResult: (Boolean) -> Unit = {}) {
        if (state != State.CONNECTED) {
            onResult(false)
            return
        }
        sendQueue.offer(bytes to onResult)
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
        while (true) {
            val pending = sendQueue.poll() ?: break
            pending.second(false)
        }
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

