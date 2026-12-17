package cz.velometry.karoo.rr

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/** UUID standardní služby Heart Rate a souvisejících charakteristik (Bluetooth SIG Assigned Numbers). */
object HrUuids {
    val HR_SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
    val HR_MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
    val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}

object BlePermissions {
    val required: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun granted(context: Context): Boolean =
        required.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
}

/** Uložený pás (adresa BLE a název pro zobrazení). */
object StrapPrefs {
    private const val FILE = "velometry_rr"
    private const val KEY_ADDRESS = "strap_address"
    private const val KEY_NAME = "strap_name"

    fun address(context: Context): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_ADDRESS, null)

    fun name(context: Context): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_NAME, null)

    fun save(context: Context, address: String, name: String?) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_ADDRESS, address).putString(KEY_NAME, name).apply()
    }
}

/**
 * Připojení k hrudnímu pásu přes standardní službu Heart Rate (0x180D) – Polar H10 i jiné pásy s RR v BLE.
 *
 * Proč ne Polar SDK (jako velovigil-karoo): stačí veřejná charakteristika 0x2A37, není potřeba spárování (bonding),
 * jehož výzva na Karoo zůstane neviditelná a spojení pak každých ~37 s spadne, ani RxJava a balík z JitPacku.
 *
 * Pás drží připojený, dokud ho někdo potřebuje ([acquire] / [release]): virtuální snímač tepu pro Karoo a zápis do FIT
 * jízdy. Po výpadku se znovu připojuje s rostoucí prodlevou (2 s → 30 s). Vše na hlavním vlákně (Handler), callbacky
 * GATT přicházejí z vlákna Binderu a přeposílají se na něj.
 */
@SuppressLint("MissingPermission") // oprávnění se ověřuje v [start] přes BlePermissions.granted
class HrStrap(context: Context) {
    interface Listener {
        fun onState(connected: Boolean) {}
        fun onMeasurement(m: HeartRateMeasurement) {}
        fun onBattery(percent: Int) {}
        fun onDeviceName(name: String?) {}
    }

    companion object {
        private const val TAG = "VelometryRR.Strap"
        private const val SCAN_TIMEOUT_MS = 30_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val FIND_TIMEOUT_MS = 12_000L
        private const val CONNECT_TIMEOUT_MS = 20_000L
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val holders = HashSet<String>()
    /**
     * Značka jen pro odložené pokusy (opakované připojení, konec hledání). [stop] smí rušit jen je – dřív rušil všechny
     * zprávy hlavního vlákna, a tím i čekající [acquire]: stránka, kterou Karoo zavřelo a hned otevřelo jinou (release +
     * acquire těsně po sobě), tak pás odpojila natrvalo a pole psalo „searching for strap“ (na zařízení 2026-12-17).
     */
    private val timers = Any()
    private var gatt: BluetoothGatt? = null
    private var scanning: ScanCallback? = null
    private var backoffMs = 2_000L
    @Volatile var connected = false
        private set
    @Volatile var lastHr: Int? = null
        private set
    /** Pro obrazovku nastavení: poslední potíž se spojením a počet pokusů o připojení. */
    @Volatile var lastProblem: String? = null
        private set
    @Volatile var attempts = 0
        private set

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)

    /** [who] potřebuje pás (např. „sensor“, „fit“); první držitel spustí připojení. */
    fun acquire(who: String) = main.post {
        val wasIdle = holders.isEmpty()
        synchronized(holders) { holders += who }
        if (wasIdle) start()
    }

    /** [who] pás už nepotřebuje; poslední držitel spojení ukončí. */
    fun release(who: String) = main.post {
        synchronized(holders) { holders -= who }
        if (holders.isEmpty()) stop()
    }

    private fun start() {
        if (!BlePermissions.granted(app)) {
            Log.w(TAG, "chybí oprávnění Bluetooth – otevřete aplikaci Velometry RR a povolte je")
            return
        }
        val address = StrapPrefs.address(app)
        if (address != null) findAndConnect(address) else scanAndPick()
    }

    private fun stop() {
        main.removeCallbacksAndMessages(timers)
        stopScan()
        gatt?.let { runCatching { it.disconnect() }; runCatching { it.close() } }
        gatt = null
        setConnected(false)
        backoffMs = 2_000L
    }

