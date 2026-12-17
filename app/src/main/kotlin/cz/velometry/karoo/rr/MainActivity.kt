package cz.velometry.karoo.rr

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Nastavení: povolení Bluetooth a výběr pásu. Bez výběru se rozšíření při první jízdě připojí k prvnímu Polar H10
 * v dosahu (HrStrap.scanAndPick). Obyčejné View, bez Compose – obrazovka je jedna a jednoduchá.
 */
@SuppressLint("MissingPermission", "SetTextI18n")
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private var scan: ScanCallback? = null
    private lateinit var live: TextView
    /** Stav spojení s pásem po sekundách – bez něj nebylo vidět, zda se rozšíření k pásu opravdu připojilo. */
    private val tick = object : Runnable {
        override fun run() { showLive(); main.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        root.addView(TextView(this).apply { text = "Velometry RR"; textSize = 22f })
        root.addView(TextView(this).apply {
            text = "RR intervals from the chest strap into the FIT file. Pick your strap, then in Karoo Sensors → Search pair " +
                "\"Velometry RR\" (or keep the strap paired in Karoo over ANT+ – RR is recorded either way)."
            setPadding(0, pad / 2, 0, pad / 2)
        })
        status = TextView(this)
        root.addView(status)
        live = TextView(this).apply { setPadding(0, pad / 2, 0, pad / 2) }
        root.addView(live)
        root.addView(Button(this).apply { text = "Allow Bluetooth"; setOnClickListener { requestPermissions(BlePermissions.required, 1) } })
        root.addView(Button(this).apply { text = "Search for straps"; setOnClickListener { startScan() } })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        // dokud je obrazovka otevřená, drží pás i ona – spojení jde vyzkoušet i bez jízdy
        RrExtension.instance?.strap?.acquire("settings")
        main.post(tick)
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        RrExtension.instance?.strap?.release("settings")
        stopScan()
        super.onPause()
    }

    private fun showLive() {
        val ext = RrExtension.instance
        live.text = if (ext == null) {
            "Extension service not running – it starts with the Karoo ride app."
        } else {
            val s = ext.strap
            val state = if (s.connected) "connected over Bluetooth" else "not connected (searching…)"
            val hr = s.lastHr?.let { " · HR $it" } ?: ""
            val dfa = when (val r = ext.liveDfa.compute(android.os.SystemClock.elapsedRealtime())) {
                is LiveDfa.Result.Value -> "α1 %.2f".format(java.util.Locale.US, r.alpha1)
                is LiveDfa.Result.WarmingUp -> "α1 in %d:%02d".format(r.secondsLeft / 60, r.secondsLeft % 60)
                is LiveDfa.Result.TooFewBeats -> "α1: too few beats"
                is LiveDfa.Result.TooManyArtifacts -> "α1: artifacts %d %%".format(Math.round(r.artifactPct))
            }
            val why = if (s.connected) "" else "\nAttempts: ${s.attempts}, last problem: ${s.lastProblem ?: "–"}"
            "Strap: $state$hr$why\n$dfa\nUsed by: ${s.holderNames.joinToString().ifEmpty { "–" }}"
        }
    }

    private fun refresh() {
        val perm = if (BlePermissions.granted(this)) "Bluetooth allowed" else "Bluetooth NOT allowed – the strap cannot connect without it"
        val strap = StrapPrefs.address(this)?.let { "Strap: ${StrapPrefs.name(this) ?: "?"} ($it)" }
            ?: "No strap selected – the first Polar H10 in range will be used"
        status.text = "$perm\n$strap"
    }

    private fun startScan() {
        if (!BlePermissions.granted(this)) return requestPermissions(BlePermissions.required, 1)
        val scanner = getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        stopScan()
        list.removeAllViews()
        val seen = HashSet<String>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val address = result.device.address
                if (!seen.add(address)) return
                val name = result.scanRecord?.deviceName ?: result.device.name ?: "Strap"
                list.addView(Button(this@MainActivity).apply {
                    text = "$name\n$address"
                    gravity = Gravity.START
                    setOnClickListener {
                        StrapPrefs.save(this@MainActivity, address, name)
                        stopScan()
                        refresh()
                    }
                })
            }
        }
        scan = cb
        scanner.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(HrUuids.HR_SERVICE)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            cb,
        )
        status.text = "Searching for straps (20 s)… Put the strap on – it does not transmit without skin contact."
        main.postDelayed({ stopScan(); refresh() }, 20_000)
    }

    private fun stopScan() {
        val cb = scan ?: return
        scan = null
        runCatching { getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(cb) }
    }
}
