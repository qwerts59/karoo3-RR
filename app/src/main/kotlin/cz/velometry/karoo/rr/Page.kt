package cz.velometry.karoo.rr

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.hammerhead.karooext.models.ViewConfig
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Společné vykreslování stránek přes celou plochu (hlavní jízdní a trenažérová): motiv, měřítko návrhu 480 × 720 px,
 * čísla s menšími desetinami a jednotkou, blok výkonu (stejný na obou stránkách) a proužek zón.
 */
class PageStyle(val ctx: Context, config: ViewConfig) {
    val light = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_NO
    val ink = if (light) 0xFF111318.toInt() else 0xFFF4F5F7.toInt()
    val mute = if (light) 0xFF5B6170.toInt() else 0xFF9AA1AE.toInt()
    val line = if (light) 0xFFC9CDD4.toInt() else 0xFF3A3F4A.toInt()
    val iconC = if (light) 0xFF3A3F4A.toInt() else 0xFFC9CED8.toInt()
    val tileRes = if (light) R.drawable.tile_light else R.drawable.tile_dark
    val w = config.viewSize.first
    val h = config.viewSize.second
    /** Měřítko návrhu (480 × 720 px) – podle menšího z poměrů, ať se vše vejde. */
    val s = min(w / 480f, h / 720f)
    val density = ctx.resources.displayMetrics.density

    fun px(x: Float) = (x * s).roundToInt()

    /** Výška řádku v px: rozvržení dělí výšku bez okrajů stránky (6 px) a mezer mezi řádky (6 dp) podle vah. */
    fun rowPx(weight: Int, weights: Int, rows: Int): Float =
        (h - 2 * px(6f) - (rows - 1) * 6 * density) * weight / weights

    fun tile(v: RemoteViews, id: Int, bottomPad: Boolean = true) {
        v.setInt(id, "setBackgroundResource", tileRes)
        v.setViewPadding(id, px(10f), px(6f), px(10f), if (bottomPad) px(6f) else 0)
    }

    fun icons(v: RemoteViews, vararg ids: Int) {
        for (id in ids) v.setInt(id, "setColorFilter", iconC)
    }

