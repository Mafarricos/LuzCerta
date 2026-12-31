package pt.mafarricos.luzcerta.ai

/** Estado do Gemini Nano obtido só com checkStatus (sem download nem geração). */
enum class GeminiNanoStatus {
    AVAILABLE,
    DOWNLOADABLE,
    DOWNLOADING,
    UNAVAILABLE,
    ERROR;

    val label: String
        get() = when (this) {
            AVAILABLE -> "Disponível ✅"
            DOWNLOADABLE -> "Descarregável — modelo ainda não descarregado ⚠️"
            DOWNLOADING -> "A descarregar o modelo… ⚠️"
            UNAVAILABLE -> "Indisponível neste aparelho ❌"
            ERROR -> "Erro/timeout ao verificar ⚠️"
        }

    /** Texto de fallback mostrado sempre que o Nano não está pronto a usar. */
    val fallbackNote: String?
        get() = if (this == AVAILABLE) null
        else "Entretanto a app usa OCR + leitura local/manual (fallback), sem bloquear."
}

/** Resultado da extração: estado do modelo separado do sucesso do pedido. */
data class InvoiceExtractionOutcome(
    val data: pt.mafarricos.luzcerta.domain.model.InvoiceData?,
    val modelStatus: GeminiNanoStatus,
    val diagnostic: LlmDiagnostic,
    val detail: String? = null
) {
    val userMessage: String get() = when {
        data != null -> "Sugestões Gemini Nano parciais/validadas por campo (${detail ?: "campos úteis aceites"}); leitura local manda nos restantes. Confirma antes de aplicar."
        modelStatus == GeminiNanoStatus.AVAILABLE ->
            "Gemini Nano disponível, mas o pedido de extração falhou (${diagnostic.withDetail(detail)}). Sugestões por leitura local. Confirma/edita manualmente."
        modelStatus == GeminiNanoStatus.DOWNLOADABLE ->
            "Gemini Nano ainda a descarregar para esta app; sugestões por leitura local. Confirma/edita manualmente."
        modelStatus == GeminiNanoStatus.DOWNLOADING ->
            "Gemini Nano a descarregar; sugestões por leitura local. Confirma/edita manualmente."
        modelStatus == GeminiNanoStatus.ERROR ->
            "Não foi possível confirmar o estado do Gemini Nano (${diagnostic.withDetail(detail)}); sugestões por leitura local. Confirma/edita manualmente."
        else -> "Gemini Nano indisponível neste aparelho; sugestões por leitura local. Confirma/edita manualmente."
    }
}

object GeminiNanoStatusMapper {
    fun fromDiagnostic(d: LlmDiagnostic): GeminiNanoStatus = when (d) {
        LlmDiagnostic.VALIDATED, LlmDiagnostic.GENERATION_ERROR,
        LlmDiagnostic.GENERATION_TIMEOUT, LlmDiagnostic.EMPTY_RESPONSE,
        LlmDiagnostic.INVALID_JSON, LlmDiagnostic.VALIDATION_REJECTED -> GeminiNanoStatus.AVAILABLE
        LlmDiagnostic.MODEL_DOWNLOADABLE -> GeminiNanoStatus.DOWNLOADABLE
        LlmDiagnostic.MODEL_DOWNLOADING -> GeminiNanoStatus.DOWNLOADING
        LlmDiagnostic.STATUS_TIMEOUT, LlmDiagnostic.STATUS_ERROR -> GeminiNanoStatus.ERROR
        else -> GeminiNanoStatus.UNAVAILABLE
    }
}
