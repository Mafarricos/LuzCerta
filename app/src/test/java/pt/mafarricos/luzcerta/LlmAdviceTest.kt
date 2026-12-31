package pt.mafarricos.luzcerta

import org.junit.Assert.*
import org.junit.Test
import pt.mafarricos.luzcerta.ai.LlmDiagnostic
import pt.mafarricos.luzcerta.ai.LlmDiagnosticMapper
import pt.mafarricos.luzcerta.ai.TariffAdvisor
import pt.mafarricos.luzcerta.domain.model.*

class LlmAdviceTest {
    private fun offer(supplier: String) = ErseOffer(
        supplier, supplier, "Digital", "", "", "ELE", 6.9,
        CountingCycle.BI_HORARIO, 0.6, 0.1, 0.2
    )
    private val current = InvoiceData("Goldenergy", 6.9, CountingCycle.BI_HORARIO,
        0.3300, 0.1020, 0.1980, 60.0, 120.0)
    // Prejuízo: atual 60,00; EDPC 64,25 (+4,25).
    private val dearer = listOf(
        ComparisonResult(offer("EDPC"), 64.25, 4.25),
        ComparisonResult(offer("LUZIGAS"), 69.50, 9.50)
    )
    // Poupança: EDPC 50,00 (-10,00).
    private val cheaper = listOf(ComparisonResult(offer("EDPC"), 50.00, -10.00))
    // Empate: EDPC 60,20 (+0,20).
    private val aligned = listOf(ComparisonResult(offer("EDPC"), 60.20, 0.20))

    @Test fun promptCurtoComFactosInequivocos() {
        val prompt = TariffAdvisor.buildLlmPrompt(current, dearer, "equivalente mensal E-REDES")!!
        assertTrue(prompt.contains("Diferença oferta-atual: +4,25 €/mês"))
        assertTrue(prompt.contains("nunca poupança"))
        assertTrue(prompt.contains("Não compensa mudar"))
        assertTrue(prompt.contains("\"conclusion_code\":\"CURRENT_CHEAPER\""))
        assertTrue("prompt deve ser curto para Nano", prompt.length < 1800)
        val simple = TariffAdvisor.buildSimpleLlmPrompt(current, dearer)!!
        assertTrue(simple.length < prompt.length)
    }

    @Test fun llmDizNaoCompensaEValidado() {
        val raw = """{"conclusion_code":"CURRENT_CHEAPER","headline":"Não compensa mudar: mantém a tarifa atual da Goldenergy.","explanation":"A melhor oferta, EDPC, custa 64,25 €/mês contra 60,00 €/mês da atual, ou seja mais 4,25 €/mês (cerca de 51 €/ano). Como 120,0 kWh estão fora de vazio, o perfil pesa mais nesse período.","tip":"Desloca cargas flexíveis para o horário de vazio quando der."}"""
        val v = TariffAdvisor.validateLlmAdvice(raw, current, dearer, "equivalente mensal E-REDES")
        assertNotNull(v.reason, v.advice)
        val (text, usedAi) = TariffAdvisor.withLlmAdvice(current, dearer, "equivalente mensal E-REDES", raw)
        assertTrue(usedAi)
        assertTrue(text.contains("Não compensa mudar"))
        assertTrue(text.contains("Fonte do consumo: equivalente mensal E-REDES"))
    }

    @Test fun analiseErradaOriginalRejeitadaEFallback() {
        // Análise errada sintética: dizia poupar 10 € com diferença +4,25.
        val raw = """{"conclusion_code":"CURRENT_CHEAPER","headline":"A mudança para a EDPC é a opção mais vantajosa.","explanation":"Poupa cerca de 10,00 € por mês, aproximadamente 120 € por ano, face à tarifa atual.","tip":"Otimiza o consumo fora de vazio."}"""
        val v = TariffAdvisor.validateLlmAdvice(raw, current, dearer)
        assertNull(v.advice)
        assertNotNull(v.reason)
        val (text, usedAi) = TariffAdvisor.withLlmAdvice(current, dearer, null, raw)
        assertFalse(usedAi)
        assertTrue(text.contains("não compensa mudar"))
        assertFalse(text.contains("120"))
    }

