package cz.velometry.karoo.rr

import android.os.SystemClock
import android.util.Log
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.HttpResponseState
import io.hammerhead.karooext.models.OnHttpResponse
import io.hammerhead.karooext.models.OnLocationChanged
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.UserProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.cos

/**
 * Poslední hodnoty od Karoo pro jízdní pole (zapisují toky z [subscribe], čte vykreslování). Hodnoty jsou v jednotkách
 * Karoo (m/s, m, W, °C); chybějící = null, nic se nevymýšlí.
 */
class RideLive {
    @Volatile var speed: Double? = null
    @Volatile var avgSpeed: Double? = null
    @Volatile var power: Double? = null
    @Volatile var np: Double? = null
    @Volatile var avgPower: Double? = null
    @Volatile var hr: Double? = null
    @Volatile var cadence: Double? = null
    @Volatile var avgCadence: Double? = null
    @Volatile var grade: Double? = null
    @Volatile var distance: Double? = null
    @Volatile var ascent: Double? = null
    @Volatile var temperature: Double? = null
    @Volatile var heading: Double? = null
    @Volatile var lat: Double? = null
    @Volatile var lon: Double? = null
    @Volatile var toDestination: Double? = null
    @Volatile var onRoute: Boolean = true
    @Volatile var routeLength: Double? = null
    @Volatile var profile: RouteProfile? = null
    @Volatile var climbs: List<RouteClimb> = emptyList()
    @Volatile var powerZones: List<Pair<Int, Int>> = emptyList()
    @Volatile var hrZones: List<Pair<Int, Int>> = emptyList()
    @Volatile var ftp: Int? = null
    /** Váha jezdce z profilu Karoo (kg) – pro W/kg; bez zadané váhy null. */
    @Volatile var weight: Double? = null

    // trénink (jen trenažérová stránka, [subscribeWorkout]); časy v ms
    @Volatile var elapsed: Double? = null
    @Volatile var workoutStep: Int? = null
    @Volatile var workoutSteps: Int = 0
    @Volatile var stepRemain: Double? = null
    @Volatile var workoutRemain: Double? = null
    @Volatile var targetW: Double? = null
    @Volatile var targetMinW: Double? = null
    @Volatile var targetMaxW: Double? = null
    @Volatile var targetCadence: Double? = null

    /** Vzdálenost podél trasy = délka trasy − vzdálenost do cíle (jen na trase). */
    val along: Double? get() = routeLength?.let { len -> toDestination?.let { len - it } }

    fun climbHint(): ClimbHint? = along?.takeIf { onRoute }?.let { ClimbHint.of(it, climbs, profile) }

    /** Vítr vůči směru jízdy – jen s čerstvou předpovědí (do 30 min) a známým směrem. */
    fun wind(): RelativeWind? {
        val w = WindCache.current() ?: return null
        val h = heading ?: return null
        return RelativeWind.of(w.second, w.first, h)
    }

