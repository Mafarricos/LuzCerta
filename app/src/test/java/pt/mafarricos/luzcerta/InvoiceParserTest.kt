package pt.mafarricos.luzcerta

import org.junit.Assert.*
import org.junit.Test
import pt.mafarricos.luzcerta.ai.InvoiceRegexParser
import pt.mafarricos.luzcerta.domain.calculator.InvoiceBreakdownCalculator
import pt.mafarricos.luzcerta.domain.model.CountingCycle
import pt.mafarricos.luzcerta.domain.model.InvoiceData

class InvoiceParserTest {
    // Fixture 100% sintética (valores inventados, aritmética coerente):
    // mesma estrutura de uma fatura com parcelas por taxa de IVA, sem
    // nome, morada, CPE, contador ou nº de fatura reais.
    private val fatura = """
        Goldenergy
        Período de Faturação 01/03/2026 a 31/03/2026
        Acesso às Redes Potência Contratada 6,90 kVA 01/03/2026 31/03/2026 31 Dia 0,3120 9,67 23
        Potência Contratada 6,90 kVA 01/03/2026 31/03/2026 31 Dia 0,0180 0,56 23
        Consumo Eletricidade Vazio medido 01/03/2026 31/03/2026 150 kWh 0,1020 15,30 6
        Consumo Eletricidade Ponta medido 01/03/2026 31/03/2026 20 kWh 0,1980 3,96 6
        Consumo Eletricidade Cheia medido 01/03/2026 31/03/2026 25 kWh 0,1980 4,95 6
        Consumo Eletricidade Vazio medido 01/03/2026 31/03/2026 60 kWh 0,1020 6,12 23
        Consumo Eletricidade Ponta medido 01/03/2026 31/03/2026 8 kWh 0,1980 1,58 23
        Consumo Eletricidade Cheia medido 01/03/2026 31/03/2026 10 kWh 0,1980 1,98 23
        Acessos de Energia Vazio (Desde 01/03/2026 a 31/03/2026) 3,32€ (0,0158 €/kWh * 210 kWh)
        Contribuição Audiovisual 01/03/2026 31/03/2026 1 Mês 2,85 2,85 6
        Taxa de Exploração DGEG 01/03/2026 31/03/2026 1 Mês 0,07 0,07 23
        Imposto Especial de Consumo Electricidade medido 273 kWh 0,001 0,27 23
        Encargo Tarifa Social (DL 104/2023, 17/11) medido 180 kWh 0,0020666 0,37 6
        Encargo Tarifa Social (DL 104/2023, 17/11) medido 93 kWh 0,0020666 0,19 23
        Taxas, impostos e outros encargos 3,75€ s/IVA
        Valor sem IVA 47,87€
        Valor Tributável Taxa de IVA Valor do IVA
        27,43€ 6% 1,65€
        20,44€ 23% 4,70€
        Valor Total a Pagar 54,22€
    """.trimIndent()

    @Test fun somaParcelasPorPeriodoIndependentementeDoIva() {
        val inv = InvoiceRegexParser.parse(fatura)
        assertEquals(210.0, inv.consumptionVazioKwh, 0.001) // 150 (6%) + 60 (23%)
        assertEquals(63.0, inv.consumptionForaVazioKwh, 0.001) // Ponta 28 + Cheia 35
        assertEquals(0.1020, inv.energyPriceVazio, 0.0001)
        assertEquals(0.1980, inv.energyPriceForaVazio, 0.0001)
        assertEquals(0.3300, inv.fixedTermPerDay, 0.0001)
        assertEquals(6.9, inv.powerKva, 0.001)
    }

    @Test fun extraiTotalDiasTaxasEIva() {
        val inv = InvoiceRegexParser.parse(fatura)
        assertEquals(54.22, inv.declaredTotalEur!!, 0.001)
        assertEquals(31, inv.billingDays)
        assertEquals(3.75, inv.taxesAndFeesEur!!, 0.001)
        assertEquals(6.35, inv.vatTotalEur!!, 0.001) // 1,65 + 4,70
        assertEquals(0.0, inv.serviceCostEur, 0.001)
    }

