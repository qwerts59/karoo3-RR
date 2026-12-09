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
    }

    @Test
    fun skladaKrokyPostupne() {
        val t = WorkoutTrack()
        // 4 kroky: rozcvičení 10 min 150 W, pak dalších 30 min tréninku
        t.update(0, 4, 600_000.0, 2_400_000.0, 150.0)
        t.update(0, 4, 300_000.0, 2_100_000.0, 150.0)
        var v = assertNotNull(t.view())
        assertEquals(4, v.bars.size)
        assertEquals(WorkoutTrack.State.CURRENT, v.bars[0].state)
        assertEquals(150.0, v.bars[0].target)
        // aktuální 10 min, budoucí 3 × 10 min (30 min zbytek po kroku) → poloha 5/40
        assertEquals(0.25, v.bars[0].width, 1e-9)
        assertEquals(0.125, v.position, 1e-9)
        assertNull(v.bars[1].target)
        // krok 0 doběhne, krok 1: 4 min 260 W
        t.update(0, 4, 0.0, 1_800_000.0, 150.0)
        t.update(1, 4, 240_000.0, 1_800_000.0, 260.0)
        t.update(1, 4, 120_000.0, 1_680_000.0, 260.0)
        v = assertNotNull(t.view())
        assertEquals(WorkoutTrack.State.PAST, v.bars[0].state)
        assertEquals(150.0, v.bars[0].target)
        assertEquals(260.0, v.bars[1].target)
        val total = 600.0 + 240.0 + 1560.0
        assertEquals(600.0 / total, v.bars[0].width, 1e-9)
        assertEquals((600.0 + 120.0) / total, v.position, 1e-9)
    }

    @Test
    fun novyTreninkZacneZnovu() {
        val t = WorkoutTrack()
        t.update(2, 5, 60_000.0, 600_000.0, 200.0)
        t.update(0, 3, 60_000.0, 300_000.0, 100.0)
        val v = assertNotNull(t.view())
        assertEquals(3, v.bars.size)
        assertEquals(0.0, v.bars[0].start, 1e-9)
    }
}
