package pt.mafarricos.luzcerta

import org.junit.Assert.*
import org.junit.Test
import pt.mafarricos.luzcerta.ai.InvoiceRegexParser
import pt.mafarricos.luzcerta.ai.NanoInvoiceParser
import pt.mafarricos.luzcerta.domain.model.CountingCycle
import pt.mafarricos.luzcerta.domain.model.InvoiceData

class NanoInvoiceParserTest {
    @Test fun markdownStringsPtEParcialUtil() {
        val r = NanoInvoiceParser.parse("""
            Claro! ```json
            {"supplier":"Goldenergy","powerKva":"6,9 kVA","fixedTermPerDay":"0,3300 €/dia",
             "priceVazio":"0,1020 €/kWh","priceForaVazio":54.22,
             "consumptionVazioKwh":"210 kWh","consumptionForaVazioKwh":63,
             "billingDays":"31 dias","declaredTotalEur":"54,22 €"}
            ```
        """.trimIndent())
        assertNotNull(r.data)
        assertEquals(0.3300, r.data!!.fixedTermPerDay, 0.00001)
        assertEquals(0.0, r.data.energyPriceForaVazio, 0.0)
        assertTrue(r.rejectedCategories.any { it.contains("preço fora") })
        assertTrue(r.detail.contains("aceites"))
    }

    @Test fun chavesPtSemJsonPerfeito() {
        val r = NanoInvoiceParser.parse("comercializador: Galp; potencia: 3,45; precoVazio: 0,1012; consumoVazio: 120")
        assertEquals("Galp", r.data!!.supplier)
        assertEquals(3.45, r.data.powerKva, 0.001)
    }

    @Test fun tudoAbsurdoRejeitaComCategoria() {
        val r = NanoInvoiceParser.parse("""{"powerKva":999,"priceVazio":54.22,"fixedTermPerDay":99}""")
        assertNull(r.data)
        assertTrue(r.detail.contains("fora do intervalo"))
    }

    @Test fun jsonNumericoSemAspasFormatoDoPrompt() {
        // Regressão 0.4.0: a vírgula separadora era consumida pelo número
        // ("0.3300," -> 3614 rejeitado; "54.22," -> 5401 e "3.75," -> 383
        // aceites). É exatamente o formato que o prompt pede ao Nano.
        val r = NanoInvoiceParser.parse(
            """{"supplier":"Goldenergy","powerKva":6.9,"fixedTermPerDay":0.3300,"priceVazio":0.1020,"priceForaVazio":0.1980,"consumptionVazioKwh":210,"consumptionForaVazioKwh":63,"billingDays":31,"declaredTotalEur":54.22,"taxesAndFeesEur":3.75,"vatTotalEur":6.35}""")
        val d = r.data!!
        assertEquals(6.9, d.powerKva, 0.001)
        assertEquals(0.3300, d.fixedTermPerDay, 0.00001)
        assertEquals(0.1020, d.energyPriceVazio, 0.00001)
        assertEquals(0.1980, d.energyPriceForaVazio, 0.00001)
        assertEquals(210.0, d.consumptionVazioKwh, 0.001)
        assertEquals(63.0, d.consumptionForaVazioKwh, 0.001)
        assertEquals(31, d.billingDays)
        assertEquals(54.22, d.declaredTotalEur!!, 0.001)
        assertEquals(3.75, d.taxesAndFeesEur!!, 0.001)
        assertEquals(6.35, d.vatTotalEur!!, 0.001)
        assertTrue(r.rejectedCategories.isEmpty())
    }

    @Test fun aliasForaNaoContaminaVazio() {
        val r = NanoInvoiceParser.parse("""{"foraVazioEurKwh":0.1980}""")
        assertEquals(0.0, r.data!!.energyPriceVazio, 0.0)
        assertEquals(0.1980, r.data.energyPriceForaVazio, 0.00001)
    }

    @Test fun plausivelMasImpossivelEmConjuntoRejeita() {
        // Preços trocados, taxas acima do total e 365 dias: cada valor está
        // "na gama", mas em conjunto são impossíveis para uma fatura mensal.
        val r = NanoInvoiceParser.parse(
            """{"priceVazio":0.1980,"priceForaVazio":0.1020,"billingDays":365,"declaredTotalEur":54.22,"taxesAndFeesEur":383.0,"vatTotalEur":6.35,"consumptionVazioKwh":210}""")
        val d = r.data!!
        assertEquals(0.0, d.energyPriceVazio, 0.0)
        assertEquals(0.0, d.energyPriceForaVazio, 0.0)
        assertNull(d.billingDays)
        assertNull(d.taxesAndFeesEur)
        assertEquals(54.22, d.declaredTotalEur!!, 0.001)
        assertEquals(210.0, d.consumptionVazioKwh, 0.001)
    }

    @Test fun mergeDescartaNanoQueInvertePrecosEPotenciaInventada() {
        // Determinístico só tem vazio; Nano preenche fora com valor trocado.
        val regex = InvoiceData("Goldenergy", 0.0, CountingCycle.BI_HORARIO, 0.3300,
            0.1020, 0.0, 210.0, 63.0, 31, 54.22, null, null)
        val nano = NanoInvoiceParser.parse(
            """{"powerKva":3.45,"priceForaVazio":0.1020,"taxesAndFeesEur":99.0}""").data
        val merged = InvoiceRegexParser.mergeDeterministic(regex, nano)
        assertEquals(3.45, merged.powerKva, 0.001) // lacuna preenchida
        assertEquals(0.0, merged.energyPriceForaVazio, 0.0) // inversão descartada
        assertNull(merged.taxesAndFeesEur) // taxas >= total descartadas
        // Sem kVA no OCR, o parser determinístico deixa lacuna (não inventa 6,9).
        assertEquals(0.0, InvoiceRegexParser.parse("Goldenergy Vazio 100 kWh 0,1000").powerKva, 0.0)
    }

    @Test fun deterministicoNaoESobrescrito() {
        val regex = InvoiceData("Goldenergy", 6.9, CountingCycle.BI_HORARIO, 0.3300,
            0.1020, 0.1980, 210.0, 63.0, 31, 54.22, 3.75, 6.35)
        val nano = NanoInvoiceParser.parse(
            """{"supplier":"Outra","fixedTermPerDay":0.3120,"priceForaVazio":0.1020,"taxesAndFeesEur":9.99}""").data
        val merged = InvoiceRegexParser.mergeDeterministic(regex, nano)
        assertEquals(0.3300, merged.fixedTermPerDay, 0.0)
        assertEquals(0.1980, merged.energyPriceForaVazio, 0.0)
        assertEquals(3.75, merged.taxesAndFeesEur!!, 0.0)
    }
}
