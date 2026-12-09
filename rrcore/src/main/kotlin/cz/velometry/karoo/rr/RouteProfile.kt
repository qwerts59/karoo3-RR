package cz.velometry.karoo.rr

import kotlin.math.max
import kotlin.math.min

/**
 * Výškový profil trasy z navigace Karoo (`NavigatingRoute.routeElevationPolyline`): dvojice (vzdálenost podél trasy v m,
 * výška v m) zakódované jako Google polyline s přesností 1 (×10). Slouží poli s mapou – profil na dalších km a stoupání.
 *
 * Nic se nedopočítává mimo data trasy: za koncem trasy úsek profilu chybí (null), bez profilu pole profil nekreslí.
 */
class RouteProfile private constructor(private val dist: DoubleArray, private val elev: DoubleArray) {
    companion object {
        /** Dekóduje polyline Googlu (dvojice čísel, přesnost 10^precision); neplatný vstup = null. */
        fun decode(encoded: String, precision: Int = 1): RouteProfile? {
            val factor = Math.pow(10.0, precision.toDouble())
            val d = ArrayList<Double>()
            val e = ArrayList<Double>()
            var i = 0
            var a = 0L
            var b = 0L
            fun next(): Long? {
                var result = 0L
                var shift = 0
                while (true) {
                    if (i >= encoded.length) return null
                    val c = encoded[i++].code - 63
                    if (c < 0 || c > 63) return null
                    result = result or ((c and 0x1f).toLong() shl shift)
                    shift += 5
                    if (c < 0x20) break
                    if (shift > 60) return null
                }
                return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
            }
            while (i < encoded.length) {
                a += next() ?: return null
                b += next() ?: return null
                d.add(a / factor)
                e.add(b / factor)
            }
            return of(d.toDoubleArray(), e.toDoubleArray())
        }

        /** Profil z bodů; vzdálenosti musí neklesat, nejméně dva body. */
        fun of(dist: DoubleArray, elev: DoubleArray): RouteProfile? {
            if (dist.size < 2 || dist.size != elev.size) return null
            for (k in 1 until dist.size) if (dist[k] < dist[k - 1]) return null
            if (dist.last() <= dist.first()) return null
            return RouteProfile(dist, elev)
        }
    }

    val length: Double get() = dist.last()

    /** Výška v místě `d` (lineárně mezi body); mimo trasu null. */
    fun elevationAt(d: Double): Double? {
        if (d < dist.first() || d > dist.last()) return null
        var lo = 0
        var hi = dist.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (dist[mid] <= d) lo = mid else hi = mid
        }
        val span = dist[hi] - dist[lo]
        if (span <= 0.0) return elev[hi]
        return elev[lo] + (elev[hi] - elev[lo]) * (d - dist[lo]) / span
    }

    /** Úsek profilu: průměrný sklon v % a výška na konci; za koncem trasy null. */
    data class Bin(val grade: Double, val endElevation: Double)

    /** Profil od `along` na `span` metrů po `step` m (dalších 5 km po 100 m = 50 úseků). */
    fun ahead(along: Double, span: Double = 5000.0, step: Double = 100.0): List<Bin?> {
        val n = (span / step).toInt()
        return (0 until n).map { k ->
            val s = along + k * step
            val e = along + (k + 1) * step
            val z0 = elevationAt(s)
            val z1 = elevationAt(e)
            if (z0 == null || z1 == null) null else Bin((z1 - z0) / step * 100.0, z1)
        }
    }

    /** Výška na začátku a nejnižší / nejvyšší výška v okně (pro měřítko grafu). */
    fun range(from: Double, to: Double): Pair<Double, Double>? {
        val a = max(from, dist.first())
        val b = min(to, dist.last())
        if (b <= a) return null
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        elevationAt(a)?.let { lo = min(lo, it); hi = max(hi, it) }
        elevationAt(b)?.let { lo = min(lo, it); hi = max(hi, it) }
        for (k in dist.indices) if (dist[k] in a..b) { lo = min(lo, elev[k]); hi = max(hi, elev[k]) }
        return lo to hi
    }
}

/** Stoupání na trase (z `NavigatingRoute.climbs`): začátek a délka podél trasy v m, průměrný sklon v %, převýšení v m. */
data class RouteClimb(val start: Double, val length: Double, val grade: Double, val totalElevation: Double)

/** Co ukázat nad profilem: zbytek právě jetého stoupání, nebo nejbližší další stoupání. */
sealed class ClimbHint {
    /** Ve stoupání: do vrcholu zbývá `distance` m a `elevation` m převýšení (null, když chybí profil). */
    data class ToTop(val distance: Double, val elevation: Double?, val topAt: Double) : ClimbHint()

    /** Před stoupáním: začne za `distance` m, průměrný sklon a délka. */
    data class Next(val distance: Double, val grade: Double, val length: Double) : ClimbHint()

    companion object {
        /** Jen stoupání do `lookAhead` m před jezdcem (dál to na mapě nepotřebuje). */
        fun of(along: Double, climbs: List<RouteClimb>, profile: RouteProfile?, lookAhead: Double = 20_000.0): ClimbHint? {
            val sorted = climbs.sortedBy { it.start }
            sorted.firstOrNull { along >= it.start && along < it.start + it.length }?.let { c ->
                val top = c.start + c.length
                val here = profile?.elevationAt(along)
                val atTop = profile?.elevationAt(top)
                val up = if (here != null && atTop != null) max(0.0, atTop - here) else null
                return ToTop(top - along, up, top)
            }
            return sorted.firstOrNull { it.start > along && it.start - along <= lookAhead }
                ?.let { Next(it.start - along, it.grade, it.length) }
        }
    }
}
