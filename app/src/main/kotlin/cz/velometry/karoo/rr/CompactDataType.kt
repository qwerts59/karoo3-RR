package cz.velometry.karoo.rr

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.UpdateGraphicConfig
import io.hammerhead.karooext.models.UserProfile
import io.hammerhead.karooext.models.ViewConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Datové pole „Velometry map strip“ (texty rozšíření jsou anglicky – rozhodnutí vlastníka 2026-12-09) – kompaktní pole na stránku s mapou (návrh: artefakt „Velometry RR – jízdní stránka
 * Karoo“, deska Mapa). Rychlost, výkon 3 s a tep v barvě zóny z profilu jezdce v Karoo, kadence, sklon v barvě sklonu
 * a profil trasy na dalších 5 km po 100 m obarvený sklonem, nad ním zbytek stoupání („vrchol za …“) nebo další stoupání.
 *
 * Data bere od Karoo (streamy vestavěných typů, `OnNavigationState`, `UserProfile`) – nic se nevymýšlí: chybějící hodnota
 * = „–“, profil jen při navigaci po trase a na trase. Vzdálenost podél trasy = délka trasy − vzdálenost do cíle.
 *
 * Šetrnost k baterii: pohled se překreslí jen při změně zobrazeného obsahu (nejvýš 1× za s – limit karoo-ext), obrázek
 * profilu jen při posunu o 25 m nebo změně trasy; malý obrázek (sloupce, žádný text) roztáhne ImageView.
 */
class CompactDataType(extension: String) : DataTypeImpl(extension, TYPE_ID) {
    companion object {
        const val TYPE_ID = "kompakt-mapa"
        private val EN = Locale.US
        private const val SPAN_M = 5000.0
        private const val STEP_M = 100.0
        private const val BITMAP_W = 250
        private const val BITMAP_H = 64
    }