    /**
     * Odběr tréninku od Karoo: číslo kroku (od 0) a počet kroků, čas do konce kroku a tréninku (ms – u kroku ověřeno na
     * zařízení rozšířením karoo-maverick-hud), cíl výkonu a kadence aktuálního kroku, čas jízdy bez pauz (ms).
     * Počet kroků Karoo posílá nenulový jen s načteným tréninkem. Cíl 0 = krok bez cíle → null. Navíc NP, průměrný
     * výkon a kadence.
     */
    fun subscribeWorkout(scope: CoroutineScope, karoo: KarooSystemService) {
        fun dp(type: String, set: (Map<String, Double>?) -> Unit) = scope.launch {
            karoo.streamDataFlow(type).collect { s -> set((s as? StreamState.Streaming)?.dataPoint?.values) }
        }
        dp(DataType.Type.ELAPSED_TIME) { elapsed = it?.get(DataType.Field.ELAPSED_TIME) }
        // souhrny jízdy pro blok výkonu a kadenci (stránka trenažéru bere základ ze subscribe(full = false))
        dp(DataType.Type.NORMALIZED_POWER) { np = it?.get(DataType.Field.NORMALIZED_POWER) }
        dp(DataType.Type.AVERAGE_POWER) { avgPower = it?.get(DataType.Field.AVERAGE_POWER) }
        dp(DataType.Type.AVERAGE_CADENCE) { avgCadence = it?.get(DataType.Field.AVERAGE_CADENCE) }
        dp(DataType.Type.WORKOUT_INTERVAL_COUNT) {
            workoutSteps = it?.get(DataType.Field.WORKOUT_STEP_COUNT)?.toInt() ?: 0
            workoutStep = it?.get(DataType.Field.WORKOUT_CURRENT_STEP)?.toInt()
        }
        dp(DataType.Type.WORKOUT_REMAINING_INTERVAL_DURATION) { stepRemain = it?.get(DataType.Field.WORKOUT_TIME_TO_STEP_FINISH) }
        dp(DataType.Type.WORKOUT_REMAINING_TOTAL_DURATION) { workoutRemain = it?.get(DataType.Field.WORKOUT_REMAINING_TIME) }
        dp(DataType.Type.WORKOUT_POWER_TARGET) {
            targetW = it?.get(DataType.Field.WORKOUT_TARGET_VALUE)?.takeIf { v -> v > 0 }
            targetMinW = it?.get(DataType.Field.WORKOUT_TARGET_MIN_VALUE)?.takeIf { v -> v > 0 }
            targetMaxW = it?.get(DataType.Field.WORKOUT_TARGET_MAX_VALUE)?.takeIf { v -> v > 0 }
        }
        dp(DataType.Type.WORKOUT_CADENCE_TARGET) { targetCadence = it?.get(DataType.Field.WORKOUT_TARGET_VALUE)?.takeIf { v -> v > 0 } }
    }

    /** Odběr dat od Karoo; `basic` = jen hodnoty pole pod mapu, jinak i souhrny jízdy, poloha a vítr. */
    fun subscribe(scope: CoroutineScope, karoo: KarooSystemService, full: Boolean) {
        fun stream(type: String, field: String, set: (Double?) -> Unit) = scope.launch {
            karoo.streamDataFlow(type).collect { s -> set((s as? StreamState.Streaming)?.dataPoint?.values?.get(field)) }
        }
        stream(DataType.Type.SPEED, DataType.Field.SPEED) { speed = it }
        stream(DataType.Type.SMOOTHED_3S_AVERAGE_POWER, DataType.Field.SMOOTHED_3S_AVERAGE_POWER) { power = it }
        stream(DataType.Type.HEART_RATE, DataType.Field.HEART_RATE) { hr = it }
        stream(DataType.Type.CADENCE, DataType.Field.CADENCE) { cadence = it }
        stream(DataType.Type.ELEVATION_GRADE, DataType.Field.ELEVATION_GRADE) { grade = it }
        if (full) {
            stream(DataType.Type.AVERAGE_SPEED, DataType.Field.AVERAGE_SPEED) { avgSpeed = it }
            stream(DataType.Type.NORMALIZED_POWER, DataType.Field.NORMALIZED_POWER) { np = it }
            stream(DataType.Type.AVERAGE_POWER, DataType.Field.AVERAGE_POWER) { avgPower = it }
            stream(DataType.Type.AVERAGE_CADENCE, DataType.Field.AVERAGE_CADENCE) { avgCadence = it }
            stream(DataType.Type.DISTANCE, DataType.Field.DISTANCE) { distance = it }
            stream(DataType.Type.ELEVATION_GAIN, DataType.Field.ELEVATION_GAIN) { ascent = it }
            stream(DataType.Type.TEMPERATURE, DataType.Field.TEMPERATURE) { temperature = it }
            stream(DataType.Type.HEADING, DataType.Field.HEADING) { heading = it }
            scope.launch {
                karoo.consumerFlow<OnLocationChanged>().collect { lat = it.lat; lon = it.lng }
            }
            scope.launch { WindCache.keepFresh(this, karoo, this@RideLive) }
        }
        scope.launch {
            karoo.streamDataFlow(DataType.Type.DISTANCE_TO_DESTINATION).collect { s ->
                val dp = (s as? StreamState.Streaming)?.dataPoint
                toDestination = dp?.values?.get(DataType.Field.DISTANCE_TO_DESTINATION)
                // ON_ROUTE chybí = bereme jako na trase; 0 = mimo trasu (vzdálenost do cíle pak vede přes návrat na trasu)
                onRoute = dp?.values?.get(DataType.Field.ON_ROUTE)?.let { it != 0.0 } ?: true
            }
        }
        scope.launch {
            karoo.consumerFlow<OnNavigationState>().collect { ev ->
                when (val st = ev.state) {
                    is OnNavigationState.NavigationState.NavigatingRoute -> {
                        profile = st.routeElevationPolyline?.let { RouteProfile.decode(it) }
                        routeLength = st.routeDistance
                        climbs = st.climbs.map { RouteClimb(it.startDistance, it.length, it.grade, it.totalElevation) }
                    }
                    is OnNavigationState.NavigationState.NavigatingToDestination -> {
                        val p = st.elevationPolyline?.let { RouteProfile.decode(it) }
                        profile = p
                        routeLength = p?.length
                        climbs = st.climbs.map { RouteClimb(it.startDistance, it.length, it.grade, it.totalElevation) }
                    }
                    else -> {
                        profile = null
                        routeLength = null
                        climbs = emptyList()
                    }
                }
            }
        }
        scope.launch {
            karoo.consumerFlow<UserProfile>().collect { u ->
                powerZones = u.powerZones.map { it.min to it.max }
                hrZones = u.heartRateZones.map { it.min to it.max }
                ftp = u.ftp.takeIf { it > 0 }
                weight = u.weight.toDouble().takeIf { it > 20.0 }
            }
        }
    }
}

