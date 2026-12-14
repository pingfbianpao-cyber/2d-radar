package com.liz.radar

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    companion object { val RANGES_CM = listOf(60, 100, 200, 400, 1000, 2000, 4000) }

    // ---------- palette ----------
    private val bg = Color.rgb(11, 15, 12)
    private val panel = Color.rgb(22, 32, 26)
    private val panelHi = Color.rgb(31, 46, 37)
    private val textMain = Color.rgb(230, 242, 233)
    private val textDim = Color.rgb(150, 175, 158)
    private val accent = Color.rgb(74, 222, 128)

    private lateinit var prefs: SharedPreferences
    private val ui = Handler(Looper.getMainLooper())
    private var adapter: BluetoothAdapter? = null

    private lateinit var statusBar: TextView
    private lateinit var pages: List<View>
    private lateinit var tabButtons: List<Button>

    // radar page
    private lateinit var radarView: RadarView
    private lateinit var readout: TextView
    private lateinit var rangeButtons: List<Button>
    private lateinit var controlButtons: List<Button>
    private lateinit var angleSlider: SeekBar
    private lateinit var angleLabel: TextView
    private lateinit var controlHint: TextView
    private var lastAngleSendMs = 0L

    // serial page
    private data class LogEntry(val timeMs: Long, val isTx: Boolean, val bytes: ByteArray)
    private val logEntries = ArrayList<LogEntry>()
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var autoScrollBox: CheckBox
    private lateinit var hexBox: CheckBox
    private lateinit var crlfBox: CheckBox
    private lateinit var sendInput: EditText
    private lateinit var shortcutRow: LinearLayout

    // connect page
    private lateinit var connectStatus: TextView
    private lateinit var deviceList: LinearLayout
    private lateinit var reconnectBtn: Button
    private lateinit var disconnectBtn: Button

    private val frameRegex = Regex(
        """ANG:\s*(-?\d+(?:\.\d+)?)\s*,\s*DIST:\s*(-?\d+(?:\.\d+)?)\s*,\s*LEVEL:(.*)""",
        RegexOption.IGNORE_CASE
    )

    private val link = BtLink(
        onState = { state, msg -> ui.post { onLinkState(state, msg) } },
        onLine = { bytes -> ui.post { onRxLine(bytes) } }
    )

    // ============================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("radar", MODE_PRIVATE)
        adapter = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        setContentView(buildUi())
        selectTab(0)
        refreshDeviceList()
        updateReconnectButton()
        requestBtPermissions()
        if (adapter == null) setStatus("此设备不支持蓝牙")
        else if (adapter?.isEnabled != true) setStatus("蓝牙未开启，请在连接页打开")
    }

    override fun onDestroy() {
        link.disconnect(silent = true)
        super.onDestroy()
    }

    private fun requestBtPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            val need = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshDeviceList()
    }

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    // ============================================================ UI building

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int = 8): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = dp(radiusDp).toFloat() }

    private fun makeButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(textMain)
            background = rounded(panelHi)
            isAllCaps = false
            minHeight = dp(44)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { onClick() }
        }

    private fun makeCheck(label: String, checked: Boolean): CheckBox =
        CheckBox(this).apply {
            text = label
            setTextColor(textMain)
            isChecked = checked
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
        }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }

        statusBar = TextView(this).apply {
            text = "未连接"
            setTextColor(accent)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        root.addView(statusBar)

        val container = FrameLayout(this)
        container.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        val radarPage = buildRadarPage()
        val serialPage = buildSerialPage()
        val connectPage = buildConnectPage()
        pages = listOf(radarPage, serialPage, connectPage)
        pages.forEach { container.addView(it) }
        root.addView(container)

        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(panel)
            setPadding(dp(8), dp(6), dp(8), dp(10))
        }
        val labels = listOf("雷达", "串口助手", "连接")
        tabButtons = labels.mapIndexed { i, label ->
            makeButton(label) { selectTab(i) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(4), 0, dp(4), 0) }
            }
        }
        tabButtons.forEach { tabBar.addView(it) }
        root.addView(tabBar)
        return root
    }

    private fun selectTab(index: Int) {
        pages.forEachIndexed { i, page -> page.visibility = if (i == index) View.VISIBLE else View.GONE }
        tabButtons.forEachIndexed { i, btn ->
            btn.background = rounded(if (i == index) Color.rgb(20, 83, 45) else panelHi)
            btn.setTextColor(if (i == index) accent else textMain)
        }
        if (index == 0) radarView.invalidate()
        if (index == 2) refreshDeviceList()
    }

    private fun buildRadarPage(): View {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        readout = TextView(this).apply {
            text = "等待数据…"
            setTextColor(textMain)
            textSize = 20f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        page.addView(readout)

        radarView = RadarView(this)
        radarView.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        radarView.maxRangeCm = prefs.getFloat("rangeCm", 100f)
        page.addView(radarView)

        val rangeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        val label = TextView(this).apply {
            text = "量程 "
            setTextColor(textDim)
            textSize = 15f
        }
        rangeRow.addView(label)
        rangeButtons = RANGES_CM.map { cm ->
            makeButton(if (cm < 1000) "${cm}cm" else "${cm / 100}m") {
                radarView.maxRangeCm = cm.toFloat()
                prefs.edit().putFloat("rangeCm", cm.toFloat()).apply()
                highlightRangeButtons()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(3), 0, dp(3), 0) }
            }
        }
        rangeButtons.take(4).forEach { rangeRow.addView(it) }
        page.addView(rangeRow)
        val rangeRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), dp(8))
        }
        rangeButtons.drop(4).forEach { rangeRow2.addView(it) }
        page.addView(rangeRow2)
        highlightRangeButtons()

        // ---- device control panel (DX-BT04 protocol commands) ----
        val panelBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(panel)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(10), 0, dp(10), dp(8)) }
        }

        fun controlRow(vararg specs: Pair<String, String>): LinearLayout {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((btnLabel, cmd) in specs) {
                val btn = makeButton(btnLabel) { sendCommand(cmd) }
                btn.layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
                row.addView(btn)
            }
            return row
        }
        val row1 = controlRow("雷达模式" to "MODE:RADAR", "手动模式" to "MODE:MANUAL")
        val row2 = controlRow("报警开" to "ALM_ON", "报警关" to "ALM_OFF")
        panelBox.addView(row1)
        panelBox.addView(row2)
        controlButtons = listOf(row1, row2).flatMap { row ->
            (0 until row.childCount).map { row.getChildAt(it) as Button }
        }

        val sliderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), 0)
        }
        angleLabel = TextView(this).apply {
            text = "手动角度 90°"
            setTextColor(textMain)
            textSize = 15f
        }
        sliderRow.addView(angleLabel)
        angleSlider = SeekBar(this).apply {
            max = 180
            progress = 90
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { setMargins(dp(8), 0, 0, 0) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    angleLabel.text = "手动角度 ${value}°"
                    if (!fromUser) return
                    // Throttle while dragging so the 9600 link is not flooded.
                    val now = System.currentTimeMillis()
                    if (now - lastAngleSendMs >= 150) {
                        lastAngleSendMs = now
                        sendCommand("ANG:$value")
                    }
                }

                override fun onStartTrackingTouch(bar: SeekBar?) { /* no-op */ }

                override fun onStopTrackingTouch(bar: SeekBar?) {
                    lastAngleSendMs = System.currentTimeMillis()
                    sendCommand("ANG:${bar?.progress ?: 90}")
                }
            })
        }
        sliderRow.addView(angleSlider)
        panelBox.addView(sliderRow)

        controlHint = TextView(this).apply {
            text = "未连接，连接后可控制"
            setTextColor(textDim)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        panelBox.addView(controlHint)
        page.addView(panelBox)
        updateControlState()
        return page
    }

    /** Enable/disable radar control panel by connection state. */
    private fun updateControlState() {
        if (!::controlButtons.isInitialized) return
        val connected = link.state == BtLink.State.CONNECTED
        controlButtons.forEach { it.isEnabled = connected; it.alpha = if (connected) 1f else 0.5f }
        angleSlider.isEnabled = connected
        angleSlider.alpha = if (connected) 1f else 0.5f
        angleLabel.alpha = if (connected) 1f else 0.5f
        controlHint.visibility = if (connected) View.GONE else View.VISIBLE
    }

    private fun highlightRangeButtons() {
        val ranges = RANGES_CM
        rangeButtons.forEachIndexed { i, btn ->
            val active = radarView.maxRangeCm == ranges[i].toFloat()
            btn.background = rounded(if (active) Color.rgb(20, 83, 45) else panelHi)
            btn.setTextColor(if (active) accent else textMain)
        }
    }

    private fun buildSerialPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(8))
        }

        logText = TextView(this).apply {
            setTextColor(textMain)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setTextIsSelectable(true)
        }
        logScroll = ScrollView(this).apply {
            background = rounded(panel)
            addView(logText)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        page.addView(logScroll)

        val optRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        autoScrollBox = makeCheck("自动滚动", prefs.getBoolean("autoScroll", true))
        hexBox = makeCheck("十六进制", prefs.getBoolean("hex", false))
        crlfBox = makeCheck("发送加\\r\\n", prefs.getBoolean("crlf", true))
        autoScrollBox.setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean("autoScroll", v).apply() }
        hexBox.setOnCheckedChangeListener { _, v ->
            prefs.edit().putBoolean("hex", v).apply()
            renderLog()
        }
        crlfBox.setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean("crlf", v).apply() }
        optRow.addView(autoScrollBox)
        optRow.addView(hexBox)
        optRow.addView(crlfBox)
        page.addView(optRow)

        // shortcut commands
        val shortcutScroll = HorizontalScrollView(this)
        shortcutRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        shortcutScroll.addView(shortcutRow)
        page.addView(shortcutScroll)
        rebuildShortcuts()

        val sendRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sendInput = EditText(this).apply {
            hint = "输入要发送的内容"
            setHintTextColor(textDim)
            setTextColor(textMain)
            background = rounded(panel)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(0, 0, dp(8), 0) }
        }
        sendRow.addView(sendInput)
        sendRow.addView(makeButton("发送") {
            val text = sendInput.text.toString()
            if (text.isNotEmpty()) sendText(text)
        })
        page.addView(sendRow)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        actionRow.addView(makeButton("清空日志") {
            logEntries.clear()
            renderLog()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(0, 0, dp(4), 0) }
        })
        actionRow.addView(makeButton("保存并分享日志") { saveAndShareLog() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(dp(4), 0, 0, 0) }
        })
        page.addView(actionRow)
        return page
    }

    private fun buildConnectPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(8))
        }

        connectStatus = TextView(this).apply {
            text = "未连接"
            setTextColor(textMain)
            textSize = 16f
            setPadding(0, dp(4), 0, dp(10))
        }
        page.addView(connectStatus)

        reconnectBtn = makeButton("重连上次设备") { reconnectLast() }
        page.addView(reconnectBtn)
        disconnectBtn = makeButton("断开连接") { link.disconnect() }
        disconnectBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(8), 0, 0) }
        page.addView(disconnectBtn)

        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(6))
        }
        headRow.addView(TextView(this).apply {
            text = "已配对设备"
            setTextColor(textMain)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headRow.addView(makeButton("刷新") { refreshDeviceList() })
        page.addView(headRow)

        deviceList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            addView(deviceList)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        page.addView(scroll)

        page.addView(TextView(this).apply {
            text = "新设备请先在系统蓝牙设置里配对，再回来刷新列表点选连接。"
            setTextColor(textDim)
            textSize = 13f
            setPadding(0, dp(8), 0, 0)
        })
        return page
    }

    // ============================================================ connection

    private fun setStatus(msg: String) {
        statusBar.text = msg
        connectStatus.text = msg
    }

    private fun onLinkState(state: BtLink.State, msg: String) {
        setStatus(msg)
        statusBar.setTextColor(
            when (state) {
                BtLink.State.CONNECTED -> accent
                BtLink.State.CONNECTING -> Color.rgb(250, 204, 21)
                BtLink.State.DISCONNECTED -> Color.rgb(248, 113, 113)
            }
        )
        if (state == BtLink.State.CONNECTED) {
            prefs.edit()
                .putString("lastAddress", link.deviceAddress)
                .putString("lastName", link.deviceName)
                .apply()
            updateReconnectButton()
            appendLog(isTx = false, bytes = "— 已连接 ${link.deviceName} —".toByteArray(Charsets.UTF_8))
        }
        if (state == BtLink.State.DISCONNECTED) radarView.invalidate()
        updateControlState()
    }

    private fun updateReconnectButton() {
        val name = prefs.getString("lastName", null)
        val addr = prefs.getString("lastAddress", null)
        reconnectBtn.text = if (name != null && addr != null) "重连 $name" else "重连上次设备（无记录）"
        reconnectBtn.isEnabled = addr != null
        reconnectBtn.alpha = if (addr != null) 1f else 0.5f
    }

    private fun reconnectLast() {
        val addr = prefs.getString("lastAddress", null) ?: return
        val ad = adapter ?: run { toast("此设备不支持蓝牙"); return }
        if (!ensureBtReady()) return
        try {
            link.connect(ad, ad.getRemoteDevice(addr))
        } catch (e: Exception) {
            toast("重连失败：${e.message}")
        }
    }

    private fun ensureBtReady(): Boolean {
        val ad = adapter
        if (ad == null) { toast("此设备不支持蓝牙"); return false }
        if (!hasConnectPermission()) {
            requestBtPermissions()
            toast("需要蓝牙权限，请允许后重试")
            return false
        }
        if (!ad.isEnabled) {
            try {
                startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (e: Exception) {
                toast("请先在系统设置里打开蓝牙")
            }
            return false
        }
        return true
    }

    private fun refreshDeviceList() {
        if (!::deviceList.isInitialized) return
        deviceList.removeAllViews()
        val ad = adapter
        if (ad == null) {
            deviceList.addView(dimText("此设备不支持蓝牙"))
            return
        }
        if (!hasConnectPermission()) {
            deviceList.addView(dimText("未授予蓝牙权限，点刷新时请允许"))
            return
        }
        val bonded: Set<BluetoothDevice> = try {
            ad.bondedDevices ?: emptySet()
        } catch (e: SecurityException) {
            emptySet()
        }
        if (bonded.isEmpty()) {
            deviceList.addView(dimText("没有已配对设备"))
            return
        }
        for (device in bonded.sortedBy { safeName(it) }) {
            val name = safeName(device)
            val btn = makeButton("$name\n${device.address}") {
                if (ensureBtReady()) link.connect(ad, device)
            }
            btn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            btn.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(8)) }
            deviceList.addView(btn)
        }
    }

    private fun safeName(device: BluetoothDevice): String =
        try { device.name ?: device.address } catch (e: SecurityException) { device.address }

    private fun dimText(s: String): TextView = TextView(this).apply {
        text = s
        setTextColor(textDim)
        textSize = 15f
        setPadding(0, dp(8), 0, dp(8))
    }

    // ============================================================ data path

    private fun onRxLine(bytes: ByteArray) {
        appendLog(isTx = false, bytes = bytes)
        val text = String(bytes, Charsets.UTF_8)
        val m = frameRegex.find(text) ?: return // malformed: log only, radar ignores
        val angle = m.groupValues[1].toFloatOrNull() ?: return
        val dist = m.groupValues[2].toFloatOrNull() ?: return
        val level = m.groupValues[3].trim()
        radarView.addPoint(RadarPoint(angle, dist, level, System.currentTimeMillis()))
        readout.text = "ANG ${angle.toInt()}°   DIST ${"%.1f".format(dist)} cm   $level"
        readout.setTextColor(LevelColors.colorFor(level))
        if (pages[0].visibility == View.VISIBLE) radarView.invalidate()
    }

    private fun sendText(text: String) {
        if (link.state != BtLink.State.CONNECTED) {
            toast("未连接，先到连接页连接设备")
            return
        }
        val payload = if (crlfBox.isChecked) "$text\r\n" else text
        val bytes = payload.toByteArray(Charsets.UTF_8)
        if (link.send(bytes)) {
            appendLog(isTx = true, bytes = text.toByteArray(Charsets.UTF_8))
        } else {
            toast("发送失败")
        }
    }

    /** Protocol command (ALM_ON, MODE:RADAR, ANG:90, ...): always append \r\n. */
    private fun sendCommand(cmd: String) {
        if (link.state != BtLink.State.CONNECTED) {
            toast("未连接，先到连接页连接设备")
            return
        }
        val bytes = "$cmd\r\n".toByteArray(Charsets.UTF_8)
        if (link.send(bytes)) {
            appendLog(isTx = true, bytes = cmd.toByteArray(Charsets.UTF_8))
        } else {
            toast("发送失败")
        }
    }

    // ============================================================ serial log

    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private fun appendLog(isTx: Boolean, bytes: ByteArray) {
        logEntries.add(LogEntry(System.currentTimeMillis(), isTx, bytes))
        if (logEntries.size > 2000) {
            logEntries.subList(0, logEntries.size - 2000).clear()
            renderLog()
            return
        }
        logText.append(formatEntry(logEntries.last()) + "\n")
        if (autoScrollBox.isChecked) {
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun formatEntry(e: LogEntry): String {
        val dir = if (e.isTx) "发" else "收"
        val body = if (hexBox.isChecked) {
            e.bytes.joinToString(" ") { "%02X".format(it) }
        } else {
            String(e.bytes, Charsets.UTF_8)
        }
        return "${timeFmt.format(Date(e.timeMs))} $dir> $body"
    }

    private fun renderLog() {
        val sb = StringBuilder()
        for (e in logEntries) sb.append(formatEntry(e)).append('\n')
        logText.text = sb.toString()
        if (autoScrollBox.isChecked) {
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun saveAndShareLog() {
        if (logEntries.isEmpty()) {
            toast("日志是空的")
            return
        }
        try {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val dir = getExternalFilesDir(null) ?: filesDir
            val file = File(dir, "serial-log-$stamp.txt")
            val sb = StringBuilder()
            for (e in logEntries) {
                val dirLabel = if (e.isTx) "TX" else "RX"
                sb.append("${timeFmt.format(Date(e.timeMs))} $dirLabel> ")
                    .append(String(e.bytes, Charsets.UTF_8)).append('\n')
            }
            file.writeText(sb.toString(), Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "分享日志"))
            toast("已保存 ${file.name}")
        } catch (e: Exception) {
            toast("保存失败：${e.message}")
        }
    }

    // ============================================================ shortcuts

    private fun loadShortcuts(): MutableList<Pair<String, String>> {
        // v2 key: v1 defaults were START/STOP placeholders; protocol commands
        // confirmed 2026-12-13, so old saved defaults must not shadow them.
        val raw = prefs.getString("shortcuts_v2", null)
        val list = ArrayList<Pair<String, String>>()
        if (raw != null) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(o.getString("name") to o.getString("cmd"))
                }
                return list
            } catch (e: Exception) { /* fall through to defaults */ }
        }
        list.add("开报警" to "ALM_ON")
        list.add("关报警" to "ALM_OFF")
        list.add("雷达模式" to "MODE:RADAR")
        list.add("手动模式" to "MODE:MANUAL")
        return list
    }

    private fun saveShortcuts(list: List<Pair<String, String>>) {
        val arr = JSONArray()
        for ((name, cmd) in list) {
            arr.put(org.json.JSONObject().put("name", name).put("cmd", cmd))
        }
        prefs.edit().putString("shortcuts_v2", arr.toString()).apply()
    }

    private fun rebuildShortcuts() {
        shortcutRow.removeAllViews()
        val shortcuts = loadShortcuts()
        shortcuts.forEachIndexed { index, (name, cmd) ->
            val btn = makeButton(name) { sendCommand(cmd) }
            btn.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(4), dp(8), dp(4)) }
            btn.setOnLongClickListener {
                editShortcut(index)
                true
            }
            shortcutRow.addView(btn)
        }
        val addBtn = makeButton("＋ 快捷指令") { editShortcut(-1) }
        addBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(4), 0, dp(4)) }
        shortcutRow.addView(addBtn)
    }

    /** index = -1 adds a new shortcut; otherwise edits/deletes existing. */
    private fun editShortcut(index: Int) {
        val shortcuts = loadShortcuts()
        val existing = if (index in shortcuts.indices) shortcuts[index] else null
        val nameInput = EditText(this).apply {
            hint = "按钮名称"
            setText(existing?.first ?: "")
        }
        val cmdInput = EditText(this).apply {
            hint = "要发送的指令内容"
            setText(existing?.second ?: "")
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
            addView(nameInput)
            addView(cmdInput)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "添加快捷指令" else "编辑快捷指令")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val name = nameInput.text.toString().trim()
                val cmd = cmdInput.text.toString()
                if (name.isEmpty() || cmd.isEmpty()) {
                    toast("名称和指令都不能为空")
                    return@setPositiveButton
                }
                if (existing == null) shortcuts.add(name to cmd)
                else shortcuts[index] = name to cmd
                saveShortcuts(shortcuts)
                rebuildShortcuts()
            }
            .setNegativeButton("取消", null)
        if (existing != null) {
            builder.setNeutralButton("删除") { _, _ ->
                shortcuts.removeAt(index)
                saveShortcuts(shortcuts)
                rebuildShortcuts()
            }
        }
        builder.show()
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
