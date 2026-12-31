package pt.mafarricos.luzcerta

import org.junit.Assert.*
import org.junit.Test
import pt.mafarricos.luzcerta.ai.InvoiceRegexParser
import pt.mafarricos.luzcerta.domain.energy.EnergyInterval
import pt.mafarricos.luzcerta.domain.energy.InvoiceCrossChecker
import pt.mafarricos.luzcerta.domain.model.CountingCycle
import pt.mafarricos.luzcerta.domain.model.InvoiceData
import java.time.LocalDate
import java.time.LocalTime

class InvoiceCrossCheckTest {
    private fun invoice(cycle: String?) = InvoiceData(
        supplier = "Goldenergy", powerKva = 6.9, cycle = CountingCycle.BI_HORARIO,
        fixedTermPerDay = 0.3300, energyPriceVazio = 0.1020, energyPriceForaVazio = 0.1980,
        consumptionVazioKwh = 210.0, consumptionForaVazioKwh = 63.0,
        billingDays = 31, billingStart = LocalDate.of(2026, 3, 1),
        billingEnd = LocalDate.of(2026, 3, 31), cycleLabel = cycle
    )

    private fun intervals(realFraction: Double): List<EnergyInterval> {
        val start = LocalDate.of(2026, 3, 1)
        val out = mutableListOf<EnergyInterval>()
        var idx = 0
        for (d in 0 until 31) {
            for (q in 1..96) {
                val minutes = q * 15
                val date = if (minutes == 1440) start.plusDays(d + 1L) else start.plusDays(d.toLong())
                val time = if (minutes == 1440) LocalTime.MIDNIGHT else LocalTime.of(minutes / 60, minutes % 60)
                val real = idx < 31 * 96 * realFraction
                // 273 kWh em 31 dias = 0,3672 kW médios.
                out += EnergyInterval(date, time, 273.0 / (31 * 24), 0.0, real, real)
                idx++
            }
        }
        return out
    }

    @Test fun coberturaCompletaCoincide() {
        val c = InvoiceCrossChecker.check(invoice("Bi-Horário (Ciclo Semanal sem Feriados)"), intervals(1.0))
        assertTrue(c.available)
        assertEquals(100.0, c.coveragePercent, 0.01)
        assertEquals(273.0, c.eredKwh, 0.01)
        assertEquals(0.0, c.differenceKwh, 0.01)
        assertTrue(c.verdict.contains("Coincide"))
        assertNull(c.eredVazioKwh) // ciclo semanal: só total
        assertTrue(c.periodSplitNote!!.contains("semanal"))
    }

    @Test fun coberturaIncompletaInconclusivoSemAfirmarErro() {
        val c = InvoiceCrossChecker.check(invoice("Bi-Horário (Ciclo Diário)"), intervals(0.8))
        assertTrue(c.coveragePercent < 99.0)
        assertTrue(c.estimatedIntervals > 0)
        assertTrue(c.verdict.contains("Inconclusivo"))
        assertTrue(c.verdict.contains("não dá para afirmar erro"))
        assertNotNull(c.eredVazioKwh) // ciclo diário conhecido
    }

    @Test fun parserExtraiDatasECiclo() {
        val inv = InvoiceRegexParser.parse(
            "Goldenergy Período de Faturação 01/03/2026 a 31/03/2026 " +
                "Potência: 6,90 kVA/Bi-Horário (Ciclo Semanal sem Feriados)"
        )
        assertEquals(LocalDate.of(2026, 3, 1), inv.billingStart)
        assertEquals(LocalDate.of(2026, 3, 31), inv.billingEnd)
        assertTrue(inv.cycleLabel!!.contains("Semanal"))
    }
}
