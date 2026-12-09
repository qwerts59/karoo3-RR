package cz.velometry.karoo.rr

import android.os.SystemClock
import android.util.Log
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.extension.KarooExtension
import io.hammerhead.karooext.internal.Emitter
import io.hammerhead.karooext.models.BatteryStatus
import io.hammerhead.karooext.models.ConnectionStatus
import io.hammerhead.karooext.models.DataPoint
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.DeveloperField
import io.hammerhead.karooext.models.Device
import io.hammerhead.karooext.models.DeviceEvent
import io.hammerhead.karooext.models.FieldValue
import io.hammerhead.karooext.models.FitEffect
import io.hammerhead.karooext.models.ManufacturerInfo
import io.hammerhead.karooext.models.OnBatteryStatus
import io.hammerhead.karooext.models.OnConnectionStatus
import io.hammerhead.karooext.models.OnDataPoint
import io.hammerhead.karooext.models.OnManufacturerInfo
import io.hammerhead.karooext.models.OnStreamState
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.WriteToRecordMesg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Rozšíření Karoo: RR intervaly z hrudního pásu (Polar H10) do souboru FIT jízdy.
 *
 *  - **Snímač tepu** (`scansDevices`): v Senzory → Hledat se objeví „Velometry RR“. Spárovaný dává Karoo tep z pásu přes
 *    BLE tohoto rozšíření – pás pak nemusí být v Karoo spárovaný zvlášť (H10 má omezený počet spojení BLE).
 *  - **Zápis do FIT** (`fitFile`): po celou jízdu jednou za sekundu zapíše do zprávy `record` údery, které od minula přišly
 *    (protokol [RrFitProtocol]). Funguje i bez spárovaného snímače – pás se pak připojí jen kvůli RR a tep může Karoo brát
 *    z H10 přes ANT+.
 *  - **Datové pole** „RR údery“: kolik úderů se v jízdě zapsalo (kontrola, že záznam běží).
 *  - **Datové pole** „DFA α1“: živá hodnota z posledních 2 min úderů ([DfaDataType], výpočet [LiveDfa] = Velometry).
 *  - **Datové pole** „Velometry map strip“: kompaktní pole pod mapu ([CompactDataType]).
 *  - **Datové pole** „Velometry ride page“: hlavní jízdní stránka přes celou stránku ([RidePageDataType]).
 *  - **Datové pole** „Velometry trainer page“: trenažérová stránka s náhledem tréninku ([TrainerDataType]).
 *
 * Texty na Karoo jsou anglicky (rozhodnutí vlastníka 2026-12-09); komentáře a dokumentace česky.
 *
 * Údery mimo záznam (pauza, jízda neběží) se zahodí; mezera v pořadových číslech je ve FIT vidět. Nic se nedopočítává.
 */
class RrExtension : KarooExtension(EXTENSION_ID, BuildConfig.VERSION_NAME) {
    companion object {
        const val EXTENSION_ID = "velometry-rr"
        private const val TAG = "VelometryRR"
        private const val SENSOR_UID = "velometry-rr-hr"

        /** Instance služby pro datové pole (běží ve stejném procesu). */
        @Volatile var instance: RrExtension? = null
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var karooSystem: KarooSystemService
        private set
    lateinit var strap: HrStrap
        private set
    val batcher = RrBatcher()
    val liveDfa = LiveDfa()

    @Volatile private var recording = false

    override val types by lazy { listOf(RrBeatsDataType(extension), DfaDataType(extension), CompactDataType(extension), RidePageDataType(extension), TrainerDataType(extension)) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        strap = HrStrap(this)
        // údery z pásu do fronty zápisu – i když zrovna nikdo nezapisuje (fronta má strop a v pauze se vyprázdní)
        strap.addListener(object : HrStrap.Listener {
            override fun onMeasurement(m: HeartRateMeasurement) {
                if (m.rrMs.isEmpty()) return
                batcher.add(m.rrMs)
                // živé DFA jen s kontaktem pásu s kůží – údery bez kontaktu jsou šum; chybějící údery LiveDfa pozná
                // podle mezery a započte jako artefakty
                if (m.contact != false) liveDfa.add(m.rrMs, SystemClock.elapsedRealtime())
            }
        })
        karooSystem = KarooSystemService(this)
        karooSystem.connect { connected -> Log.i(TAG, "Karoo System: $connected") }
    }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        strap.release("sensor")
        strap.release("fit")
        karooSystem.disconnect()
        super.onDestroy()
    }

    // --- virtuální snímač tepu ---

    override fun startScan(emitter: Emitter<Device>) {
        val job = scope.launch {
            delay(500)
            emitter.onNext(Device(extension, SENSOR_UID, listOf(DataType.Source.HEART_RATE), getString(R.string.sensor_name)))
        }
        emitter.setCancellable { job.cancel() }
    }

