package cz.velometry.karoo.rr

/**
 * Náhled struktury tréninku pro trenažérovou stránku, skládaný postupně z toho, co Karoo posílá.
 *
 * karoo-ext nedává celý plán tréninku – jen číslo kroku (od 0) a počet kroků, cíl aktuálního kroku, čas do konce kroku
 * a čas do konce tréninku (oba v ms; u konce kroku ověřeno na zařízení rozšířením karoo-maverick-hud). Proto:
 * - kroky, které už proběhly (a jsme je viděli), mají skutečnou délku a cíl;
 * - aktuální krok má délku = čas do konce kroku při prvním pozorování + nic víc (přišli-li jsme uprostřed kroku, je
 *   kratší, než byl v plánu – lepší než vymýšlet);
 * - budoucí kroky neznáme vůbec (cíl ani délky) – kreslí se jako jeden šedý blok o délce zbytku tréninku, bez
 *   vymyšleného dělení na kroky;
 * - kroky před prvním pozorováním (rozšíření spuštěné uprostřed tréninku) mají průměrnou délku známých kroků, šedě.
 * Pauza čas kroku nezastaví falešně: postup v kroku se bere z odpočtu Karoo, ne z hodin.
 *
 * Čas do konce tréninku Karoo pošle na začátku, ale pak ho neaktualizuje (na zařízení 2026-12-09: po 3 min jízdy stále
 * 55:00). Proto [left] = poslední poslaná hodnota − postup tréninku od ní; postup = úbytek odpočtu kroku (při přechodu
 * na další krok i zbytek předchozího). Pošle-li Karoo novou hodnotu, platí ona.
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
    private var anchorTotal: Double? = null
    private var progress = 0.0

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
        // postup tréninku od poslední poslané hodnoty zbytku: v témže kroku úbytek odpočtu, při přechodu zbytek kroku
        if (current >= 0) progress += if (step == current) (currentRemain - remain).coerceAtLeast(0.0) else currentRemain
        val tot = totalRemainMs?.takeIf { it >= 0 }
        if (tot != null && tot != anchorTotal) {
            anchorTotal = tot
            progress = 0.0
        }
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
    }

    /** Čas do konce tréninku (ms) – viz hlavička; nikdy méně než zbytek aktuálního kroku. Null bez tréninku / hodnoty. */
    fun left(): Double? {
        if (count <= 0 || current < 0) return null
        return anchorTotal?.let { (it - progress).coerceAtLeast(currentRemain) }
    }

    fun reset() {
        steps.clear()
        count = 0
        current = -1
        currentFirstRemain = 0.0
        currentRemain = 0.0
        anchorTotal = null
        progress = 0.0
    }

    /** Náhled, nebo null bez načteného tréninku. */
    fun view(): View? {
        if (count <= 0 || current < 0) return null
        val known = steps.values.map { it.durMs }.filter { it > 0 }
        val avg = if (known.isEmpty()) 60_000.0 else known.average()
        val futureN = count - current - 1
        // zbytek tréninku po aktuálním kroku jako jeden blok; bez údaje odhad průměrnou délkou známých kroků
        val future = if (futureN <= 0) 0.0 else left()?.let { it - currentRemain }?.takeIf { it > 0 } ?: (avg * futureN)
        val durs = (0..current).map { i -> steps[i]?.durMs?.takeIf { it > 0 } ?: avg }
        val total = durs.sum() + future
        if (total <= 0) return null
        var acc = 0.0
        var pos = 0.0
        val bars = durs.mapIndexed { i, d ->
            val state = if (i < current) State.PAST else State.CURRENT
            if (i == current) pos = (acc + (d - currentRemain).coerceIn(0.0, d)) / total
            val b = Bar(acc / total, d / total, steps[i]?.target, state)
            acc += d
            b
        } + (if (future > 0) listOf(Bar(acc / total, future / total, null, State.FUTURE)) else emptyList())
        return View(bars, pos)
    }
}
