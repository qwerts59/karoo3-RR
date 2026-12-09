package cz.velometry.karoo.rr

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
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
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Datové pole „Velometry ride page“ – hlavní jízdní stránka přes celou stránku (návrh: artefakt „Velometry RR – jízdní
 * stránka Karoo“, deska Tmavý / Světlý motiv). Rychlost s průměrem, výkon 3 s se zónou, % FTP, NP a průměrem, tep se zónou,
 * kadence s průměrem, sklon (se zbytkem stoupání při navigaci), vítr vůči směru jízdy, vzdálenost, nastoupáno, teplota.
 *
 * Vítr: Karoo ho rozšířením nedává – stahuje se z Open-Meteo přes HTTP Karoo ([WindCache], poloha zaokrouhlená na ≈ 1 km,
 * jen když je pole zobrazené). Je to předpověď pro 10 m nad zemí, ne měření; bez spojení „–“.
 * Překresluje se jen při změně zobrazeného obsahu (nejvýš 1× za s).
 */
class RidePageDataType(extension: String) : DataTypeImpl(extension, TYPE_ID) {
    companion object {
        const val TYPE_ID = "jizdni-stranka"
        private val EN = Locale.US
    }

    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        emitter.onNext(UpdateGraphicConfig(showHeader = false))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val live = if (config.preview) sample() else RideLive().also { l ->
            RrExtension.instance?.karooSystem?.let { l.subscribe(scope, it, full = true) }
        }
        val r = Renderer(context, config, preview = config.preview)
        scope.launch {
            var last: Snap? = null
            while (isActive) {
                try {
                    val sn = r.snap(live)
                    if (sn != last) {
                        emitter.updateView(r.render(sn))
                        last = sn
                    }
                } catch (e: Exception) {
                    Log.e("VelometryRR", "ride page render", e)
                }
                delay(1000)
            }
        }
        emitter.setCancellable { scope.cancel() }
    }

    private fun sample() = RideLive().apply {
        speed = 32.4 / 3.6; avgSpeed = 28.9 / 3.6; power = 268.0; np = 241.0; avgPower = 212.0; ftp = 280
        hr = 154.0; cadence = 88.0; avgCadence = 86.0; grade = 6.8; distance = 47_300.0; ascent = 812.0; temperature = 18.0
        powerZones = listOf(0 to 154, 155 to 210, 211 to 252, 253 to 294, 295 to 336, 337 to 420, 421 to 2500)
        hrZones = listOf(0 to 120, 121 to 140, 141 to 150, 151 to 165, 166 to 220)
    }

    private data class Snap(
        val speed: String, val avgSpeed: String,
        val power: String, val pZone: Int?, val pZones: Int, val ftpPct: Int?, val powerSub: String,
        val hr: String, val hZone: Int?, val hZones: Int,
        val cad: String, val cadAvg: String,
        val grade: String, val gradeV: Double?, val climb: String?,
        val windSpeed: String, val windRel: Double?, val windText: String, val windKind: RelativeWind.Kind?,
        val dist: String, val asc: String, val temp: String,
    )

    private class Renderer(private val ctx: Context, private val config: ViewConfig, private val preview: Boolean) {
        private val light = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_NO
        private val ink = if (light) 0xFF111318.toInt() else 0xFFF4F5F7.toInt()
        private val mute = if (light) 0xFF5B6170.toInt() else 0xFF9AA1AE.toInt()
        private val line = if (light) 0xFFD5D8DE.toInt() else 0xFF2C3038.toInt()
        private val windC = if (light) 0xFF1D4ED8.toInt() else 0xFF60A5FA.toInt()
        private val tileRes = if (light) R.drawable.tile_light else R.drawable.tile_dark
        // návrh 480 × 720 px; měřítko podle menšího z poměrů, ať se vše vejde
        private val s = min(config.viewSize.first / 480f, config.viewSize.second / 720f)

        fun snap(l: RideLive): Snap {
            val p = l.power
            val pz = p?.let { RideColors.zoneIndex(it, l.powerZones) }
            val h = l.hr
            val hint = l.climbHint() as? ClimbHint.ToTop
            val w = if (preview) RelativeWind.of(35.0, 14.0, 0.0) else l.wind()
            return Snap(
                speed = l.speed?.let { f1(it * 3.6) } ?: "–",
                avgSpeed = l.avgSpeed?.let { f1(it * 3.6) } ?: "–",
                power = p?.roundToInt()?.toString() ?: "–",
                pZone = pz, pZones = l.powerZones.size,
                ftpPct = if (p != null) l.ftp?.let { (p / it * 100).roundToInt() } else null,
                powerSub = ctx.getString(R.string.page_power_sub, l.np?.roundToInt()?.toString() ?: "–", l.avgPower?.roundToInt()?.toString() ?: "–"),
                hr = h?.roundToInt()?.toString() ?: "–",
                hZone = h?.let { RideColors.zoneIndex(it, l.hrZones) }, hZones = l.hrZones.size,
                cad = l.cadence?.roundToInt()?.toString() ?: "–",
                cadAvg = ctx.getString(R.string.page_cad_avg, l.avgCadence?.roundToInt()?.toString() ?: "–"),
                grade = l.grade?.let { f1(it) } ?: "–", gradeV = l.grade,
                climb = hint?.let { hh -> hh.elevation?.let { ctx.getString(R.string.page_climb, km(hh.distance), it.roundToInt()) } ?: km(hh.distance) },
                windSpeed = w?.speed?.roundToInt()?.toString() ?: "–",
                windRel = w?.relative,
                windText = when (w?.kind) {
                    null -> ctx.getString(R.string.page_no_wind)
                    RelativeWind.Kind.HEAD -> ctx.getString(R.string.page_headwind, w!!.headwind.roundToInt())
                    RelativeWind.Kind.TAIL -> ctx.getString(R.string.page_tailwind, abs(w!!.headwind).roundToInt())
                    RelativeWind.Kind.CROSS_LEFT -> ctx.getString(R.string.page_cross_left)
                    RelativeWind.Kind.CROSS_RIGHT -> ctx.getString(R.string.page_cross_right)
                    RelativeWind.Kind.CALM -> ctx.getString(R.string.page_calm)
                },
                windKind = w?.kind,
                dist = l.distance?.let { f1(it / 1000) } ?: "–",
                asc = l.ascent?.roundToInt()?.toString() ?: "–",
                temp = l.temperature?.roundToInt()?.toString() ?: "–",
            )
        }

        fun render(sn: Snap): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.ride_page)
            v.setViewPadding(R.id.rp_root, px(8f), px(8f), px(8f), px(8f))
            for (id in intArrayOf(R.id.rp_speed_tile, R.id.rp_power_tile, R.id.rp_hr_tile, R.id.rp_cad_tile, R.id.rp_grade_tile,
                R.id.rp_wind_tile, R.id.rp_dist_tile, R.id.rp_asc_tile, R.id.rp_temp_tile)) {
                v.setInt(id, "setBackgroundResource", tileRes)
                v.setViewPadding(id, px(14f), px(10f), px(14f), px(10f))
            }
            // popisky
            lab(v, R.id.rp_speed_label, R.string.compact_speed)
            lab(v, R.id.rp_speed_avg_label, R.string.page_avg)
            lab(v, R.id.rp_power_label, R.string.compact_power)
            lab(v, R.id.rp_hr_label, R.string.compact_hr)
            lab(v, R.id.rp_cad_label, R.string.compact_cadence)
            lab(v, R.id.rp_grade_label, R.string.compact_grade)
            lab(v, R.id.rp_wind_label, R.string.page_wind)
            lab(v, R.id.rp_dist_label, R.string.page_distance)
            lab(v, R.id.rp_asc_label, R.string.page_ascent)
            lab(v, R.id.rp_temp_label, R.string.page_temp)
            // rychlost
            t(v, R.id.rp_speed, sn.speed, ink, 80f)
            t(v, R.id.rp_speed_unit, "km/h", mute, 30f)
            t(v, R.id.rp_speed_avg, sn.avgSpeed, mute, 52f)
            // výkon
            val pz = sn.pZone
            t(v, R.id.rp_power, sn.power, pz?.let { RideColors.power(it, light) } ?: ink, 76f)
            t(v, R.id.rp_power_unit, "W", mute, 30f)
            t(v, R.id.rp_power_sub, sn.powerSub, mute, 21f)
            if (pz != null) {
                t(v, R.id.rp_power_badge, sn.ftpPct?.let { ctx.getString(R.string.page_badge, pz + 1, it) } ?: "Z${pz + 1}", 0xFF111318.toInt(), 19f)
                v.setInt(R.id.rp_power_badge, "setBackgroundColor", RideColors.powerFill(pz))
                v.setViewPadding(R.id.rp_power_badge, px(8f), px(2f), px(8f), px(2f))
                v.setViewVisibility(R.id.rp_power_badge, View.VISIBLE)
            } else {
                v.setViewVisibility(R.id.rp_power_badge, View.INVISIBLE)
            }
            val nP = if (sn.pZones > 0) sn.pZones else 7
            v.setImageViewBitmap(R.id.rp_power_bar, zoneBar(nP, pz) { RideColors.powerFill(it) })
            val zl = intArrayOf(R.id.rp_pz1, R.id.rp_pz2, R.id.rp_pz3, R.id.rp_pz4, R.id.rp_pz5, R.id.rp_pz6, R.id.rp_pz7)
            zl.forEachIndexed { i, id ->
                if (i < nP) {
                    v.setViewVisibility(id, View.VISIBLE)
                    t(v, id, "Z${i + 1}", if (i == pz) RideColors.power(i, light) else mute, 17f)
                } else {
                    v.setViewVisibility(id, View.GONE)
                }
            }
            // tep
            val hz = sn.hZone
            val hColor = hz?.let { RideColors.hr(it, sn.hZones, light) } ?: ink
            t(v, R.id.rp_hr, sn.hr, hColor, 60f)
            t(v, R.id.rp_hr_unit, "bpm", mute, 24f)
            t(v, R.id.rp_hr_zone, hz?.let { "Z${it + 1}" } ?: "", hColor, 21f)
            val nH = if (sn.hZones > 0) sn.hZones else 5
            v.setImageViewBitmap(R.id.rp_hr_bar, zoneBar(nH, hz) { RideColors.hrFill(it, nH) })
            // kadence
            t(v, R.id.rp_cad, sn.cad, ink, 60f)
            t(v, R.id.rp_cad_unit, "rpm", mute, 24f)
            t(v, R.id.rp_cad_avg, sn.cadAvg, mute, 21f)
            // sklon
            val g = sn.gradeV
            t(v, R.id.rp_grade, sn.grade, g?.let { RideColors.grade(it, light) } ?: ink, 60f)
            t(v, R.id.rp_grade_unit, "%", mute, 26f)
            v.setViewVisibility(R.id.rp_grade_hint, if (sn.climb == null) View.GONE else View.VISIBLE)
            sn.climb?.let { t(v, R.id.rp_grade_hint, it, mute, 21f) }
            v.setImageViewBitmap(R.id.rp_grade_wedge, wedge(g))
            // vítr
            v.setImageViewBitmap(R.id.rp_compass, compass(sn.windRel))
            t(v, R.id.rp_wind, sn.windSpeed, ink, 40f)
            t(v, R.id.rp_wind_unit, "km/h", mute, 20f)
            t(v, R.id.rp_wind_rel, sn.windText, if (sn.windKind == null) mute else windC, 19f)
            // spodní řádek
            t(v, R.id.rp_dist, sn.dist, ink, 42f); t(v, R.id.rp_dist_unit, "km", mute, 20f)
            t(v, R.id.rp_asc, sn.asc, ink, 42f); t(v, R.id.rp_asc_unit, "m", mute, 20f)
            t(v, R.id.rp_temp, sn.temp, ink, 42f); t(v, R.id.rp_temp_unit, "°C", mute, 20f)
            return v
        }

        /** Pruh zón: aktivní zóna plnou barvou, ostatní tlumeně (jako návrh). */
        private fun zoneBar(n: Int, active: Int?, color: (Int) -> Int): Bitmap {
            val w = 280
            val h = 12
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val seg = w.toFloat() / n
            for (i in 0 until n) {
                p.color = color(i)
                p.alpha = if (i == active) 255 else 77
                val top = if (i == active) 0f else 3f
                c.drawRoundRect(i * seg + 1.5f, top, (i + 1) * seg - 1.5f, h.toFloat(), 3f, 3f, p)
            }
            return bmp
        }

        /** Klín sklonu: přepona pod úhlem podle sklonu (zvýrazněno), výplň barvou sklonu. */
        private fun wedge(g: Double?): Bitmap {
            val w = px(80f).coerceAtLeast(8)
            val h = px(56f).coerceAtLeast(6)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            if (g == null) return bmp
            val c = Canvas(bmp)
            val col = RideColors.gradeFill(g)
            // výška klínu: 0–15 % na celou výšku (stejný vzhled jako návrh při ~7 %); z kopce zrcadlově
            val frac = (abs(g) / 15.0).coerceIn(0.05, 1.0).toFloat()
            val top = h - h * frac
            val path = Path()
            if (g >= 0) { path.moveTo(0f, h.toFloat()); path.lineTo(w.toFloat(), h.toFloat()); path.lineTo(w.toFloat(), top) }
            else { path.moveTo(0f, top); path.lineTo(0f, h.toFloat()); path.lineTo(w.toFloat(), h.toFloat()) }
            path.close()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = col
            p.alpha = 56
            c.drawPath(path, p)
            p.alpha = 255
            p.strokeWidth = 4f * s
            p.strokeCap = Paint.Cap.ROUND
            if (g >= 0) c.drawLine(2f, h - 2f, w.toFloat(), top, p) else c.drawLine(0f, top, w - 2f, h - 2f, p)
            return bmp
        }

        /** Kompas vůči jezdci: šipka jezdce nahoru, modrá šipka větru z okraje směrem dovnitř (odkud fouká). */
        private fun compass(rel: Double?): Bitmap {
            val d = px(64f).coerceAtLeast(16)
            val bmp = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val k = d / 84f
            c.scale(k, k)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2f
            p.color = line
            c.drawCircle(42f, 42f, 39f, p)
            p.style = Paint.Style.FILL
            p.color = mute
            val rider = Path().apply { moveTo(42f, 30f); lineTo(50f, 52f); lineTo(42f, 47f); lineTo(34f, 52f); close() }
            c.drawPath(rider, p)
            if (rel != null) {
                c.save()
                c.rotate(rel.toFloat(), 42f, 42f)
                p.color = windC
                p.strokeWidth = 4f
                p.strokeCap = Paint.Cap.ROUND
                c.drawLine(42f, 4f, 42f, 22f, p)
                val head = Path().apply { moveTo(34f, 18f); lineTo(42f, 29f); lineTo(50f, 18f); close() }
                c.drawPath(head, p)
                c.restore()
            }
            return bmp
        }

        private fun lab(v: RemoteViews, id: Int, res: Int) = t(v, id, ctx.getString(res), mute, 19f)

        private fun t(v: RemoteViews, id: Int, value: String, color: Int, sizePx: Float) {
            v.setTextViewText(id, value)
            v.setTextColor(id, color)
            v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_PX, sizePx * s)
        }

        private fun px(x: Float) = (x * s).roundToInt()
        private fun f1(x: Double) = String.format(EN, "%.1f", x)
        private fun km(m: Double) = if (m < 1000) "${(m / 10).roundToInt() * 10} m" else String.format(EN, "%.1f km", m / 1000)
    }
}
