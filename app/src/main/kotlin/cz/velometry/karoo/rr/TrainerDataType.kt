package cz.velometry.karoo.rr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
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
import kotlin.math.roundToInt

/**
 * Datové pole „Velometry trainer page“ – trenažérová stránka přes celou stránku (návrh: artefakt „Velometry RR – jízdní
 * stránka Karoo“, deska Trainer). Výkon 3 s se zónou, W/kg, NP a průměrem; interval tréninku: zbývající čas kroku,
 * cíl (výkon, kadence), náhled tréninku ([WorkoutTrack] – skládá se postupně, karoo-ext celý plán nedává) a ukazatel
 * výkonu vůči pásmu cíle; tep, kadence, čas jízdy a čas do konce tréninku. Bez tréninku interval ukazuje „no workout“.
 */
class TrainerDataType(extension: String) : DataTypeImpl(extension, TYPE_ID) {
    companion object {
        const val TYPE_ID = "trenazer"
    }

    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        emitter.onNext(UpdateGraphicConfig(showHeader = false))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val track = WorkoutTrack()
        if (!config.preview) RrExtension.instance?.strap?.acquire("trainer-page")
        val live = if (config.preview) sample(track) else RideLive().also { l ->
            RrExtension.instance?.karooSystem?.let {
                l.subscribe(scope, it, full = false)
                l.subscribeWorkout(scope, it)
            }
        }
        val r = Renderer(context, config, config.preview)
        scope.launch {
            var last: List<Any?>? = null
            while (isActive) {
                try {
                    if (!config.preview) track.update(live.workoutStep, live.workoutSteps, live.stepRemain, live.workoutRemain, live.targetW)
                    val view = track.view()
                    // čas do konce tréninku odpočítává WorkoutTrack – Karoo ho po startu neaktualizuje
                    val left = track.left()
                    val k = r.key(live, view, left)
                    if (k != last) {
                        emitter.updateView(r.render(live, view, left))
                        last = k
                    }
                } catch (e: Exception) {
                    Log.e("VelometryRR", "trainer page render", e)
                }
                delay(1000)
            }
        }
        emitter.setCancellable {
            scope.cancel()
            if (!config.preview) RrExtension.instance?.strap?.release("trainer-page")
        }
    }

    /** Náhled v nastavení stránky: ukázkový trénink (FTP 280) – rozcvičení, 3 × 4 min / 2 min, vyjetí; právě 4. krok. */
    private fun sample(track: WorkoutTrack): RideLive {
        val plan = listOf(480 to 150.0, 240 to 260.0, 120 to 140.0, 240 to 260.0, 120 to 140.0, 240 to 260.0, 120 to 140.0, 300 to 120.0)
        val ms = plan.map { it.first * 1000.0 }
        for (i in 0 until 3) {
            val after = ms.drop(i + 1).sum()
            track.update(i, plan.size, ms[i], ms[i] + after, plan[i].second)
            track.update(i, plan.size, 0.0, after, plan[i].second)
        }
        val after3 = ms.drop(4).sum()
        track.update(3, plan.size, ms[3], ms[3] + after3, 260.0)
        track.update(3, plan.size, 135_000.0, 135_000.0 + after3, 260.0)
        return RideLive().apply {
            power = 268.0; np = 241.0; avgPower = 212.0; ftp = 280; weight = 74.0
            hr = 154.0; cadence = 88.0; avgCadence = 86.0
            powerZones = listOf(0 to 154, 155 to 210, 211 to 252, 253 to 294, 295 to 336, 337 to 420, 421 to 2500)
            hrZones = listOf(0 to 120, 121 to 140, 141 to 150, 151 to 165, 166 to 220)
            elapsed = 3_735_000.0; workoutStep = 3; workoutSteps = plan.size; stepRemain = 135_000.0
            workoutRemain = 135_000.0 + after3; targetW = 260.0; targetMinW = 250.0; targetMaxW = 270.0; targetCadence = 90.0
        }
    }

    private class Renderer(private val c: Context, config: ViewConfig, private val preview: Boolean) {
        private val st = PageStyle(c, config)
        // výšky řádků v poměru návrhu (Trainer.dc.html): 220/236/140/84
        private fun row(w: Int) = st.rowPx(w, 680, 4)

        fun key(l: RideLive, view: WorkoutTrack.View?, left: Double?): List<Any?> = listOf(
            l.power?.roundToInt(), l.np?.roundToInt(), l.avgPower?.roundToInt(), l.ftp, l.weight, l.powerZones, l.hrZones,
            l.hr?.roundToInt(), l.cadence?.roundToInt(), l.avgCadence?.roundToInt(), l.elapsed?.let { (it / 1000).toLong() },
            l.workoutStep, l.workoutSteps, l.stepRemain?.let { (it / 1000).toLong() }, left?.let { (it / 1000).toLong() },
            l.targetW, l.targetMinW, l.targetMaxW, l.targetCadence, view, dfa(preview),
        )

        fun render(l: RideLive, view: WorkoutTrack.View?, left: Double?): RemoteViews {
            val v = RemoteViews(c.packageName, R.layout.trainer_page)
            val p6 = st.px(6f)
            v.setViewPadding(R.id.rt_root, p6, p6, p6, p6)
            val d = st.density

            st.power(v, PageStyle.PowerIds(R.id.rt_power_tile, R.id.rt_power_icon, R.id.rt_power, R.id.rt_power_badge,
                R.id.rt_power_wkg, R.id.rt_power_np, R.id.rt_power_avg, R.id.rt_power_bar), l, row(220) - p6 - 14 * d)
            interval(v, l, view)
            st.hr(v, R.id.rt_hr_tile, R.id.rt_hr_icon, R.id.rt_hr, R.id.rt_hr_zone, R.id.rt_hr_a1, R.id.rt_hr_bar, R.id.rt_hr_body, l,
                row(140) - p6 - 14 * d - st.px(22f), dfa(preview))
            st.cadence(v, R.id.rt_cad_tile, R.id.rt_cad_icon, R.id.rt_cad, R.id.rt_cad_avg, l, row(140) - 2 * p6 - 28 * st.s)

            val bottomPx = row(84) - st.px(10f) - st.px(20f)
            bottom(v, R.id.rt_time_tile, R.id.rt_time_icon, R.id.rt_time_unit, R.id.rt_time_body, R.id.rt_time,
                c.getString(R.string.trainer_time), l.elapsed?.let { hms(it) } ?: "–", bottomPx)
            bottom(v, R.id.rt_left_tile, R.id.rt_left_icon, R.id.rt_left_unit, R.id.rt_left_body, R.id.rt_left,
                c.getString(R.string.trainer_left), left?.let { hms(it) } ?: "–", bottomPx)
            return v
        }

        private fun interval(v: RemoteViews, l: RideLive, view: WorkoutTrack.View?) {
            st.tile(v, R.id.rt_int_tile)
            st.icons(v, R.id.rt_int_icon)
            val on = l.workoutSteps > 0 && l.workoutStep != null
            val label = if (on) st.pair(c.getString(R.string.trainer_interval), "${l.workoutStep!! + 1}/${l.workoutSteps}", labelFirst = true)
            else c.getString(R.string.trainer_no_workout)
            st.t(v, R.id.rt_int_label, label, if (on) st.ink else st.mute, 22f)
            st.num(v, R.id.rt_int_time, if (on) l.stepRemain?.let { hms(it) } ?: "–" else "–", st.ink)
            // místo pro číslo: řádek bez okrajů, popisku a mezer, poměrem 104 / (104 + 58 + 14)
            val inner = row(236) - 2 * st.px(6f) - 26 * st.s - 12 * st.density
            Digits.fill(v, R.id.rt_int_time, inner * 104 / 176)

            // cíl: výkon v barvě zóny cíle, pod ním jednotka a cílová kadence
            val lo = l.targetMinW
            val hi = l.targetMaxW
            val tw = l.targetW
            val power = when {
                lo != null && hi != null && hi > lo -> "${lo.roundToInt()}–${hi.roundToInt()}"
                tw != null -> tw.roundToInt().toString()
                else -> null
            }
            val cad = l.targetCadence?.roundToInt()
            if (on && (power != null || cad != null)) {
                v.setViewVisibility(R.id.rt_target_col, View.VISIBLE)
                st.t(v, R.id.rt_target_label, c.getString(R.string.trainer_target), st.mute, 18f)
                val mid = tw ?: if (lo != null && hi != null) (lo + hi) / 2 else null
                val z = mid?.let { RideColors.zoneIndex(it, l.powerZones) }
                st.t(v, R.id.rt_target, power ?: cad.toString(), z?.let { RideColors.power(it, st.light) } ?: st.ink, 40f)
                val sub = when {
                    power != null && cad != null -> "W · $cad rpm"
                    power != null -> "W"
                    else -> "rpm"
                }
                st.t(v, R.id.rt_target_sub, sub, st.mute, 16f)
            } else {
                v.setViewVisibility(R.id.rt_target_col, View.GONE)
            }
            v.setImageViewBitmap(R.id.rt_graph, graph(if (on) view else null, l))
            v.setImageViewBitmap(R.id.rt_gauge, gauge(if (on) l else null))
        }

        private val graphW get() = (st.w - 2 * st.px(6f) - 2 * st.px(10f)).coerceAtLeast(40)

        /**
         * Náhled tréninku: šířka = délka kroku, výška = cílový výkon (do 120 % FTP), barva = zóna cíle. Proběhlé kroky
         * tlumeně, aktuální plně s obrysem, zbytek tréninku (kroky neznáme) jeden šedý nízký blok; bílá svislá čára = kde
         * v tréninku jsem.
         */
        private fun graph(view: WorkoutTrack.View?, l: RideLive): Bitmap {
            val w = graphW
            val h = st.px(58f).coerceAtLeast(10)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            if (view == null) return bmp
            val cv = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val top = st.px(4f).toFloat()
            val bottom = h - st.px(2f).toFloat()
            val maxW = maxOf((l.ftp ?: 250) * 1.2, view.bars.mapNotNull { it.target }.maxOrNull() ?: 0.0)
            val gap = st.px(2f).toFloat()
            for (b in view.bars) {
                val x0 = (b.start * w).toFloat()
                val x1 = ((b.start + b.width) * w).toFloat() - gap
                if (x1 <= x0) continue
                val t = b.target
                val frac = if (t != null) (t / maxW).coerceIn(0.08, 1.0) else 0.3
                val y = (bottom - (bottom - top) * frac).toFloat()
                val z = t?.let { RideColors.zoneIndex(it, l.powerZones) }
                p.style = Paint.Style.FILL
                p.color = z?.let { RideColors.powerFill(it) } ?: st.line
                p.alpha = when (b.state) {
                    WorkoutTrack.State.PAST -> 102
                    WorkoutTrack.State.CURRENT -> 255
                    WorkoutTrack.State.FUTURE -> 204
                }
                cv.drawRect(x0, y, x1, bottom, p)
                if (b.state == WorkoutTrack.State.CURRENT) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = st.px(2f).toFloat().coerceAtLeast(1f)
                    p.color = st.ink
                    cv.drawRect(x0, y, x1, bottom, p)
                }
            }
            p.style = Paint.Style.FILL
            p.alpha = 255
            p.color = st.line
            cv.drawRect(0f, h - st.px(2f).toFloat(), w.toFloat(), h.toFloat(), p)
            p.color = st.ink
            val x = (view.position * w).toFloat().coerceIn(1f, w - 2f)
            val mw = st.px(3f).toFloat().coerceAtLeast(2f)
            cv.drawRoundRect(x - mw / 2, 0f, x + mw / 2, h.toFloat(), mw / 2, mw / 2, p)
            return bmp
        }

        /** Ukazatel: šedá dráha, pásmo cíle barvou zóny (uprostřed, 20 % šířky), bílá značka aktuálního výkonu. */
        private fun gauge(l: RideLive?): Bitmap {
            val w = graphW
            val h = st.px(14f).coerceAtLeast(6)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            if (l == null) return bmp
            val tw = l.targetW
            val lo = l.targetMinW ?: tw?.let { it * 0.95 } ?: return bmp
            val hi = (l.targetMaxW ?: tw?.let { it * 1.05 } ?: return bmp).coerceAtLeast(lo + 1)
            // rozsah tak, aby pásmo zabralo 40–60 % šířky
            val span = hi - lo
            val from = lo - 2 * span
            val to = hi + 2 * span
            fun xOf(watts: Double) = (((watts - from) / (to - from)).coerceIn(0.0, 1.0) * w).toFloat()
            val cv = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val r = st.px(3f).toFloat()
            p.color = st.line
            cv.drawRoundRect(0f, h - st.px(8f).toFloat(), w.toFloat(), h - st.px(2f).toFloat(), r, r, p)
            val z = RideColors.zoneIndex((lo + hi) / 2, l.powerZones)
            p.color = z?.let { RideColors.powerFill(it) } ?: st.mute
            cv.drawRoundRect(xOf(lo), h - st.px(10f).toFloat(), xOf(hi), h.toFloat(), r, r, p)
            l.power?.let { pw ->
                p.color = st.ink
                val x = xOf(pw)
                val mw = st.px(5f).toFloat().coerceAtLeast(2f)
                cv.drawRoundRect((x - mw / 2).coerceAtLeast(0f), 0f, (x + mw / 2).coerceAtMost(w.toFloat()), h.toFloat(), r, r, p)
            }
            return bmp
        }

        private fun bottom(v: RemoteViews, tile: Int, icon: Int, unitId: Int, body: Int, id: Int, top: String, value: String, numPx: Float) {
            st.tile(v, tile)
            v.setViewPadding(tile, st.px(12f), st.px(5f), st.px(12f), st.px(5f))
            st.icons(v, icon)
            st.t(v, unitId, top, st.mute, 18f)
            v.setViewPadding(body, 0, st.px(20f), 0, 0)
            st.num(v, id, value, st.ink)
            Digits.fill(v, id, numPx, right = st.px(22f))
        }

        /** Čas „h:mm:ss“, pod hodinu „m:ss“. */
        private fun hms(ms: Double): String {
            val sec = (ms / 1000).roundToInt().coerceAtLeast(0)
            val hh = sec / 3600
            val mm = sec / 60 % 60
            val ss = sec % 60
            return if (hh > 0) "%d:%02d:%02d".format(hh, mm, ss) else "%d:%02d".format(mm, ss)
        }
    }
}
