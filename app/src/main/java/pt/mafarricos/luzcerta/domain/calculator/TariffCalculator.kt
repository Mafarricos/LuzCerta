package pt.mafarricos.luzcerta.domain.calculator

import pt.mafarricos.luzcerta.domain.model.ComparisonResult
import pt.mafarricos.luzcerta.domain.model.CountingCycle
import pt.mafarricos.luzcerta.domain.model.ErseOffer
import pt.mafarricos.luzcerta.domain.model.InvoiceData

object TariffCalculator {

    /**
     * Normaliza o consumo da fatura para o período de comparação de 30 dias.
     * Sem isto, uma fatura de 31 dias entrava no ranking rotulado "30 dias"
     * com 31 dias de kWh mas só 30 dias de termo fixo, inflacionando custo
     * mensal e poupança anualizada. Consumo já mensal (equivalente E-REDES)
     * nunca é escalado outra vez. A reconciliação da fatura não usa isto:
     * continua no período real da fatura.
     */
    fun normalizedForRanking(invoice: InvoiceData, consumptionAlreadyMonthly: Boolean): InvoiceData {
        val days = invoice.billingDays
        if (consumptionAlreadyMonthly || days == null || days == 30 || days !in 1..366) return invoice
        val factor = 30.0 / days
        return invoice.copy(
            consumptionVazioKwh = invoice.consumptionVazioKwh * factor,
            consumptionForaVazioKwh = invoice.consumptionForaVazioKwh * factor
        )
    }

    fun calculateMonthlyCost(
        fixedTermPerDay: Double,
        priceVazio: Double,
        priceForaVazio: Double,
        vazioKwh: Double,
        foraVazioKwh: Double,
        days: Int = 30,
        powerKva: Double = 6.9,
        includeTaxes: Boolean = false
    ): Double {
        val baseFixed = days * fixedTermPerDay
        val baseEnergy = vazioKwh * priceVazio + foraVazioKwh * priceForaVazio
        if (!includeTaxes) return baseFixed + baseEnergy

        val totalKwh = vazioKwh + foraVazioKwh
        val avgEnergyPrice = if (totalKwh > 0) baseEnergy / totalKwh else 0.0
        val reducedKwh = if (powerKva <= 6.9) minOf(totalKwh, 200.0 * (days / 30.0)) else 0.0
        val normalKwh = (totalKwh - reducedKwh).coerceAtLeast(0.0)

        val energyWithVat = reducedKwh * avgEnergyPrice * 1.06 + normalKwh * avgEnergyPrice * 1.23
        val fixedWithVat = baseFixed * 1.23
        val audiovisual = 2.85 * 1.06
        val dgeg = 0.07 * 1.23
        val iec = totalKwh * 0.001 * 1.23
        val socialTariff = totalKwh * 0.0020666 * 1.06

        return fixedWithVat + energyWithVat + audiovisual + dgeg + iec + socialTariff
    }

    fun compareOffers(
        current: InvoiceData,
        offers: List<ErseOffer>,
        days: Int = 30,
        includeTaxes: Boolean = false
    ): List<ComparisonResult> {
        val currentCost = calculateMonthlyCost(
            current.fixedTermPerDay,
            current.energyPriceVazio,
            current.energyPriceForaVazio,
            current.consumptionVazioKwh,
            current.consumptionForaVazioKwh,
            days,
            current.powerKva,
            includeTaxes
        )

        return offers
            .filter { it.powerKva == current.powerKva }
            .map { offer ->
                val cost = when (offer.cycle) {
                    CountingCycle.SIMPLES -> calculateMonthlyCost(
                        offer.fixedTermPerDay,
                        offer.priceForaVazio,
                        offer.priceForaVazio,
                        current.consumptionVazioKwh,
                        current.consumptionForaVazioKwh,
                        days,
                        offer.powerKva,
                        includeTaxes
                    )
                    CountingCycle.BI_HORARIO -> calculateMonthlyCost(
                        offer.fixedTermPerDay,
                        offer.priceVazio,
                        offer.priceForaVazio,
                        current.consumptionVazioKwh,
                        current.consumptionForaVazioKwh,
                        days,
                        offer.powerKva,
                        includeTaxes
                    )
                }
                val serviceMonthly = offer.annualServiceCostEur / 12.0 * (if (includeTaxes) 1.23 else 1.0)
                val total = cost + serviceMonthly
                ComparisonResult(offer, total, total - currentCost,
                    fixedCostEur = days * offer.fixedTermPerDay,
                    energyCostEur = if (offer.cycle == CountingCycle.SIMPLES)
                        (current.consumptionVazioKwh + current.consumptionForaVazioKwh) * offer.priceForaVazio
                    else current.consumptionVazioKwh * offer.priceVazio + current.consumptionForaVazioKwh * offer.priceForaVazio,
                    serviceCostEur = serviceMonthly,
                    taxesAndFeesEur = if (includeTaxes) total - days * offer.fixedTermPerDay -
                        (if (offer.cycle == CountingCycle.SIMPLES)
                            (current.consumptionVazioKwh + current.consumptionForaVazioKwh) * offer.priceForaVazio
                        else current.consumptionVazioKwh * offer.priceVazio + current.consumptionForaVazioKwh * offer.priceForaVazio) -
                        serviceMonthly else 0.0)
            }
            .sortedBy { it.monthlyCostEur }
    }
}

