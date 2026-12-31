package pt.mafarricos.luzcerta.ai

import pt.mafarricos.luzcerta.domain.model.ComparisonResult
import pt.mafarricos.luzcerta.domain.model.InvoiceData
import java.text.Normalizer
import kotlin.math.abs

/**
 * Análise assistida por LLM com guardrails: os factos, sinais e código de
 * conclusão são calculados aqui e entregues ao modelo de forma inequívoca.
 * O LLM redige a conclusão (incluindo "não compensa mudar") em JSON
 * estruturado; um validador semântico/numérico rejeita qualquer
 * discrepância e só então se usa o fallback determinístico [buildAdvice].
 * Sem LLM disponível (ex.: Android sem AICore), o fallback é direto.
 */
object TariffAdvisor {

    enum class Conclusion { SAVE_BY_SWITCHING, CURRENT_CHEAPER, ALIGNED }

    data class Facts(
        val currentMonthlyEur: Double,
        val best: ComparisonResult,
        val conclusion: Conclusion,
        val monthlyDiffEur: Double, // best - atual (negativo = poupa ao mudar)
        val annualDiffEur: Double,
        val totalKwh: Double,
        val vazioPercent: Double,
        val foraVazioPercent: Double
    )

    fun facts(current: InvoiceData, results: List<ComparisonResult>): Facts? {
        val best = results.minByOrNull { it.monthlyCostEur } ?: return null
        val diff = best.differenceVsCurrentEur
        val total = current.consumptionVazioKwh + current.consumptionForaVazioKwh
        return Facts(
            // Derivado do ranking para nunca contradizer os cartões.
            currentMonthlyEur = best.monthlyCostEur - diff,
            best = best,
            conclusion = when {
                diff < -0.50 -> Conclusion.SAVE_BY_SWITCHING
                diff > 0.50 -> Conclusion.CURRENT_CHEAPER
                else -> Conclusion.ALIGNED
            },
            monthlyDiffEur = diff,
            annualDiffEur = diff * 12,
            totalKwh = total,
            vazioPercent = if (total > 0) current.consumptionVazioKwh / total * 100 else 0.0,
            foraVazioPercent = if (total > 0) current.consumptionForaVazioKwh / total * 100 else 0.0
        )
    }

    private fun eur(v: Double) = "%.2f".format(v).replace('.', ',')
    private fun kwh(v: Double) = "%.1f".format(v).replace('.', ',')

    /**
     * Análise determinística completa. [basis] descreve a fonte/período do
     * consumo usado no ranking (ex.: equivalente mensal E-REDES ou campos
     * da fatura/manual), para o utilizador saber de onde vêm os kWh.
     */
    fun buildAdvice(
        current: InvoiceData,
        results: List<ComparisonResult>,
        basis: String? = null
    ): String {
        val f = facts(current, results) ?: return "Sem ofertas compatíveis encontradas na ERSE."
        val best = f.best
        return buildString {
            when (f.conclusion) {
                Conclusion.SAVE_BY_SWITCHING -> appendLine(
                    "Conclusão (calculada): mudar para ${best.offer.supplier} (${best.offer.proposalName}) " +
                    "poupa ${eur(abs(f.monthlyDiffEur))} €/mês (~${"%.0f".format(abs(f.annualDiffEur))} €/ano): " +
                    "${eur(best.monthlyCostEur)} €/mês contra ${eur(f.currentMonthlyEur)} €/mês da tarifa atual."
                )
                Conclusion.CURRENT_CHEAPER -> appendLine(
                    "Conclusão (calculada): não compensa mudar. A tarifa atual (${current.supplier.ifBlank { "atual" }}, " +
                    "${eur(f.currentMonthlyEur)} €/mês) é ${eur(f.monthlyDiffEur)} €/mês mais barata do que a melhor " +
                    "oferta ERSE, ${best.offer.supplier} (${best.offer.proposalName}) a ${eur(best.monthlyCostEur)} €/mês " +
                    "(+${eur(f.monthlyDiffEur)} €/mês, ~+${"%.0f".format(f.annualDiffEur)} €/ano se mudasses)."
                )
                Conclusion.ALIGNED -> appendLine(
                    "Conclusão (calculada): tarifa atual (${eur(f.currentMonthlyEur)} €/mês) alinhada com a melhor " +
                    "oferta ERSE, ${best.offer.supplier} (${eur(best.monthlyCostEur)} €/mês); diferença de " +
                    "${eur(f.monthlyDiffEur)} €/mês, inferior a 0,50 €/mês."
                )
            }
            appendLine()
            appendLine(
                "Base do ranking: ${kwh(current.consumptionVazioKwh)} kWh em Vazio + " +
                "${kwh(current.consumptionForaVazioKwh)} kWh fora de vazio = ${kwh(f.totalKwh)} kWh " +
                "(${ "%.0f".format(f.vazioPercent)}% Vazio / ${"%.0f".format(f.foraVazioPercent)}% fora de vazio), " +
                "potência ${current.powerKva} kVA, período de comparação de 30 dias."
            )
            if (!basis.isNullOrBlank()) appendLine("Fonte do consumo: $basis")
            appendLine(
                if (f.vazioPercent >= 60.0)
                    "Como a maioria do consumo está em Vazio, o ciclo bi-horário tende a continuar vantajoso."
                else
                    "Como há consumo relevante fora de vazio, compara também as tarifas simples da lista e desloca cargas flexíveis para o Vazio quando der."
            )
        }.trim()
    }


