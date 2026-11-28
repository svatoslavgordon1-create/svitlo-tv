package io.github.svatoslavgordon1create.svitlotv

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The two LED sticks (MELK-OC21, ELK-BLEDOM protocol) as seen from the TV.
 * Colour frames are "newest wins": while a write is in flight only the latest frame is kept.
 */
@SuppressLint("MissingPermission")
object Sticks {
    class Stick(val address: String, var name: String) {
        @Volatile var gatt: BluetoothGatt? = null
        @Volatile var ch: BluetoothGattCharacteristic? = null
        @Volatile var ready = false
        @Volatile var pending: ByteArray? = null
        @Volatile var busySince = 0L
        @Volatile var wanted = true
        var retries = 0
    }

    private val SERVICES = listOf("fff0" to "fff3", "ffe0" to "ffe1", "ffd5" to "ffd9")
    private fun uuid(s: String): UUID = UUID.fromString("0000$s-0000-1000-8000-00805f9b34fb")

    val sticks = CopyOnWriteArrayList<Stick>()
    @Volatile var onChange: (() -> Unit)? = null
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())

    fun init(ctx: Context) {
        if (!::app.isInitialized) app = ctx.applicationContext
    }

    private val adapter get() = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private val prefs get() = app.getSharedPreferences("svitlo_tv", Context.MODE_PRIVATE)

    fun bluetoothOn(): Boolean = adapter?.isEnabled == true
    fun readyCount() = sticks.count { it.ready }

    fun statusText(): String {
        if (!bluetoothOn()) return "Bluetooth вимкнений"
        if (sticks.isEmpty()) return "Палки не вибрані"
        return sticks.joinToString("   ") { s ->
            (if (s.ready) "● " else "○ ") + s.name + (if (s.ready) "" else " (підключаюсь…)")
        }
    }

    private fun changed() = main.post { onChange?.invoke() }

    /** Scan for ~6 s, remember every LED stick found and connect to them. */
    fun scanAndConnect(onDone: (Int) -> Unit) {
        val ad = adapter
        val scanner = ad?.bluetoothLeScanner
        if (ad == null || !ad.isEnabled || scanner == null) { onDone(-1); return }
        val found = LinkedHashMap<String, String>()
        val fff0 = ParcelUuid(uuid("fff0"))
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                val n = (r.scanRecord?.deviceName ?: r.device.name ?: "").trim()
                val u = n.uppercase()
                val svc = r.scanRecord?.serviceUuids ?: emptyList()
                if (u.startsWith("MELK") || u.startsWith("ELK") || u.contains("BLEDOM") || u.startsWith("LEDBLE") ||
                    u.contains("OC21") || svc.contains(fff0)) {
                    found[r.device.address] = n.ifEmpty { "Палка" }
                }
            }
        }
        try { scanner.startScan(cb) } catch (e: Exception) { onDone(-1); return }
        main.postDelayed({
            try { scanner.stopScan(cb) } catch (_: Exception) {}
            if (found.isNotEmpty()) {
                disconnectAll()
                prefs.edit().putString("sticks", found.entries.joinToString(";") { it.key + "|" + it.value }).apply()
                connectSaved()
            }
            onDone(found.size)
        }, 6000)
    }

    fun hasSaved() = !prefs.getString("sticks", "").isNullOrBlank()

    fun connectSaved() {
        val saved = prefs.getString("sticks", "") ?: ""
        for (entry in saved.split(";").filter { it.contains("|") }) {
            val (addr, name) = entry.split("|", limit = 2)
            val s = sticks.firstOrNull { it.address == addr } ?: Stick(addr, name).also { sticks += it }
            s.wanted = true
            if (s.gatt == null) connect(s)
        }
        changed()
    }

    /** Swap which stick is "left" and which is "right". */
    fun swap() {
        if (sticks.size >= 2) {
            val a = sticks[0]; val b = sticks[1]
            sticks[0] = b; sticks[1] = a
            prefs.edit().putString("sticks", sticks.joinToString(";") { it.address + "|" + it.name }).apply()
            changed()
        }
    }

    private fun connect(s: Stick) {
        val ad = adapter ?: return
        val dev: BluetoothDevice = try { ad.getRemoteDevice(s.address) } catch (_: Exception) { return }
        s.gatt = if (Build.VERSION.SDK_INT >= 23) dev.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE)
                 else dev.connectGatt(app, false, callback)
        changed()
    }

    fun disconnectAll() {
        for (s in sticks) {
            s.wanted = false
            s.ready = false
            try { s.gatt?.disconnect(); s.gatt?.close() } catch (_: Exception) {}
            s.gatt = null
        }
        sticks.clear()
        changed()
    }

    private fun byGatt(g: BluetoothGatt) = sticks.firstOrNull { it.address == g.device.address }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            val s = byGatt(g) ?: return
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) } catch (_: Exception) {}
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                s.ready = false
                s.busySince = 0
                try { g.close() } catch (_: Exception) {}
                s.gatt = null
                changed()
                if (s.wanted) {
                    // the stick dropped: try again with growing pauses
                    s.retries++
                    main.postDelayed({ if (s.wanted && s.gatt == null) connect(s) }, minOf(15000L, 1500L * s.retries))
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val s = byGatt(g) ?: return
            for ((sv, c) in SERVICES) {
                val ch = g.getService(uuid(sv))?.getCharacteristic(uuid(c))
                if (ch != null) {
                    s.ch = ch
                    s.ready = true
                    s.retries = 0
                    write(s, POWER_ON)
                    changed()
                    return
                }
            }
            g.disconnect()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            val s = byGatt(g) ?: return
            s.busySince = 0
            pump(s)
        }
    }

    private val POWER_ON = byteArrayOf(0x7e, 0x07, 0x04, 0xff.toByte(), 0x00, 0x01, 0x02, 0x01, 0xef.toByte())

    /** Colour for stick [index] (0 = left, 1 = right). Values 0..255. */
    fun setColor(index: Int, r: Int, g: Int, b: Int) {
        val s = sticks.getOrNull(index) ?: return
        s.pending = byteArrayOf(0x7e, 0x07, 0x05, 0x03, r.toByte(), g.toByte(), b.toByte(), 0x10, 0xef.toByte())
        pump(s)
    }

    private fun pump(s: Stick) {
        if (!s.ready) return
        val now = SystemClock.elapsedRealtime()
        if (s.busySince != 0L && now - s.busySince < 200) return
        val b = s.pending ?: return
        s.pending = null
        write(s, b)
    }

    private fun write(s: Stick, bytes: ByteArray) {
        val g = s.gatt ?: return
        val ch = s.ch ?: return
        val noResp = ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val type = if (noResp) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        s.busySince = SystemClock.elapsedRealtime()
        val ok = try {
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(ch, bytes, type) == BluetoothGatt.GATT_SUCCESS
            else @Suppress("DEPRECATION") run {
                ch.writeType = type
                ch.value = bytes
                g.writeCharacteristic(ch)
            }
        } catch (_: Exception) { false }
        if (!ok) s.busySince = 0
    }
}
