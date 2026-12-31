package pt.mafarricos.luzcerta.domain.energy

import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.ceil

data class EnergyInterval(
    val date: LocalDate,
    val endTime: LocalTime,
    val consumptionKw: Double?,
    val injectionKw: Double?,
    val consumptionReal: Boolean,
    val injectionReal: Boolean
)

data class EredesSummary(
    val totalIntervals: Int,
    val realIntervals: Int,
    val coveragePercent: Double,
    val firstDate: LocalDate?,
    val lastDate: LocalDate?,
    val realDays: Double,
    val consumptionKwh: Double,
    val injectionKwh: Double,
    val vazioKwh: Double,
    val foraVazioKwh: Double,
    val pontaKwh: Double,
    val cheiaKwh: Double,
    val monthlyVazioKwh: Double,
    val monthlyForaVazioKwh: Double,
    val monthlyInjectionKwh: Double,
    val maxKw: Double,
    val p99Kw: Double,
    val p95Kw: Double,
    val peakCountAbove46: Int,
    val peakCountAbove575: Int,
    val recommendedPowerKva: Double?,
    val recommendationNote: String,
    val dailyConsumption: List<Pair<LocalDate, Double>>,
    val dailyInjection: List<Pair<LocalDate, Double>>,
    val hourlyAverageKw: List<Double>,
    val topPeaks: List<EnergyInterval>
)

object EredesAnalyzer {
    val powerTiers = listOf(1.15, 2.3, 3.45, 4.6, 5.75, 6.9, 10.35, 13.8, 17.25, 20.7)

    // Aproximação ciclo diário; a app identifica-a como estimativa de repartição.
    fun isVazio(time: LocalTime): Boolean = time.hour >= 22 || time.hour < 8
    fun isPonta(date: LocalDate, time: LocalTime): Boolean {
        if (date.dayOfWeek.value >= 6) return false
        val m = time.hour * 60 + time.minute
        val summer = date.monthValue in 4..10
        return if (summer) m in 631..780 || m in 1171..1260 else m in 541..630 || m in 1081..1230
    }

