package cz.velometry.karoo.rr

import kotlin.math.roundToInt

/**
 * Živé DFA α1 z úderů přicházejících z pásu – stejné okno a pravidla jako `shared/dfa.ts → dfaWindows` ve Velometry
 * (okno 2 min, přepočet po 5 s, nejméně 100 úderů, nejvýš 5 % artefaktů), aby hodnota na Karoo odpovídala křivce
 * v detailu jízdy.
 *
 * Čas úderu: poslední úder oznámení = čas příchodu, dřívější o součet následujících intervalů dřív (jako parser Velometry).
 * Výpadek (pás odpojený, ztracená oznámení) se pozná podle mezery mezi posledním úderem a začátkem nového oznámení;
 * chybějící údery se započtou jako artefakty, takže okno s výpadkem se nepočítá – nic se nedopočítává.
 * Nemožné hodnoty (≤ 200 ms nebo ≥ 3000 ms) jsou artefakty jako v parseru Velometry.
 *
 * Čas je monotónní v ms (na Androidu `SystemClock.elapsedRealtime()`); třída je bezpečná pro více vláken.
 */
class LiveDfa {
    sealed class Result {
        /** α1 posledních 2 min; [artifactPct] = podíl opravených a chybějících úderů v %. */
        data class Value(val alpha1: Double, val artifactPct: Double, val beats: Int) : Result()
        /** Okno ještě není plné (prvních 2 min po připojení nebo po resetu). */
        data class WarmingUp(val secondsLeft: Int) : Result()
        /** V okně je málo úderů (výpadek pásu) nebo nefyziologicky mnoho. */
        data class TooFewBeats(val beats: Int) : Result()
        /** Víc než 5 % artefaktů – hodnota by byla zkreslená. */
        data class TooManyArtifacts(val artifactPct: Double) : Result()
    }

    private val beatT = ArrayDeque<Long>()
    private val beatRr = ArrayDeque<Double>()
    private val badT = ArrayDeque<Long>()
    private var lastBeat: Long? = null
    private var since: Long? = null

    @Synchronized
    fun reset() {
        beatT.clear(); beatRr.clear(); badT.clear()
        lastBeat = null
        since = null
    }

    /** Údery jednoho oznámení z pásu (ms, v pořadí příchodu) přijaté v čase [nowMs]. */
    @Synchronized
    fun add(rrMs: List<Int>, nowMs: Long) {
        if (rrMs.isEmpty()) return
        if (since == null) since = nowMs
        val valid = rrMs.filter { it in (MIN_RR + 1) until MAX_RR }
        val prev = lastBeat
        val start = nowMs - valid.sum()
        if (prev != null && start - prev > GAP_TOLERANCE_MS) {
            // výpadek: kolik úderů by se do mezery vešlo při posledním známém intervalu
            val typical = beatRr.lastOrNull() ?: valid.firstOrNull()?.toDouble() ?: 1000.0
            val missing = ((start - prev) / typical).roundToInt().coerceIn(1, MAX_GAP_MARKS)
            repeat(missing) { badT.addLast(prev) }
        }
        repeat(rrMs.size - valid.size) { badT.addLast(maxOf(prev ?: nowMs, start)) }
        var t = start
        var last = prev ?: Long.MIN_VALUE
        for (rr in valid) {
            t += rr
            val at = maxOf(t, last) // čas nikdy nejde zpět
            beatT.addLast(at)
            beatRr.addLast(rr.toDouble())
            last = at
        }
        if (valid.isNotEmpty()) lastBeat = last
        prune(nowMs)
    }

    /** α1 za okno končící v [nowMs]. */
    @Synchronized
    fun compute(nowMs: Long): Result {
        prune(nowMs)
        val s = since ?: return Result.WarmingUp((Dfa.WINDOW_MS / 1000).toInt())
        if (nowMs - s < Dfa.WINDOW_MS) return Result.WarmingUp(((Dfa.WINDOW_MS - (nowMs - s) + 999) / 1000).toInt())
        val beats = beatRr.size
        if (beats < Dfa.MIN_BEATS || beats > Dfa.MAX_BEATS) return Result.TooFewBeats(beats)
        val (rr, artifacts) = Dfa.correctArtifacts(beatRr.toDoubleArray())
        val bad = badT.size
        val pct = (artifacts + bad).toDouble() / (beats + bad)
        if (pct > Dfa.MAX_ARTIFACT) return Result.TooManyArtifacts(pct * 100)
        val a = Dfa.alpha1(rr) ?: return Result.TooFewBeats(beats)
        if (!a.isFinite()) return Result.TooFewBeats(beats)
        return Result.Value(a, pct * 100, beats)
    }

    private fun prune(nowMs: Long) {
        val from = nowMs - Dfa.WINDOW_MS
        while (beatT.isNotEmpty() && beatT.first() <= from) { beatT.removeFirst(); beatRr.removeFirst() }
        while (badT.isNotEmpty() && badT.first() <= from) badT.removeFirst()
    }

    companion object {
        const val MIN_RR = 200
        const val MAX_RR = 3000
        /** Mezera mezi úderem a začátkem dalšího oznámení, která už je výpadek (pás posílá jednou za sekundu). */
        const val GAP_TOLERANCE_MS = 2_500L
        private const val MAX_GAP_MARKS = 1000
    }
}