    // ---------- Análise LLM estruturada ----------

    data class LlmAdvice(val headline: String, val explanation: String, val tip: String)
    data class LlmValidation(val advice: LlmAdvice?, val reason: String?)

    private fun jsonEscape(s: String): String = buildString {
        for (c in s) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\")
            '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
    }
    private fun num(v: Double) = "%.2f".format(java.util.Locale.US, v)
    private fun signed(v: Double) = "%+.2f".format(java.util.Locale.US, v)

    /** Significado textual inequívoco do sinal da diferença. */
    fun diffMeaning(f: Facts): String = when (f.conclusion) {
        Conclusion.SAVE_BY_SWITCHING ->
            "A diferença é NEGATIVA: a melhor oferta custa MENOS do que a tarifa atual; mudar POUPA dinheiro."
        Conclusion.CURRENT_CHEAPER ->
            "A diferença é POSITIVA: a melhor oferta custa MAIS do que a tarifa atual; mudar AUMENTA o custo e NÃO poupa nada."
        Conclusion.ALIGNED ->
            "A diferença é inferior a 0,50 €/mês em valor absoluto: as duas opções estão ALINHADAS/equivalentes."
    }

    fun allowedStatement(f: Facts, current: InvoiceData): String = when (f.conclusion) {
        Conclusion.SAVE_BY_SWITCHING ->
            "Compensa mudar para ${f.best.offer.supplier}: poupa ${eur(abs(f.monthlyDiffEur))} €/mês."
        Conclusion.CURRENT_CHEAPER ->
            "Não compensa mudar: manter a tarifa atual (${current.supplier.ifBlank { "atual" }}), porque a melhor oferta custa mais ${eur(f.monthlyDiffEur)} €/mês."
        Conclusion.ALIGNED ->
            "Tarifa atual e melhor oferta estão alinhadas; a diferença é inferior a 0,50 €/mês."
    }

