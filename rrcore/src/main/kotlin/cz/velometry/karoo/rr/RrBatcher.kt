package cz.velometry.karoo.rr

/**
 * Údery jednoho zápisu do záznamu FIT.
 *
 * @property seq pořadové číslo prvního úderu v [rrMs] (u prázdné dávky číslo dalšího úderu, který přijde)
 */
data class RrBatch(val seq: Long, val rrMs: List<Int>)

/**
 * Fronta RR intervalů mezi BLE (oznámení pásu) a zápisem do FIT (jednou za sekundu).
 *
 * Každý úder přijatý z pásu dostane pořadové číslo – i ten, který se nezapíše (pauza, přeplnění fronty). Velometry
 * (`shared/parsers/recordRr.ts`) podle mezery v číslech pozná ztracené údery a okno DFA s nimi vynechá; nic nedopočítává.
 *
 * Volá se ze dvou vláken (BLE callback a korutina zápisu) – vše pod zámkem.
 *
 * @param maxPending strop čekajících úderů (výpadek zápisu): nejstarší se zahodí, jejich čísla se přeskočí
 */
class RrBatcher(private val maxPending: Int = 600) {
    private val lock = Any()
    private val pending = ArrayDeque<Int>()
    private var nextSeq = 0L // číslo prvního úderu ve frontě
    private var total = 0L

    /** Údery přijaté z pásu v pořadí, v jakém přišly. */
    fun add(rrMs: List<Int>) = synchronized(lock) {
        for (v in rrMs) {
            if (pending.size >= maxPending) {
                pending.removeFirst()
                nextSeq++
            }
            pending.addLast(v)
        }
    }

    /** Nejvýš [max] úderů k zápisu; zbytek počká na další sekundu (při 5 slotech až 300 tepů/min bez zpoždění). */
    fun take(max: Int = RrFitProtocol.SLOTS): RrBatch = synchronized(lock) {
        val n = minOf(max, pending.size)
        val out = List(n) { pending.removeFirst() }
        val batch = RrBatch(nextSeq, out)
        nextSeq += n
        total += n
        batch
    }

    /** Údery mimo záznam (pauza, jízda neběží) se zahodí; čísla se posunou, takže mezera zůstane vidět. */
    fun discardPending() = synchronized(lock) {
        nextSeq += pending.size
        pending.clear()
    }

    /** Kolik úderů už bylo předáno k zápisu (pro datové pole na displeji). */
    fun written(): Long = synchronized(lock) { total }

    fun resetWritten() = synchronized(lock) { total = 0 }
}
