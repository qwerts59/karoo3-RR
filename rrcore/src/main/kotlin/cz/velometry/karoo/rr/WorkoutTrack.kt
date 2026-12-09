package cz.velometry.karoo.rr

/**
 * Náhled struktury tréninku pro trenažérovou stránku, skládaný postupně z toho, co Karoo posílá.
 *
 * karoo-ext nedává celý plán tréninku – jen číslo kroku (od 0) a počet kroků, cíl aktuálního kroku, čas do konce kroku
 * a čas do konce tréninku (oba v ms; u konce kroku ověřeno na zařízení rozšířením karoo-maverick-hud). Proto:
 * - kroky, které už proběhly (a jsme je viděli), mají skutečnou délku a cíl;
 * - aktuální krok má délku = čas do konce kroku při prvním pozorování + nic víc (přišli-li jsme uprostřed kroku, je
 *   kratší, než byl v plánu – lepší než vymýšlet);
 * - budoucí kroky cíl nemají (šedé), jejich délky jsou zbývající čas tréninku po aktuálním kroku rozdělený rovným dílem
 *   – je to odhad, kreslí se jen jako šedé obdélníky;
 * - kroky před prvním pozorováním (rozšíření spuštěné uprostřed tréninku) mají průměrnou délku známých kroků, šedě.
 * Pauza čas kroku nezastaví falešně: postup v kroku se bere z odpočtu Karoo, ne z hodin.
 */
class WorkoutTrack {
    enum class State { PAST, CURRENT, FUTURE }

    /** Úsek náhledu: začátek a šířka jako podíl celé délky (0–1), cíl ve W (null = neznámý / ne výkonem). */
    data class Bar(val start: Double, val width: Double, val target: Double?, val state: State)

    data class View(val bars: List<Bar>, val position: Double)

    private data class Step(var durMs: Double, var target: Double?)

    private val steps = HashMap<Int, Step>()
    private var count = 0
    private var current = -1
    private var currentFirstRemain = 0.0
    private var currentRemain = 0.0
    private var totalRemain: Double? = null

    /**
     * Nové hodnoty od Karoo. [step] od 0, [stepCount] > 0 jen při načteném tréninku; [stepRemainMs] = čas do konce kroku,
     * [totalRemainMs] = čas do konce tréninku, [targetW] = cílový výkon kroku (střed pásma), null bez cíle výkonem.
     */
    fun update(step: Int?, stepCount: Int, stepRemainMs: Double?, totalRemainMs: Double?, targetW: Double?) {
        if (stepCount <= 0 || step == null || step < 0) {
            reset()
            return
        }
        if (stepCount != count || step < current) {
            // jiný trénink nebo jeho nový začátek
            reset()
            count = stepCount
        }
        val remain = (stepRemainMs ?: 0.0).coerceAtLeast(0.0)
        if (step != current) {
            // předchozí krok skončil: jeho délka = co z něj uběhlo podle odpočtu
            if (current >= 0) steps[current]?.let { it.durMs = (currentFirstRemain - currentRemain).coerceAtLeast(0.0) }
            current = step
            currentFirstRemain = remain
            steps[step] = Step(remain, targetW)
        }
        currentRemain = remain
        steps[step]?.let { s ->
            if (remain > currentFirstRemain) currentFirstRemain = remain
            s.durMs = currentFirstRemain
            if (targetW != null) s.target = targetW
        }
        totalRemain = totalRemainMs?.takeIf { it >= 0 }
    }

    fun reset() {
        steps.clear()
        count = 0
        current = -1
        currentFirstRemain = 0.0
        currentRemain = 0.0
        totalRemain = null
    }

    /** Náhled, nebo null bez načteného tréninku. */
    fun view(): View? {
        if (count <= 0 || current < 0) return null
        val known = steps.values.map { it.durMs }.filter { it > 0 }
        val avg = if (known.isEmpty()) 60_000.0 else known.average()
        val futureN = count - current - 1
        // zbývající čas po aktuálním kroku; jednotky ověřit: je-li celkový zbytek menší než zbytek kroku, posílá Karoo
        // nejspíš sekundy
        val tr = totalRemain?.let { if (it < currentRemain && it * 1000 >= currentRemain) it * 1000 else it }
        val futureEach = if (futureN <= 0) 0.0 else tr?.let { (it - currentRemain) / futureN }?.takeIf { it > 0 } ?: avg
        val durs = (0 until count).map { i ->
            when {
                i < current -> steps[i]?.durMs?.takeIf { it > 0 } ?: avg
                i == current -> steps[i]?.durMs?.takeIf { it > 0 } ?: avg
                else -> futureEach
            }
        }
        val total = durs.sum().takeIf { it > 0 } ?: return null
        var acc = 0.0
        var pos = 0.0
        val bars = durs.mapIndexed { i, d ->
            val state = when {
                i < current -> State.PAST
                i == current -> State.CURRENT
                else -> State.FUTURE
            }
            if (i == current) pos = (acc + (d - currentRemain).coerceIn(0.0, d)) / total
            val b = Bar(acc / total, d / total, if (state == State.FUTURE) null else steps[i]?.target, state)
            acc += d
            b
        }
        return View(bars, pos)
    }
}
