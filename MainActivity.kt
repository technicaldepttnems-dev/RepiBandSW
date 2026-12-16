package com.repi.test

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.*
import java.text.SimpleDateFormat
import java.util.*

/**
 * App test BLE cho đồng hồ Repi:
 *  1. Quét thiết bị (lọc theo tên, mặc định "repi")
 *  2. Kết nối GATT, liệt kê service/characteristic
 *  3. Chạm vào characteristic để: đọc / bật notify / chọn làm đích ghi
 *  4. Ghi dữ liệu hex vào characteristic đã chọn
 *  5. Log toàn bộ gói tin
 */
@SuppressLint("MissingPermission")
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? by lazy {
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }

    private var scanning = false
    private var gatt: BluetoothGatt? = null
    private var selected: BluetoothGattCharacteristic? = null

    private val found = LinkedHashMap<String, ScanResult>()
    private val rows = ArrayList<String>()
    private val chars = ArrayList<BluetoothGattCharacteristic>()
    private var showingChars = false

    private lateinit var filterEt: EditText
    private lateinit var hexEt: EditText
    private lateinit var statusTv: TextView
    private lateinit var logTv: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var listView: ListView
    private lateinit var listAdapter: ArrayAdapter<String>
    private lateinit var scanBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (adapter == null) log("Thiết bị không có Bluetooth")
        requestPerms()
    }

    // ---------------------------------------------------------------- UI
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(24), dp(12), dp(12))
        }
        statusTv = TextView(this).apply { text = "Chưa kết nối"; textSize = 16f; setTypeface(null, Typeface.BOLD) }
        root.addView(statusTv)

        filterEt = EditText(this).apply {
            hint = "Lọc tên thiết bị (để trống = hiện tất cả)"
            setText("repi")
            setSingleLine()
        }
        root.addView(filterEt)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scanBtn = Button(this).apply { text = "Quét"; setOnClickListener { toggleScan() } }
        val discBtn = Button(this).apply { text = "Ngắt kết nối"; setOnClickListener { disconnect() } }
        val clrBtn = Button(this).apply { text = "Xoá log"; setOnClickListener { logTv.text = "" } }
        listOf(scanBtn, discBtn, clrBtn).forEach {
            btnRow.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(btnRow)

        listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        listView = ListView(this).apply {
            adapter = listAdapter
            setOnItemClickListener { _, _, pos, _ -> onRowClick(pos) }
        }
        root.addView(listView, LinearLayout.LayoutParams(-1, 0, 1f))

        val writeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hexEt = EditText(this).apply {
            hint = "Hex để ghi, vd: 01 02 FF"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setSingleLine()
        }
        val writeBtn = Button(this).apply { text = "Ghi"; setOnClickListener { doWrite() } }
        writeRow.addView(hexEt, LinearLayout.LayoutParams(0, -2, 1f))
        writeRow.addView(writeBtn)
        root.addView(writeRow)

        logTv = TextView(this).apply { textSize = 11f; typeface = Typeface.MONOSPACE }
        logScroll = ScrollView(this).apply { addView(logTv) }
        root.addView(logScroll, LinearLayout.LayoutParams(-1, 0, 1.2f))

        setContentView(root)
    }

    private fun log(msg: String) = ui.post {
        val t = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        logTv.append("$t $msg\n")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun status(s: String) = ui.post { statusTv.text = s }

    private fun refreshRows(list: List<String>) = ui.post {
        rows.clear(); rows.addAll(list); listAdapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------- Permissions
    private fun requestPerms() {
        val need = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun hasPerms(): Boolean {
        val need = if (Build.VERSION.SDK_INT >= 31)
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        return need.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    // -------------------------------------------------------------- Scan
    private val scanCb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            val name = r.scanRecord?.deviceName ?: r.device.name ?: ""
            val f = filterEt.text.toString().trim()
            if (f.isNotEmpty() && !name.contains(f, ignoreCase = true)) return
            val isNew = !found.containsKey(r.device.address)
            found[r.device.address] = r
            if (isNew) log("Thấy: ${name.ifEmpty { "(không tên)" }} ${r.device.address} RSSI ${r.rssi}")
            if (!showingChars) refreshRows(found.values.sortedByDescending { it.rssi }.map {
                val n = it.scanRecord?.deviceName ?: it.device.name ?: "(không tên)"
                "$n\n${it.device.address}   RSSI ${it.rssi} dBm"
            })
        }
        override fun onScanFailed(code: Int) = log("Quét lỗi, code=$code")
    }

    private fun toggleScan() {
        if (scanning) { stopScan(); return }
        if (!hasPerms()) { requestPerms(); log("Chưa cấp quyền Bluetooth"); return }
        val ad = adapter
        if (ad == null || !ad.isEnabled) { log("Hãy bật Bluetooth (và Vị trí nếu Android ≤ 11)"); return }
        showingChars = false
        found.clear(); refreshRows(emptyList())
        ad.bluetoothLeScanner.startScan(
            null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb
        )
        scanning = true; scanBtn.text = "Dừng"; log("Bắt đầu quét…")
        ui.postDelayed({ if (scanning) stopScan() }, 20_000)
    }

    private fun stopScan() {
        if (!scanning) return
        adapter?.bluetoothLeScanner?.stopScan(scanCb)
        scanning = false; ui.post { scanBtn.text = "Quét" }; log("Dừng quét (${found.size} thiết bị)")
    }

    // ----------------------------------------------------------- Connect
    private fun onRowClick(pos: Int) {
        if (!showingChars) {
            val dev = found.values.sortedByDescending { it.rssi }.getOrNull(pos)?.device ?: return
            stopScan()
            log("Kết nối ${dev.address}…"); status("Đang kết nối…")
            gatt?.close()
            gatt = if (Build.VERSION.SDK_INT >= 23)
                dev.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE)
            else dev.connectGatt(this, false, gattCb)
        } else {
            val c = chars.getOrNull(pos) ?: return
            charMenu(c)
        }
    }

    private fun charMenu(c: BluetoothGattCharacteristic) {
        val p = c.properties
        val opts = ArrayList<String>(); val acts = ArrayList<() -> Unit>()
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) { opts += "Đọc"; acts += { gatt?.readCharacteristic(c) } }
        if (p and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
            opts += "Bật notify"; acts += { enableNotify(c, true) }
            opts += "Tắt notify"; acts += { enableNotify(c, false) }
        }
        if (p and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            opts += "Chọn làm đích ghi"; acts += { selected = c; log("Đích ghi: ${c.uuid}"); status("Đích ghi: ${c.uuid.toString().take(8)}") }
        }
        if (opts.isEmpty()) return
        android.app.AlertDialog.Builder(this).setTitle(c.uuid.toString())
            .setItems(opts.toTypedArray()) { _, i -> acts[i]() }.show()
    }

    private fun enableNotify(c: BluetoothGattCharacteristic, on: Boolean) {
        val g = gatt ?: return
        g.setCharacteristicNotification(c, on)
        val d = c.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
        if (d == null) { log("Không có CCCD"); return }
        val indicate = c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 &&
                c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0
        val v = when {
            !on -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            indicate -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            else -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v)
        else { @Suppress("DEPRECATION") d.value = v; @Suppress("DEPRECATION") g.writeDescriptor(d) }
        log("${if (on) "Bật" else "Tắt"} notify ${c.uuid}")
    }

    private fun doWrite() {
        val c = selected ?: run { log("Chưa chọn characteristic để ghi"); return }
        val hex = hexEt.text.toString().replace(Regex("[^0-9A-Fa-f]"), "")
        if (hex.isEmpty() || hex.length % 2 != 0) { log("Hex không hợp lệ"); return }
        val bytes = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val g = gatt ?: return
        val noResp = c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0
        val type = if (noResp) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                   else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, bytes, type)
        else {
            @Suppress("DEPRECATION") c.writeType = type
            @Suppress("DEPRECATION") c.value = bytes
            @Suppress("DEPRECATION") g.writeCharacteristic(c)
        }
        log("TX → ${hexOf(bytes)}")
    }

    private fun disconnect() {
        gatt?.disconnect(); log("Ngắt kết nối")
    }

    private fun hexOf(b: ByteArray?) = b?.joinToString(" ") { "%02X".format(it) } ?: ""

    private fun propsOf(p: Int): String {
        val l = ArrayList<String>()
        if (p and 0x02 != 0) l += "R"
        if (p and 0x08 != 0) l += "W"
        if (p and 0x04 != 0) l += "WNR"
        if (p and 0x10 != 0) l += "N"
        if (p and 0x20 != 0) l += "I"
        return l.joinToString("/")
    }

    // -------------------------------------------------------------- GATT
    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, st: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                log("Đã kết nối (status=$st). Khám phá service…"); status("Đã kết nối ${g.device.address}")
                if (Build.VERSION.SDK_INT >= 21) g.requestMtu(247) else g.discoverServices()
            } else {
                log("Mất kết nối (status=$st)"); status("Chưa kết nối")
                g.close(); selected = null
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, st: Int) {
            log("MTU=$mtu"); g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, st: Int) {
            chars.clear(); val out = ArrayList<String>()
            for (s in g.services) {
                log("Service ${s.uuid}")
                for (c in s.characteristics) {
                    chars += c
                    out += "${c.uuid}\n  svc ${s.uuid.toString().take(8)}  [${propsOf(c.properties)}]"
                    log("  Char ${c.uuid} [${propsOf(c.properties)}]")
                }
            }
            showingChars = true
            refreshRows(out)
        }

        @Deprecated("old API")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, st: Int) {
            if (Build.VERSION.SDK_INT < 33) log("RX ${c.uuid.toString().take(8)} ← ${hexOf(c.value)}  \"${String(c.value ?: ByteArray(0)).filter { it.code in 32..126 }}\"")
        }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray, st: Int) {
            log("RX ${c.uuid.toString().take(8)} ← ${hexOf(v)}  \"${String(v).filter { it.code in 32..126 }}\"")
        }

        @Deprecated("old API")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) log("NOTIFY ${c.uuid.toString().take(8)} ← ${hexOf(c.value)}")
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray) {
            log("NOTIFY ${c.uuid.toString().take(8)} ← ${hexOf(v)}")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, st: Int) {
            log("Ghi ${if (st == BluetoothGatt.GATT_SUCCESS) "OK" else "lỗi status=$st"}")
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, st: Int) {
            log("CCCD ${if (st == BluetoothGatt.GATT_SUCCESS) "OK" else "lỗi status=$st"}")
        }
    }

    override fun onDestroy() {
        stopScan(); gatt?.close(); super.onDestroy()
    }

    @Deprecated("back")
    override fun onBackPressed() {
        if (showingChars) {
            disconnect(); showingChars = false
            refreshRows(found.values.map { "${it.device.name ?: "(không tên)"}\n${it.device.address}" })
        } else super.onBackPressed()
    }
}