    override fun connectDevice(uid: String, emitter: Emitter<DeviceEvent>) {
        if (uid != SENSOR_UID) return
        emitter.onNext(OnConnectionStatus(ConnectionStatus.SEARCHING))
        val listener = object : HrStrap.Listener {
            override fun onState(connected: Boolean) {
                emitter.onNext(OnConnectionStatus(if (connected) ConnectionStatus.CONNECTED else ConnectionStatus.SEARCHING))
            }

            override fun onDeviceName(name: String?) {
                emitter.onNext(OnManufacturerInfo(ManufacturerInfo(manufacturer = name?.substringBefore(' '), modelNumber = name)))
            }

            override fun onBattery(percent: Int) {
                emitter.onNext(OnBatteryStatus(BatteryStatus.fromPercentage(percent)))
            }

            override fun onMeasurement(m: HeartRateMeasurement) {
                // pás bez kontaktu s kůží posílá nesmysly – Karoo dostane tep jen s kontaktem (nebo když ho pás nehlásí)
                if (m.contact == false || m.hr <= 0) return
                emitter.onNext(
                    OnDataPoint(DataPoint(DataType.Source.HEART_RATE, mapOf(DataType.Field.HEART_RATE to m.hr.toDouble()), SENSOR_UID)),
                )
            }
        }
        strap.addListener(listener)
        if (strap.connected) listener.onState(true)
        strap.acquire("sensor")
        emitter.setCancellable {
            strap.removeListener(listener)
            strap.release("sensor")
        }
    }

    // --- zápis RR do FIT ---

    private val developerFields: Map<RrFitProtocol.Field, DeveloperField> by lazy {
        RrFitProtocol.ALL.associateWith { DeveloperField(it.number, it.baseType, it.name, it.units) }
    }

    override fun startFit(emitter: Emitter<FitEffect>) {
        Log.i(TAG, "startFit")
        batcher.discardPending()
        batcher.resetWritten()
        strap.acquire("fit")
        val stateJob = scope.launch {
            karooSystem.consumerFlow<RideState>().collect { state ->
                recording = state is RideState.Recording
                if (!recording) batcher.discardPending()
            }
        }
        // Takt = změna celé sekundy uplynulého času jízdy, tedy stejný takt, jakým Karoo zapisuje `record` (1 Hz).
        // Dvě dávky v jedné sekundě by se mohly přepsat – proto jen jedna dávka na sekundu; případnou ztrátu pozná
        // Velometry podle pořadových čísel.
        val tickJob = scope.launch {
            karooSystem.streamDataFlow(DataType.Type.ELAPSED_TIME)
                .mapNotNull { (it as? StreamState.Streaming)?.dataPoint?.singleValue?.let { ms -> (ms / 1000).toLong() } }
                .distinctUntilChanged()
                .collect {
                    if (!recording) {
                        batcher.discardPending()
                        return@collect
                    }
                    val values = RrFitProtocol.values(batcher.take()).map { (f, v) -> FieldValue(developerFields.getValue(f), v) }
                    emitter.onNext(WriteToRecordMesg(values))
                }
        }
        emitter.setCancellable {
            Log.i(TAG, "stopFit, zapsáno ${batcher.written()} úderů")
            stateJob.cancel()
            tickJob.cancel()
            recording = false
            batcher.discardPending()
            strap.release("fit")
        }
    }
}

/** Datové pole „RR údery“ – počet úderů zapsaných do FIT v této jízdě; bez spojení s pásem „hledám“. */
class RrBeatsDataType(extension: String) : DataTypeImpl(extension, "rr-beats") {
    override fun startStream(emitter: Emitter<StreamState>) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            while (isActive) {
                val ext = RrExtension.instance
                if (ext == null || !ext.strap.connected) {
                    emitter.onNext(StreamState.Searching)
                } else {
                    emitter.onNext(
                        StreamState.Streaming(DataPoint(dataTypeId, mapOf(DataType.Field.SINGLE to ext.batcher.written().toDouble()))),
                    )
                }
                delay(1000)
            }
        }
        emitter.setCancellable { scope.cancel() }
    }
}

// Pomocné toky nad posluchači KarooSystemService (vzor: ukázkové rozšíření karoo-ext).

fun KarooSystemService.streamDataFlow(dataTypeId: String): Flow<StreamState> = callbackFlow {
    val id = addConsumer(OnStreamState.StartStreaming(dataTypeId)) { event: OnStreamState -> trySend(event.state) }
    awaitClose { removeConsumer(id) }
}

inline fun <reified T : io.hammerhead.karooext.models.KarooEvent> KarooSystemService.consumerFlow(): Flow<T> = callbackFlow {
    val id = addConsumer<T> { trySend(it) }
    awaitClose { removeConsumer(id) }
}