    /** Text pevné velikosti (px návrhu). */
    fun t(v: RemoteViews, id: Int, value: CharSequence, color: Int, sizePx: Float) {
        v.setTextViewText(id, value)
        v.setTextColor(id, color)
        v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_PX, sizePx * s)
    }

    /**
     * Číslo pro autoSize: desetinná část 0,6 velikosti, jednotka [unit] malým písmem v barvě textu ([unitRel] = poměr
     * k velikosti čísla – jako v návrhu, např. 22 px vedle 132 px).
     */
    fun num(v: RemoteViews, id: Int, value: String, color: Int, unit: String? = null, unitRel: Float = 0.17f) {
        val b = SpannableStringBuilder(value)
        val i = value.indexOf('.')
        if (i >= 0) b.setSpan(RelativeSizeSpan(0.6f), i, value.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (unit != null && value != "–") {
            val st = b.length
            b.append(' ').append(unit)
            b.setSpan(RelativeSizeSpan(unitRel), st, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            b.setSpan(ForegroundColorSpan(ink), st, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        v.setTextViewText(id, b)
        v.setTextColor(id, color)
    }

    /** „hodnota popisek“ nebo „popisek hodnota“ – hodnota bílá, popisek menší šedý (sloupec u výkonu, popisky nahoře). */
    fun pair(label: String, value: String, labelFirst: Boolean): CharSequence {
        val b = SpannableStringBuilder()
        fun lab() {
            val st = b.length
            b.append(label)
            b.setSpan(RelativeSizeSpan(0.74f), st, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            b.setSpan(ForegroundColorSpan(mute), st, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (labelFirst) { lab(); b.append(' ').append(value) } else { b.append(value).append(' '); lab() }
        return b
    }

    /** Proužek zón: aktivní zóna plnou barvou a vyšší, ostatní tlumeně. */
    fun zoneBar(n: Int, active: Int?, color: (Int) -> Int): Bitmap {
        val bw = 280
        val bh = 12
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val seg = bw.toFloat() / n
        for (i in 0 until n) {
            p.color = color(i)
            p.alpha = if (i == active) 255 else 77
            val top = if (i == active) 0f else 4f
            c.drawRoundRect(i * seg + 1.5f, top, (i + 1) * seg - 1.5f, bh.toFloat(), 3f, 3f, p)
        }
        return bmp
    }

    /** Id prvků bloku výkonu – stejný blok na hlavní i trenažérové stránce. */
    class PowerIds(val tile: Int, val icon: Int, val value: Int, val badge: Int, val wkg: Int, val np: Int, val avg: Int, val bar: Int)

    /**
     * Výkon 3 s v barvě zóny s malým „W“, vpravo sloupec: štítek zóny s % FTP (výplň barvou zóny), W/kg, NP, průměr.
     * Proužek zón přilepený k dolní hraně dlaždice. Chybějící hodnota „–“, nic se nevymýšlí.
     */
    fun power(v: RemoteViews, ids: PowerIds, l: RideLive, numPx: Float) {
        tile(v, ids.tile, bottomPad = false)
        icons(v, ids.icon)
        val p = l.power
        val pz = p?.let { RideColors.zoneIndex(it, l.powerZones) }
        num(v, ids.value, p?.roundToInt()?.toString() ?: "–", pz?.let { RideColors.power(it, light) } ?: ink, "W", 0.15f)
        Digits.fill(v, ids.value, numPx)
        val pct = if (p != null) l.ftp?.let { (p / it * 100).roundToInt() } else null
        if (pz != null) {
            t(v, ids.badge, if (pct != null) "Z${pz + 1} · $pct%" else "Z${pz + 1}", RideColors.powerFillInk(pz), 23f)
            v.setInt(ids.badge, "setBackgroundColor", RideColors.powerFill(pz))
            v.setViewPadding(ids.badge, px(9f), px(2f), px(9f), px(2f))
            v.setViewVisibility(ids.badge, View.VISIBLE)
        } else {
            v.setViewVisibility(ids.badge, View.INVISIBLE)
        }
        val wkg = if (p != null) l.weight?.let { String.format(Locale.US, "%.1f", p / it) } else null
        // na Karoo má písmo vyšší řádek než v návrhu – 4 řádky po 27 px se do dlaždice nevešly (avg chybělo)
        t(v, ids.wkg, pair("W/kg", wkg ?: "–", labelFirst = false), ink, 23f)
        t(v, ids.np, pair("NP", l.np?.roundToInt()?.toString() ?: "–", labelFirst = true), ink, 23f)
        t(v, ids.avg, pair(ctx.getString(R.string.page_avg), l.avgPower?.roundToInt()?.toString() ?: "–", labelFirst = true), ink, 23f)
        for (id in intArrayOf(ids.wkg, ids.np, ids.avg)) v.setViewPadding(id, 0, px(3f), 0, 0)
        val n = if (l.powerZones.isNotEmpty()) l.powerZones.size else 7
        v.setImageViewBitmap(ids.bar, zoneBar(n, pz) { RideColors.powerFill(it) })
    }

    /**
     * Tep v barvě zóny, „Zx“ nahoře uprostřed, živé DFA α1 vpravo nahoře (barva pásma; bez hodnoty „–“ – prvních 2 min,
     * výpadek pásu, artefakty), proužek zón u dolní hrany. [a1] = null v náhledu → ukázková hodnota.
     */
    fun hr(v: RemoteViews, tileId: Int, icon: Int, value: Int, zoneId: Int, a1Id: Int, bar: Int, body: Int, l: RideLive, numPx: Float, a1: Double?) {
        tile(v, tileId, bottomPad = false)
        icons(v, icon)
        val h = l.hr
        val hz = h?.let { RideColors.zoneIndex(it, l.hrZones) }
        val nH = if (l.hrZones.isNotEmpty()) l.hrZones.size else 5
        val col = hz?.let { RideColors.hr(it, nH, light) } ?: ink
        num(v, value, h?.roundToInt()?.toString() ?: "–", col)
        t(v, zoneId, hz?.let { "Z${it + 1}" } ?: "", col, 24f)
        t(v, a1Id, pair("α1", a1?.let { String.format(Locale.US, "%.2f", it) } ?: "–", labelFirst = true),
            a1?.let { RideColors.dfa(it, light) } ?: mute, 24f)
        // místo pro „Zx“ nad číslem
        v.setViewPadding(body, 0, px(22f), 0, 0)
        Digits.fill(v, value, numPx)
        v.setImageViewBitmap(bar, zoneBar(nH, hz) { RideColors.hrFill(it, nH) })
    }

    /** Kadence uprostřed dlaždice, nahoře „avg 86“. */
    fun cadence(v: RemoteViews, tileId: Int, icon: Int, value: Int, avgId: Int, l: RideLive, numPx: Float) {
        tile(v, tileId)
        icons(v, icon)
        num(v, value, l.cadence?.roundToInt()?.toString() ?: "–", ink)
        // číslo uprostřed dlaždice, ne uprostřed místa vedle piktogramu (vpravo okraj o šířce piktogramu)
        Digits.fill(v, value, numPx, right = px(26f))
        t(v, avgId, pair(ctx.getString(R.string.page_avg), l.avgCadence?.roundToInt()?.toString() ?: "–", labelFirst = true), ink, 24f)
    }
}

/** Živé DFA α1 pro dlaždici tepu: v náhledu ukázková hodnota, jinak jen platná hodnota z [LiveDfa] (jinak null = „–“). */
fun dfa(preview: Boolean): Double? {
    if (preview) return 0.82
    val ext = RrExtension.instance ?: return null
    if (!ext.strap.connected) return null
    val r = ext.liveDfa.compute(android.os.SystemClock.elapsedRealtime())
    return (r as? LiveDfa.Result.Value)?.alpha1?.let { Math.round(it * 100) / 100.0 }
}