    @Test fun codigoTrocadoENumerosInventadosRejeitados() {
        val wrongCode = """{"conclusion_code":"SAVE_BY_SWITCHING","headline":"Compensa mudar para a EDPC.","explanation":"A oferta custa 64,25 €/mês contra 60,00 €/mês da atual, com diferença de 4,25 €/mês.","tip":"Desloca cargas para o vazio."}"""
        assertNull(TariffAdvisor.validateLlmAdvice(wrongCode, current, dearer).advice)
        // Troca €/mês por €/ano.
        val swappedUnit = """{"conclusion_code":"CURRENT_CHEAPER","headline":"Não compensa mudar da Goldenergy.","explanation":"A EDPC custa mais 4,25 €/ano do que a tarifa atual de 60,00 €/mês, por isso mantém a atual.","tip":"Desloca cargas para o vazio."}"""
        assertNull(TariffAdvisor.validateLlmAdvice(swappedUnit, current, dearer).advice)
        // Sem JSON -> fallback (ex.: LLM indisponível devolve null).
        val (text, usedAi) = TariffAdvisor.withLlmAdvice(current, dearer, null, null)
        assertFalse(usedAi)
        assertTrue(text.contains("não compensa mudar"))
    }

    @Test fun poupancaRealValidada() {
        val raw = """{"conclusion_code":"SAVE_BY_SWITCHING","headline":"Compensa mudar para a EDPC: poupa 10,00 €/mês.","explanation":"A EDPC fica a 50,00 €/mês contra 60,00 €/mês da Goldenergy, cerca de 120 €/ano de poupança no período de 30 dias comparado.","tip":"Mantém os consumos flexíveis no vazio para preservar a vantagem."}"""
        val v = TariffAdvisor.validateLlmAdvice(raw, current, cheaper)
        assertNotNull(v.reason, v.advice)
        // E dizer o contrário é rejeitado.
        val wrong = raw.replace("SAVE_BY_SWITCHING", "CURRENT_CHEAPER")
            .replace("Compensa mudar para a EDPC: poupa 10,00 €/mês.", "Não compensa mudar da Goldenergy.")
        assertNull(TariffAdvisor.validateLlmAdvice(wrong, current, cheaper).advice)
    }

    @Test fun empateValidado() {
        val raw = """{"conclusion_code":"ALIGNED","headline":"Goldenergy e EDPC estão alinhadas.","explanation":"A diferença é de apenas 0,20 €/mês (60,00 €/mês contra 60,20 €/mês), inferior a 0,50 €/mês, por isso as opções são equivalentes.","tip":"Decide pelas condições do contrato e desloca cargas para o vazio."}"""
        val v = TariffAdvisor.validateLlmAdvice(raw, current, aligned)
        assertNotNull(v.reason, v.advice)
        val wrong = """{"conclusion_code":"ALIGNED","headline":"Compensa mudar para a EDPC, é mais vantajosa.","explanation":"A EDPC poupa muito face aos 60,00 €/mês atuais, com diferença de 0,20 €/mês.","tip":"Muda já."}"""
        assertNull(TariffAdvisor.validateLlmAdvice(wrong, current, aligned).advice)
    }

    @Test fun jsonParcialETextoSimplesSaoReparadosSemPerderValidacao() {
        val partial = """{"conclusion_code":"CURRENT_CHEAPER","headline":"Não compensa mudar da Goldenergy","explanation":"A EDPC custa 64,25 €/mês contra 60,00 €/mês da atual, mais 4,25 €/mês.","tip":"Desloca cargas para o vazio."""
        assertNotNull(TariffAdvisor.validateLlmAdvice(partial, current, dearer).advice)
        val plain = "Não compensa mudar da Goldenergy. A EDPC custa 64,25 €/mês contra 60,00 €/mês da tarifa atual, mais 4,25 €/mês."
        assertNotNull(TariffAdvisor.validateLlmAdvice(plain, current, dearer).advice)
        val contradictoryPlain = "Compensa mudar para a EDPC e poupa 10,00 €/mês. A tarifa atual custa 60,00 €/mês."
        assertNull(TariffAdvisor.validateLlmAdvice(contradictoryPlain, current, dearer).advice)
    }

    @Test fun diagnosticoSeguroSemDadosFatura() {
        val category = LlmDiagnosticMapper.validationCategory(
            "número 999.99 não existe nos factos ou tem unidade trocada")
        assertEquals("número ou unidade não coincidia com os factos calculados", category)
        assertFalse(category.contains("999"))
        assertTrue(LlmDiagnosticMapper.isInvalidJson("saída não é JSON estruturado"))
        assertTrue(LlmDiagnostic.MODEL_DOWNLOADABLE.userMessage.contains("download iniciado"))
        assertTrue(LlmDiagnostic.VALIDATION_REJECTED.userMessage.contains("validação"))
    }
}
