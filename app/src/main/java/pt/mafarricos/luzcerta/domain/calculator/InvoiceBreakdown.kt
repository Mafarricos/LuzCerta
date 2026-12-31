package pt.mafarricos.luzcerta.domain.calculator

import pt.mafarricos.luzcerta.domain.model.InvoiceData

data class BreakdownSlice(val label: String, val eur: Double, val percent: Double, val estimated: Boolean = false)
data class InvoiceBreakdown(
    val slices: List<BreakdownSlice>,
    val calculatedTotalEur: Double,
    val declaredTotalEur: Double?,
    val reconciliationDifferenceEur: Double?,
    val warnings: List<String>,
    /** Potência + taxas + serviços + IVA respetivo. */
    val fixedEur: Double = 0.0,
    /** Energia + IVA da energia. */
    val variableEur: Double = 0.0,
    /** IVA total, já incluído no fixo e no variável (não somar outra vez). */
    val vatTotalEur: Double = 0.0,
    val fixedPercent: Double = 0.0,
    val variablePercent: Double = 0.0,
    /** True quando a repartição do IVA entre fixo/variável é estimada. */
    val vatSplitEstimated: Boolean = true
)

object InvoiceBreakdownCalculator {
    fun calculate(
        invoice: InvoiceData,
        days: Int = 30,
        declaredTotalEur: Double? = null,
        monthlyServiceCostEur: Double = 0.0,
        consumptionEstimated: Boolean = false,
        /** Taxas/impostos sem IVA lidos da fatura (null = estimar). */
        actualTaxesAndFeesEur: Double? = null,
        /** IVA total lido da fatura (null = estimar). */
        actualVatEur: Double? = null
    ): InvoiceBreakdown {
        val fixedBase = days * invoice.fixedTermPerDay
        val energyBase = invoice.consumptionVazioKwh * invoice.energyPriceVazio +
            invoice.consumptionForaVazioKwh * invoice.energyPriceForaVazio
        val totalKwh = invoice.consumptionVazioKwh + invoice.consumptionForaVazioKwh

        // Taxas estimadas sem IVA e respetivo IVA estimado por componente
        // (audiovisual 6%, DGEG/IEC 23%, tarifa social aprox. 6%).
        val estimatedTaxesNet = 2.85 + 0.07 + totalKwh * 0.001 + totalKwh * 0.0020666
        val estimatedTaxesVat = 2.85 * 0.06 + 0.07 * 0.23 +
            totalKwh * 0.001 * 0.23 + totalKwh * 0.0020666 * 0.06
        val taxesNet = actualTaxesAndFeesEur ?: estimatedTaxesNet
        // Sem detalhe do IVA das taxas na fatura, estima-se pela mesma
        // proporção das componentes conhecidas.
        val taxesVatEstimated = if (actualTaxesAndFeesEur != null && estimatedTaxesNet > 0)
            actualTaxesAndFeesEur * estimatedTaxesVat / estimatedTaxesNet
        else estimatedTaxesVat

        // IVA da energia estimado: parcela reduzida (200 kWh/30 dias até
        // 6,9 kVA) a 6%, restante a 23%, repartindo a base pelo custo.
        val reducedKwh = if (invoice.powerKva <= 6.9) minOf(totalKwh, 200.0 * days / 30.0) else 0.0
        val reducedBase = if (totalKwh > 0) energyBase * reducedKwh / totalKwh else 0.0
        val energyVatEstimated = reducedBase * 0.06 + (energyBase - reducedBase).coerceAtLeast(0.0) * 0.23
        val fixedVatEstimated = (fixedBase + monthlyServiceCostEur) * 0.23 + taxesVatEstimated

        // Com IVA total real da fatura, a repartição estimada é escalada
        // para reconciliar exatamente com esse total.
        val estimatedVatTotal = energyVatEstimated + fixedVatEstimated
        val vatTotal = actualVatEur ?: estimatedVatTotal
        val scale = if (actualVatEur != null && estimatedVatTotal > 0) actualVatEur / estimatedVatTotal else 1.0
        val energyVat = energyVatEstimated * scale
        val fixedVat = vatTotal - energyVat

        val fixedEur = fixedBase + monthlyServiceCostEur + taxesNet + fixedVat
        val variableEur = energyBase + energyVat
        val total = fixedEur + variableEur

        val raw = listOf(
            Triple("Energia (${"%.0f".format(totalKwh)} kWh, s/IVA)", energyBase, consumptionEstimated),
            Triple("Potência / termo fixo (s/IVA)", fixedBase, false),
            Triple("Serviços (s/IVA)", monthlyServiceCostEur, false),
            Triple("Taxas e encargos (s/IVA)", taxesNet, actualTaxesAndFeesEur == null),
            Triple(if (actualVatEur != null) "IVA (6% + 23%)" else "IVA (estimado)", vatTotal, actualVatEur == null)
        ).filter { it.second != 0.0 }
        val slices = raw.map { (label, eur, est) ->
            BreakdownSlice(label, eur, if (total > 0) eur * 100.0 / total else 0.0, est)
        }.sortedByDescending { it.eur }

        val warnings = mutableListOf<String>()
        if (invoice.fixedTermPerDay <= 0) warnings += "Falta termo fixo/potência: total subestimado."
        // Tarifa simples só tem um preço (fora de vazio): não é falta.
        val simple = invoice.cycle == pt.mafarricos.luzcerta.domain.model.CountingCycle.SIMPLES
        if ((!simple && (invoice.energyPriceVazio <= 0 || invoice.energyPriceForaVazio <= 0)) ||
            (simple && invoice.energyPriceForaVazio <= 0))
            warnings += "Falta preço de energia vazio/fora de vazio."
        if (totalKwh <= 0) warnings += "Falta consumo kWh."
        if (consumptionEstimated) warnings += "Consumo extrapolado de intervalos reais E-REDES com cobertura incompleta."
        if (actualTaxesAndFeesEur == null || actualVatEur == null)
            warnings += "Taxas e IVA são estimativas; confirma na fatura."
        warnings += "Repartição do IVA entre fixo e variável estimada (sem detalhe por componente na fatura)."
        val diff = declaredTotalEur?.takeIf { it > 0 }?.let { it - total }
        if (diff != null && kotlin.math.abs(diff) <= 0.05)
            warnings += "Reconcilia com o total da fatura (diferença de arredondamento ${"%.2f".format(diff)} €)."
        if (diff != null && kotlin.math.abs(diff) > 0.05)
            warnings += "⚠️ Não reconcilia: diferença de ${"%.2f".format(diff)} € face ao total declarado. Confirma termo fixo e preços antes de comparar."
        return InvoiceBreakdown(
            slices = slices,
            calculatedTotalEur = total,
            declaredTotalEur = declaredTotalEur?.takeIf { it > 0 },
            reconciliationDifferenceEur = diff,
            warnings = warnings,
            fixedEur = fixedEur,
            variableEur = variableEur,
            vatTotalEur = vatTotal,
            fixedPercent = if (total > 0) fixedEur * 100.0 / total else 0.0,
            variablePercent = if (total > 0) variableEur * 100.0 / total else 0.0,
            vatSplitEstimated = true
        )
    }
}
