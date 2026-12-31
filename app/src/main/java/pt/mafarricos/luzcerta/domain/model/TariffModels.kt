package pt.mafarricos.luzcerta.domain.model

import java.time.LocalDate

enum class CountingCycle { SIMPLES, BI_HORARIO }

data class InvoiceData(
    val supplier: String,
    val powerKva: Double,
    val cycle: CountingCycle,
    val fixedTermPerDay: Double,
    val energyPriceVazio: Double,
    val energyPriceForaVazio: Double,
    val consumptionVazioKwh: Double,
    val consumptionForaVazioKwh: Double,
    // Extraídos da fatura quando presentes (null = não encontrados).
    val billingDays: Int? = null,
    val declaredTotalEur: Double? = null,
    /** Taxas/impostos/outros encargos sem IVA, tal como na fatura. */
    val taxesAndFeesEur: Double? = null,
    /** IVA total da fatura (soma das parcelas 6% + 23%). */
    val vatTotalEur: Double? = null,
    val serviceCostEur: Double = 0.0,
    /** Período de faturação extraído (para validação cruzada E-REDES). */
    val billingStart: LocalDate? = null,
    val billingEnd: LocalDate? = null,
    /** Ex.: "Bi-Horário (Ciclo Semanal sem Feriados)"; null = desconhecido. */
    val cycleLabel: String? = null
)

data class ErseOffer(
    val code: String,
    val supplier: String,
    val proposalName: String,
    val modality: String,
    val contractDuration: String,
    val supplyType: String,
    val powerKva: Double,
    val cycle: CountingCycle,
    val fixedTermPerDay: Double,
    val priceVazio: Double,
    val priceForaVazio: Double,
    val annualServiceCostEur: Double = 0.0,
    val catalog: CatalogOffer? = null
)

data class ComparisonResult(
    val offer: ErseOffer,
    val monthlyCostEur: Double,
    val differenceVsCurrentEur: Double,
    val fixedCostEur: Double = 0.0,
    val energyCostEur: Double = 0.0,
    val serviceCostEur: Double = 0.0,
    val taxesAndFeesEur: Double = 0.0
) {
    val explanation: String get() =
        "Termo fixo ${"%.2f".format(fixedCostEur)} € + energia ${"%.2f".format(energyCostEur)} €" +
        (if (serviceCostEur > 0) " + serviços ${"%.2f".format(serviceCostEur)} €" else "") +
        (if (taxesAndFeesEur != 0.0) " + IVA/taxas ${"%.2f".format(taxesAndFeesEur)} €" else " (sem IVA/taxas)")
}
