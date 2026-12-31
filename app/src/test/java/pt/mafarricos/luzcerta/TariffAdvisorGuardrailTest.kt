package pt.mafarricos.luzcerta

import org.junit.Assert.*
import org.junit.Test
import pt.mafarricos.luzcerta.ai.TariffAdvisor
import pt.mafarricos.luzcerta.domain.model.*

class TariffAdvisorGuardrailTest {
    private fun offer(supplier: String) = ErseOffer(
        supplier, supplier, "Digital", "", "", "ELE", 6.9,
        CountingCycle.BI_HORARIO, 0.6, 0.1, 0.2
    )
    // Fixture sintética: atual 60,00; EDPC 64,25 (+4,25); FV 120,0 kWh.
    private val current = InvoiceData("Goldenergy", 6.9, CountingCycle.BI_HORARIO,
        0.3300, 0.1020, 0.1980, 60.0, 120.0)
    private val results = listOf(
        ComparisonResult(offer("EDPC"), 64.25, 4.25),
        ComparisonResult(offer("LUZIGAS"), 69.50, 9.50)
    )

    @Test fun conclusaoNaoContradizRanking() {
        val f = TariffAdvisor.facts(current, results)!!
        assertEquals(TariffAdvisor.Conclusion.CURRENT_CHEAPER, f.conclusion)
        assertEquals(60.00, f.currentMonthlyEur, 0.001)
        val text = TariffAdvisor.buildAdvice(current, results,
            "equivalente mensal E-REDES (teste)")
        assertTrue(text.contains("não compensa mudar"))
        assertTrue(text.contains("64,25"))
        assertTrue(text.contains("60,00"))
        assertTrue(text.contains("+4,25"))
        assertTrue(text.contains("120,0 kWh fora de vazio"))
        assertTrue(text.contains("Fonte do consumo: equivalente mensal E-REDES"))
        assertFalse(text.contains("poupa 10"))
    }

    @Test fun dicaIaComNumerosOuPoupancaRejeitada() {
        assertNull(TariffAdvisor.validateAiTip(
            "A mudança para a EDPC poupa cerca de 10,00 € por mês.", current, results))
        assertNull(TariffAdvisor.validateAiTip(
            "Recomendo otimizar o consumo fora de vazio, pois são 120.0 kWh.", current, results))
        assertNull(TariffAdvisor.validateAiTip(
            "É a opção mais vantajosa para ti.", current, results))
        assertNull(TariffAdvisor.validateAiTip(
            "A EDPC tem boas condições para a tua casa.", current, results))
        val (text, usedAi) = TariffAdvisor.withAiTip(current, results, null,
            "A mudança poupa 120 € por ano.")
        assertFalse(usedAi)
        assertFalse(text.contains("120"))
    }

    @Test fun dicaQualitativaValidaAceiteSemAlterarNumeros() {
        val tip = "Desloca a máquina de lavar e o termoacumulador para o horário de vazio sempre que der."
        val (text, usedAi) = TariffAdvisor.withAiTip(current, results, null, tip)
        assertTrue(usedAi)
        assertTrue(text.contains(tip))
        assertTrue(text.contains("não compensa mudar"))
    }

    @Test fun poupancaRealQuandoDiferencaNegativa() {
        val cheaper = listOf(ComparisonResult(offer("EDPC"), 50.00, -10.00))
        val text = TariffAdvisor.buildAdvice(current, cheaper)
        assertTrue(text.contains("poupa 10,00 €/mês"))
        assertTrue(text.contains("~120 €/ano"))
    }
}
