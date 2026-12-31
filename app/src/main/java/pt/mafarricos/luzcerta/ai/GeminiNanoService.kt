package pt.mafarricos.luzcerta.ai

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pt.mafarricos.luzcerta.domain.model.ComparisonResult
import pt.mafarricos.luzcerta.domain.model.CountingCycle
import pt.mafarricos.luzcerta.domain.model.InvoiceData

data class AdviceResult(
    val text: String,
    val poweredByGeminiNano: Boolean,
    val diagnostic: LlmDiagnostic = if (poweredByGeminiNano) LlmDiagnostic.VALIDATED else LlmDiagnostic.GENERATION_ERROR,
    val diagnosticDetail: String? = null
) {
    val diagnosticMessage: String get() = diagnostic.withDetail(diagnosticDetail)
}

class GeminiNanoService(
    private val context: Context,
    private val localLlmManager: LocalLlmManager = LocalLlmManager(context)
) {
    private data class PromptOutcome(
        val text: String?,
        val diagnostic: LlmDiagnostic,
        val detail: String? = null
    )

    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var downloadStarted = false

    /** Inicia download do modelo sem bloquear UI; estado fica visível no diagnóstico/configuração. */
    fun startModelDownload() {
        if (downloadStarted) return
        downloadStarted = true
        downloadScope.launch {
            val model = Generation.getClient()
            try {
                Log.i("LuzCertaAI", "llm_diagnostic=${LlmDiagnostic.MODEL_DOWNLOADABLE.code} download_started")
                model.download().collect { }
                Log.i("LuzCertaAI", "llm_diagnostic=model_download_finished")
            } catch (t: Throwable) {
                if (t !is CancellationException)
                    Log.w("LuzCertaAI", "llm_diagnostic=model_download_error type=${t.javaClass.simpleName}")
            } finally {
                runCatching { model.close() }
                downloadStarted = false
            }
        }
    }

    private fun safeErrorDetail(t: Throwable): String {
        // Só classe/código técnico; nunca mensagem livre (pode ecoar prompt/dados).
        val code = runCatching {
            t.javaClass.methods.firstOrNull { it.name == "getErrorCode" }?.invoke(t)
        }.getOrNull()
        return if (code != null) "${t.javaClass.simpleName} código $code" else t.javaClass.simpleName
    }

    private suspend fun runPromptDetailed(
        promptText: String,
        bitmap: Bitmap? = null,
        waitForDownloadMs: Long = 0L,
        generationTimeoutMs: Long = 60_000L,
        temperature: Float = 0.2f,
        forceNano: Boolean = false
    ): PromptOutcome = withContext(Dispatchers.IO) {
        if (!forceNano && localLlmManager.gemmaUsableAutomatically() && bitmap == null) {
            if (!localLlmManager.isGemmaDownloaded())
                return@withContext PromptOutcome(null, LlmDiagnostic.GEMMA_UNAVAILABLE)
            return@withContext try {
                val text = withTimeoutOrNull(generationTimeoutMs) {
                    localLlmManager.generateWithGemma(promptText)
                } ?: return@withContext PromptOutcome(null, LlmDiagnostic.GENERATION_TIMEOUT, "Gemma local")
                if (text.isBlank()) PromptOutcome(null, LlmDiagnostic.EMPTY_RESPONSE, "Gemma local")
                else PromptOutcome(text, LlmDiagnostic.VALIDATED)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                PromptOutcome(null, LlmDiagnostic.GEMMA_ERROR, safeErrorDetail(t))
            }
        }
        if (!isAiCoreInstalled())
            return@withContext PromptOutcome(null, LlmDiagnostic.AICORE_UNAVAILABLE, "AICore não instalado")

        val deadline = System.currentTimeMillis() + waitForDownloadMs
        while (true) {
            val model = Generation.getClient()
            try {
                val status = withTimeoutOrNull(5_000L) { model.checkStatus() }
                    ?: return@withContext PromptOutcome(null, LlmDiagnostic.STATUS_TIMEOUT)
                when (status) {
                    FeatureStatus.AVAILABLE -> {
                        val request = if (bitmap != null) {
                            generateContentRequest(ImagePart(bitmap), TextPart(promptText)) {
                                this.temperature = temperature; topK = 10; candidateCount = 1; maxOutputTokens = 512
                            }
                        } else {
                            generateContentRequest(TextPart(promptText)) {
                                this.temperature = temperature; topK = 10; candidateCount = 1; maxOutputTokens = 512
                            }
                        }
                        val response = withTimeoutOrNull(generationTimeoutMs) { model.generateContent(request) }
                            ?: return@withContext PromptOutcome(null, LlmDiagnostic.GENERATION_TIMEOUT)
                        val text = response.candidates.firstOrNull()?.text?.trim()
                        return@withContext if (text.isNullOrBlank())
                            PromptOutcome(null, LlmDiagnostic.EMPTY_RESPONSE)
                        else PromptOutcome(text, LlmDiagnostic.VALIDATED)
                    }
                    FeatureStatus.DOWNLOADABLE -> {
                        startModelDownload()
                        if (System.currentTimeMillis() >= deadline)
                            return@withContext PromptOutcome(null, LlmDiagnostic.MODEL_DOWNLOADABLE)
                    }
                    FeatureStatus.DOWNLOADING -> {
                        if (System.currentTimeMillis() >= deadline)
                            return@withContext PromptOutcome(null, LlmDiagnostic.MODEL_DOWNLOADING)
                    }
                    else -> return@withContext PromptOutcome(null, LlmDiagnostic.AICORE_UNAVAILABLE)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                return@withContext PromptOutcome(null, LlmDiagnostic.GENERATION_ERROR, safeErrorDetail(t))
            } finally {
                runCatching { model.close() }
            }
            delay(3_000L)
        }
        @Suppress("UNREACHABLE_CODE") PromptOutcome(null, LlmDiagnostic.GENERATION_ERROR)
    }

    private suspend fun runPrompt(promptText: String, bitmap: Bitmap? = null): String? =
        runPromptDetailed(promptText, bitmap).text

    suspend fun extractInvoiceFields(ocrText: String, bitmap: Bitmap? = null): Result<InvoiceData> {
        val outcome = extractInvoiceFieldsDetailed(ocrText, bitmap)
        return outcome.data?.let { Result.success(it) }
            ?: Result.failure(IllegalStateException(outcome.diagnostic.code))
    }

    suspend fun extractInvoiceFieldsDetailed(
        ocrText: String,
        bitmap: Bitmap? = null
    ): InvoiceExtractionOutcome = withContext(Dispatchers.IO) {
        val relevantLines = ocrText.lines()
            .filter { line ->
                line.contains("kVA", true) || line.contains("kWh", true) ||
                line.contains("Vazio", true) || line.contains("Cheia", true) ||
                line.contains("Ponta", true) || line.contains("Potência", true) ||
                line.contains("Dia", true) || line.contains("Goldenergy", true) ||
                line.contains("EDP", true) || line.contains("Galp", true) ||
                line.contains("Endesa", true) || line.contains("Iberdrola", true) ||
                line.contains("€", true)
            }
            .joinToString("\n")
            .ifBlank { ocrText }
            .take(3500)
        val prompt = """
            Extrai os valores de eletricidade deste texto de fatura ou tabela portuguesa.
            Regras:
            - priceVazio e priceForaVazio são preços unitários em €/kWh (entre 0.05 e 0.40), NUNCA o total da fatura.
            - fixedTermPerDay é o preço diário da potência (€/Dia; se houver duas linhas como Acesso às Redes + Potência, soma-as).
            - Cheia ou Ponta = Fora Vazio. Soma TODAS as parcelas de cada período, independentemente do IVA.
            - Se um campo não existir, coloca null. Números só com ponto decimal, sem €, kWh ou texto.
            Responde APENAS com JSON válido, sem markdown:
            {"supplier":"","powerKva":0.0,"fixedTermPerDay":0.0,"priceVazio":0.0,"priceForaVazio":0.0,"consumptionVazioKwh":0.0,"consumptionForaVazioKwh":0.0,"billingDays":0,"declaredTotalEur":0.0,"taxesAndFeesEur":0.0,"vatTotalEur":0.0}
            Texto:
            $relevantLines
        """.trimIndent()
        val shortPrompt = "Extrai desta fatura PT apenas JSON com supplier,powerKva,fixedTermPerDay,priceVazio,priceForaVazio,consumptionVazioKwh,consumptionForaVazioKwh,billingDays,declaredTotalEur,taxesAndFeesEur,vatTotalEur. Soma parcelas por período. Texto:\n" + relevantLines.take(1800)

        // Retry: imagem (se houver), texto, prompt curto. checkStatus AVAILABLE
        // nunca é reportado como indisponível só porque a geração/parse falhou.
        val gemmaSelected = localLlmManager.gemmaUsableAutomatically()
        // Gemma: uma só inferência (prompt curto) e, se falhar, Nano.
        // Repetir Engine nativo 3x por PDF só aumenta memória/crash.
        val attempts = if (gemmaSelected) listOf(
            Triple(shortPrompt, null as Bitmap?, 0.0f) to false,
            Triple(shortPrompt, null as Bitmap?, 0.0f) to true
        ) else buildList {
            if (bitmap != null) add(Triple(prompt, bitmap, 0.2f) to false)
            add(Triple(prompt, null, 0.2f) to false)
            add(Triple(shortPrompt, null, 0.0f) to false)
        }
        var last = PromptOutcome(null, LlmDiagnostic.GENERATION_ERROR)
        for ((index, attemptPair) in attempts.withIndex()) {
            val attempt = attemptPair.first
            val outcome = runPromptDetailed(
                attempt.first, attempt.second,
                waitForDownloadMs = if (index == 0) 90_000L else 15_000L,
                generationTimeoutMs = 60_000L,
                temperature = attempt.third,
                forceNano = attemptPair.second
            )
            last = outcome
            Log.i("LuzCertaAI", "invoice_extract_attempt=${index + 1} diagnostic=${outcome.diagnostic.code}")
            if (outcome.text == null) {
                if (outcome.diagnostic in setOf(
                        LlmDiagnostic.AICORE_UNAVAILABLE, LlmDiagnostic.MODEL_DOWNLOADABLE,
                        LlmDiagnostic.MODEL_DOWNLOADING, LlmDiagnostic.GEMMA_UNAVAILABLE)) break
                continue
            }
            val parsed = NanoInvoiceParser.parse(outcome.text)
            Log.i("LuzCertaAI", "invoice_extract_parse accepted=${parsed.acceptedFields.size} rejected=${parsed.rejectedCategories.size}")
            if (parsed.data != null) {
                return@withContext InvoiceExtractionOutcome(
                    parsed.data, GeminiNanoStatus.AVAILABLE, LlmDiagnostic.VALIDATED, parsed.detail)
            }
            last = PromptOutcome(null, LlmDiagnostic.VALIDATION_REJECTED, parsed.detail)
        }
        InvoiceExtractionOutcome(
            null, GeminiNanoStatusMapper.fromDiagnostic(last.diagnostic), last.diagnostic, last.detail)
    }

    suspend fun generateAdvice(
        current: InvoiceData,
        results: List<ComparisonResult>,
        basis: String? = null
    ): AdviceResult = withContext(Dispatchers.IO) {
        val prompt = TariffAdvisor.buildLlmPrompt(current, results, basis)
            ?: return@withContext AdviceResult(
                TariffAdvisor.buildAdvice(current, results, basis), false, LlmDiagnostic.NO_OFFERS)
        // Pixel-first: se modelo precisa download, inicia e aguarda bounded;
        // retries com prompts progressivamente mais simples/temperatura baixa.
        val prompts = listOfNotNull(
            prompt,
            TariffAdvisor.buildRepairPrompt(current, results, basis, null, "resposta anterior inválida"),
            TariffAdvisor.buildSimpleLlmPrompt(current, results)
        )
        var lastOutcome: PromptOutcome? = null
        var lastValidation: TariffAdvisor.LlmValidation? = null
        for ((index, attemptPrompt) in prompts.withIndex()) {
            val outcome = runPromptDetailed(
                attemptPrompt,
                waitForDownloadMs = if (index == 0) 90_000L else 15_000L,
                generationTimeoutMs = 60_000L,
                temperature = if (index == 0) 0.2f else 0.0f
            )
            lastOutcome = outcome
            Log.i("LuzCertaAI", "llm_attempt=${index + 1} diagnostic=${outcome.diagnostic.code}")
            if (outcome.text == null) {
                // Indisponibilidade real não melhora com retry imediato, exceto download já tratado com espera.
                if (outcome.diagnostic in setOf(
                        LlmDiagnostic.AICORE_UNAVAILABLE, LlmDiagnostic.MODEL_DOWNLOADABLE,
                        LlmDiagnostic.MODEL_DOWNLOADING, LlmDiagnostic.GEMMA_UNAVAILABLE)) break
                continue
            }
            val validation = TariffAdvisor.validateLlmAdvice(outcome.text, current, results, basis)
            lastValidation = validation
            if (validation.advice != null) {
                val (text, usedAi) = TariffAdvisor.withLlmAdvice(current, results, basis, outcome.text)
                if (usedAi) return@withContext AdviceResult(text, true, LlmDiagnostic.VALIDATED)
            }
            Log.w("LuzCertaAI", "llm_validation_rejected attempt=${index + 1} category=" +
                LlmDiagnosticMapper.validationCategory(validation.reason))
            // Próxima tentativa usa motivo categorizado, sem ecoar resposta/dados.
            if (index == 0) {
                val repair = TariffAdvisor.buildRepairPrompt(
                    current, results, basis, null, validation.reason ?: "discrepância")
                if (repair != null) {
                    val repaired = runPromptDetailed(repair, waitForDownloadMs = 15_000L, temperature = 0.0f)
                    lastOutcome = repaired
                    if (repaired.text != null) {
                        val rv = TariffAdvisor.validateLlmAdvice(repaired.text, current, results, basis)
                        lastValidation = rv
                        if (rv.advice != null) {
                            val (text, usedAi) = TariffAdvisor.withLlmAdvice(current, results, basis, repaired.text)
                            if (usedAi) return@withContext AdviceResult(text, true, LlmDiagnostic.VALIDATED)
                        }
                    }
                }
            }
        }
        val diagnostic = when {
            lastValidation?.advice == null && lastOutcome?.text != null &&
                LlmDiagnosticMapper.isInvalidJson(lastValidation?.reason) -> LlmDiagnostic.INVALID_JSON
            lastValidation?.advice == null && lastOutcome?.text != null -> LlmDiagnostic.VALIDATION_REJECTED
            else -> lastOutcome?.diagnostic ?: LlmDiagnostic.GENERATION_ERROR
        }
        val detail = if (diagnostic == LlmDiagnostic.VALIDATION_REJECTED || diagnostic == LlmDiagnostic.INVALID_JSON)
            LlmDiagnosticMapper.validationCategory(lastValidation?.reason)
        else lastOutcome?.detail
        Log.w("LuzCertaAI", "llm_fallback diagnostic=${diagnostic.code}")
        AdviceResult(TariffAdvisor.buildAdvice(current, results, basis), false, diagnostic, detail)
    }

    fun isAiCoreInstalled(): Boolean = try {
        context.packageManager.getPackageInfo("com.google.android.aicore", 0)
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * Estado do Gemini Nano apenas via checkStatus(), com timeout curto.
     * Sem generateContent() e sem download(): nunca fica preso a verificar.
     */
    suspend fun checkGeminiNanoStatus(timeoutMs: Long = 5_000L, startDownload: Boolean = false): GeminiNanoStatus =
        withContext(Dispatchers.IO) {
            if (!isAiCoreInstalled()) return@withContext GeminiNanoStatus.UNAVAILABLE
            val status = try {
                withTimeoutOrNull(timeoutMs) {
                    val model = Generation.getClient()
                    try {
                        model.checkStatus()
                    } finally {
                        runCatching { model.close() }
                    }
                }
            } catch (t: Throwable) {
                Log.e("LuzCertaAI", "checkGeminiNanoStatus failed: ${t.javaClass.simpleName}: ${t.message}", t)
                return@withContext GeminiNanoStatus.ERROR
            } ?: return@withContext GeminiNanoStatus.ERROR // timeout
            when (status) {
                FeatureStatus.AVAILABLE -> GeminiNanoStatus.AVAILABLE
                FeatureStatus.DOWNLOADABLE -> {
                    if (startDownload) startModelDownload()
                    GeminiNanoStatus.DOWNLOADABLE
                }
                FeatureStatus.DOWNLOADING -> GeminiNanoStatus.DOWNLOADING
                else -> GeminiNanoStatus.UNAVAILABLE
            }
        }

    suspend fun testGeminiNano(): Boolean =
        checkGeminiNanoStatus() == GeminiNanoStatus.AVAILABLE

    suspend fun chatWithSpecialist(
        question: String,
        current: InvoiceData,
        results: List<ComparisonResult>
    ): AdviceResult = withContext(Dispatchers.IO) {
        val topOffer = results.firstOrNull()
        val contextInfo = buildString {
            append("Fatura atual: ${current.supplier}, ${current.powerKva} kVA, TF=${current.fixedTermPerDay} €/dia, ")
            append("Vazio=${current.energyPriceVazio} €/kWh (${current.consumptionVazioKwh} kWh), ")
            append("Fora Vazio=${current.energyPriceForaVazio} €/kWh (${current.consumptionForaVazioKwh} kWh). ")
            if (topOffer != null) {
                append("Melhor oferta ERSE: ${topOffer.offer.supplier} (${topOffer.offer.proposalName}) a ${"%.2f".format(topOffer.monthlyCostEur)} €/mês.")
            }
        }
        val prompt = """
            És um especialista em faturas de eletricidade em Portugal (ERSE, TAR, CIEG, IVA 6%/23%, bi-horário).
            Se o utilizador perguntar um cenário "E se..." (ex: mudar potência ou % de vazio), faz uma estimativa prática com base nos dados.
            Contexto do utilizador: $contextInfo
            Pergunta: $question
            Responde de forma clara, direta e em Português de Portugal.
        """.trimIndent()

        try {
            val aiText = runPrompt(prompt)
            // Guardrail também no chat: só aceita texto da IA sem números nem
            // afirmações de poupança/conclusão; caso contrário, análise local.
            val tip = TariffAdvisor.validateAiTip(aiText, current, results)
            if (tip != null) {
                return@withContext AdviceResult(
                    TariffAdvisor.buildAdvice(current, results) + "\n\nResposta (IA local, sem valores): " + tip,
                    poweredByGeminiNano = true
                )
            }
            return@withContext AdviceResult("Análise local (valores calculados pela app):\n" + TariffAdvisor.buildAdvice(current, results), poweredByGeminiNano = false)
        } catch (t: Throwable) {
            Log.e("LuzCertaAI", "chatWithSpecialist failed", t)
            return@withContext AdviceResult(
                "Análise local (valores calculados pela app):\n" + TariffAdvisor.buildAdvice(current, results),
                poweredByGeminiNano = false,
                diagnostic = LlmDiagnostic.GENERATION_ERROR,
                diagnosticDetail = safeErrorDetail(t)
            )
        }
    }

    suspend fun generateNegotiationEmail(
        current: InvoiceData,
        target: ComparisonResult
    ): String = withContext(Dispatchers.IO) {
        if (target.differenceVsCurrentEur >= 0) {
            return@withContext "Não faz sentido negociar com base nesta oferta: ${target.offer.supplier} fica ${"%.2f".format(target.differenceVsCurrentEur)} €/mês mais cara do que a tua tarifa atual, segundo o ranking calculado. Mantém a tarifa atual ou escolhe uma oferta com diferença negativa."
        }
        val annualSavings = kotlin.math.abs(target.differenceVsCurrentEur * 12)
        val prompt = """
            Escreve um email curto e educado (em Português de Portugal) para o comercializador atual (${current.supplier})
            a pedir revisão de preços, referindo que no simulador da ERSE a oferta ${target.offer.supplier} (${target.offer.proposalName})
            fica ${"%.2f".format(target.monthlyCostEur)} €/mês (poupança de ${"%.0f".format(annualSavings)} €/ano).
        """.trimIndent()
        try {
            val aiText = runPrompt(prompt)
            val nums = Regex("""\d+(?:[.,]\d+)?""").findAll(aiText.orEmpty())
                .mapNotNull { it.value.replace(',', '.').toDoubleOrNull() }.toList()
            val allowed = listOf(target.monthlyCostEur, annualSavings, current.powerKva)
            if (!aiText.isNullOrBlank() && nums.all { n -> allowed.any { kotlin.math.abs(it - n) < 1.0 } }) return@withContext aiText
        } catch (_: Throwable) {}
        "Exmos. Srs. (${current.supplier}),\n\nApós consulta no Simulador de Preços da ERSE, verifiquei que a oferta ${target.offer.supplier} (${target.offer.proposalName}) representa uma poupança estimada de ${"%.0f".format(annualSavings)} €/ano para o meu perfil (${current.powerKva} kVA).\nGostaria de saber se dispõem de alguma campanha de retenção equivalente antes de avançar com a mudança.\n\nCom os melhores cumprimentos."
    }
}