    @Test fun breakdownReconciliaComTotalDaFatura() {
        val inv = InvoiceRegexParser.parse(fatura)
        val b = InvoiceBreakdownCalculator.calculate(
            inv, days = inv.billingDays!!, declaredTotalEur = inv.declaredTotalEur,
            monthlyServiceCostEur = inv.serviceCostEur,
            actualTaxesAndFeesEur = inv.taxesAndFeesEur, actualVatEur = inv.vatTotalEur
        )
        assertEquals(54.22, b.calculatedTotalEur, 0.02)
        assertEquals(0.0, b.reconciliationDifferenceEur!!, 0.02)
        assertEquals(100.0, b.slices.sumOf { it.percent }, 0.01)
        assertTrue(b.slices.any { it.label == "Taxas e encargos (s/IVA)" && it.eur == 3.75 && !it.estimated })
        assertTrue("rótulos curtos para não esconder valores", b.slices.all { it.label.length <= 32 })
        assertTrue(b.slices.filterNot { it.label.startsWith("IVA") }.all { it.label.contains("s/IVA") })
        assertTrue(b.slices.any { it.label.contains("IVA") && kotlin.math.abs(it.eur - 6.35) < 0.001 && !it.estimated })
        assertTrue(b.warnings.any { it.contains("Reconcilia") })
        // Fixo vs variável com IVA repartido, sem dupla contagem.
        assertEquals(16.74, b.fixedEur, 0.15)
        assertEquals(37.49, b.variableEur, 0.15)
        assertEquals(30.9, b.fixedPercent, 0.5)
        assertEquals(69.1, b.variablePercent, 0.5)
        assertEquals(b.calculatedTotalEur, b.fixedEur + b.variableEur, 0.001)
        assertEquals(6.35, b.vatTotalEur, 0.001)
        assertTrue(b.vatSplitEstimated)
    }

    @Test fun nanoNaoSobrescreveCamposDeterministicos() {
        val regex = InvoiceRegexParser.parse(fatura)
        val nanoErrado = InvoiceData("Goldenergy", 6.9, CountingCycle.BI_HORARIO,
            0.3120, 0.1020, 0.1020, 210.0, 63.0, billingDays = 31,
            declaredTotalEur = 54.22, taxesAndFeesEur = 3.75, vatTotalEur = 6.35)
        val merged = InvoiceRegexParser.mergeDeterministic(regex, nanoErrado)
        assertEquals(0.3300, merged.fixedTermPerDay, 0.0001)
        assertEquals(0.1980, merged.energyPriceForaVazio, 0.0001)
        val b = InvoiceBreakdownCalculator.calculate(merged, days = 31,
            declaredTotalEur = 54.22, actualTaxesAndFeesEur = 3.75, actualVatEur = 6.35)
        assertEquals(54.22, b.calculatedTotalEur, 0.02)
        val wrong = InvoiceBreakdownCalculator.calculate(nanoErrado, days = 31,
            declaredTotalEur = 54.22, actualTaxesAndFeesEur = 3.75, actualVatEur = 6.35)
        assertTrue(wrong.warnings.any { it.contains("Não reconcilia") })
    }

    @Test fun termoFixoMaiorQueUmPrecosCincoDecimaisEMilharesKwh() {
        // Regressão 0.3.8: regex só aceitava 0,ddd(d) — termo fixo >=1 €/dia
        // (potências altas) e preços com 5 decimais davam tudo zero, e
        // consumo com milhares PT ("1.234 kWh") era lido como 1,234 kWh.
        val inv = InvoiceRegexParser.parse("""
            Goldenergy
            Potência Contratada 20,70 kVA 31 Dia 1,2957 40,17 23
            Consumo Eletricidade Vazio medido 1.234 kWh 0,10200 116,57 23
            Consumo Eletricidade Cheia medido 50 kWh 0,19800 9,23 23
            Valor Total a Pagar 166,00€
        """.trimIndent())
        assertEquals(20.7, inv.powerKva, 0.001)
        assertEquals(1.2957, inv.fixedTermPerDay, 0.0001)
        assertEquals(0.1020, inv.energyPriceVazio, 0.00001)
        assertEquals(0.1980, inv.energyPriceForaVazio, 0.00001)
        assertEquals(1234.0, inv.consumptionVazioKwh, 0.001)
        assertEquals(50.0, inv.consumptionForaVazioKwh, 0.001)
    }

