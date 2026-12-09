package cz.velometry.karoo.rr

import android.widget.RemoteViews
import kotlin.math.roundToInt

/**
 * Čísla přes celou výšku dlaždice.
 *
 * autoSize volí písmo tak, aby se do výšky vešel celý řádek (horní dotah + dolní dotah písma), ale číslice zabírají
 * jen výšku verzálek: u Roboto Condensed ≈ 0,71 em z řádku ≈ 1,17 em (bez `includeFontPadding`), tedy ~60 % výšky
 * dlaždice – zbytek je prázdné místo nad a pod čísly (připomínka vlastníka). Záporný svislý okraj TextView o 20 %
 * výšky zvětší prostor, podle kterého autoSize písmo volí, na 1,4 × výšky: číslice pak mají ~85 % výšky a nad i pod
 * nimi zůstane ~6–9 % rezervy (horní mezera 0,217 em, dolní 0,244 em). Text se kreslí ořezaný na hranice TextView,
 * prázdné části řádku tak padnou mimo dlaždici. Omezuje-li písmo šířka (trojmístná čísla), číslo zůstane svisle
 * uprostřed (okraje jsou souměrné).
 */
object Digits {
    private const val OVERSCAN = 0.2f

    /** [contentPx] = výška místa pro číslo v px (bez okrajů dlaždice a piktogramu). */
    fun fill(v: RemoteViews, id: Int, contentPx: Float, left: Int = 0, right: Int = 0) {
        val n = if (contentPx <= 0f) 0 else -(contentPx * OVERSCAN).roundToInt()
        v.setViewPadding(id, left, n, right, n)
    }
}