fun TariffCalculator.compareCatalog(
    current: InvoiceData, catalog: pt.mafarricos.luzcerta.domain.model.TariffCatalog,
    omie: pt.mafarricos.luzcerta.domain.model.OmieSnapshot? = null,
    hourlyAverageKw: List<Double> = emptyList(), days: Int = 30, includeTaxes: Boolean = false
): List<ComparisonResult> {
    val usable = catalog.offers.filter { offer ->
        offer.type == pt.mafarricos.luzcerta.domain.model.TariffType.FIXED ||
            offer.indexed?.omieReferenceEurMwh != null || omie != null
    }
    val effective = usable.map { offer ->
        val f = offer.indexed
        if (offer.type == pt.mafarricos.luzcerta.domain.model.TariffType.FIXED || f == null) offer.toErseOffer()
        else {
            val ref = f.omieReferenceEurMwh ?: omie!!.averageEurMwh
            fun price(omieEurMwh: Double, tar: Double) =
                f.alpha * (omieEurMwh / 1000.0) * (1 + f.lossesPercent / 100.0) + f.adderEurKwh + tar +
                    f.regulationEurKwh + f.socialTariffFinancingEurKwh
            var vazio = price(ref, f.tarVazioEurKwh)
            var fora = price(ref, f.tarForaVazioEurKwh)
            if (offer.type == pt.mafarricos.luzcerta.domain.model.TariffType.INDEXED_QUARTER_HOURLY &&
                omie != null && omie.quarterHourlyEurMwh.size >= 24) {
                // Perfil OMIE do dia mais recente ponderado pelo perfil horário E-REDES quando existe;
                // sem E-REDES, repartição vazio/fora-vazio pelos períodos do dia (estimativa assinalada na UI).
                val qh = omie.quarterHourlyEurMwh
                fun weighted(vazioPeriod: Boolean): Double {
                    var num = 0.0; var den = 0.0
                    qh.forEachIndexed { idx, p ->
                        val hour = (idx * 24 / qh.size).coerceIn(0, 23)
                        val isV = hour >= 22 || hour < 8
                        if (isV == vazioPeriod) {
                            val w = hourlyAverageKw.getOrNull(hour)?.takeIf { it > 0 } ?: 1.0
                            num += p * w; den += w
                        }
                    }
                    return if (den > 0) num / den else ref
                }
                vazio = price(weighted(true), f.tarVazioEurKwh)
                fora = price(weighted(false), f.tarForaVazioEurKwh)
            }
            offer.toErseOffer(vazio, fora)
        }
    }
    val base = compareOffers(current, effective, days, includeTaxes)
    return base.map { result ->
        val o = result.offer.catalog ?: return@map result
        val vatFactor = if (includeTaxes) 1.23 else 1.0
        var adjustment = 0.0
        // Packs obrigatórios entram; opcionais não (condição mostrada).
        adjustment += o.packs.filter { it.mandatory }.sumOf { it.monthlyCostEur } * vatFactor
        // Promoções/descontos: valor mensal equivalente no 1.º ano, sem esconder duração na explicação.
        o.promotions.forEach { p ->
            val months = (p.months ?: 12).coerceIn(1, 12)
            adjustment -= p.monthlyDiscountEur * months / 12.0 * vatFactor
            adjustment -= p.oneOffCreditEur / 12.0
            adjustment -= result.energyCostEur * p.energyDiscountPercent / 100.0 * months / 12.0 * vatFactor
            adjustment -= result.fixedCostEur * p.fixedDiscountPercent / 100.0 * months / 12.0 * vatFactor
        }
        o.discounts.forEach { d ->
            val months = (d.months ?: 12).coerceIn(1, 12)
            adjustment -= d.monthlyEur * months / 12.0 * vatFactor
            adjustment -= d.oneOffEur / 12.0
        }
        val total = result.monthlyCostEur + adjustment
        result.copy(monthlyCostEur = total, differenceVsCurrentEur = result.differenceVsCurrentEur + adjustment,
            serviceCostEur = result.serviceCostEur + adjustment)
    }.sortedBy { it.monthlyCostEur }
}
