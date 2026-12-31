package pt.mafarricos.luzcerta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.mafarricos.luzcerta.ai.InvoiceRegexParser
import pt.mafarricos.luzcerta.domain.calculator.TariffCalculator
import pt.mafarricos.luzcerta.domain.model.*
class LuzCertaTest {
    @Test fun ivaReduzidoPrimeiros200kwh() {
        val cost = TariffCalculator.calculateMonthlyCost(0.0,0.20,0.20,0.0,350.0,30,6.9,true)
        val expected = 200*0.20*1.06 + 150*0.20*1.23 + 2.85*1.06 + 0.07*1.23 + 350*0.001*1.23 + 350*0.0020666*1.06
        assertEquals(expected, cost, 0.001)
    }
    @Test fun servicoAnualEntraNoRanking() {
        val current = InvoiceData("Atual",6.9,CountingCycle.BI_HORARIO,0.30,0.10,0.20,100.0,100.0)
        fun offer(code:String,service:Double)=ErseOffer(code,"X",code,"","","ELE",6.9,CountingCycle.BI_HORARIO,0.30,0.10,0.20,service)
        val r = TariffCalculator.compareOffers(current,listOf(offer("com",120.0),offer("sem",0.0)))
        assertEquals("sem",r.first().offer.code)
        assertEquals(10.0,r.last().monthlyCostEur-r.first().monthlyCostEur,0.001)
    }
    @Test fun rankingNormalizaFatura31DiasPara30() {
        // Regressão 0.3.8: fatura de 31 dias (210+63 kWh) entrava no
        // ranking "30 dias" com 31 dias de energia e 30 de termo fixo.
        val inv = InvoiceData("Goldenergy",6.9,CountingCycle.BI_HORARIO,0.3300,0.1020,0.1980,
            210.0,63.0,billingDays=31,declaredTotalEur=54.22)
        val n = TariffCalculator.normalizedForRanking(inv, consumptionAlreadyMonthly=false)
        assertEquals(210.0*30/31, n.consumptionVazioKwh, 0.001)
        assertEquals(63.0*30/31, n.consumptionForaVazioKwh, 0.001)
        // Equivalente mensal E-REDES nunca é escalado outra vez.
        val mensal = TariffCalculator.normalizedForRanking(inv, consumptionAlreadyMonthly=true)
        assertEquals(210.0, mensal.consumptionVazioKwh, 0.001)
        // Sem dias / já 30 dias: inalterado.
        assertEquals(210.0, TariffCalculator.normalizedForRanking(
            inv.copy(billingDays=null), false).consumptionVazioKwh, 0.001)
        assertEquals(210.0, TariffCalculator.normalizedForRanking(
            inv.copy(billingDays=30), false).consumptionVazioKwh, 0.001)
        // Custo atual mensal normalizado < custo com kWh de 31 dias.
        val raw = TariffCalculator.calculateMonthlyCost(0.3300,0.1020,0.1980,210.0,63.0,30,6.9,true)
        val norm = TariffCalculator.calculateMonthlyCost(0.3300,0.1020,0.1980,
            n.consumptionVazioKwh,n.consumptionForaVazioKwh,30,6.9,true)
        assertEquals(53.69, raw, 0.01)
        assertEquals(52.31, norm, 0.01)
    }
    @Test fun parserSomaCheiaEPonta() {
        val inv = InvoiceRegexParser.parse("Galp Potência contratada 6,9 kVA\nVazio 100 kWh 0,1000 €/kWh\nCheia 80 kWh 0,2000 €/kWh\nPonta 20 kWh 0,2000 €/kWh")
        assertEquals(100.0,inv.consumptionVazioKwh,0.001)
        assertEquals(100.0,inv.consumptionForaVazioKwh,0.001)
        assertTrue(inv.powerKva==6.9)
    }
}
// Testes E-REDES com fixtures sintéticas em ficheiro separado.
