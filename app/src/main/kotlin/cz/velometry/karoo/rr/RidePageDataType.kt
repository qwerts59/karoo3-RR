package cz.velometry.karoo.rr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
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
import kotlin.math.roundToInt

/**
 * Datové pole „Velometry ride page“ – hlavní jízdní stránka přes celou stránku (návrh: artefakt „Velometry RR – jízdní
 * stránka Karoo“, deska Main / Light). Rychlost s průměrem, výkon 3 s se zónou, % FTP, W/kg, NP a průměrem, tep se zónou,
 * kadence s průměrem, sklon (se zbytkem stoupání při navigaci), vítr vůči směru jízdy, vzdálenost, nastoupáno, teplota.
 * Barvy zón a sklonu jako Karoo ([RideColors]). Dlouhé hodnoty bez desetin (≥ 100 km, sklon ≤ −10 %, stoupání nad 10 km).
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
        // pás pro živé α1 v dlaždici tepu (jako pole DFA α1)
        if (!config.preview) RrExtension.instance?.strap?.acquire("ride-page")
        val live = if (config.preview) sample() else RideLive().also { l ->
            RrExtension.instance?.karooSystem?.let { l.subscribe(scope, it, full = true) }
        }
        val r = Renderer(context, config, preview = config.preview)
        scope.launch {
            var last: List<Any?>? = null
            while (isActive) {
                try {
                    val k = r.key(live)
                    if (k != last) {
                        emitter.updateView(r.render(live))
                        last = k
                    }
                } catch (e: Exception) {
                    Log.e("VelometryRR", "ride page render", e)
                }
                delay(1000)
            }
        }
        emitter.setCancellable {
            scope.cancel()
            if (!config.preview) RrExtension.instance?.strap?.release("ride-page")
        }
    }

    private fun sample() = RideLive().apply {
        speed = 32.4 / 3.6; avgSpeed = 28.9 / 3.6; power = 268.0; np = 241.0; avgPower = 212.0; ftp = 280; weight = 74.0
        hr = 154.0; cadence = 88.0; avgCadence = 86.0; grade = 6.8; distance = 47_300.0; ascent = 812.0; temperature = 18.0
        powerZones = listOf(0 to 154, 155 to 210, 211 to 252, 253 to 294, 295 to 336, 337 to 420, 421 to 2500)
        hrZones = listOf(0 to 120, 121 to 140, 141 to 150, 151 to 165, 166 to 220)
    }

    private class Renderer(ctx: Context, config: ViewConfig, private val preview: Boolean) {
        private val st = PageStyle(ctx, config)
        private val c = ctx
        // výšky řádků v poměru návrhu (Main.dc.html): 127/173/135/148/101
        private fun row(w: Int) = st.rowPx(w, 684, 5)

        /** Co se zobrazí – překresluje se jen při změně. */
        fun key(l: RideLive): List<Any?> = listOf(
            l.speed?.let { (it * 36).roundToInt() }, l.avgSpeed?.let { (it * 36).roundToInt() },
            l.power?.roundToInt(), l.np?.roundToInt(), l.avgPower?.roundToInt(), l.ftp, l.weight, l.powerZones, l.hrZones,
            l.hr?.roundToInt(), l.cadence?.roundToInt(), l.avgCadence?.roundToInt(), l.grade?.let { (it * 10).roundToInt() },
            l.climbHint(), dfa(preview), wind(l)?.let { listOf(it.speed.roundToInt(), (it.relative / 5).roundToInt()) },
            l.distance?.let { (it / 100).roundToInt() }, l.ascent?.roundToInt(), l.temperature?.roundToInt(),
        )

        private fun wind(l: RideLive) = if (preview) RelativeWind.of(35.0, 14.0, 0.0) else l.wind()

        fun render(l: RideLive): RemoteViews {
            val v = RemoteViews(c.packageName, R.layout.ride_page)
            val p6 = st.px(6f)
            v.setViewPadding(R.id.rp_root, p6, p6, p6, p6)
            val d = st.density

            // rychlost + průměr
            st.tile(v, R.id.rp_speed_tile)
            st.icons(v, R.id.rp_speed_icon)
            st.num(v, R.id.rp_speed, l.speed?.let { f1(it * 3.6) } ?: "–", st.ink, "km/h")
            Digits.fill(v, R.id.rp_speed, row(127) - 2 * p6)
            st.t(v, R.id.rp_speed_avg_label, c.getString(R.string.page_avg), st.mute, 18f)
            st.num(v, R.id.rp_speed_avg, l.avgSpeed?.let { f1(it * 3.6) } ?: "–", st.ink)

            // výkon
            st.power(v, PageStyle.PowerIds(R.id.rp_power_tile, R.id.rp_power_icon, R.id.rp_power, R.id.rp_power_badge,
                R.id.rp_power_wkg, R.id.rp_power_np, R.id.rp_power_avg, R.id.rp_power_bar), l, row(173) - p6 - 14 * d)

            // tep | kadence
            st.hr(v, R.id.rp_hr_tile, R.id.rp_hr_icon, R.id.rp_hr, R.id.rp_hr_zone, R.id.rp_hr_a1, R.id.rp_hr_bar, R.id.rp_hr_body, l,
                row(135) - p6 - 14 * d - st.px(22f), dfa(preview))
            st.cadence(v, R.id.rp_cad_tile, R.id.rp_cad_icon, R.id.rp_cad, R.id.rp_cad_avg, l, row(135) - 2 * p6 - 28 * st.s)

            // sklon: nad číslem zbytek stoupání (při navigaci), klín vpravo dole
            st.tile(v, R.id.rp_grade_tile)
            st.icons(v, R.id.rp_grade_icon)
            val g = l.grade
            st.num(v, R.id.rp_grade, g?.let { if (it <= -10) it.roundToInt().toString() else f1(it) } ?: "–",
                g?.let { RideColors.grade(it, st.light) } ?: st.ink)
            val hint = l.climbHint() as? ClimbHint.ToTop
            val climb = hint?.let { hh -> hh.elevation?.let { c.getString(R.string.page_climb, km(hh.distance), it.roundToInt()) } ?: km(hh.distance) }
            v.setViewVisibility(R.id.rp_grade_hint, if (climb == null) View.GONE else View.VISIBLE)
            climb?.let { st.t(v, R.id.rp_grade_hint, it, st.ink, 24f) }
            Digits.fill(v, R.id.rp_grade, row(148) - 2 * p6 - (if (climb == null) 0f else 28 * st.s))
            v.setImageViewBitmap(R.id.rp_grade_wedge, wedge(g))

            // vítr: kompas s šipkou barvou podle účinku, km/h nad číslem, slovně pod ním
            st.tile(v, R.id.rp_wind_tile)
            v.setViewPadding(R.id.rp_wind_tile, st.px(6f), p6, st.px(10f), p6)
            val w = wind(l)
            val wc = when (w?.kind) {
                null -> st.mute
                RelativeWind.Kind.HEAD -> RideColors.windHead(st.light)
                RelativeWind.Kind.TAIL -> RideColors.windTail(st.light)
                RelativeWind.Kind.CROSS_LEFT, RelativeWind.Kind.CROSS_RIGHT -> RideColors.windCross(st.light)
                RelativeWind.Kind.CALM -> st.ink
            }
            v.setImageViewBitmap(R.id.rp_compass, compass(w?.relative, wc))
            st.t(v, R.id.rp_wind_unit, "km/h", st.ink, 18f)
            st.num(v, R.id.rp_wind, w?.speed?.roundToInt()?.toString() ?: "–", st.ink)
            Digits.fill(v, R.id.rp_wind, row(148) - 2 * p6 - 44 * st.s)
            val wt = when (w?.kind) {
                null -> c.getString(R.string.page_no_wind)
                RelativeWind.Kind.HEAD -> c.getString(R.string.page_headwind, w!!.headwind.roundToInt())
                RelativeWind.Kind.TAIL -> c.getString(R.string.page_tailwind, abs(w!!.headwind).roundToInt())
                RelativeWind.Kind.CROSS_LEFT -> c.getString(R.string.page_cross_left)
                RelativeWind.Kind.CROSS_RIGHT -> c.getString(R.string.page_cross_right)
                RelativeWind.Kind.CALM -> c.getString(R.string.page_calm)
            }
            st.t(v, R.id.rp_wind_rel, wt, wc, 18f)

            // spodní řádek: jednotka nad číslem (km, m), teplota s °C za číslem
            val bottomPx = row(101) - 2 * p6 - st.px(18f)
            val dist = l.distance?.let { it / 1000 }?.let { if (it >= 100) it.roundToInt().toString() else f1(it) } ?: "–"
            bottom(v, R.id.rp_dist_tile, R.id.rp_dist_icon, R.id.rp_dist_unit, R.id.rp_dist_body, R.id.rp_dist, "km", dist, null, bottomPx)
            bottom(v, R.id.rp_asc_tile, R.id.rp_asc_icon, R.id.rp_asc_unit, R.id.rp_asc_body, R.id.rp_asc, "m",
                l.ascent?.roundToInt()?.toString() ?: "–", null, bottomPx)
            bottom(v, R.id.rp_temp_tile, R.id.rp_temp_icon, R.id.rp_temp_unit, R.id.rp_temp_body, R.id.rp_temp, "",
                l.temperature?.roundToInt()?.toString() ?: "–", "°C", bottomPx)
            return v
        }

        private fun bottom(v: RemoteViews, tile: Int, icon: Int, unitId: Int, body: Int, id: Int, top: String, value: String, unit: String?, numPx: Float) {
            st.tile(v, tile)
            v.setViewPadding(tile, st.px(6f), st.px(4f), st.px(6f), st.px(6f))
            st.icons(v, icon)
            st.t(v, unitId, top, st.ink, 18f)
            v.setViewPadding(body, 0, st.px(18f), 0, 0)
            st.num(v, id, value, st.ink, unit, 0.28f)
            Digits.fill(v, id, numPx)
        }

        /** Klín sklonu: přepona pod úhlem podle sklonu (zvýrazněno), výplň barvou sklonu. */
        private fun wedge(g: Double?): Bitmap {
            val w = st.px(72f).coerceAtLeast(8)
            val h = st.px(48f).coerceAtLeast(6)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            // v rovině klín nekreslit – vypadal jako podtržení čísla
            if (g == null || abs(g) < 0.5) return bmp
            val cv = Canvas(bmp)
            val col = RideColors.gradeFill(g)
            // výška klínu: 0–15 % na celou výšku; z kopce zrcadlově
            val frac = (abs(g) / 15.0).coerceIn(0.05, 1.0).toFloat()
            val top = h - h * frac
            val path = Path()
            if (g >= 0) { path.moveTo(0f, h.toFloat()); path.lineTo(w.toFloat(), h.toFloat()); path.lineTo(w.toFloat(), top) }
            else { path.moveTo(0f, top); path.lineTo(0f, h.toFloat()); path.lineTo(w.toFloat(), h.toFloat()) }
            path.close()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = col
            p.alpha = 56
            cv.drawPath(path, p)
            p.alpha = 255
            p.strokeWidth = 4f * st.s
            p.strokeCap = Paint.Cap.ROUND
            if (g >= 0) cv.drawLine(2f, h - 2f, w.toFloat(), top, p) else cv.drawLine(0f, top, w - 2f, h - 2f, p)
            return bmp
        }

        /** Kompas vůči jezdci: šipka jezdce nahoru, silná šipka větru z okraje dovnitř (odkud fouká) barvou účinku. */
        private fun compass(rel: Double?, color: Int): Bitmap {
            val dd = st.px(116f).coerceAtLeast(16)
            val bmp = Bitmap.createBitmap(dd, dd, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            val k = dd / 84f
            cv.scale(k, k)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 3f
            p.color = st.line
            cv.drawCircle(42f, 42f, 39f, p)
            p.style = Paint.Style.FILL
            p.color = st.mute
            cv.drawPath(Path().apply { moveTo(42f, 34f); lineTo(48f, 50f); lineTo(42f, 46f); lineTo(36f, 50f); close() }, p)
            if (rel != null) {
                cv.save()
                cv.rotate(rel.toFloat(), 42f, 42f)
                p.color = color
                p.style = Paint.Style.STROKE
                p.strokeWidth = 9f
                p.strokeCap = Paint.Cap.ROUND
                cv.drawLine(42f, 4f, 42f, 24f, p)
                p.style = Paint.Style.FILL_AND_STROKE
                p.strokeWidth = 3f
                p.strokeJoin = Paint.Join.ROUND
                cv.drawPath(Path().apply { moveTo(28f, 20f); lineTo(42f, 37f); lineTo(56f, 20f); close() }, p)
                cv.restore()
            }
            return bmp
        }

        private fun f1(x: Double) = String.format(EN, "%.1f", x)
        private fun km(m: Double) = when {
            m < 1000 -> "${(m / 10).roundToInt() * 10} m"
            m > 10_000 -> "${(m / 1000).roundToInt()} km"
            else -> String.format(EN, "%.1f km", m / 1000)
        }
    }
}
