package cz.velometry.karoo.rr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class WorkoutTrackTest {
    @Test
    fun bezTreninku() {
        val t = WorkoutTrack()
        t.update(null, 0, null, null, null)
        assertNull(t.view())
        assertNull(t.left())
    }

    @Test
    fun skladaKrokyPostupneZbytekJednimBlokem() {
        val t = WorkoutTrack()
        // 4 kroky: rozcvičení 10 min 150 W, pak dalších 30 min tréninku
        t.update(0, 4, 600_000.0, 2_400_000.0, 150.0)
        t.update(0, 4, 300_000.0, 2_100_000.0, 150.0)
        var v = assertNotNull(t.view())
        // aktuální krok + jeden šedý blok zbytku (30 min)
        assertEquals(2, v.bars.size)
        assertEquals(WorkoutTrack.State.CURRENT, v.bars[0].state)
        assertEquals(150.0, v.bars[0].target)
        assertEquals(0.25, v.bars[0].width, 1e-9)
        assertEquals(WorkoutTrack.State.FUTURE, v.bars[1].state)
        assertNull(v.bars[1].target)
        assertEquals(0.125, v.position, 1e-9)
        // krok 0 doběhne, krok 1: 4 min 260 W
        t.update(0, 4, 0.0, 1_800_000.0, 150.0)
        t.update(1, 4, 240_000.0, 1_800_000.0, 260.0)
        t.update(1, 4, 120_000.0, 1_680_000.0, 260.0)
        v = assertNotNull(t.view())
        assertEquals(3, v.bars.size)
        assertEquals(WorkoutTrack.State.PAST, v.bars[0].state)
        assertEquals(260.0, v.bars[1].target)
        val total = 600.0 + 240.0 + 1560.0
        assertEquals(600.0 / total, v.bars[0].width, 1e-9)
        assertEquals((600.0 + 120.0) / total, v.position, 1e-9)
    }

    @Test
    fun zbytekTreninkuOdpocitavaSamKdyzKarooPosilaPorad55min() {
        val t = WorkoutTrack()
        val total = 55 * 60_000.0
        // rozcvičení 3 min, Karoo posílá stále 55:00
        t.update(0, 7, 180_000.0, total, 120.0)
        assertEquals(total, t.left()!!, 1e-9)
        t.update(0, 7, 120_000.0, total, 120.0)
        assertEquals(total - 60_000.0, t.left()!!, 1e-9)
        t.update(0, 7, 1_000.0, total, 120.0)
        // další krok: zbytek předchozího se započte
        t.update(1, 7, 720_000.0, total, 200.0)
        assertEquals(total - 180_000.0, t.left()!!, 1e-9)
        t.update(1, 7, 700_000.0, total, 200.0)
        assertEquals(total - 200_000.0, t.left()!!, 1e-9)
        // pošle-li Karoo novou hodnotu, platí ona
        t.update(1, 7, 690_000.0, 2_900_000.0, 200.0)
        assertEquals(2_900_000.0, t.left()!!, 1e-9)
    }

    @Test
    fun novyTreninkZacneZnovu() {
        val t = WorkoutTrack()
        t.update(2, 5, 60_000.0, 600_000.0, 200.0)
        t.update(0, 3, 60_000.0, 300_000.0, 100.0)
        val v = assertNotNull(t.view())
        assertEquals(0.0, v.bars[0].start, 1e-9)
        assertEquals(300_000.0, t.left()!!, 1e-9)
    }
}
