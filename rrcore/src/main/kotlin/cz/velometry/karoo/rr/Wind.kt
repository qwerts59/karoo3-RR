package cz.velometry.karoo.rr

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Vítr vůči směru jízdy. Vstup = vítr z předpovědi (Open-Meteo `wind_direction_10m` = odkud fouká, ve stupních od severu;
 * `wind_speed_10m` v km/h, výška 10 m – u země bývá slabší) a směr jízdy z Karoo (stupně od severu).
 *
 * `relative` = odkud fouká vůči jezdci: 0 = přímo zepředu, 90 = zprava, ±180 = zezadu, −90 = zleva.
 * `headwind` = složka proti jezdci (km/h), záporná = do zad (v·cos úhlu).
 */
data class RelativeWind(val relative: Double, val speed: Double, val headwind: Double) {
    enum class Kind { HEAD, TAIL, CROSS_LEFT, CROSS_RIGHT, CALM }

    /** Slovní druh: do 45° od osy čelní / zadní, jinak boční; pod 3 km/h bezvětří. */
    val kind: Kind
        get() = when {
            speed < 3.0 -> Kind.CALM
            abs(relative) <= 45.0 -> Kind.HEAD
            abs(relative) >= 135.0 -> Kind.TAIL
            relative > 0 -> Kind.CROSS_RIGHT
            else -> Kind.CROSS_LEFT
        }

    companion object {
        fun of(windFromDeg: Double, speedKmh: Double, headingDeg: Double): RelativeWind {
            var rel = (windFromDeg - headingDeg) % 360.0
            if (rel > 180.0) rel -= 360.0
            if (rel <= -180.0) rel += 360.0
            return RelativeWind(rel, speedKmh, speedKmh * cos(Math.toRadians(rel)))
        }
    }
}

/** Dotaz na aktuální vítr – poloha zaokrouhlená na 0,01° (≈ 1 km), jako počasí ve Velometry; nic jiného se neposílá. */
object WindRequest {
    fun url(lat: Double, lon: Double): String {
        fun r(x: Double) = ((x * 100).roundToInt() / 100.0).toString()
        return "https://api.open-meteo.com/v1/forecast?latitude=${r(lat)}&longitude=${r(lon)}" +
            "&current=wind_speed_10m,wind_direction_10m&wind_speed_unit=kmh"
    }

    /** Vytáhne `current.wind_speed_10m` a `wind_direction_10m` z odpovědi (bez knihovny JSON – rrcore je čistý JVM). */
    fun parse(json: String): Pair<Double, Double>? {
        val cur = json.substringAfter("\"current\":", "").ifEmpty { return null }
        fun num(key: String): Double? =
            Regex("\"$key\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?)").find(cur)?.groupValues?.get(1)?.toDoubleOrNull()
        val speed = num("wind_speed_10m") ?: return null
        val dir = num("wind_direction_10m") ?: return null
        return speed to dir
    }
}