/**
 * Aktuální vítr z Open-Meteo přes HTTP Karoo (telefon / Wi-Fi). Jedna hodnota pro celý proces; obnova po 15 min nebo po
 * posunu o víc než 3 km. Posílá se jen poloha zaokrouhlená na ≈ 1 km ([WindRequest]). Bez spojení vítr chybí („–“).
 */
object WindCache {
    private const val TAG = "VelometryRR"
    private const val REFRESH_MS = 15 * 60_000L
    private const val MAX_AGE_MS = 30 * 60_000L

    @Volatile private var value: Pair<Double, Double>? = null // km/h, odkud fouká (°)
    @Volatile private var at = 0L
    @Volatile private var atLat = 0.0
    @Volatile private var atLon = 0.0

    fun current(): Pair<Double, Double>? = value?.takeIf { SystemClock.elapsedRealtime() - at < MAX_AGE_MS }

    suspend fun keepFresh(scope: CoroutineScope, karoo: KarooSystemService, live: RideLive) {
        while (scope.isActive) {
            val la = live.lat
            val lo = live.lon
            if (la != null && lo != null) {
                val age = SystemClock.elapsedRealtime() - at
                if (value == null || age > REFRESH_MS || movedKm(la, lo) > 3.0) {
                    fetch(karoo, la, lo)?.let {
                        value = it
                        at = SystemClock.elapsedRealtime()
                        atLat = la
                        atLon = lo
                    }
                }
            }
            delay(if (value == null) 30_000L else 60_000L)
        }
    }

    private fun movedKm(la: Double, lo: Double): Double {
        val dy = (la - atLat) * 111.0
        val dx = (lo - atLon) * 111.0 * cos(Math.toRadians(la))
        return abs(dx) + abs(dy)
    }

    private suspend fun fetch(karoo: KarooSystemService, lat: Double, lon: Double): Pair<Double, Double>? {
        val done = CompletableDeferred<Pair<Double, Double>?>()
        val id = karoo.addConsumer<OnHttpResponse>(
            OnHttpResponse.MakeHttpRequest("GET", WindRequest.url(lat, lon), waitForConnection = false),
            onError = { done.complete(null) },
            onComplete = { if (!done.isCompleted) done.complete(null) },
        ) { ev ->
            val st = ev.state
            if (st is HttpResponseState.Complete) {
                val body = st.body?.toString(Charsets.UTF_8)
                if (st.statusCode != 200 || body == null) Log.w(TAG, "wind: HTTP ${st.statusCode} ${st.error}")
                done.complete(if (st.statusCode == 200 && body != null) WindRequest.parse(body) else null)
            }
        }
        val r = withTimeoutOrNull(30_000L) { done.await() }
        karoo.removeConsumer(id)
        return r
    }
}
