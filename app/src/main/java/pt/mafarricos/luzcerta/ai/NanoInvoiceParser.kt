package pt.mafarricos.luzcerta.ai

import pt.mafarricos.luzcerta.domain.model.CountingCycle
import pt.mafarricos.luzcerta.domain.model.InvoiceData

/** Resultado seguro: categorias apenas, nunca ecoa resposta/dados da fatura. */
data class NanoInvoiceParseResult(
    val data: InvoiceData?,
    val acceptedFields: List<String>,
    val rejectedCategories: List<String>
) {
    val detail: String get() = buildList {
        if (acceptedFields.isNotEmpty()) add("aceites: ${acceptedFields.joinToString(", ")}")
        if (rejectedCategories.isNotEmpty()) add("rejeitados: ${rejectedCategories.joinToString(", ")}")
    }.joinToString("; ").ifBlank { "sem campos úteis" }
}

/**
 * Parser tolerante para respostas típicas do Nano: markdown, texto antes/depois,
 * números como strings PT ("0,1980 €/kWh"), chaves PT e campos em falta.
 * Validação é por campo: um valor absurdo não deita fora os restantes.
 */
object NanoInvoiceParser {
    private val aliases = mapOf(
        "supplier" to listOf("supplier", "comercializador", "empresa"),
        "powerKva" to listOf("powerKva", "potenciaKva", "potênciaKva", "potencia", "potência"),
        "fixedTermPerDay" to listOf("fixedTermPerDay", "termoFixoDia", "termoFixo", "precoPotenciaDia"),
        "priceVazio" to listOf("priceVazio", "precoVazio", "preçoVazio", "vazioEurKwh"),
        "priceForaVazio" to listOf("priceForaVazio", "precoForaVazio", "preçoForaVazio", "foraVazioEurKwh"),
        "consumptionVazioKwh" to listOf("consumptionVazioKwh", "consumoVazioKwh", "consumoVazio"),
        "consumptionForaVazioKwh" to listOf("consumptionForaVazioKwh", "consumoForaVazioKwh", "consumoForaVazio"),
        "billingDays" to listOf("billingDays", "diasFatura", "dias"),
        "declaredTotalEur" to listOf("declaredTotalEur", "totalFaturaEur", "totalEur", "total"),
        "taxesAndFeesEur" to listOf("taxesAndFeesEur", "taxasEur", "taxas"),
        "vatTotalEur" to listOf("vatTotalEur", "ivaTotalEur", "ivaEur", "iva")
    )

    private fun rawValue(response: String, names: List<String>): String? {
        for (name in names) {
            // Fronteira à esquerda: "vazioEurKwh" não pode casar dentro de
            // "foraVazioEurKwh". Número tem de terminar em dígito: sem isto a
            // vírgula separadora do JSON era consumida ("0.3300," -> 3614,
            // "54.22," -> 5401 aceite, "3.75," -> 383 aceite).
            val rx = Regex(
                """(?<![A-Za-zÀ-ÿ0-9_])["']?${Regex.escape(name)}["']?\s*[:=]\s*("[^"]*"|'[^']*'|null|[-+]?\d(?:[\d\s.,]*\d)?)""",
                RegexOption.IGNORE_CASE
            )
            rx.find(response)?.groupValues?.get(1)?.trim()?.let { return it }
        }
        return null
    }