    /** Poslední hodnoty od Karoo (zapisují toky, čte vykreslování). */
    private class Live {
        @Volatile var speed: Double? = null
        @Volatile var power: Double? = null
        @Volatile var hr: Double? = null
        @Volatile var cadence: Double? = null
        @Volatile var grade: Double? = null
        @Volatile var toDestination: Double? = null
        @Volatile var onRoute: Boolean = true
        @Volatile var routeLength: Double? = null
        @Volatile var profile: RouteProfile? = null
        @Volatile var climbs: List<RouteClimb> = emptyList()
        @Volatile var powerZones: List<Pair<Int, Int>> = emptyList()
        @Volatile var hrZones: List<Pair<Int, Int>> = emptyList()
    }

    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        emitter.onNext(UpdateGraphicConfig(showHeader = false))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val live = if (config.preview) sample() else Live().also { subscribe(scope, it) }
        val renderer = Renderer(context, config)
        scope.launch {
            var last: Snapshot? = null
            while (isActive) {
                // chyba jednoho snímku nesmí zastavit pole (smyčka by skončila a pole zůstalo prázdné)
                try {
                    val snap = renderer.snapshot(live)
                    if (snap != last) {
                        emitter.updateView(renderer.render(snap))
                        last = snap
                    }
                } catch (e: Exception) {
                    Log.e("VelometryRR", "map strip render", e)
                }
                delay(1000)
            }
        }
        emitter.setCancellable { scope.cancel() }
    }

    private fun subscribe(scope: CoroutineScope, live: Live) {
        val karoo = RrExtension.instance?.karooSystem ?: return
        fun stream(type: String, field: String? = null, set: (Double?) -> Unit) = scope.launch {
            karoo.streamDataFlow(type).collect { s ->
                set((s as? StreamState.Streaming)?.dataPoint?.let { dp -> if (field != null) dp.values[field] else dp.singleValue })
            }
        }
        stream(DataType.Type.SPEED, DataType.Field.SPEED) { live.speed = it }
        stream(DataType.Type.SMOOTHED_3S_AVERAGE_POWER, DataType.Field.SMOOTHED_3S_AVERAGE_POWER) { live.power = it }
        stream(DataType.Type.HEART_RATE, DataType.Field.HEART_RATE) { live.hr = it }
        stream(DataType.Type.CADENCE, DataType.Field.CADENCE) { live.cadence = it }
        stream(DataType.Type.ELEVATION_GRADE, DataType.Field.ELEVATION_GRADE) { live.grade = it }
        scope.launch {
            karoo.streamDataFlow(DataType.Type.DISTANCE_TO_DESTINATION).collect { s ->
                val dp = (s as? StreamState.Streaming)?.dataPoint
                live.toDestination = dp?.values?.get(DataType.Field.DISTANCE_TO_DESTINATION)
                // ON_ROUTE chybí = bereme jako na trase; 0 = mimo trasu (vzdálenost do cíle pak vede přes návrat na trasu)
                live.onRoute = dp?.values?.get(DataType.Field.ON_ROUTE)?.let { it != 0.0 } ?: true
            }
        }
        scope.launch {
            karoo.consumerFlow<OnNavigationState>().collect { ev ->
                when (val st = ev.state) {
                    is OnNavigationState.NavigationState.NavigatingRoute -> {
                        val p = st.routeElevationPolyline?.let { RouteProfile.decode(it) }
                        live.profile = p
                        live.routeLength = st.routeDistance
                        live.climbs = st.climbs.map { RouteClimb(it.startDistance, it.length, it.grade, it.totalElevation) }
                    }
                    is OnNavigationState.NavigationState.NavigatingToDestination -> {
                        val p = st.elevationPolyline?.let { RouteProfile.decode(it) }
                        live.profile = p
                        live.routeLength = p?.length
                        live.climbs = st.climbs.map { RouteClimb(it.startDistance, it.length, it.grade, it.totalElevation) }
                    }
                    else -> {
                        live.profile = null
                        live.routeLength = null
                        live.climbs = emptyList()
                    }
                }
            }
        }
        scope.launch {
            karoo.consumerFlow<UserProfile>().collect { u ->
                live.powerZones = u.powerZones.map { it.min to it.max }
                live.hrZones = u.heartRateZones.map { it.min to it.max }
            }
        }
    }

    /** Náhled v editoru stránky: ukázkové hodnoty a profil (stoupání 1,4 km, sjezd, zvlnění) – stejné jako návrh. */
    private fun sample(): Live = Live().apply {
        speed = 32.4 / 3.6; power = 268.0; hr = 154.0; cadence = 88.0; grade = 6.8
        powerZones = listOf(0 to 140, 141 to 190, 191 to 225, 226 to 270, 271 to 310, 311 to 380, 381 to 2500)
        hrZones = listOf(0 to 120, 121 to 140, 141 to 150, 151 to 165, 166 to 220)
        val grades = doubleArrayOf(5.5, 6.2, 6.8, 7.4, 8.1, 9.3, 8.6, 7.2, 6.9, 7.8, 6.1, 5.4, 4.2, 3.0,
            -2.0, -4.5, -6.0, -5.2, -3.8, -2.0, -1.0, 0.5, 1.2, 2.4, 3.1, 2.2, 1.0, 0.4, -0.8, -1.5,
            -2.2, -1.0, 0.8, 2.6, 4.4, 5.2, 4.8, 3.6, 2.0, 1.2, 0.6, 0.2, -0.4, -1.2, -0.6, 0.8, 1.9, 2.8, 3.4, 2.5)
        val d = DoubleArray(grades.size + 1) { it * STEP_M }
        val e = DoubleArray(grades.size + 1)
        e[0] = 420.0
        for (k in grades.indices) e[k + 1] = e[k] + grades[k]
        profile = RouteProfile.of(d, e)
        routeLength = d.last()
        toDestination = d.last()
        climbs = listOf(RouteClimb(0.0, 1400.0, 6.9, 96.0))
    }

    /** Co je na displeji – porovnává se, aby se nepřekreslovalo zbytečně. */
    private data class Snapshot(
        val speed: String, val power: String, val powerZone: Int?, val hr: String, val hrZone: Int?, val hrZoneCount: Int,
        val cadence: String, val grade: String, val gradeValue: Double?,
        val climb: String?, val profileKey: Long?, val bins: List<RouteProfile.Bin?>?, val topAt: Double?,
    )

    private class Renderer(private val context: Context, private val config: ViewConfig) {
        private val light = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_NO
        private val ink = if (light) 0xFF111318.toInt() else 0xFFF4F5F7.toInt()
        private val mute = if (light) 0xFF5B6170.toInt() else 0xFF9AA1AE.toInt()
        private val tileRes = if (light) R.drawable.tile_light else R.drawable.tile_dark
        // návrh je kreslený pro šířku 480 px; pole jiné šířky se zmenší / zvětší poměrem
        private val s = config.viewSize.first / 480f
        private val tall = config.viewSize.second >= 200 * s

        fun snapshot(l: Live): Snapshot {
            val p = l.power
            val h = l.hr
            val along = l.routeLength?.let { len -> l.toDestination?.let { len - it } }
            val profile = l.profile
            val showProfile = tall && profile != null && along != null && l.onRoute
            val hint = if (along != null && l.onRoute) ClimbHint.of(along, l.climbs, profile) else null
            return Snapshot(
                speed = l.speed?.let { fmt1(it * 3.6) } ?: "–",
                power = p?.roundToInt()?.toString() ?: "–",
                powerZone = p?.let { RideColors.zoneIndex(it, l.powerZones) },
                hr = h?.roundToInt()?.toString() ?: "–",
                hrZone = h?.let { RideColors.zoneIndex(it, l.hrZones) },
                hrZoneCount = l.hrZones.size,
                cadence = l.cadence?.roundToInt()?.toString() ?: "–",
                grade = l.grade?.let { fmt1(it) } ?: "–",
                gradeValue = l.grade,
                climb = when {
                    !tall -> null
                    profile == null || along == null -> context.getString(R.string.compact_no_route)
                    !l.onRoute -> context.getString(R.string.compact_off_route)
                    hint is ClimbHint.ToTop -> hint.elevation?.let { context.getString(R.string.compact_to_top, km(hint.distance), it.roundToInt()) }
                        ?: context.getString(R.string.compact_to_top_no_elev, km(hint.distance))
                    hint is ClimbHint.Next -> context.getString(R.string.compact_next_climb, km(hint.distance), fmt1(hint.grade), km(hint.length))
                    else -> null
                },
                // obrázek profilu jen po 25 m posunu (a při změně trasy)
                profileKey = if (showProfile) (along!! / 25.0).toLong() * 31 + System.identityHashCode(profile) else null,
                bins = if (showProfile) profile!!.ahead(along!!, SPAN_M, STEP_M) else null,
                topAt = (hint as? ClimbHint.ToTop)?.let { it.topAt - along!! },
            )
        }

        private var bitmapKey: Long? = null
        private var bitmap: Bitmap? = null

        fun render(sn: Snapshot): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.compact_view)
            val pad = px(8f)
            val tilePadH = px(10f)
            val tilePadV = px(6f)
            v.setViewPadding(R.id.cf_root, px(4f), px(4f), px(4f), px(4f))
            for (id in intArrayOf(R.id.speed_tile, R.id.power_tile, R.id.hr_tile, R.id.cad_tile, R.id.grade_tile, R.id.cf_profile_tile)) {
                v.setInt(id, "setBackgroundResource", tileRes)
                v.setViewPadding(id, tilePadH, tilePadV, tilePadH, tilePadV)
            }
            for (id in intArrayOf(R.id.speed_label, R.id.power_label, R.id.hr_label, R.id.cad_label, R.id.grade_label,
                R.id.power_zone, R.id.hr_zone, R.id.cf_climb)) {
                text(v, id, null, mute, 17f)
            }
            // velké hodnoty
            text(v, R.id.speed_value, sn.speed, ink, 50f)
            val pz = sn.powerZone
            val pColor = pz?.let { RideColors.power(it, light) } ?: ink
            text(v, R.id.power_value, sn.power, pColor, 50f)
            zone(v, R.id.power_zone, R.id.power_strip, pz, pColor, pz?.let { RideColors.powerFill(it) })
            val hz = sn.hrZone
            val hColor = hz?.let { RideColors.hr(it, sn.hrZoneCount, light) } ?: ink
            text(v, R.id.hr_value, sn.hr, hColor, 50f)
            zone(v, R.id.hr_zone, R.id.hr_strip, hz, hColor, hz?.let { RideColors.hrFill(it, sn.hrZoneCount) })
            v.setViewVisibility(R.id.speed_strip, View.INVISIBLE)
            // menší hodnoty
            text(v, R.id.cad_value, sn.cadence, ink, 40f)
            text(v, R.id.grade_value, sn.grade, sn.gradeValue?.let { RideColors.grade(it, light) } ?: ink, 40f)
            text(v, R.id.grade_unit, null, mute, 22f)
            // profil
            if (!tall) {
                v.setViewVisibility(R.id.cf_profile_tile, View.GONE)
            } else {
                v.setViewVisibility(R.id.cf_climb, if (sn.climb == null) View.GONE else View.VISIBLE)
                sn.climb?.let { v.setTextViewText(R.id.cf_climb, it); v.setTextColor(R.id.cf_climb, ink) }
                val bins = sn.bins
                val showBars = bins != null
                v.setViewVisibility(R.id.cf_profile, if (showBars) View.VISIBLE else View.GONE)
                v.setViewVisibility(R.id.cf_axis, if (showBars) View.VISIBLE else View.GONE)
                if (bins != null) {
                    if (sn.profileKey != bitmapKey || bitmap == null) {
                        bitmap = drawProfile(bins, sn.topAt)
                        bitmapKey = sn.profileKey
                    }
                    v.setImageViewBitmap(R.id.cf_profile, bitmap)
                    for (id in intArrayOf(R.id.cf_axis1, R.id.cf_axis2, R.id.cf_axis3, R.id.cf_axis4, R.id.cf_axis5)) {
                        text(v, id, null, mute, 15f)
                    }
                }
            }
            v.setViewPadding(R.id.cf_row2, 0, pad / 2, 0, 0)
            return v
        }

        private fun zone(v: RemoteViews, labelId: Int, stripId: Int, zone: Int?, textColor: Int, fill: Int?) {
            v.setTextViewText(labelId, zone?.let { "Z${it + 1}" } ?: "")
            v.setTextColor(labelId, textColor)
            if (fill == null) {
                v.setViewVisibility(stripId, View.INVISIBLE)
            } else {
                v.setViewVisibility(stripId, View.VISIBLE)
                v.setInt(stripId, "setBackgroundColor", fill)
            }
        }

        /** Sloupce po 100 m, výška = výška terénu na konci úseku (měřítko z okna), barva = sklon úseku. */
        private fun drawProfile(bins: List<RouteProfile.Bin?>, topAt: Double?): Bitmap {
            val bmp = Bitmap.createBitmap(BITMAP_W, BITMAP_H, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val elevs = bins.mapNotNull { it?.endElevation }
            if (elevs.isEmpty()) return bmp
            val lo = elevs.min()
            // měřítko nejméně 40 m, ať rovina nevypadá jako hory
            val hi = max(elevs.max(), lo + 40.0)
            val n = bins.size
            val w = BITMAP_W.toFloat() / n
            bins.forEachIndexed { i, b ->
                if (b == null) return@forEachIndexed
                val frac = ((b.endElevation - lo) / (hi - lo)).toFloat()
                val h = BITMAP_H * (0.14f + 0.86f * frac)
                paint.color = RideColors.gradeFill(b.grade)
                c.drawRect(i * w + 0.5f, BITMAP_H - h, (i + 1) * w - 0.5f, BITMAP_H.toFloat(), paint)
            }
            // vrchol stoupání čárkovaně, poloha jezdce plnou čarou vlevo
            paint.color = mute
            paint.strokeWidth = 2f
            if (topAt != null && topAt in 0.0..SPAN_M) {
                val x = (topAt / SPAN_M * BITMAP_W).toFloat()
                paint.pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f)
                c.drawLine(x, 0f, x, BITMAP_H.toFloat(), paint)
                paint.pathEffect = null
            }
            paint.color = ink
            paint.strokeWidth = 3f
            c.drawLine(1.5f, 0f, 1.5f, BITMAP_H.toFloat(), paint)
            return bmp
        }

        private fun text(v: RemoteViews, id: Int, value: String?, color: Int, sizePx: Float) {
            if (value != null) v.setTextViewText(id, value)
            v.setTextColor(id, color)
            v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_PX, sizePx * s)
        }

        private fun px(dpAt480: Float) = (dpAt480 * s).roundToInt()
        private fun fmt1(x: Double) = String.format(EN, "%.1f", x)
        private fun km(m: Double) = if (m < 1000) "${(m / 10).roundToInt() * 10} m" else String.format(EN, "%.1f km", m / 1000)
    }
}
