package cz.velometry.karoo.rr

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Shoda s Velometry: očekávané hodnoty spočítala implementace `shared/dfa.ts` (Velometry) nad stejnými řadami
 * ze stejného generátoru (Park–Miller, přesný v Long i v double JavaScriptu).
 */
class DfaTest {
    private fun series(kind: Int, n: Int, seed: Long): IntArray {
        var x = seed
        fun u(): Double { x = (x * 48271) % 2147483647; return x / 2147483647.0 }
        var z = 0.0
        return IntArray(n) { i ->
            when (kind) {
                0 -> { z = 0.95 * z + 40 * (u() - 0.5); jsRound(820 + z) }
                1 -> jsRound(520 + 40 * (u() - 0.5))
                else -> { z = 0.8 * z + 30 * (u() - 0.5); if (i % 37 == 20) jsRound(1.6 * (700 + z)) else jsRound(700 + z) }
            }
        }
    }

    /** Math.round z JavaScriptu (půlky nahoru). */
    private fun jsRound(v: Double) = kotlin.math.floor(v + 0.5).toInt()

    private fun close(expected: Double, actual: Double?) =
        assertTrue(actual != null && abs(expected - actual) < 1e-9, "očekáváno $expected, je $actual")

    @Test
    fun `α1 a oprava artefaktů jako ve Velometry`() {
        val cases = listOf(Triple(0, 1.38585591915510, 0), Triple(1, 0.525264549402250, 0), Triple(2, 1.19271940606478, 4))
        for ((kind, alpha, artifacts) in cases) {
            val (rr, n) = Dfa.correctArtifacts(series(kind, 150, 42L + kind).map { it.toDouble() }.toDoubleArray())
            assertEquals(artifacts, n, "artefakty řady $kind")
            close(alpha, Dfa.alpha1(rr))
        }
        // bez opravy by artefakty α1 výrazně zkreslily (Velometry: 0,6216)
        close(0.621644555465311, Dfa.alpha1(series(2, 150, 44L).map { it.toDouble() }.toDoubleArray()))
    }

    @Test
    fun `živé okno po 5 s dává stejné hodnoty jako dfaWindows ve Velometry`() {
        val expected = doubleArrayOf(1.41109381981339, 1.38463977587436, 1.43167806851956, 1.36950244464101, 1.45838672576510, 1.38538725915732, 1.45392303174944, 1.47951837695552, 1.36953210159913, 1.46438034608426, 1.38005451071954, 1.42763126444526, 1.38254526579807, 1.43896044702245, 1.44066114117331, 1.37303749796651, 1.40793100222768, 1.36389163476033, 1.37592233169391, 1.40797307983507, 1.37834717367051, 1.39863813437506, 1.29909420449999, 1.35019755838780, 1.32944918815759, 1.32314210041264, 1.29052707958358, 1.24327123908682, 1.31830775228054, 1.23188982301716, 1.37145283959635, 1.29151900642578, 1.29914170090411, 1.27515457562425, 1.27069219953333, 1.39371263515311, 1.34306019884808, 1.34281354637852, 1.32226262934802, 1.29500325190228)
        val beats = intArrayOf(151, 151, 152, 152, 152, 151, 151, 151, 151, 151, 150, 150, 149, 149, 149, 149, 149, 149, 149, 148, 148, 148, 148, 147, 147, 147, 146, 146, 147, 147, 148, 149, 149, 149, 149, 149, 149, 149, 149, 149)
        val s = series(0, 400, 7L)
        val dfa = LiveDfa()
        // údery po jednom, čas příchodu = konec úderu; první úder končí přesně ve 2 s (hranice oken jsou pak v obou
        // implementacích přesná čísla – JavaScript počítá v sekundách jako double)
        val times = LongArray(s.size)
        var acc = 2000L - s[0]
        for (i in s.indices) { acc += s[i]; times[i] = acc }
        val got = mutableListOf<LiveDfa.Result>()
        var next = times[0] + Dfa.WINDOW_MS
        for (i in s.indices) {
            while (next < times[i]) { got += dfa.compute(next); next += Dfa.STEP_MS }
            dfa.add(listOf(s[i]), times[i])
        }
        while (next <= times.last()) { got += dfa.compute(next); next += Dfa.STEP_MS }
        assertEquals(expected.size, got.size)
        for (k in expected.indices) {
            val v = got[k] as? LiveDfa.Result.Value ?: error("okno $k: ${got[k]}")
            close(expected[k], v.alpha1)
            assertEquals(beats[k], v.beats, "údery v okně $k")
        }
    }

    @Test
    fun `prvních 2 min se čeká, výpadek pásu okno vyřadí, nemožné hodnoty jsou artefakty`() {
        val dfa = LiveDfa()
        var t = 0L
        fun beat(rr: Int) { t += rr; dfa.add(listOf(rr), t) }
        repeat(60) { beat(800 + (it % 7) * 10) }
        assertTrue(dfa.compute(t) is LiveDfa.Result.WarmingUp)
        repeat(160) { beat(800 + (it % 7) * 10 + (it % 3) * 15) }
        assertTrue(dfa.compute(t) is LiveDfa.Result.Value, "${dfa.compute(t)}")
        // výpadek 20 s: ~25 chybějících úderů ze ~150 → přes 5 % → hodnota se nedává
        t += 20_000
        repeat(5) { beat(800) }
        val r = dfa.compute(t)
        assertTrue(r is LiveDfa.Result.TooManyArtifacts || r is LiveDfa.Result.TooFewBeats, "$r")
        // po dalších 2 min bez výpadku je hodnota zpět
        repeat(170) { beat(800 + (it % 5) * 12) }
        assertTrue(dfa.compute(t) is LiveDfa.Result.Value, "${dfa.compute(t)}")
        // nemožné hodnoty: 10 z ~150 = přes 5 %
        repeat(10) { t += 800; dfa.add(listOf(150), t) }
        assertTrue(dfa.compute(t) is LiveDfa.Result.TooManyArtifacts, "${dfa.compute(t)}")
        dfa.reset()
        assertTrue(dfa.compute(t) is LiveDfa.Result.WarmingUp)
    }

    @Test
    fun `údery jednoho oznámení se časují zpětně od příchodu`() {
        val dfa = LiveDfa()
        // 2 údery v oznámení ~ každou 1,5 s při tepu 80 → bez mezer, žádné artefakty
        var t = 0L
        var rem = 0
        val rr = 750
        repeat(250) { t += 1500; dfa.add(listOf(rr, rr), t); rem++ }
        val r = dfa.compute(t)
        assertTrue(r is LiveDfa.Result.Value || r is LiveDfa.Result.TooFewBeats, "$r")
        if (r is LiveDfa.Result.Value) assertEquals(0.0, r.artifactPct)
        assertEquals(160, (Dfa.WINDOW_MS / rr).toDouble().roundToInt())
    }
}
