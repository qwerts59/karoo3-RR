package cz.velometry.karoo.rr

/**
 * Barvy jízdních polí (ARGB). Stejné stupnice jako návrh stránky a Velometry: výkon Coggan Z1–Z7, tep Z1–Z5, sklon.
 * Ve světlém motivu jsou barvy textu tmavší odstín kvůli kontrastu na bílé.
 */
object RideColors {
    private val POWER = longArrayOf(0xFF9CA3AF, 0xFF3B82F6, 0xFF22C55E, 0xFFEAB308, 0xFFF97316, 0xFFEF4444, 0xFFA855F7)
    private val POWER_TEXT_LIGHT = longArrayOf(0xFF4B5563, 0xFF1D4ED8, 0xFF15803D, 0xFFA16207, 0xFFC2410C, 0xFFB91C1C, 0xFF7E22CE)
    private val HR = longArrayOf(0xFF9CA3AF, 0xFF3B82F6, 0xFF22C55E, 0xFFF97316, 0xFFEF4444)
    private val HR_TEXT_LIGHT = longArrayOf(0xFF4B5563, 0xFF1D4ED8, 0xFF15803D, 0xFFC2410C, 0xFFB91C1C)

    /** Index zóny (0 = Z1) podle hranic z profilu Karoo; hodnota pod první zónou = Z1, nad poslední = poslední. */
    fun zoneIndex(value: Double, zones: List<Pair<Int, Int>>): Int? {
        if (zones.isEmpty()) return null
        val i = zones.indexOfFirst { value <= it.second }
        return if (i < 0) zones.size - 1 else i
    }

    /** Barva zóny výkonu; víc než 7 zón (vlastní nastavení) dostane barvu poslední. */
    fun power(zone: Int, light: Boolean = false): Int = pick(if (light) POWER_TEXT_LIGHT else POWER, zone)
    fun powerFill(zone: Int): Int = pick(POWER, zone)

    /** Barva zóny tepu; Karoo dává 5 zón, jiný počet se namapuje poměrem. */
    fun hr(zone: Int, count: Int, light: Boolean = false): Int {
        val i = if (count <= 1) 0 else Math.round(zone * (HR.size - 1).toDouble() / (count - 1)).toInt()
        return pick(if (light) HR_TEXT_LIGHT else HR, i)
    }
    fun hrFill(zone: Int, count: Int): Int = hr(zone, count, false)

    /** Sklon: z kopce šedomodrá, 0–3 zelená, 3–6 žlutá, 6–9 oranžová, 9–12 červená, nad 12 fialová. */
    fun grade(g: Double, light: Boolean = false): Int = when {
        g < 0 -> if (light) 0xFF475569.toInt() else 0xFF94A3B8.toInt()
        g < 3 -> if (light) 0xFF15803D.toInt() else 0xFF22C55E.toInt()
        g < 6 -> if (light) 0xFFA16207.toInt() else 0xFFEAB308.toInt()
        g < 9 -> if (light) 0xFFC2410C.toInt() else 0xFFF97316.toInt()
        g < 12 -> if (light) 0xFFB91C1C.toInt() else 0xFFEF4444.toInt()
        else -> if (light) 0xFF7E22CE.toInt() else 0xFFA855F7.toInt()
    }

    /** Výplň sloupce profilu (vždy plná barva, i ve světlém motivu). */
    fun gradeFill(g: Double): Int = if (g < 0) 0xFF64748B.toInt() else grade(g, false)

    private fun pick(a: LongArray, i: Int) = a[i.coerceIn(0, a.size - 1)].toInt()
}
