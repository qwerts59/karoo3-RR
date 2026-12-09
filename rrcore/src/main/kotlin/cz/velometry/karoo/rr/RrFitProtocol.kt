package cz.velometry.karoo.rr

/**
 * Developer pole, kterými rozšíření zapisuje RR intervaly do zpráv `record` (1 Hz).
 *
 * SDK Karoo (karoo-ext 1.1.x, `FitEffect`) dovoluje zapisovat jen do `record`, `session` a `event` – vlastní zprávu
 * `hrv` (78), kam RR podle FIT SDK patří, rozšíření zapsat nemůže. Proto pevný počet slotů na sekundu a pořadové číslo.
 *
 * **Stejný protokol čte Velometry v `shared/parsers/recordRr.ts` – při změně upravit obojí.**
 * Názvy obsahují „rr_interval“, aby je Velometry (i jiné nástroje) poznaly jako údaj o tepu.
 */
object RrFitProtocol {
    /** Nejvíc úderů v jednom záznamu (5/s = 300 tepů/min). */
    const val SLOTS = 5

    // FIT base type id (FIT SDK, Profile → fit_base_type)
    const val BASE_UINT8: Short = 2
    const val BASE_UINT16: Short = 132
    const val BASE_UINT32: Short = 134

    data class Field(val number: Short, val name: String, val baseType: Short, val units: String)

    /** Pořadové číslo prvního úderu v záznamu. Číslo pole = index (SDK chce řadu od 0). */
    val SEQ = Field(0, "rr_interval_seq", BASE_UINT32, "beats")

    /** Kolik slotů v záznamu platí – Karoo může staré hodnoty slotů opakovat, rozhoduje tohle číslo. */
    val COUNT = Field(1, "rr_interval_count", BASE_UINT8, "beats")

    val SLOT_FIELDS: List<Field> = (1..SLOTS).map { Field((it + 1).toShort(), "rr_interval_$it", BASE_UINT16, "ms") }

    val ALL: List<Field> = listOf(SEQ, COUNT) + SLOT_FIELDS

    /** Rozsah uint16 bez neplatné hodnoty 0xFFFF; nesmyslné hodnoty posoudí až Velometry (≤ 200 ms, ≥ 3 s = artefakt). */
    private const val MAX_RR = 0xFFFE

    /** Hodnoty jednoho záznamu: (pole, hodnota). Vždy číslo a počet, sloty jen platné. */
    fun values(batch: RrBatch): List<Pair<Field, Double>> {
        require(batch.rrMs.size <= SLOTS) { "nejvýš $SLOTS úderů na záznam" }
        val out = ArrayList<Pair<Field, Double>>(2 + batch.rrMs.size)
        out += SEQ to (batch.seq and 0xFFFF_FFFFL).toDouble()
        out += COUNT to batch.rrMs.size.toDouble()
        batch.rrMs.forEachIndexed { i, v -> out += SLOT_FIELDS[i] to v.coerceIn(0, MAX_RR).toDouble() }
        return out
    }
}
