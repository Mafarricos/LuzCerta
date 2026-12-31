package pt.mafarricos.luzcerta

import org.junit.Assert.*
import org.junit.Test
import pt.mafarricos.luzcerta.ai.GeminiNanoStatus
import pt.mafarricos.luzcerta.ai.GeminiNanoStatusMapper
import pt.mafarricos.luzcerta.ai.InvoiceExtractionOutcome
import pt.mafarricos.luzcerta.ai.LlmDiagnostic

class GeminiNanoStatusTest {
    @Test fun estadosDistintosComFallback() {
        assertTrue(GeminiNanoStatus.AVAILABLE.label.contains("Disponível"))
        assertNull(GeminiNanoStatus.AVAILABLE.fallbackNote)
        assertTrue(GeminiNanoStatus.DOWNLOADABLE.label.contains("Descarregável"))
        assertTrue(GeminiNanoStatus.DOWNLOADING.label.contains("descarregar"))
        assertTrue(GeminiNanoStatus.UNAVAILABLE.label.contains("Indisponível"))
        assertTrue(GeminiNanoStatus.ERROR.label.contains("Erro"))
        // Sem Nano pronto, a UI tem sempre de mostrar o fallback.
        GeminiNanoStatus.entries.filter { it != GeminiNanoStatus.AVAILABLE }
            .forEach { assertNotNull(it.fallbackNote) }
    }

    @Test fun pedidoFalhadoNaoEModeloIndisponivel() {
        val outcome = InvoiceExtractionOutcome(
            null, GeminiNanoStatusMapper.fromDiagnostic(LlmDiagnostic.GENERATION_ERROR),
            LlmDiagnostic.GENERATION_ERROR)
        assertEquals(GeminiNanoStatus.AVAILABLE, outcome.modelStatus)
        assertTrue(outcome.userMessage.contains("disponível, mas o pedido"))
        assertFalse(outcome.userMessage.contains("indisponível neste aparelho"))
    }
}