    private fun number(raw: String?): Double? {
        if (raw == null) return null
        var s = raw.trim().trim('"', '\'')
        if (s.equals("null", true) || s.isBlank()) return null
        s = Regex("""[-+]?\d(?:[\d\s.,]*\d)?""").find(s)?.value?.replace(" ", "") ?: return null
        // PT: 1.234,56 ; decimal simples: 0,1980 ou 0.1980
        s = if (',' in s) s.replace(".", "").replace(',', '.') else s
        return s.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    fun parse(response: String): NanoInvoiceParseResult {
        val accepted = mutableListOf<String>()
        val rejected = mutableListOf<String>()
        fun field(label: String, key: String, range: ClosedFloatingPointRange<Double>): Double {
            val raw = rawValue(response, aliases.getValue(key)) ?: return 0.0
            val value = number(raw)
            return when {
                value == null || value == 0.0 -> 0.0
                value in range -> { accepted += label; value }
                else -> { rejected += "$label fora do intervalo"; 0.0 }
            }
        }
        val supplierRaw = (rawValue(response, aliases.getValue("supplier"))
            ?: Regex("""(?<![A-Za-zÀ-ÿ0-9_])["']?(?:supplier|comercializador|empresa)["']?\s*[:=]\s*([A-Za-zÀ-ÿ][A-Za-zÀ-ÿ .&-]{1,59})""", RegexOption.IGNORE_CASE)
                .find(response)?.groupValues?.get(1))
            ?.trim()?.trim('"', '\'', ';', ',')?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val supplier = supplierRaw?.takeIf { it.length in 2..60 && it.any(Char::isLetter) } ?: ""
        if (supplier.isNotBlank()) accepted += "comercializador"
        else if (supplierRaw != null) rejected += "comercializador inválido"

        val power = field("potência", "powerKva", 1.0..41.4)
        val fixed = field("termo fixo", "fixedTermPerDay", 0.0001..5.0)
        var priceVazio = field("preço vazio", "priceVazio", 0.0001..1.0)
        var priceFv = field("preço fora de vazio", "priceForaVazio", 0.0001..1.0)
        val consVazio = field("consumo vazio", "consumptionVazioKwh", 0.0001..100_000.0)
        val consFv = field("consumo fora de vazio", "consumptionForaVazioKwh", 0.0001..100_000.0)
        // Fatura mensal/bimestral: 365 dias normalizaria o consumo ×30/365.
        val daysValue = field("dias", "billingDays", 1.0..62.0)
        val total = field("total", "declaredTotalEur", 0.01..100_000.0)
        var taxes = field("taxas", "taxesAndFeesEur", 0.0001..100_000.0)
        var vat = field("IVA", "vatTotalEur", 0.0001..100_000.0)

        // Guardas cruzadas: valores plausíveis isolados mas impossíveis em
        // conjunto (troca vazio/fora, taxas ou IVA acima do total) não entram.
        if (priceVazio > 0 && priceFv > 0 && priceVazio >= priceFv) {
            accepted.removeAll(listOf("preço vazio", "preço fora de vazio"))
            rejected += "preços vazio/fora possivelmente trocados"
            priceVazio = 0.0; priceFv = 0.0
        }
        if (total > 0 && taxes >= total) {
            accepted.remove("taxas"); rejected += "taxas >= total"; taxes = 0.0
        }
        if (total > 0 && vat >= total) {
            accepted.remove("IVA"); rejected += "IVA >= total"; vat = 0.0
        }
        if (total > 0 && taxes > 0 && vat > 0 && taxes + vat >= total) {
            accepted.removeAll(listOf("taxas", "IVA"))
            rejected += "taxas+IVA >= total"; taxes = 0.0; vat = 0.0
        }

        if (accepted.isEmpty()) {
            if (rejected.isEmpty()) rejected += "sem JSON/campos reconhecíveis"
            return NanoInvoiceParseResult(null, accepted, rejected)
        }
        return NanoInvoiceParseResult(
            InvoiceData(
                supplier = supplier,
                powerKva = power,
                cycle = CountingCycle.BI_HORARIO,
                fixedTermPerDay = fixed,
                energyPriceVazio = priceVazio,
                energyPriceForaVazio = priceFv,
                consumptionVazioKwh = consVazio,
                consumptionForaVazioKwh = consFv,
                billingDays = daysValue.takeIf { it > 0 }?.toInt(),
                declaredTotalEur = total.takeIf { it > 0 },
                taxesAndFeesEur = taxes.takeIf { it > 0 },
                vatTotalEur = vat.takeIf { it > 0 }
            ), accepted, rejected
        )
    }
}
