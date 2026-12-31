package pt.mafarricos.luzcerta.ai

import pt.mafarricos.luzcerta.domain.model.InvoiceData

enum class InvoiceInputMode {
    INVOICE_DOCUMENT, // Fatura atual (PDF ou foto)
    TARIFF_TABLE,     // Foto de tabela de tarifário (ex: atualização de preços)
    MANUAL_ENTRY      // Introdução manual pelo utilizador
}

/**
 * Extrai dados estruturados localmente no Pixel:
 * 1. ML Kit Text Recognition (OCR) -> texto bruto da fatura ou tabela de tarifário
 * 2. Gemini Nano (AICore) -> JSON estruturado com os valores tarifários
 */
interface InvoiceExtractor {
    suspend fun extractFromText(
        ocrText: String,
        mode: InvoiceInputMode = InvoiceInputMode.INVOICE_DOCUMENT
    ): Result<InvoiceData>
}