    @Test fun layoutGalpGuiaSimplesComDescontoPotencia() {
        // Guia "Como ler a sua fatura da Galp" (fatura-amiga, 2018): páginas
        // 1-3 são imagem anotada -> texto tipo OCR. Valores da imagem:
        // simples 4,6 kVA, 226 kWh fora do vazio a 0,1608, potência
        // 0,2851/dia com desconto 1,20 (líquido 6,78/28 dias), taxas 3,43,
        // IVA 10,22, total 56,77. Leitura 23034 kWh não é consumo.
        val inv = InvoiceRegexParser.parse("""
            Como ler a sua fatura da galp
            Período de Faturação: 14 FEV 2018 a 14 MAR 2018
            O valor desta fatura é 56,77 € e pode pagar até 06 ABR 2018
            43,12 € 0,00 € 0,00 € 3,43 € 10,22 €
            Eletricidade Gás Natural Serviços Taxas e Impostos de Energia IVA
            Designação da oferta: Galp Eletricidade
            CONSUMO DE ELETRICIDADE
            14 FEV a 14 FEV
            Fora do Vazio 0 kWh 0,1608 €/kWh 0,00 € 0,00 € 0,00 € 23%
            15 FEV a 14 MAR Estimado a 14 MAR
            Fora do Vazio 226 kWh 0,1608 €/kWh 36,34 € 0,00 € 36,34 € 23%
            Potência 4,6kVA 28 dias 0,2851 €/dia 7,98 € 1,20 € 6,78 € 23%
            CONSUMO DE ELETRICIDADE 43,12 €
            COMO CALCULAMOS O SEU CONSUMO? Contador: 1XXXXXX
            Estimado 14 FEV 226 kWh Estimado 14 MAR 22808 kWh 23034 kWh
            Leitura Estimada a 14 MAR 2018 FORA VAZIO 23034 kWh
            TAXAS E IMPOSTOS SOBRE A ELETRICIDADE
            DETALHE DAS TAXAS E IMPOSTOS SOBRE A ELETRICIDADE
            CAV 1 2,85 € 2,85 € 2,85 € 6%
            ISPE 226 kWh 0,001 €/kWh 0,23 € 0,23 € 23%
            Taxa DGEG 1 0,35 € 0,35 € 0,35 € 23%
            TAXAS E IMPOSTOS SOBRE A ELETRICIDADE 3,43 €
            O SEU CONSUMO MÉDIO DE ELETRICIDADE É DE 252 kWh / MÊS
            Tarifa Contratada Eletricidade: 4,6kVA Simples Ciclo Horário: Sem Ciclo
            IVA DETALHE
            IVA (6%) 2,85€ 0,17€
            IVA (23%) 43,70€ 10,05€
            VALOR DO IVA 10,22 €
            VALOR TOTAL DESTA FATURA 46,55 € + 10,22 € = 56,77 €
        """.trimIndent())
        assertEquals("Galp", inv.supplier)
        assertEquals(4.6, inv.powerKva, 0.001)
        assertEquals(CountingCycle.SIMPLES, inv.cycle)
        assertEquals(226.0, inv.consumptionForaVazioKwh, 0.001)
        assertEquals(0.0, inv.consumptionVazioKwh, 0.001)
        assertEquals(0.1608, inv.energyPriceForaVazio, 0.0001)
        assertEquals(0.0, inv.energyPriceVazio, 0.0001)
        assertEquals(6.78 / 28, inv.fixedTermPerDay, 0.0001)
        assertEquals(28, inv.billingDays)
        assertEquals(56.77, inv.declaredTotalEur!!, 0.001)
        assertEquals(3.43, inv.taxesAndFeesEur!!, 0.001)
        assertEquals(10.22, inv.vatTotalEur!!, 0.001)
        assertEquals("2018-02-14", inv.billingStart.toString())
        assertEquals("2018-03-14", inv.billingEnd.toString())
        val b = InvoiceBreakdownCalculator.calculate(inv, days = inv.billingDays!!,
            declaredTotalEur = inv.declaredTotalEur,
            actualTaxesAndFeesEur = inv.taxesAndFeesEur, actualVatEur = inv.vatTotalEur)
        assertEquals(56.77, b.calculatedTotalEur, 0.02)
        assertTrue(b.warnings.any { it.contains("Reconcilia") })
        assertFalse(b.warnings.any { it.contains("Falta preço") })
    }
}
