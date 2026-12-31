package pt.mafarricos.luzcerta.ai

import pt.mafarricos.luzcerta.domain.model.CountingCycle
import pt.mafarricos.luzcerta.domain.model.InvoiceData
import java.time.LocalDate
import java.time.temporal.ChronoUnit

object InvoiceRegexParser {

    private val suppliers = listOf(
        "Goldenergy", "EDP Comercial", "EDP", "Galp", "Endesa",
        "Iberdrola", "Plenitude", "Repsol", "Coopérnico", "Luzboa"
    )

    private val kvaRegex = Regex("""(\d+[.,]\d+)\s*kVA""", RegexOption.IGNORE_CASE)
    // Preço unitário: energia <1 €/kWh com 3-6 decimais, ou termo fixo
    // >=1 €/dia (potências altas, ex. 1,2957 a 20,7 kVA) com 4 decimais.
    // Exigir 4 decimais no segundo caso evita apanhar milhares "1.234".
    private val unitPriceRegex = Regex("""\b(0[.,]\d{3,6}|[1-9][.,]\d{4})\b""")
    private val kwhRegex = Regex(
        """\b(\d{1,3}(?:\.\d{3})+(?:,\d+)?|\d+(?:[.,]\d+)?)\s*kWh\b""", RegexOption.IGNORE_CASE
    )

