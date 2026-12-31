package pt.mafarricos.luzcerta.domain.energy

import pt.mafarricos.luzcerta.domain.model.InvoiceData
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs

data class InvoiceCrossCheck(
    val available: Boolean,
    val reason: String,
    val start: LocalDate? = null,
    val end: LocalDate? = null,
    val expectedIntervals: Int = 0,
    val presentIntervals: Int = 0,
    val realIntervals: Int = 0,
    val estimatedIntervals: Int = 0,
    val coveragePercent: Double = 0.0,
    val invoiceKwh: Double = 0.0,
    val eredKwh: Double = 0.0,
    val differenceKwh: Double = 0.0,
    val differencePercent: Double = 0.0,
    val invoiceVazioKwh: Double? = null,
    val eredVazioKwh: Double? = null,
    val invoiceForaVazioKwh: Double? = null,
    val eredForaVazioKwh: Double? = null,
    val periodSplitNote: String? = null,
    val verdict: String = "",
    val warnings: List<String> = emptyList()
)

/**
 * Validação cruzada fatura vs E-REDES no mesmo período.
 * Só soma intervalos reais; estimados contam para cobertura, nunca para kWh.
 * Com cobertura incompleta o veredito é inconclusivo — nunca afirma erro.
 */
object InvoiceCrossChecker {
    // Fatura arredonda kWh por período; tolerância cobre arredondamentos
    // e um intervalo de fronteira.
    const val TOLERANCE_KWH = 2.0
    const val MIN_COVERAGE_PERCENT = 99.0

    fun check(invoice: InvoiceData, intervals: List<EnergyInterval>): InvoiceCrossCheck {
        val start = invoice.billingStart
        val end = invoice.billingEnd
        if (start == null || end == null || end.isBefore(start)) {
            return InvoiceCrossCheck(false,
                "Sem datas do período da fatura: importa a fatura (PDF/foto) para validar contra a E-REDES.")
        }
        if (intervals.isEmpty()) {
            return InvoiceCrossCheck(false,
                "Sem relatório E-REDES importado para validar o período $start a $end.", start, end)
        }
        val days = (ChronoUnit.DAYS.between(start, end) + 1).toInt()
        val expected = days * 96
        val from = start.atStartOfDay()
        val until = end.plusDays(1).atStartOfDay()
        fun endTimestamp(i: EnergyInterval): LocalDateTime =
            if (i.endTime == LocalTime.MIDNIGHT) i.date.atStartOfDay()
            else LocalDateTime.of(i.date, i.endTime)
        val inPeriod = intervals.filter {
            val ts = endTimestamp(it)
            ts.isAfter(from) && !ts.isAfter(until)
        }
        val real = inPeriod.filter { it.consumptionReal && it.consumptionKw != null }
        val estimated = inPeriod.count { !it.consumptionReal }
        val coverage = if (expected > 0) real.size * 100.0 / expected else 0.0
        val eredKwh = real.sumOf { (it.consumptionKw ?: 0.0) * 0.25 }
        val invoiceKwh = invoice.consumptionVazioKwh + invoice.consumptionForaVazioKwh
        val diff = eredKwh - invoiceKwh
        val diffPct = if (invoiceKwh > 0) diff * 100.0 / invoiceKwh else 0.0

        // Repartição por período só com ciclo diário conhecido (o modelo
        // horário da app é ciclo diário); semanal/desconhecido = só total.
        val label = invoice.cycleLabel.orEmpty()
        val dailyKnown = label.contains("diário", true) || label.contains("diario", true)
        var eredVazio: Double? = null
        var eredFv: Double? = null
        val splitNote = when {
            dailyKnown -> {
                eredVazio = real.filter { EredesAnalyzer.isVazio(it.endTime) }
                    .sumOf { (it.consumptionKw ?: 0.0) * 0.25 }
                eredFv = eredKwh - (eredVazio ?: 0.0)
                "Repartição Vazio/fora de vazio pelo ciclo diário da fatura."
            }
            label.contains("semanal", true) ->
                "Ciclo semanal na fatura: repartição por período não comparada (modelo horário da app é ciclo diário); compara-se só o total."
            label.isNotBlank() ->
                "Ciclo '${label}': repartição por período não comparada; compara-se só o total."
            else -> "Ciclo da fatura desconhecido: compara-se só o total."
        }

        val warnings = mutableListOf<String>()
        if (estimated > 0) warnings += "$estimated intervalos estimados no período foram ignorados na soma (só reais contam)."
        if (inPeriod.size < expected) warnings += "Faltam ${expected - inPeriod.size} intervalos no relatório para este período."
        warnings += "Fronteiras: intervalos de 15 min alinhados ao fim; leitura do contador pode cair a meio de um intervalo (±1 intervalo)."

        val verdict = when {
            coverage < MIN_COVERAGE_PERCENT ->
                "Inconclusivo: cobertura real ${"%.1f".format(coverage)}% do período. " +
                    "A diferença pode vir dos intervalos em falta/estimados — não dá para afirmar erro da fatura."
            abs(diff) <= TOLERANCE_KWH ->
                "Coincide dentro da tolerância de arredondamento (±${TOLERANCE_KWH} kWh)."
            else ->
                "Divergência de ${"%.1f".format(diff)} kWh (${"%+.1f".format(diffPct)}%) com cobertura completa: " +
                    "vale a pena confirmar leituras/datas com o comercializador."
        }
        return InvoiceCrossCheck(
            available = true, reason = "", start = start, end = end,
            expectedIntervals = expected, presentIntervals = inPeriod.size,
            realIntervals = real.size, estimatedIntervals = estimated,
            coveragePercent = coverage, invoiceKwh = invoiceKwh, eredKwh = eredKwh,
            differenceKwh = diff, differencePercent = diffPct,
            invoiceVazioKwh = if (dailyKnown) invoice.consumptionVazioKwh else null,
            eredVazioKwh = eredVazio,
            invoiceForaVazioKwh = if (dailyKnown) invoice.consumptionForaVazioKwh else null,
            eredForaVazioKwh = eredFv,
            periodSplitNote = splitNote, verdict = verdict, warnings = warnings
        )
    }
}
