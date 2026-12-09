package cz.velometry.karoo.rr

/**
 * Barvy jízdních polí (ARGB) – stupnice jako vestavěná pole Karoo (přání vlastníka 2026-12-09).
 *
 * Zdroj hodnot: paleta „Karoo“ rozšíření Barberfish (github.com/jpweytjens/Barberfish, docs/color-palettes.md,
 * docs/palettes/palette-{power,hr,grade}-karoo.svg). Hammerhead barvy nezveřejňuje a Barberfish neuvádí, že je opsal
 * z firmwaru – je to nejlepší dostupná shoda, ověřit na zařízení. Každá barva má tři podoby: číslo na tmavém pozadí,
 * číslo na světlém (tmavší odstín) a výplň (proužek zón, štítek) s černým nebo bílým textem podle jasu.
 * Sklon: stejné barvy po pásmech 0/2/5/8/11/14/20 %; z kopce Karoo nebarví – tady šedomodrá.
 */
object RideColors {
    private val DARK = longArrayOf(0xFF22AA48, 0xFF40D078, 0xFFF0D800, 0xFFF08868, 0xFFF86421, 0xFFFC5C61, 0xFFDE5AF3)
    private val LIGHT = longArrayOf(0xFF1A8C3A, 0xFF3BC16F, 0xFFC0AC00, 0xFFF08868, 0xFFF06020, 0xFFD01020, 0xFF9020A0)
    private val FILL = longArrayOf(0xFF1A8C3A, 0xFF40D078, 0xFFF0D800, 0xFFF08868, 0xFFF06020, 0xFFD01020, 0xFF9020A0)
    // text na výplni: bílý na tmavých odstínech (Z1, Z5–Z7), černý na světlých
    private val FILL_INK = longArrayOf(0xFFFFFFFF, 0xFF000000, 0xFF000000, 0xFF000000, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF)
    // tep má 5 zón: Z1–Z4 jako výkon, Z5 = červená (index 5 stupnice)
    private val HR_MAP = intArrayOf(0, 1, 2, 3, 5)

    /** Index zóny (0 = Z1) podle hranic z profilu Karoo; hodnota pod první zónou = Z1, nad poslední = poslední. */
    fun zoneIndex(value: Double, zones: List<Pair<Int, Int>>): Int? {
        if (zones.isEmpty()) return null
        val i = zones.indexOfFirst { value <= it.second }
        return if (i < 0) zones.size - 1 else i
    }

    /** Barva čísla výkonu v zóně; víc než 7 zón (vlastní nastavení) dostane barvu poslední. */
    fun power(zone: Int, light: Boolean = false): Int = pick(if (light) LIGHT else DARK, zone)
    fun powerFill(zone: Int): Int = pick(FILL, zone)
    fun powerFillInk(zone: Int): Int = pick(FILL_INK, zone)

    /** Barva čísla tepu; Karoo dává 5 zón, jiný počet se namapuje poměrem. */
    fun hr(zone: Int, count: Int, light: Boolean = false): Int = pick(if (light) LIGHT else DARK, hrSlot(zone, count))
    fun hrFill(zone: Int, count: Int): Int = pick(FILL, hrSlot(zone, count))

    private fun hrSlot(zone: Int, count: Int): Int {
        val i = if (count <= 1) 0 else Math.round(zone * (HR_MAP.size - 1).toDouble() / (count - 1)).toInt()
        return HR_MAP[i.coerceIn(0, HR_MAP.size - 1)]
    }

    /** Pásmo sklonu 0–6 podle hranic Karoo (0/2/5/8/11/14/20 %); z kopce null. */
    fun gradeBand(g: Double): Int? = when {
        g < 0 -> null
        g < 2 -> 0
        g < 5 -> 1
        g < 8 -> 2
        g < 11 -> 3
        g < 14 -> 4
        g < 20 -> 5
        else -> 6
    }

    fun grade(g: Double, light: Boolean = false): Int =
        gradeBand(g)?.let { pick(if (light) LIGHT else DARK, it) } ?: (if (light) 0xFF475569.toInt() else 0xFF94A3B8.toInt())

    /** Výplň sloupce profilu (vždy plná barva, i ve světlém motivu). */
    fun gradeFill(g: Double): Int = gradeBand(g)?.let { pick(FILL, it) } ?: 0xFF64748B.toInt()

    /** Barvy účinku větru: proti = červená, v zádech = zelená, z boku = žlutá (stejné odstíny jako zóny). */
    fun windHead(light: Boolean) = pick(if (light) LIGHT else DARK, 5)
    fun windTail(light: Boolean) = pick(if (light) LIGHT else DARK, 1)
    fun windCross(light: Boolean) = pick(if (light) LIGHT else DARK, 2)

    /** DFA α1 barvou pásma: nad aerobním prahem (≥ 0,75) zelená, mezi prahy žlutá, pod 0,5 červená. */
    fun dfa(a1: Double, light: Boolean = false) = pick(if (light) LIGHT else DARK, if (a1 >= Dfa.HRVT1) 1 else if (a1 >= Dfa.HRVT2) 2 else 5)

    private fun pick(a: LongArray, i: Int) = a[i.coerceIn(0, a.size - 1)].toInt()
}