    /** "1.234" / "1.234,5" (milhares PT) e "210" / "171,5" -> Double */
    internal fun parseKwh(s: String): Double? =
        if (Regex("""\d{1,3}(\.\d{3})+(,\d+)?""").matches(s))
            s.replace(".", "").replace(",", ".").toDoubleOrNull()
        else s.replace(",", ".").toDoubleOrNull()
    private val money = """(\d{1,3}(?:\.\d{3})*,\d{2}|\d+[.,]\d{2})"""
    private val totalRegexes = listOf(
        Regex("""Valor Total a Pagar\D{0,40}?$money\s*€""", RegexOption.IGNORE_CASE),
        Regex("""Valor FT\s+\S+\s+$money\s*€""", RegexOption.IGNORE_CASE),
        Regex("""valor do seu documento\s*\(\s*$money\s*\)""", RegexOption.IGNORE_CASE),
        Regex("""Total a Pagar\D{0,40}?$money\s*€""", RegexOption.IGNORE_CASE),
        // Galp: "O valor desta fatura é 56,77 €" / "MONTANTE: 56,77 €"
        Regex("""valor desta fatura\s*(?:é|e)?\s*$money\s*€""", RegexOption.IGNORE_CASE),
        Regex("""MONTANTE\s*:\s*$money\s*€""", RegexOption.IGNORE_CASE)
    )
    // Galp p.3: "VALOR TOTAL DESTA FATURA 46,55 € + 10,22 € = 56,77 €"
    // (o total é o último valor da linha, não a base sem IVA).
    private val galpTotalLineRegex = Regex(
        """VALOR TOTAL DESTA FATURA.*$money\s*€\s*$""", RegexOption.IGNORE_CASE
    )
    private val taxesRegexes = listOf(
        Regex("""Taxas, impostos e outros encargos\s+$money\s*€\s*s/IVA""", RegexOption.IGNORE_CASE),
        // Galp: linha-total "TAXAS E IMPOSTOS SOBRE A ELETRICIDADE 3,43 €"
        // (o cabeçalho "DETALHE DAS TAXAS..." não tem valor a seguir).
        Regex("""^\s*TAXAS E IMPOSTOS SOBRE A ELETRICIDADE\s+$money\s*€\s*$""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    )
    // Linhas do quadro de IVA: "26,09€  6%  1,57€" (Goldenergy) ou
    // Galp "IVA (6%) 2,85€ 0,17€" / "IVA (23%) 43,70€ 10,05€".
    private val vatRowRegex = Regex("""$money\s*€\s+(?:6|23)\s*%\s+$money\s*€""")
    private val vatGalpRowRegex = Regex(
        """IVA\s*\(\s*(?:6|23)\s*%\s*\)\s*$money\s*€?\s+$money\s*€""", RegexOption.IGNORE_CASE)
    private val vatTotalRegex = Regex(
        """VALOR DO IVA[^\S\n]+$money[^\S\n]*€""", RegexOption.IGNORE_CASE)
    private val daysRegex = Regex("""\b(\d{1,3})\s*Dias?\b""", RegexOption.IGNORE_CASE)
    // Galp: "Período de Faturação: 14 FEV 2018 a 14 MAR 2018"
    private val periodMonthRegex = Regex(
        """Per[ií]odo de Fatura[cç][aã]o\D{0,30}?(\d{1,2})\s+([A-Za-zÇç]{3,})\s+(\d{4})\s+a\s+(\d{1,2})\s+([A-Za-zÇç]{3,})\s+(\d{4})""",
        RegexOption.IGNORE_CASE
    )
    private val monthNumbers = mapOf(
        "JAN" to 1, "FEV" to 2, "MAR" to 3, "ABR" to 4, "MAI" to 5, "JUN" to 6,
        "JUL" to 7, "AGO" to 8, "SET" to 9, "OUT" to 10, "NOV" to 11, "DEZ" to 12,
        "JANEIRO" to 1, "FEVEREIRO" to 2, "MARÇO" to 3, "ABRIL" to 4, "MAIO" to 5,
        "JUNHO" to 6, "JULHO" to 7, "AGOSTO" to 8, "SETEMBRO" to 9,
        "OUTUBRO" to 10, "NOVEMBRO" to 11, "DEZEMBRO" to 12
    )
    private val periodRegex = Regex(
        """Per[ií]odo de Fatura[cç][aã]o\D{0,30}?(\d{2})/(\d{2})/(\d{4})\s+a\s+(\d{2})/(\d{2})/(\d{4})""",
        RegexOption.IGNORE_CASE
    )

    /** "1.234,56" / "54,22" / "54.22" -> Double */
    internal fun parseMoney(s: String): Double? {
        val t = s.trim()
        return if (',' in t) t.replace(".", "").replace(',', '.').toDoubleOrNull()
        else t.toDoubleOrNull()
    }

    /** Deterministic fields win; Nano only fills missing values. */
    fun mergeDeterministic(regex: InvoiceData, nano: InvoiceData?): InvoiceData {
        if (nano == null) return regex
        fun pos(a: Double, b: Double) = if (a > 0) a else b
        val merged = regex.copy(
            supplier = regex.supplier.ifBlank { nano.supplier },
            cycle = regex.cycle,
            powerKva = if (regex.powerKva > 0) regex.powerKva else nano.powerKva,
            fixedTermPerDay = pos(regex.fixedTermPerDay, nano.fixedTermPerDay),
            energyPriceVazio = pos(regex.energyPriceVazio, nano.energyPriceVazio),
            energyPriceForaVazio = pos(regex.energyPriceForaVazio, nano.energyPriceForaVazio),
            consumptionVazioKwh = pos(regex.consumptionVazioKwh, nano.consumptionVazioKwh),
            consumptionForaVazioKwh = pos(regex.consumptionForaVazioKwh, nano.consumptionForaVazioKwh),
            billingDays = regex.billingDays ?: nano.billingDays,
            declaredTotalEur = regex.declaredTotalEur ?: nano.declaredTotalEur,
            taxesAndFeesEur = regex.taxesAndFeesEur ?: nano.taxesAndFeesEur,
            vatTotalEur = regex.vatTotalEur ?: nano.vatTotalEur
        )
        // Um campo Nano plausível isolado não pode criar um conjunto
        // impossível com os determinísticos: inversão vazio/fora (troca de
        // períodos) ou taxas/IVA acima do total declarado são descartados
        // (volta a lacuna; a reconciliação avisa se faltar campo).
        var result = merged
        if (result.energyPriceVazio > 0 && result.energyPriceForaVazio > 0 &&
            result.energyPriceVazio >= result.energyPriceForaVazio) {
            if (regex.energyPriceVazio <= 0) result = result.copy(energyPriceVazio = 0.0)
            if (regex.energyPriceForaVazio <= 0) result = result.copy(energyPriceForaVazio = 0.0)
        }
        val total = result.declaredTotalEur
        if (total != null && total > 0) {
            if (regex.taxesAndFeesEur == null && (result.taxesAndFeesEur ?: 0.0) >= total)
                result = result.copy(taxesAndFeesEur = null)
            if (regex.vatTotalEur == null && (result.vatTotalEur ?: 0.0) >= total)
                result = result.copy(vatTotalEur = null)
            val taxes = result.taxesAndFeesEur; val vat = result.vatTotalEur
            if (taxes != null && vat != null && taxes + vat >= total) {
                if (regex.taxesAndFeesEur == null) result = result.copy(taxesAndFeesEur = null)
                if (regex.vatTotalEur == null) result = result.copy(vatTotalEur = null)
            }
        }
        return result
    }

    fun parse(ocrText: String): InvoiceData {
        val lines = ocrText.lines()
        val supplier = suppliers.firstOrNull { s -> ocrText.contains(s, ignoreCase = true) } ?: ""

        // Sem kVA no texto é lacuna (0), não 6,9 inventado: um default
        // "determinístico" bloqueava a potência correta vinda do Nano e
        // aparecia na sugestão como se tivesse sido lido da fatura.
        val powerKva = kvaRegex.find(ocrText)?.groupValues?.get(1)
            ?.replace(",", ".")?.toDoubleOrNull() ?: 0.0

        // Termo Fixo: soma linhas com "Potência" e "Dia" (ex: Acesso às Redes + Comercialização).
        // Layout Galp tem coluna Desconto: "Potência 4,6kVA 28 dias 0,2851 €/dia
        // 7,98 € 1,20 € 6,78 € 23%" — o preço impresso é bruto; o termo que
        // reconcilia é o líquido (total sem IVA / dias = 6,78/28). Sem desconto
        // (total == dias*preço) mantém-se o preço impresso.
        val moneyInLine = Regex("""$money\s*€""")
        val fixedPrices = lines
            .filter { it.contains("Potência", true) && it.contains("Dia", true) && !it.contains("Desde", true) }
            .mapNotNull { line ->
                val unit = unitPriceRegex.find(line)?.groupValues?.get(1)
                    ?.replace(",", ".")?.toDoubleOrNull() ?: return@mapNotNull null
                val days = daysRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                val amounts = moneyInLine.findAll(line)
                    .mapNotNull { parseMoney(it.groupValues[1]) }.toList()
                // Galp: [valor bruto, desconto, total sem IVA]; só usar o
                // líquido se fechar com bruto-desconto (não inventar).
                if (days != null && days > 0 && amounts.size >= 3) {
                    val (gross, discount, net) = amounts.takeLast(3)
                    if (discount > 0 && kotlin.math.abs(gross - discount - net) <= 0.02 &&
                        kotlin.math.abs(gross - days * unit) <= 0.05) net / days else unit
                } else unit
            }
        val fixedTermPerDay = if (fixedPrices.isNotEmpty()) fixedPrices.sum() else 0.0

        var priceVazio = 0.0
        var consVazio = 0.0
        var priceFv = 0.0
        var consFv = 0.0

        for (line in lines) {
            if (line.contains("Desde", true)) continue
            // Linhas de taxas/encargos com kWh não são consumo faturado por período.
            if (line.contains("Tarifa Social", true) || line.contains("Imposto Especial", true) ||
                line.contains("Audiovisual", true) || line.contains("DGEG", true) ||
                line.contains("ISPE", true) || line.contains("CAV", true) ||
                // Leitura do contador / consumo médio / gráfico não são
                // consumo faturado (Galp: "FORA VAZIO 23034 kWh" é a leitura).
                line.contains("Leitura", true) || line.contains("Contador", true) ||
                line.contains("consumo médio", true) || line.contains("calculamos", true)
            ) continue
            val isVazio = line.contains("Vazio", true) && !line.contains("Fora", true)
            val isFv = line.contains("Cheia", true) || line.contains("Ponta", true) ||
                line.contains("Fora de Vazio", true) || line.contains("Fora do Vazio", true) ||
                line.contains("Fora Vazio", true) ||
                (line.contains("Energia", true) && !line.contains("Vazio", true))

            // Parcela faturada tem preço unitário na linha; sem preço é
            // leitura/estimativa/gráfico — não somar como consumo.
            val hasUnitPrice = unitPriceRegex.containsMatchIn(line)
            if (!hasUnitPrice) continue
            if (isVazio && line.contains("kWh", true)) {
                unitPriceRegex.find(line)?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()?.let {
                    if (priceVazio == 0.0) priceVazio = it
                }
                // SOMAR todas as parcelas do período, independentemente da taxa
                // de IVA: a fatura parte o Vazio em parcelas a 6% e a 23%
                // = 210 kWh. Ficar só com a primeira parcela era o erro.
                kwhRegex.find(line)?.groupValues?.get(1)?.let { parseKwh(it) }?.let {
                    consVazio += it
                }
            } else if (isFv && line.contains("kWh", true)) {
                unitPriceRegex.find(line)?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()?.let {
                    if (priceFv == 0.0) priceFv = it
                }
                kwhRegex.find(line)?.groupValues?.get(1)?.let { parseKwh(it) }?.let {
                    consFv += it
                }
            }
        }

        val declaredTotal = totalRegexes.firstNotNullOfOrNull { rx ->
            rx.find(ocrText)?.groupValues?.get(1)?.let { parseMoney(it) }
        } ?: lines.firstNotNullOfOrNull { line ->
            galpTotalLineRegex.find(line)?.groupValues?.get(1)?.let { parseMoney(it) }
        }
        val taxes = taxesRegexes.firstNotNullOfOrNull { rx ->
            rx.find(ocrText)?.groupValues?.get(1)?.let { parseMoney(it) }
        }
        val vatRows = (vatRowRegex.findAll(ocrText).mapNotNull { parseMoney(it.groupValues[2]) } +
            vatGalpRowRegex.findAll(ocrText).mapNotNull { parseMoney(it.groupValues[2]) }).toList()
        val vatTotal = vatTotalRegex.find(ocrText)?.groupValues?.get(1)?.let { parseMoney(it) }
            ?: if (vatRows.isNotEmpty()) vatRows.sum() else null

        // Dias: quantidade "31 Dia" nas linhas de potência; senão período inclusivo.
        val daysFromLines = lines
            .filter { it.contains("Potência", true) && !it.contains("Desde", true) }
            .firstNotNullOfOrNull { daysRegex.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val periodDates = periodRegex.find(ocrText)?.let { m ->
            runCatching {
                LocalDate.of(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt()) to
                    LocalDate.of(m.groupValues[6].toInt(), m.groupValues[5].toInt(), m.groupValues[4].toInt())
            }.getOrNull()
        } ?: periodMonthRegex.find(ocrText)?.let { m ->
            runCatching {
                val m1 = monthNumbers[m.groupValues[2].uppercase()] ?: return@runCatching null
                val m2 = monthNumbers[m.groupValues[5].uppercase()] ?: return@runCatching null
                LocalDate.of(m.groupValues[3].toInt(), m1, m.groupValues[1].toInt()) to
                    LocalDate.of(m.groupValues[6].toInt(), m2, m.groupValues[4].toInt())
            }.getOrNull()
        }
        val daysFromPeriod = periodDates?.let {
            (ChronoUnit.DAYS.between(it.first, it.second) + 1).toInt()
        }
        // Dias faturados na linha de potência mandam (Galp: 28 dias num
        // período 14 FEV-14 MAR, com o 1.º dia a 0 kWh).
        val billingDays = (daysFromLines ?: daysFromPeriod)?.takeIf { it in 1..366 }
        val cycleLabel = Regex(
            """(Bi-Hor[aá]rio|Tri-Hor[aá]rio|Simples)\s*(\([^)]*Ciclo[^)]*\))?""",
            RegexOption.IGNORE_CASE
        ).find(ocrText)?.value?.trim()
        val cycle = when {
            cycleLabel?.contains("Simples", true) == true -> CountingCycle.SIMPLES
            // Só fora-de-vazio com preço e sem vazio: tarifa simples mesmo
            // sem a palavra legível (não inventar preço de vazio).
            priceVazio <= 0.0 && consVazio <= 0.0 && priceFv > 0.0 &&
                !ocrText.contains("Bi-Hor", true) && !ocrText.contains("Tri-Hor", true) ->
                CountingCycle.SIMPLES
            else -> CountingCycle.BI_HORARIO
        }

        return InvoiceData(
            supplier = supplier,
            powerKva = powerKva,
            cycle = cycle,
            fixedTermPerDay = fixedTermPerDay,
            energyPriceVazio = priceVazio,
            energyPriceForaVazio = priceFv,
            consumptionVazioKwh = consVazio,
            consumptionForaVazioKwh = consFv,
            billingDays = billingDays,
            declaredTotalEur = declaredTotal,
            taxesAndFeesEur = taxes,
            vatTotalEur = vatTotal,
            serviceCostEur = 0.0,
            billingStart = periodDates?.first,
            billingEnd = periodDates?.second,
            cycleLabel = cycleLabel
        )
    }
}
