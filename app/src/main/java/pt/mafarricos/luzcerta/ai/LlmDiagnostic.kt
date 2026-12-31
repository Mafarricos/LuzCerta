package pt.mafarricos.luzcerta.ai

/** Motivo seguro do resultado LLM: códigos/categorias, nunca dados da fatura nem texto do modelo. */
enum class LlmDiagnostic(val code: String, val userMessage: String) {
    VALIDATED("validated", "LLM respondeu e passou na validação."),
    NO_OFFERS("no_offers", "Sem ofertas ERSE para o LLM analisar."),
    AICORE_UNAVAILABLE("aicore_unavailable", "Gemini Nano/AICore indisponível neste aparelho ou para esta app."),
    MODEL_DOWNLOADABLE("model_downloadable", "Modelo Gemini Nano ainda não descarregado para esta app; download iniciado em segundo plano. Tenta novamente dentro de alguns minutos."),
    MODEL_DOWNLOADING("model_downloading", "Modelo Gemini Nano a descarregar. Tenta novamente quando terminar."),
    STATUS_TIMEOUT("status_timeout", "Timeout ao verificar o estado do Gemini Nano."),
    STATUS_ERROR("status_error", "Erro ao verificar o estado do Gemini Nano."),
    GENERATION_TIMEOUT("generation_timeout", "Timeout durante a geração do LLM."),
    GENERATION_ERROR("generation_error", "Erro durante a geração do LLM."),
    EMPTY_RESPONSE("empty_response", "LLM devolveu resposta vazia."),
    INVALID_JSON("invalid_json", "LLM devolveu JSON inválido ou incompleto, mesmo após correção."),
    VALIDATION_REJECTED("validation_rejected", "Resposta do LLM rejeitada pela validação, mesmo após correção."),
    GEMMA_UNAVAILABLE("gemma_unavailable", "Motor Gemma local selecionado, mas modelo indisponível."),
    GEMMA_ERROR("gemma_error", "Erro no motor Gemma local.");

    fun withDetail(detail: String?): String =
        if (detail.isNullOrBlank()) userMessage else "$userMessage Detalhe seguro: $detail"
}

object LlmDiagnosticMapper {
    /** Converte motivos internos (podem conter valores) em categorias sem dados pessoais/fatura. */
    fun validationCategory(reason: String?): String {
        val r = reason.orEmpty().lowercase()
        return when {
            r.contains("json") || r.contains("conclusion_code") || r.contains("headline") ||
                r.contains("explanation") || r.contains("tip") || r.contains("markdown") ->
                "formato/campos da resposta"
            r.contains("número") || r.contains("numero") || r.contains("unidade") ->
                "número ou unidade não coincidia com os factos calculados"
            r.contains("poupança") || r.contains("poupanca") || r.contains("vantagem") ||
                r.contains("mais barata") || r.contains("não mudar") || r.contains("nao mudar") ->
                "conclusão contradizia o sinal da diferença calculada"
            r.contains("comercializador") || r.contains("refere a tarifa") ->
                "referência a comercializador fora da comparação"
            r.contains("afirma") || r.contains("alinhadas") ->
                "conclusão não afirmava o resultado calculado"
            else -> "discrepância com os factos calculados"
        }
    }

    fun isInvalidJson(reason: String?): Boolean {
        val r = reason.orEmpty().lowercase()
        return r.contains("json") || r.contains("falta conclusion_code") ||
            r.contains("falta headline") || r.contains("falta explanation")
    }
}
