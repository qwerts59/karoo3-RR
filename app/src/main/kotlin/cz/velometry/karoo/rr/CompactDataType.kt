package cz.velometry.karoo.rr

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.UpdateGraphicConfig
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
import kotlin.math.min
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

    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        emitter.onNext(UpdateGraphicConfig(showHeader = false))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val live = if (config.preview) sample() else RideLive().also { l -> RrExtension.instance?.karooSystem?.let { l.subscribe(scope, it, full = false) } }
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

    /** Náhled v editoru stránky: ukázkové hodnoty a profil (stoupání 1,4 km, sjezd, zvlnění) – stejné jako návrh. */
    private fun sample(): RideLive = RideLive().apply {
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
        private val iconC = if (light) 0xFF3A3F4A.toInt() else 0xFFC9CED8.toInt()
        private val tileRes = if (light) R.drawable.tile_light else R.drawable.tile_dark
        // Návrh je kreslený pro šířku 480 px. Stránka Map dá poli na Karoo 3 jen ~čtvrtinu displeje (vlastní pole
        // Karoo tam jsou v jednom řádku a pod nimi tenký profil) – pak nízká varianta compact_short.xml: pět hodnot
        // v řádku (písmo 15 / 44 px, ~75 px) a pod nimi profil aspoň ~55 px; měřítko i podle výšky, ať se vše vejde.
        // Vysoká varianta (≥ 300 px) = návrh: dva řádky hodnot, profil s osou.
        private val density = context.resources.displayMetrics.density
        private val sW = config.viewSize.first / 480f
        private val tall = config.viewSize.second >= 300 * sW
        private val s = if (tall) sW else min(sW, max(0.4f, (config.viewSize.second - 8 * density) / 135f))

        fun snapshot(l: RideLive): Snapshot {
            val p = l.power
            val h = l.hr
            val along = l.along
            val profile = l.profile
            val showProfile = profile != null && along != null && l.onRoute
            val hint = if (along != null && l.onRoute) ClimbHint.of(along, l.climbs, profile) else null
            return Snapshot(
                // celé km/h – desetinné místo by v úzké dlaždici zbytečně zmenšilo písmo (přání vlastníka)
                speed = l.speed?.let { (it * 3.6).roundToInt().toString() } ?: "–",
                power = p?.roundToInt()?.toString() ?: "–",
                powerZone = p?.let { RideColors.zoneIndex(it, l.powerZones) },
                hr = h?.roundToInt()?.toString() ?: "–",
                hrZone = h?.let { RideColors.zoneIndex(it, l.hrZones) },
                hrZoneCount = l.hrZones.size,
                cadence = l.cadence?.roundToInt()?.toString() ?: "–",
                grade = l.grade?.let { fmt1(it) } ?: "–",
                gradeValue = l.grade,
                climb = when {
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
            val v = RemoteViews(context.packageName, if (tall) R.layout.compact_view else R.layout.compact_short)
            val tilePadH = px(if (tall) 10f else 4f)
            val tilePadV = px(if (tall) 6f else 3f)
            val labelSize = if (tall) 17f else 14f
            // nízká varianta: velikost čísel volí autoSize v rozvržení (co největší) – kód ji nenastavuje (0)
            val bigSize = if (tall) 50f else 0f
            val smallSize = if (tall) 40f else 0f
            v.setViewPadding(R.id.cf_root, px(if (tall) 4f else 2f), px(if (tall) 4f else 2f), px(if (tall) 4f else 2f), px(if (tall) 4f else 2f))
            for (id in intArrayOf(R.id.speed_tile, R.id.power_tile, R.id.hr_tile, R.id.cad_tile, R.id.grade_tile, R.id.cf_profile_tile)) {
                v.setInt(id, "setBackgroundResource", tileRes)
                v.setViewPadding(id, tilePadH, tilePadV, tilePadH, tilePadV)
            }
            for (id in intArrayOf(R.id.speed_label, R.id.power_label, R.id.hr_label, R.id.cad_label, R.id.grade_label,
                R.id.power_zone, R.id.hr_zone)) {
                text(v, id, null, mute, labelSize)
            }
            text(v, R.id.cf_climb, null, mute, if (tall) 17f else 14f)
            // nízká varianta: piktogramy místo popisků (popisky braly výšku číslům – přání vlastníka), světlé, ať jdou vidět
            if (!tall) for (id in intArrayOf(R.id.speed_icon, R.id.power_icon, R.id.hr_icon, R.id.cad_icon, R.id.grade_icon)) {
                v.setInt(id, "setColorFilter", iconC)
            }
            // velké hodnoty
            text(v, R.id.speed_value, sn.speed, ink, bigSize)
            val pz = sn.powerZone
            val pColor = pz?.let { RideColors.power(it, light) } ?: ink
            text(v, R.id.power_value, sn.power, pColor, bigSize)
            zone(v, R.id.power_zone, R.id.power_strip, pz, pColor, pz?.let { RideColors.powerFill(it) })
            val hz = sn.hrZone
            val hColor = hz?.let { RideColors.hr(it, sn.hrZoneCount, light) } ?: ink
            text(v, R.id.hr_value, sn.hr, hColor, bigSize)
            zone(v, R.id.hr_zone, R.id.hr_strip, hz, hColor, hz?.let { RideColors.hrFill(it, sn.hrZoneCount) })
            v.setViewVisibility(R.id.speed_strip, View.INVISIBLE)
            // menší hodnoty
            text(v, R.id.cad_value, sn.cadence, ink, smallSize)
            text(v, R.id.grade_value, sn.grade, sn.gradeValue?.let { RideColors.grade(it, light) } ?: ink, smallSize)
            // nízká varianta: desetinná část sklonu menší – celé číslo dostane víc místa (přání vlastníka)
            if (!tall && sn.grade.contains('.')) v.setTextViewText(R.id.grade_value, decimalsSmall(sn.grade))
            if (tall) text(v, R.id.grade_unit, null, mute, 22f)
            if (!tall) {
                // zóna jen barvou čísla – proužky pod čísly v nízké variantě nejsou (návrh proposal 2)
                for (id in intArrayOf(R.id.speed_strip, R.id.power_strip, R.id.hr_strip)) v.setViewVisibility(id, View.GONE)
                // čísla přes výšku dlaždice: řádek 1 = 98 dílů, řádek 2 = 80 dílů z výšky bez okrajů (rozvržení)
                val inner = config.viewSize.second - 2 * px(2f) - 2 * density
                val icon = 14 * density
                val row1 = inner * 98f / 178f - 2 * tilePadV - icon
                val row2 = inner * 80f / 178f - 2 * tilePadV - icon
                for (id in intArrayOf(R.id.speed_value, R.id.power_value, R.id.hr_value, R.id.cad_value)) Digits.fill(v, id, row1)
                Digits.fill(v, R.id.grade_value, row2)
            }
            // profil
            if (!tall && sn.bins == null) {
                v.setViewVisibility(R.id.cf_profile_tile, View.GONE)
            } else {
                // nízká varianta: text o stoupání by za jízdy nešel přečíst – vrchol ukazuje čárkovaná čára v profilu
                v.setViewVisibility(R.id.cf_climb, if (sn.climb == null || !tall) View.GONE else View.VISIBLE)
                sn.climb?.let { v.setTextViewText(R.id.cf_climb, it); v.setTextColor(R.id.cf_climb, ink) }
                // nízká varianta: text leží přes sloupce profilu – podklad v barvě dlaždice, ať je čitelný
                if (!tall) {
                    v.setInt(R.id.cf_climb, "setBackgroundColor", if (light) 0xDDEEF0F3.toInt() else 0xDD16181D.toInt())
                    v.setViewPadding(R.id.cf_climb, px(4f), 0, px(4f), px(1f))
                }
                val bins = sn.bins
                val showBars = bins != null
                v.setViewVisibility(R.id.cf_profile, if (showBars) View.VISIBLE else View.GONE)
                if (tall) v.setViewVisibility(R.id.cf_axis, if (showBars) View.VISIBLE else View.GONE)
                if (bins != null) {
                    if (sn.profileKey != bitmapKey || bitmap == null) {
                        bitmap = drawProfile(bins, sn.topAt)
                        bitmapKey = sn.profileKey
                    }
                    v.setImageViewBitmap(R.id.cf_profile, bitmap)
                    if (tall) for (id in intArrayOf(R.id.cf_axis1, R.id.cf_axis2, R.id.cf_axis3, R.id.cf_axis4, R.id.cf_axis5)) {
                        text(v, id, null, mute, 15f)
                    }
                }
            }
            return v
        }

        private fun zone(v: RemoteViews, labelId: Int, stripId: Int, zone: Int?, textColor: Int, fill: Int?) {
            v.setTextViewText(labelId, if (tall) zone?.let { "Z${it + 1}" } ?: "" else "")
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
            // nízká varianta nemá osu s popisky – jemné čárky na konci každého km
            if (!tall) {
                paint.color = mute
                paint.alpha = 140
                paint.strokeWidth = 1f
                for (k in 1 until (SPAN_M / 1000).toInt()) {
                    val x = (k * 1000.0 / SPAN_M * BITMAP_W).toFloat()
                    c.drawLine(x, 0f, x, BITMAP_H.toFloat(), paint)
                }
                paint.alpha = 255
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
            if (sizePx > 0f) v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_PX, sizePx * s)
        }

        private fun decimalsSmall(x: String): CharSequence {
            val i = x.indexOf('.')
            return SpannableString(x).apply { setSpan(RelativeSizeSpan(0.55f), i, x.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }

        private fun px(dpAt480: Float) = (dpAt480 * s).roundToInt()
        private fun fmt1(x: Double) = String.format(EN, "%.1f", x)
        private fun km(m: Double) = if (m < 1000) "${(m / 10).roundToInt() * 10} m" else String.format(EN, "%.1f km", m / 1000)
    }
}
