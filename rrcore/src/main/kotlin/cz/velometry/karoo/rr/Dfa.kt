package cz.velometry.karoo.rr

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * DFA α1 – krátkodobý exponent fraktální korelace variability tepu (Peng a kol. 1995, Chaos 5: 82–87) s parametry podle
 * Rogers a kol. (2021, Frontiers in Physiology 11: 596567): okno 2 min, boxy 4–16 úderů, α1 = 0,75 ≈ aerobní práh (HRVT1),
 * 0,5 ≈ druhý práh (HRVT2); okno s víc než 5 % artefaktů se nepočítá (Rogers a kol. 2021, Sensors 21: 821).
 *
 * **Věrný přepis `shared/dfa.ts` z Velometry** – živá hodnota na Karoo má vyjít stejně jako křivka v detailu jízdy.
 * Při změně upravit obojí; shodu hlídá `DfaTest` (očekávané hodnoty spočítané implementací Velometry).
 *
 * Postup v okně:
 *  1. oprava artefaktů: úder, který se od mediánu okolních úderů (±5) liší o víc než 20 %, je artefakt a nahradí se mediánem;
 *  2. integrace y(k) = Σ (RR_i − průměr);
 *  3. pro n = 4…16 boxy délky n zleva i zprava, v každém se odečte lineární trend, F(n) = odmocnina průměru čtverců zbytků;
 *  4. α1 = sklon log10 F(n) proti log10 n (nejmenší čtverce).
 */
object Dfa {
    const val WINDOW_MS = 120_000L
    const val STEP_MS = 5_000L
    const val MIN_BOX = 4
    const val MAX_BOX = 16
    /** Nejméně úderů v okně (tep 50/min za 2 min); nejvýš 300/min – víc není fyziologické. */
    const val MIN_BEATS = 100
    const val MAX_BEATS = 600
    const val MAX_ARTIFACT = 0.05
    const val ARTIFACT_REL = 0.2
    private const val ARTIFACT_HALF = 5
    const val HRVT1 = 0.75
    const val HRVT2 = 0.5

    private fun median(a: DoubleArray): Double {
        val s = a.sortedArray()
        val m = s.size shr 1
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /** Opravená řada a počet opravených úderů. */
    fun correctArtifacts(rr: DoubleArray): Pair<DoubleArray, Int> {
        val n = rr.size
        val out = DoubleArray(n)
        var artifacts = 0
        for (i in 0 until n) {
            val lo = maxOf(0, i - ARTIFACT_HALF)
            val hi = minOf(n - 1, i + ARTIFACT_HALF)
            val nb = DoubleArray(hi - lo) // okolí bez úderu samotného
            var k = 0
            for (j in lo..hi) if (j != i) nb[k++] = rr[j]
            val med = if (nb.isNotEmpty()) median(nb) else rr[i]
            if (nb.isNotEmpty() && abs(rr[i] - med) > ARTIFACT_REL * med) {
                out[i] = med
                artifacts++
            } else {
                out[i] = rr[i]
            }
        }
        return out to artifacts
    }

    /** α1 z (opravené) řady RR v ms; null = málo úderů pro boxy 4–16 nebo konstantní řada. */
    fun alpha1(rr: DoubleArray): Double? {
        val n = rr.size
        if (n < MAX_BOX * 4) return null
        val mean = rr.average()
        val y = DoubleArray(n)
        var acc = 0.0
        for (i in 0 until n) {
            acc += rr[i] - mean
            y[i] = acc
        }
        val lx = DoubleArray(MAX_BOX - MIN_BOX + 1)
        val ly = DoubleArray(lx.size)
        for ((idx, box) in (MIN_BOX..MAX_BOX).withIndex()) {
            val boxes = n / box
            val sx = box * (box - 1) / 2.0
            val sxx = (box - 1) * box * (2.0 * box - 1) / 6.0
            val den = box * sxx - sx * sx
            var sse = 0.0
            for (b in 0 until 2 * boxes) {
                val o = if (b < boxes) b * box else n - (b - boxes + 1) * box
                var sy = 0.0
                var sxy = 0.0
                for (k in 0 until box) {
                    sy += y[o + k]
                    sxy += k * y[o + k]
                }
                val slope = (box * sxy - sx * sy) / den
                val icpt = (sy - slope * sx) / box
                for (k in 0 until box) {
                    val r = y[o + k] - (icpt + slope * k)
                    sse += r * r
                }
            }
            val f = sqrt(sse / (2.0 * boxes * box))
            if (!(f > 0)) return null
            lx[idx] = log10(box.toDouble())
            ly[idx] = log10(f)
        }
        val mx = lx.average()
        val my = ly.average()
        var num = 0.0
        var dn = 0.0
        for (i in lx.indices) {
            num += (lx[i] - mx) * (ly[i] - my)
            dn += (lx[i] - mx) * (lx[i] - mx)
        }
        return num / dn
    }
}
