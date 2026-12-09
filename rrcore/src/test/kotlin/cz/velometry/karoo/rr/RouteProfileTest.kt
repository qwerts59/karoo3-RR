package cz.velometry.karoo.rr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteProfileTest {
    /** Kodér polyline Googlu – jen pro test (Karoo profil kóduje sám). */
    private fun encode(points: List<Pair<Double, Double>>, precision: Int = 1): String {
        val f = Math.pow(10.0, precision.toDouble())
        val sb = StringBuilder()
        var pa = 0L
        var pb = 0L
        fun put(v: Long) {
            var x = if (v < 0) (v shl 1).inv() else v shl 1
            while (x >= 0x20) {
                sb.append(((0x20 or (x and 0x1f).toInt()) + 63).toChar())
                x = x shr 5
            }
            sb.append((x + 63).toInt().toChar())
        }
        for ((a, b) in points) {
            val ia = Math.round(a * f)
            val ib = Math.round(b * f)
            put(ia - pa)
            put(ib - pb)
            pa = ia
            pb = ib
        }
        return sb.toString()
    }

    @Test
    fun dekodujePrikladGooglu() {
        // příklad z dokumentace Googlu (přesnost 5)
        val p = assertNotNull(RouteProfile.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", precision = 5))
        assertEquals(43.252, p.length, 1e-9)
        assertEquals(-120.2, p.elevationAt(38.5)!!, 1e-9)
    }

    @Test
    fun profilDopreduPoUsecich() {
        // 0–1000 m stoupá 6 %, pak 1000 m z kopce −4 %, výška začíná na 300 m
        val pts = listOf(0.0 to 300.0, 1000.0 to 360.0, 2000.0 to 320.0)
        val p = assertNotNull(RouteProfile.decode(encode(pts)))
        val bins = p.ahead(along = 500.0, span = 2000.0, step = 100.0)
        assertEquals(20, bins.size)
        assertEquals(6.0, bins[0]!!.grade, 1e-6)
        assertEquals(-4.0, bins[6]!!.grade, 1e-6)
        // za koncem trasy (2000 m) úsek chybí – nic se nevymýšlí
        assertNull(bins[15])
        assertEquals(330.0 to 360.0, p.range(500.0, 1500.0))
    }

    @Test
    fun stoupaniVrcholANasledujici() {
        val p = RouteProfile.of(doubleArrayOf(0.0, 1000.0, 3000.0, 4000.0), doubleArrayOf(200.0, 200.0, 340.0, 340.0))!!
        val climbs = listOf(RouteClimb(1000.0, 2000.0, 7.0, 140.0), RouteClimb(9000.0, 800.0, 5.0, 40.0))
        val inClimb = ClimbHint.of(1600.0, climbs, p) as ClimbHint.ToTop
        assertEquals(1400.0, inClimb.distance, 1e-9)
        assertEquals(98.0, inClimb.elevation!!, 1e-6)
        val before = ClimbHint.of(500.0, climbs, p) as ClimbHint.Next
        assertEquals(500.0, before.distance, 1e-9)
        val after = ClimbHint.of(3500.0, climbs, p) as ClimbHint.Next
        assertEquals(5500.0, after.distance, 1e-9)
        assertNull(ClimbHint.of(9900.0, climbs, p))
    }

    @Test
    fun neplatnyVstup() {
        assertNull(RouteProfile.decode("~"))
        assertNull(RouteProfile.of(doubleArrayOf(0.0), doubleArrayOf(1.0)))
    }

    @Test
    fun zonyABarvy() {
        val zones = listOf(0 to 140, 141 to 190, 191 to 225, 226 to 260, 261 to 300, 301 to 380, 381 to 2000)
        assertEquals(4, RideColors.zoneIndex(268.0, zones))
        assertEquals(0, RideColors.zoneIndex(0.0, zones))
        assertEquals(6, RideColors.zoneIndex(5000.0, zones))
        assertNull(RideColors.zoneIndex(100.0, emptyList()))
        assertTrue(RideColors.grade(6.8) == 0xFFF0D800.toInt())
        assertTrue(RideColors.grade(18.0) == 0xFFFC5C61.toInt())
        assertEquals(null, RideColors.gradeBand(-3.0))
        assertEquals(6, RideColors.gradeBand(20.0))
        // tep Z5 = červená jako výkon Z6
        assertEquals(RideColors.power(5), RideColors.hr(4, 5))
    }
}