    /** Bez uloženého pásu: první pás s Heart Rate, přednostně Polar H10 (do [SCAN_TIMEOUT_MS]). */
    private fun scanAndPick() {
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val scanner = adapter.bluetoothLeScanner ?: return retryLater()
        val found = LinkedHashMap<String, String?>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name
                found.putIfAbsent(result.device.address, name)
                if (name?.contains("H10", ignoreCase = true) == true) main.post { pick(result.device.address, name) }
            }
        }
        scanning = cb
        scanner.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(HrUuids.HR_SERVICE)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            cb,
        )
        later(SCAN_TIMEOUT_MS) {
            if (scanning === cb) {
                val first = found.entries.firstOrNull()
                if (first != null) pick(first.key, first.value) else { stopScan(); retryLater() }
            }
        }
    }

    private fun pick(address: String, name: String?) {
        if (scanning == null) return
        stopScan()
        Log.i(TAG, "vybrán pás $name ($address)")
        StrapPrefs.save(app, address, name)
        connect(address)
    }

    private fun stopScan() {
        val cb = scanning ?: return
        scanning = null
        runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(cb) }
    }

    /**
     * Uložený pás nejdřív vyhledá a připojí se k nalezenému zařízení. Přímé `getRemoteDevice(adresa).connectGatt` na
     * Karoo 3 opakovaně selhávalo, i když hledání v aplikaci pás vidělo (2026-12-17) – Android se k zařízení, které
     * v tomto běhu nezahlédl, často nepřipojí (status 133). Když se pás do [FIND_TIMEOUT_MS] neozve, zkusí se i tak
     * přímé připojení.
     */
    private fun findAndConnect(address: String) {
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) { problem("Bluetooth is off"); return retryLater() }
        val scanner = adapter.bluetoothLeScanner ?: return connect(address)
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                main.post { if (scanning === this) { stopScan(); connectDevice(result.device) } }
            }
            override fun onScanFailed(errorCode: Int) {
                main.post { if (scanning === this) { stopScan(); problem("scan failed ($errorCode)"); connect(address) } }
            }
        }
        scanning = cb
        runCatching {
            scanner.startScan(
                listOf(ScanFilter.Builder().setDeviceAddress(address).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                cb,
            )
        }.onFailure { scanning = null; problem("scan error: ${it.message}"); return connect(address) }
        later(FIND_TIMEOUT_MS) {
            if (scanning === cb) { stopScan(); problem("strap not seen in scan"); connect(address) }
        }
    }

    private fun connect(address: String) {
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) { problem("Bluetooth is off"); return retryLater() }
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
            ?: run { problem("invalid address"); return }
        connectDevice(device)
    }

    private fun connectDevice(device: BluetoothDevice) {
        attempts++
        Log.i(TAG, "připojuji ${device.address} (pokus $attempts)")
        val g = runCatching { device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
        if (g == null) { problem("connectGatt failed"); return retryLater() }
        gatt = g
        // pojistka: připojení, které se nikdy neozve, by jinak drželo `gatt` a další pokusy by se nespustily
        later(CONNECT_TIMEOUT_MS) {
            if (gatt === g && !connected) {
                problem("connection timeout")
                runCatching { g.disconnect() }; runCatching { g.close() }
                gatt = null
                retryLater()
            }
        }
    }

    private fun problem(what: String) {
        Log.w(TAG, what)
        lastProblem = what
    }

    private fun retryLater() {
        if (holders.isEmpty()) return
        val delay = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        later(delay) { if (holders.isNotEmpty() && gatt == null && scanning == null) start() }
    }

    private fun later(delayMs: Long, block: () -> Unit) {
        main.postAtTime(Runnable { block() }, timers, SystemClock.uptimeMillis() + delayMs)
    }

    /** Pro obrazovku nastavení: kdo pás drží (prázdné = nikdo ho nepotřebuje, nepřipojuje se). */
    val holderNames: List<String> get() = synchronized(holders) { holders.sorted() }

    private fun setConnected(value: Boolean) {
        if (connected == value) return
        connected = value
        if (!value) lastHr = null
        listeners.forEach { it.onState(value) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (g !== gatt) { runCatching { g.close() }; return@post }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    backoffMs = 2_000L
                    listeners.forEach { it.onDeviceName(g.device.name) }
                    g.discoverServices()
                } else {
                    problem(if (connected) "disconnected (status $status)" else "connect failed (status $status)")
                    runCatching { g.close() }
                    gatt = null
                    setConnected(false)
                    retryLater()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                val ch = g.getService(HrUuids.HR_SERVICE)?.getCharacteristic(HrUuids.HR_MEASUREMENT)
                val cccd = ch?.getDescriptor(HrUuids.CCCD)
                if (ch == null || cccd == null) {
                    problem("no Heart Rate service on the device")
                    g.disconnect()
                    return@post
                }
                g.setCharacteristicNotification(ch, true)
                writeDescriptor(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (d.uuid != HrUuids.CCCD) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) { problem("notifications refused (status $status)"); g.disconnect(); return@post }
                setConnected(true)
                // operace GATT jdou po jedné – baterie až po zapnutí oznámení
                g.getService(HrUuids.BATTERY_SERVICE)?.getCharacteristic(HrUuids.BATTERY_LEVEL)?.let { g.readCharacteristic(it) }
            }
        }

        // Android 12 a starší
        @Deprecated("Android 13+ volá variantu s hodnotou")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) onValue(c.uuid, c.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            onValue(c.uuid, value)
        }

        @Deprecated("Android 13+ volá variantu s hodnotou")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33 && status == BluetoothGatt.GATT_SUCCESS) onValue(c.uuid, c.value ?: return)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) onValue(c.uuid, value)
        }
    }

    /** Volá se z vlákna Binderu – posluchači musí být vláknově bezpeční (RrBatcher je). */
    private fun onValue(uuid: UUID, value: ByteArray) {
        when (uuid) {
            HrUuids.HR_MEASUREMENT -> HeartRateMeasurementParser.parse(value)?.let { m ->
                lastHr = m.hr
                listeners.forEach { it.onMeasurement(m) }
            }
            HrUuids.BATTERY_LEVEL -> value.firstOrNull()?.let { b ->
                val pct = b.toInt() and 0xFF
                listeners.forEach { it.onBattery(pct) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray) {
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, value)
        } else {
            d.value = value
            g.writeDescriptor(d)
        }
    }
}