    /** Factos estruturados entregues ao LLM — sem margem para inverter o sinal. */
    fun factsJson(current: InvoiceData, results: List<ComparisonResult>, basis: String?): String? {
        val f = facts(current, results) ?: return null
        val cheaper = when (f.conclusion) {
            Conclusion.SAVE_BY_SWITCHING -> "BEST_OFFER"
            Conclusion.CURRENT_CHEAPER -> "CURRENT"
            Conclusion.ALIGNED -> "NEITHER_ALIGNED"
        }
        return """
        {
          "schema": "luzcerta.tariff_advice.v1",
          "currency": "EUR",
          "comparison_period_days": 30,
          "current_tariff": {"supplier": "${jsonEscape(current.supplier.ifBlank { "atual" })}", "monthly_cost_eur": ${num(f.currentMonthlyEur)}},
          "best_offer": {"supplier": "${jsonEscape(f.best.offer.supplier)}", "proposal": "${jsonEscape(f.best.offer.proposalName)}", "monthly_cost_eur": ${num(f.best.monthlyCostEur)}},
          "difference": {
            "formula": "best_offer.monthly_cost_eur - current_tariff.monthly_cost_eur",
            "monthly_eur_signed": ${signed(f.monthlyDiffEur)},
            "annual_eur_signed": ${signed(f.annualDiffEur)},
            "sign": "${if (f.monthlyDiffEur > 0) "POSITIVE" else if (f.monthlyDiffEur < 0) "NEGATIVE" else "ZERO"}",
            "meaning": "${jsonEscape(diffMeaning(f))}",
            "cheaper_option": "$cheaper"
          },
          "conclusion": {"code": "${f.conclusion.name}", "allowed_statement": "${jsonEscape(allowedStatement(f, current))}"},
          "consumption": {"vazio_kwh": ${num(current.consumptionVazioKwh)}, "fora_vazio_kwh": ${num(current.consumptionForaVazioKwh)}, "total_kwh": ${num(f.totalKwh)}, "vazio_percent": ${num(f.vazioPercent)}, "fora_vazio_percent": ${num(f.foraVazioPercent)}, "power_kva": ${num(current.powerKva)}, "source": "app"}
        }
        """.trimIndent()
    }

    /**
     * Prompt da análise: factos JSON + exemplos positivo/negativo/empate.
     * Os exemplos são fictícios e servem só para ensinar o sinal; o modelo
     * tem de usar exclusivamente os FACTOS e devolver JSON estruturado.
     */
    fun buildLlmPrompt(current: InvoiceData, results: List<ComparisonResult>, basis: String?): String? {
        val f = facts(current, results) ?: return null
        // Prompt curto e direto: Nano falha mais com instruções longas/JSON verboso.
        return """
            Escreve em português de Portugal. Usa só estes factos calculados:
            Atual: ${current.supplier.ifBlank { "tarifa atual" }}, ${eur(f.currentMonthlyEur)} €/mês.
            Melhor oferta ERSE: ${f.best.offer.supplier} (${f.best.offer.proposalName}), ${eur(f.best.monthlyCostEur)} €/mês.
            Diferença oferta-atual: ${if (f.monthlyDiffEur >= 0) "+" else ""}${eur(f.monthlyDiffEur)} €/mês (${if (f.annualDiffEur >= 0) "+" else ""}${"%.0f".format(f.annualDiffEur)} €/ano).
            Significado: ${diffMeaning(f)}
            Conclusão obrigatória: ${allowedStatement(f, current)}
            Consumo 30 dias: ${kwh(current.consumptionVazioKwh)} kWh vazio + ${kwh(current.consumptionForaVazioKwh)} kWh fora de vazio; potência ${current.powerKva} kVA.
            Exemplo fictício: diferença +4,25 significa oferta mais cara, nunca poupança. Diferença -10,00 significa poupança. Diferença +0,20 significa empate.
            Responde só JSON válido, sem markdown:
            {"conclusion_code":"${f.conclusion.name}","headline":"conclusão com comercializador","explanation":"2 frases com valores acima","tip":"dica curta"}
            Não inventes números. €/mês e €/ano não se trocam.
        """.trimIndent()
    }

    /** Correção curta, sem repetir a resposta anterior (menos tokens e sem eco de erros). */
    fun buildRepairPrompt(
        current: InvoiceData, results: List<ComparisonResult>, basis: String?,
        previousRaw: String?, reason: String
    ): String? {
        val base = buildLlmPrompt(current, results, basis) ?: return null
        val category = LlmDiagnosticMapper.validationCategory(reason)
        return base + "\nA resposta anterior falhou: $category. Corrige e devolve só o JSON pedido."
    }