    fun analyze(intervals: List<EnergyInterval>, currentPowerKva: Double): EredesSummary {
        val real = intervals.filter { it.consumptionReal && it.consumptionKw != null }
        val realInjection = intervals.filter { it.injectionReal && it.injectionKw != null }
        val hours = 0.25
        var vazio = 0.0; var fv = 0.0; var ponta = 0.0; var cheia = 0.0
        real.forEach {
            val kwh = (it.consumptionKw ?: 0.0) * hours
            if (isVazio(it.endTime)) vazio += kwh else {
                fv += kwh
                if (isPonta(it.date, it.endTime)) ponta += kwh else cheia += kwh
            }
        }
        val consumption = vazio + fv
        val injection = realInjection.sumOf { (it.injectionKw ?: 0.0) * hours }
        val realDays = real.size * hours / 24.0
        val factor = if (realDays > 0) 30.0 / realDays else 0.0
        val sortedKw = real.mapNotNull { it.consumptionKw }.sorted()
        fun pct(p: Double): Double = if (sortedKw.isEmpty()) 0.0 else sortedKw[ceil(p * sortedKw.size).toInt().coerceIn(1, sortedKw.size) - 1]
        val maxKw = sortedKw.lastOrNull() ?: 0.0
        val coverage = if (intervals.isEmpty()) 0.0 else real.size * 100.0 / intervals.size
        val candidate = powerTiers.firstOrNull { it >= maxKw * 1.10 }
        val enough = coverage >= 90.0 && realDays >= 60.0
        val recommended = when {
            candidate == null -> null
            enough -> candidate
            candidate < currentPowerKva -> null
            else -> candidate
        }
        // Escalão imediatamente abaixo do recomendado/atual e quantos
        // intervalos reais já o ultrapassam (ex.: 57 acima de 5,75 kW).
        val lowerTier = powerTiers.lastOrNull { it < (recommended ?: currentPowerKva) - 0.001 }
        val aboveLower = if (lowerTier == null) 0 else sortedKw.count { it > lowerTier }
        val note = when {
            real.isEmpty() -> "Sem intervalos reais: não é possível recomendar potência."
            !enough && candidate != null && candidate < currentPowerKva ->
                "Candidato provisório ${candidate} kVA (pico ${fmt(maxKw)} kW + 10% margem), mas cobertura/período insuficientes para baixar já. Valida mais meses."
            recommended != null && recommended < currentPowerKva ->
                "Podes baixar para ${recommended} kVA: pico real ${fmt(maxKw)} kW mantém pelo menos 10% de margem nesse escalão."
            recommended != null && recommended == currentPowerKva && lowerTier != null && aboveLower > 0 ->
                "Mantém ${recommended} kVA: pico real ${fmt(maxKw)} kW e $aboveLower intervalos acima de ${lowerTier} kW. " +
                    "Baixar para ${lowerTier} kVA só com gestão/limitação de cargas que garanta picos abaixo desse escalão."
            recommended != null && recommended == currentPowerKva ->
                "Mantém ${recommended} kVA: pico real ${fmt(maxKw)} kW (10% de margem incluída)."
            recommended != null ->
                "Pico real ${fmt(maxKw)} kW; mantém pelo menos ${recommended} kVA (10% de margem)."
            else -> "Pico acima dos escalões analisados."
        }
        val dailyC = real.groupBy { it.date }.mapValues { (_, v) -> v.sumOf { (it.consumptionKw ?: 0.0) * hours } }.toSortedMap()
        val dailyI = realInjection.groupBy { it.date }.mapValues { (_, v) -> v.sumOf { (it.injectionKw ?: 0.0) * hours } }.toSortedMap()
        // Uma só passagem (relatório anual: ~34 mil intervalos reais).
        val hourSum = DoubleArray(24); val hourCount = IntArray(24)
        real.forEach {
            val kw = it.consumptionKw ?: return@forEach
            hourSum[it.endTime.hour] += kw; hourCount[it.endTime.hour]++
        }
        val hourly = (0..23).map { h -> if (hourCount[h] == 0) 0.0 else hourSum[h] / hourCount[h] }
        return EredesSummary(
            intervals.size, real.size, coverage,
            intervals.minOfOrNull { it.date }, intervals.maxOfOrNull { it.date }, realDays,
            consumption, injection, vazio, fv, ponta, cheia,
            vazio * factor, fv * factor, injection * factor,
            maxKw, pct(0.99), pct(0.95),
            sortedKw.count { it > 4.6 }, sortedKw.count { it > 5.75 },
            recommended, note, dailyC.entries.map { it.key to it.value },
            dailyI.entries.map { it.key to it.value }, hourly,
            real.sortedByDescending { it.consumptionKw ?: 0.0 }.take(5)
        )
    }
    private fun fmt(v: Double) = "%.3f".format(v)
}

data class SimulationResult(val title: String, val monthlySavingEur: Double, val note: String)

object EnergySimulations {
    fun shiftLoad(monthlyInjectionKwh: Double, shiftPercent: Double, importPrice: Double, exportPrice: Double): SimulationResult {
        val shifted = monthlyInjectionKwh * shiftPercent.coerceIn(0.0, 100.0) / 100.0
        val saving = shifted * (importPrice - exportPrice).coerceAtLeast(0.0)
        return SimulationResult("Deslocar cargas para horas solares", saving,
            "Assume deslocar ${"%.1f".format(shifted)} kWh/mês da injeção para autoconsumo; preços introduzidos por ti.")
    }
    fun battery(monthlyInjectionKwh: Double, capacityKwh: Double, efficiencyPercent: Double, importPrice: Double, exportPrice: Double): SimulationResult {
        val usable = minOf(monthlyInjectionKwh, capacityKwh.coerceAtLeast(0.0) * 30.0) * efficiencyPercent.coerceIn(0.0, 100.0) / 100.0
        val saving = usable * (importPrice - exportPrice).coerceAtLeast(0.0)
        return SimulationResult("Bateria", saving,
            "Limite simplificado: até ${"%.1f".format(usable)} kWh/mês úteis, sem degradacão nem custo de aquisição.")
    }
    fun ev(evKwhPerMonth: Double, vazioPrice: Double, foraVazioPrice: Double): SimulationResult {
        val saving = evKwhPerMonth.coerceAtLeast(0.0) * (foraVazioPrice - vazioPrice).coerceAtLeast(0.0)
        return SimulationResult("Carregar VE em vazio", saving,
            "Compara carregar ${"%.0f".format(evKwhPerMonth)} kWh/mês em vazio vs fora de vazio, aos preços introduzidos.")
    }
}
