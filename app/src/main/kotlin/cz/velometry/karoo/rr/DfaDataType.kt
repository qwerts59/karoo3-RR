package cz.velometry.karoo.rr

import android.content.Context
import android.os.SystemClock
import android.util.TypedValue
import android.widget.RemoteViews
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.internal.Emitter
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.DataPoint
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.UpdateGraphicConfig
import io.hammerhead.karooext.models.ViewConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Datové pole „DFA α1“ – živá hodnota z posledních 2 min úderů ([LiveDfa], stejný výpočet jako Velometry), přepočet po 5 s.
 *
 * Grafické pole: číselné pole Karoo zobrazuje vlastní hodnoty jako celá čísla (`UpdateNumericConfig` jinak jen převezme
 * formát vestavěného typu), α1 0,82 by se ukázalo jako 1. Proto pole kreslí rozšíření samo přes RemoteViews – dvě desetinná
 * místa a barva pásma (Rogers a kol. 2021: nad 0,75 pod aerobním prahem, 0,5–0,75 mezi prahy, pod 0,5 nad druhým prahem).
 * Kde hodnota není (prvních 2 min, výpadek pásu, víc než 5 % artefaktů), ukáže „–“ a důvod – nic se nevymýšlí.
 *
 * Pole drží spojení s pásem samo (`acquire`), takže funguje i před startem záznamu jízdy.
 */
class DfaDataType(extension: String) : DataTypeImpl(extension, TYPE_ID) {
    companion object {
        const val TYPE_ID = "dfa-a1"
        private const val GREEN = 0xFF22C55E.toInt()
        private const val AMBER = 0xFFF59E0B.toInt()
        private const val RED = 0xFFEF4444.toInt()
        private const val GREY = 0xFF9CA3AF.toInt()
    }

    override fun startStream(emitter: Emitter<StreamState>) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        RrExtension.instance?.strap?.acquire("dfa-stream")
        scope.launch {
            while (isActive) {
                val ext = RrExtension.instance
                val r = ext?.liveDfa?.compute(SystemClock.elapsedRealtime())
                emitter.onNext(
                    when {
                        ext == null || !ext.strap.connected -> StreamState.Searching
                        r is LiveDfa.Result.Value ->
                            StreamState.Streaming(DataPoint(dataTypeId, mapOf(DataType.Field.SINGLE to r.alpha1)))
                        else -> StreamState.NotAvailable
                    },
                )
                delay(Dfa.STEP_MS)
            }
        }
        emitter.setCancellable {
            scope.cancel()
            RrExtension.instance?.strap?.release("dfa-stream")
        }
    }

    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        emitter.onNext(UpdateGraphicConfig(showHeader = true))
        if (!config.preview) RrExtension.instance?.strap?.acquire("dfa-view")
        scope.launch {
            while (isActive) {
                emitter.updateView(render(context, config))
                // updateView nejvýš 1× za sekundu (karoo-ext); hodnota se mění po 5 s, odpočet po sekundě
                delay(1000)
            }
        }
        emitter.setCancellable {
            scope.cancel()
            if (!config.preview) RrExtension.instance?.strap?.release("dfa-view")
        }
    }

    private fun render(context: Context, config: ViewConfig): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.dfa_view)
        val (value, label, color) = when {
            // náhled v editoru profilu: ukázková hodnota, žádné spojení s pásem
            config.preview -> Triple(format(0.82), context.getString(R.string.dfa_zone_low), GREEN)
            else -> state(context)
        }
        views.setTextViewText(R.id.dfa_value, value)
        views.setTextColor(R.id.dfa_value, color)
        views.setTextViewTextSize(R.id.dfa_value, TypedValue.COMPLEX_UNIT_SP, config.textSize.toFloat())
        views.setTextViewText(R.id.dfa_label, label)
        views.setTextColor(R.id.dfa_label, if (color == GREY) GREY else color)
        return views
    }

    private fun state(context: Context): Triple<String, String, Int> {
        val ext = RrExtension.instance
        if (ext == null || !ext.strap.connected) return Triple("–", context.getString(R.string.dfa_searching), GREY)
        return when (val r = ext.liveDfa.compute(SystemClock.elapsedRealtime())) {
            is LiveDfa.Result.Value -> when {
                r.alpha1 >= Dfa.HRVT1 -> Triple(format(r.alpha1), context.getString(R.string.dfa_zone_low), GREEN)
                r.alpha1 >= Dfa.HRVT2 -> Triple(format(r.alpha1), context.getString(R.string.dfa_zone_mid), AMBER)
                else -> Triple(format(r.alpha1), context.getString(R.string.dfa_zone_high), RED)
            }
            is LiveDfa.Result.WarmingUp ->
                Triple("–", context.getString(R.string.dfa_warming, r.secondsLeft / 60, r.secondsLeft % 60), GREY)
            is LiveDfa.Result.TooFewBeats -> Triple("–", context.getString(R.string.dfa_few_beats), GREY)
            is LiveDfa.Result.TooManyArtifacts ->
                Triple("–", context.getString(R.string.dfa_artifacts, Math.round(r.artifactPct).toInt()), GREY)
        }
    }

    /** Dvě desetinná místa s desetinnou čárkou (Karoo běží česky i anglicky – čárka i tak, jako ve Velometry). */
    private fun format(v: Double) = String.format(Locale("cs", "CZ"), "%.2f", v)
}
