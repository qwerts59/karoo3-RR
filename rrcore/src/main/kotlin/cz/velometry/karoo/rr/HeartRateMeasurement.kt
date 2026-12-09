package cz.velometry.karoo.rr

import kotlin.math.roundToInt

/**
 * Jedno oznámení charakteristiky Heart Rate Measurement (0x2A37) standardní služby Heart Rate (0x180D).
 *
 * @property hr tep (tepy/min)
 * @property rrMs RR intervaly v ms v pořadí, v jakém přišly (může být prázdné – pás je posílá jen s detekovaným úderem)
 * @property contact kontakt elektrod s kůží: true / false, null = pás kontakt nehlásí
 */
data class HeartRateMeasurement(val hr: Int, val rrMs: List<Int>, val contact: Boolean?)

/**
 * Rozbor podle Bluetooth SIG „Heart Rate Service 1.0“, oddíl 3.1 (formát 0x2A37):
 *  - bajt 0 = příznaky: bit 0 tep jako uint16 (jinak uint8), bity 1–2 stav kontaktu (bit 2 = podporováno, bit 1 = kontakt),
 *    bit 3 přítomen Energy Expended (uint16), bit 4 přítomny RR intervaly,
 *  - RR intervaly jsou uint16 little-endian v jednotkách 1/1024 s, kolik se jich vejde do zbytku zprávy.
 * Polar H10 posílá tep jako uint8 a 0–3 RR intervaly v každém oznámení (cca 1× za sekundu).
 * Pro RR se tak nepotřebuje Polar SDK ani spárování (bonding) – stačí veřejná služba tepu, kterou mají i jiné pásy.
 */
object HeartRateMeasurementParser {
    fun parse(data: ByteArray): HeartRateMeasurement? {
        if (data.isEmpty()) return null
        val flags = data[0].toInt() and 0xFF
        var i = 1
        val hr: Int
        if (flags and 0x01 != 0) {
            if (data.size < i + 2) return null
            hr = u16(data, i); i += 2
        } else {
            if (data.size < i + 1) return null
            hr = data[i].toInt() and 0xFF; i += 1
        }
        val contact = if (flags and 0x04 != 0) flags and 0x02 != 0 else null
        if (flags and 0x08 != 0) i += 2 // Energy Expended
        val rr = ArrayList<Int>(4)
        if (flags and 0x10 != 0) {
            while (i + 1 < data.size) {
                rr += rr1024ToMs(u16(data, i))
                i += 2
            }
        }
        return HeartRateMeasurement(hr, rr, contact)
    }

    /** 1/1024 s → ms (zaokrouhlení: chyba ≤ 0,5 ms, pod rozlišením pásu ~1 ms). */
    fun rr1024ToMs(raw: Int): Int = (raw * 1000.0 / 1024.0).roundToInt()

    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
}
