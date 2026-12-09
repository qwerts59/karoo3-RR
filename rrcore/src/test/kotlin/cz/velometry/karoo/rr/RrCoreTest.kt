package cz.velometry.karoo.rr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HeartRateMeasurementTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `uint8 tep a dva RR intervaly jako z Polar H10`() {
        // příznaky 0x16: RR přítomny, kontakt podporován a je; tep 72; RR 845/1024 s a 860/1024 s
        val m = HeartRateMeasurementParser.parse(bytes(0x16, 72, 0x4D, 0x03, 0x5C, 0x03))!!
        assertEquals(72, m.hr)
        assertEquals(listOf(825, 840), m.rrMs)
        assertEquals(true, m.contact)
    }

    @Test
    fun `uint16 tep, energie a bez RR`() {
        val m = HeartRateMeasurementParser.parse(bytes(0x09, 0x2C, 0x01, 0x10, 0x00))!!
        assertEquals(300, m.hr)
        assertEquals(emptyList(), m.rrMs)
        assertNull(m.contact)
    }

    @Test
    fun `energie pred RR se preskoci, liche bajty na konci se ignoruji`() {
        val m = HeartRateMeasurementParser.parse(bytes(0x18, 60, 0x05, 0x00, 0x00, 0x04, 0x01))!!
        assertEquals(listOf(1000), m.rrMs)
    }

    @Test
    fun `kratka nebo prazdna zprava`() {
        assertNull(HeartRateMeasurementParser.parse(ByteArray(0)))
        assertNull(HeartRateMeasurementParser.parse(bytes(0x01, 0x10)))
    }
}

class RrBatcherTest {
    @Test
    fun `davky po peti, poradova cisla navazuji`() {
        val b = RrBatcher()
        b.add(listOf(800, 801, 802, 803, 804, 805, 806))
        assertEquals(RrBatch(0, listOf(800, 801, 802, 803, 804)), b.take())
        assertEquals(RrBatch(5, listOf(805, 806)), b.take())
        assertEquals(RrBatch(7, emptyList()), b.take())
        assertEquals(7, b.written())
    }

    @Test
    fun `zahozene udery posunou cislo, takze mezera je videt`() {
        val b = RrBatcher()
        b.add(listOf(800, 810))
        b.discardPending()
        b.add(listOf(820))
        assertEquals(RrBatch(2, listOf(820)), b.take())
    }

    @Test
    fun `preplnena fronta zahodi nejstarsi`() {
        val b = RrBatcher(maxPending = 3)
        b.add(listOf(1, 2, 3, 4, 5))
        assertEquals(RrBatch(2, listOf(3, 4, 5)), b.take())
    }
}

class RrFitProtocolTest {
    @Test
    fun `cisla poli jdou od nuly po sobe a nazvy odpovidaji Velometry`() {
        assertEquals((0 until 2 + RrFitProtocol.SLOTS).map { it.toShort() }, RrFitProtocol.ALL.map { it.number })
        assertEquals(
            listOf("rr_interval_seq", "rr_interval_count", "rr_interval_1", "rr_interval_2", "rr_interval_3", "rr_interval_4", "rr_interval_5"),
            RrFitProtocol.ALL.map { it.name },
        )
    }

    @Test
    fun `hodnoty zaznamu - vzdy cislo a pocet, sloty jen platne`() {
        val v = RrFitProtocol.values(RrBatch(4_294_967_297L, listOf(812, 70000)))
        assertEquals(
            listOf("rr_interval_seq" to 1.0, "rr_interval_count" to 2.0, "rr_interval_1" to 812.0, "rr_interval_2" to 65534.0),
            v.map { it.first.name to it.second },
        )
        assertEquals(listOf("rr_interval_seq" to 0.0, "rr_interval_count" to 0.0), RrFitProtocol.values(RrBatch(0, emptyList())).map { it.first.name to it.second })
    }
}