    /** Última tentativa ultra-simples: frases curtas, poucos números. */
    fun buildSimpleLlmPrompt(current: InvoiceData, results: List<ComparisonResult>): String? {
        val f = facts(current, results) ?: return null
        return """
            Português de Portugal. Factos: atual ${current.supplier.ifBlank { "tarifa atual" }} ${eur(f.currentMonthlyEur)} €/mês; melhor oferta ${f.best.offer.supplier} ${eur(f.best.monthlyCostEur)} €/mês; diferença ${eur(f.monthlyDiffEur)} €/mês.
            Conclusão obrigatória: ${allowedStatement(f, current)}
            Devolve só JSON: {"conclusion_code":"${f.conclusion.name}","headline":"${allowedStatement(f, current)}","explanation":"Explica em 1 frase usando só os valores acima.","tip":"Desloca cargas flexíveis para o vazio quando der."}
        """.trimIndent()
    }

    // Parser mínimo de campos string JSON (com escapes), sem dependências.
    private fun jsonStringField(json: String, field: String): String? {
        val m = Regex("\"" + Regex.escape(field) + "\"\\s*:\\s*\"").find(json) ?: return null
        var i = m.range.last + 1
        val sb = StringBuilder()
        while (i < json.length) {
            val c = json[i]
            when {
                c == '\\' && i + 1 < json.length -> {
                    when (val e = json[i + 1]) {
                        'n' -> { sb.append('\n'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        'u' -> {
                            val hex = json.substring(i + 2, minOf(i + 6, json.length))
                            sb.append(hex.toIntOrNull(16)?.toChar() ?: '?'); i += 6
                        }
                        else -> { sb.append(e); i += 2 }
                    }
                }
                c == '"' -> return sb.toString()
                else -> { sb.append(c); i++ }
            }
        }
        return null
    }

    private data class FoundNumber(val value: Double, val decimals: Int, val tail: String)

    private fun foundNumbers(text: String): List<FoundNumber> =
        Regex("""[+-]?\d+(?:[.,]\d+)?""").findAll(text).map { m ->
            val raw = m.value
            val dec = raw.substringAfter('.', "").substringAfter(',', "").length
                .takeIf { raw.contains('.') || raw.contains(',') } ?: 0
            FoundNumber(
                raw.replace(',', '.').toDouble(),
                dec,
                text.substring(m.range.last + 1).take(12).lowercase()
            )
        }.toList()

    private fun closeTo(n: FoundNumber, allowed: List<Double>): Boolean {
        val tol = when { n.decimals >= 2 -> 0.011; n.decimals == 1 -> 0.06; else -> 0.51 }
        return allowed.any { abs(abs(it) - abs(n.value)) <= tol }
    }

    /**
     * Validador semântico/numérico da saída estruturada do LLM. Rejeita
     * (com motivo) código de conclusão trocado, frases que contradigam o
     * sinal, fornecedores estranhos ao ranking e qualquer número que não
     * exista nos factos (incluindo troca €/mês <-> €/ano).
     */
    fun validateLlmAdvice(
        raw: String?, current: InvoiceData,
        results: List<ComparisonResult>, basis: String? = null
    ): LlmValidation {
        fun reject(reason: String) = LlmValidation(null, reason)
        val f = facts(current, results) ?: return reject("sem ofertas para analisar")
        var text = raw?.trim().orEmpty()
            .replace("“", "\"").replace("”", "\"").replace("‘", "'").replace("’", "'")
        text = text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        if (text.isBlank()) return reject("saída vazia, não é JSON estruturado")
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        val json = if (start >= 0) text.substring(start, if (end > start) end + 1 else text.length) else text
        val code = jsonStringField(json, "conclusion_code")?.trim()
        if (code != null && code != f.conclusion.name)
            return reject("conclusion_code difere do calculado")
        // Reparação proporcional: JSON parcial ou texto simples aproveitável.
        // A segurança vem da validação semântica/numérica abaixo, não do estilo.
        var headline = jsonStringField(json, "headline")?.trim()?.replace(Regex("\\s+"), " ")
        var explanation = jsonStringField(json, "explanation")?.trim()?.replace(Regex("\\s+"), " ")
        var tip = jsonStringField(json, "tip")?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        if (headline.isNullOrBlank() || explanation.isNullOrBlank()) {
            val plain = text.replace(Regex("[{}]"), " ")
                .replace(Regex("\"(conclusion_code|headline|explanation|tip)\"\\s*:"), " ")
                .replace("**", "").replace("#", "")
                .replace(Regex("\\s+"), " ").trim().trim('"', ',', ' ')
            if (plain.length < 20) return reject("saída não é JSON estruturado nem texto aproveitável")
            val sentences = plain.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
            if (headline.isNullOrBlank()) headline = sentences.firstOrNull()?.take(220) ?: plain.take(220)
            if (explanation.isNullOrBlank()) explanation = sentences.drop(1).joinToString(" ")
                .ifBlank { plain }.take(900)
        }
        headline = headline!!.replace("**", "").replace("#", "").trim().take(240)
        explanation = explanation!!.replace("**", "").replace("#", "").trim().take(1000)
        tip = tip.replace("**", "").replace("#", "").trim().take(360)
        if (headline.length < 8) return reject("headline demasiado curta")
        if (explanation.length < 15) return reject("explanation demasiado curta")
        val all = "$headline $explanation $tip"
        val norm = normalize(all)
        val normHead = normalize(headline)

        // --- Semântica da conclusão ---
        val saysNotWorth = listOf("nao compensa", "nao vale a pena", "manter a tarifa atual", "manter a atual", "fica na tarifa atual", "continuar na tarifa atual", "tarifa atual e mais barata", "atual continua mais barata", "nao mudar", "sem mudar").any { norm.contains(it) }
        // Remove negações para "não compensa mudar"/"não poupa" não contarem como poupança.
        val normPositive = norm.replace("nao compensa mudar", "").replace("nao compensa", "")
            .replace("nao vale a pena mudar", "").replace("nao vale a pena", "")
            .replace("nao poupa", "").replace("nao ha poupanca", "")
        val saysSave = listOf("poupa", "poupanca", "mais vantajos", "oferta mais barata",
            "mudar compensa", "compensa mudar", "vale a pena mudar", "recomendo mudar",
            "deves mudar", "muda para", "mudanca compensa", "trocar compensa", "oferta compensa").any { normPositive.contains(it) }
        val saysAligned = listOf("alinhad", "equivalent", "diferenca pequena",
            "diferenca inferior", "praticamente igual", "empate").any { norm.contains(it) }
        when (f.conclusion) {
            Conclusion.CURRENT_CHEAPER -> {
                if (!saysNotWorth) return reject("headline não afirma que não compensa mudar / manter a atual")
                if (saysSave) return reject("texto afirma poupança/vantagem ao mudar, mas a diferença é positiva (+${eur(f.monthlyDiffEur)} €/mês)")
                if (norm.contains("mais barata") && !norm.contains("atual"))
                    return reject("texto sugere oferta mais barata, contradizendo os factos")
            }
            Conclusion.SAVE_BY_SWITCHING -> {
                if (saysNotWorth) return reject("texto diz para não mudar, mas a diferença é negativa (poupa ao mudar)")
                if (!saysSave) return reject("headline não afirma a poupança/compensa mudar")
            }
            Conclusion.ALIGNED -> {
                if (!saysAligned) return reject("headline não afirma que as opções estão alinhadas")
                if (saysSave) return reject("texto afirma poupança relevante num empate (<0,50 €/mês)")
            }
        }
        // Fornecedores mencionados têm de ser o atual ou o da melhor oferta.
        val allowedSuppliers = listOf(current.supplier, f.best.offer.supplier)
            .map { normalize(it).trim() }.filter { it.length >= 3 }
        val otherSuppliers = results.map { normalize(it.offer.supplier).trim() }
            .filter { it.length >= 3 && it !in allowedSuppliers }.distinct()
        if (otherSuppliers.any { norm.contains(it) })
            return reject("texto menciona comercializador fora da comparação atual vs melhor oferta")

        // --- Números: só os dos factos, com unidade certa ---
        val nameNumbers = foundNumbers(
            listOf(current.supplier, f.best.offer.supplier, f.best.offer.proposalName, basis ?: "")
                .joinToString(" ")
        ).map { it.value }
        val monthlyMoney = listOf(f.currentMonthlyEur, f.best.monthlyCostEur, f.monthlyDiffEur)
        val annualMoney = listOf(f.annualDiffEur, f.currentMonthlyEur * 12, f.best.monthlyCostEur * 12)
        val kwhValues = listOf(current.consumptionVazioKwh, current.consumptionForaVazioKwh, f.totalKwh)
        val allowedAll = monthlyMoney + annualMoney + kwhValues + nameNumbers + listOf(
            f.vazioPercent, f.foraVazioPercent, current.powerKva, 30.0, 12.0, 0.50
        )
        for (n in foundNumbers(all)) {
            val tail = n.tail.trimStart()
            val ok = when {
                tail.startsWith("€/mes") || tail.startsWith("€/mês") || tail.startsWith("eur/mes") ->
                    closeTo(n, monthlyMoney)
                tail.startsWith("€/ano") || tail.startsWith("eur/ano") ->
                    closeTo(n, annualMoney)
                tail.startsWith("kwh") -> closeTo(n, kwhValues)
                tail.startsWith("%") -> closeTo(n, listOf(f.vazioPercent, f.foraVazioPercent))
                tail.startsWith("kva") -> closeTo(n, listOf(current.powerKva))
                else -> closeTo(n, allowedAll)
            }
            if (!ok) return reject("número ${n.value} não existe nos factos ou tem unidade trocada")
        }
        return LlmValidation(LlmAdvice(headline, explanation, tip), null)
    }

    /**
     * Texto final: análise do LLM validada (com fonte do consumo anexada
     * deterministicamente) ou, só em caso de discrepância/ausência,
     * fallback determinístico. Devolve também se o LLM foi usado.
     */
    fun withLlmAdvice(
        current: InvoiceData, results: List<ComparisonResult>,
        basis: String?, aiRaw: String?
    ): Pair<String, Boolean> {
        val v = validateLlmAdvice(aiRaw, current, results, basis)
        val a = v.advice ?: return buildAdvice(current, results, basis) to false
        val text = buildString {
            appendLine(a.headline)
            appendLine()
            appendLine(a.explanation)
            if (a.tip.isNotBlank()) { appendLine(); appendLine("Dica: ${a.tip}") }
            if (!basis.isNullOrBlank()) { appendLine(); appendLine("Fonte do consumo: $basis") }
        }.trim()
        return text to true
    }

    private fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")

    // Afirmações que a IA nunca pode fazer: conclusão/poupança são do código.
    private val forbiddenClaims = listOf(
        "poupa", "poupanca", "mais barat", "mais car", "compensa", "nao compensa",
        "vantajos", "mudar para", "muda para", "trocar para", "recomendo mudar",
        "recomendo trocar", "deves mudar", "vale a pena mudar", "opcao mais",
        "melhor oferta", "melhor opcao", "€", "eur", "%", "kwh", "kva"
    )

    /**
     * Valida a dica qualitativa da IA. Rejeita (null) se contiver dígitos,
     * valores, percentagens, nomes de comercializadores do ranking/atual ou
     * qualquer afirmação de poupança/conclusão — assim nunca pode contradizer
     * os números calculados. Devolve a dica limpa e curta, ou null.
     */
    fun validateAiTip(
        raw: String?,
        current: InvoiceData,
        results: List<ComparisonResult>
    ): String? {
        val text = raw?.trim()?.replace(Regex("\\s+"), " ") ?: return null
        if (text.length !in 10..320) return null
        if (text.any { it.isDigit() }) return null
        val norm = normalize(text)
        if (forbiddenClaims.any { norm.contains(normalize(it)) }) return null
        val suppliers = (listOf(current.supplier) + results.map { it.offer.supplier })
            .map { normalize(it).trim() }.filter { it.length >= 3 }.distinct()
        if (suppliers.any { norm.contains(it) }) return null
        // Sem markdown residual.
        return text.replace("**", "").replace("#", "").trim().takeIf { it.isNotBlank() }
    }

    /** Junta análise determinística + dica IA validada (se existir). */
    fun withAiTip(
        current: InvoiceData,
        results: List<ComparisonResult>,
        basis: String?,
        aiTipRaw: String?
    ): Pair<String, Boolean> {
        val base = buildAdvice(current, results, basis)
        val tip = validateAiTip(aiTipRaw, current, results) ?: return base to false
        return "$base\n\nDica (IA local, sem valores): $tip" to true
    }
}
