package pt.mafarricos.luzcerta

import org.junit.Assert.*
import org.junit.Test
import pt.mafarricos.luzcerta.data.ered.EredesXlsxParser
import pt.mafarricos.luzcerta.domain.energy.*
import pt.mafarricos.luzcerta.domain.calculator.InvoiceBreakdownCalculator
import pt.mafarricos.luzcerta.domain.model.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EredesTest {
    @Test fun soReaisECobertura() {
        val d = LocalDate.of(2026, 1, 5)
        val intervals = listOf(
            EnergyInterval(d, LocalTime.of(0, 15), 4.0, 0.0, true, true),
            EnergyInterval(d, LocalTime.of(12, 0), 8.0, 2.0, false, false),
            EnergyInterval(d, LocalTime.of(12, 15), 0.0, 4.0, true, true)
        )
        val s = EredesAnalyzer.analyze(intervals, 6.9)
        assertEquals(2, s.realIntervals)
        assertEquals(66.666, s.coveragePercent, 0.01)
        assertEquals(1.0, s.consumptionKwh, 0.001)
        assertEquals(1.0, s.injectionKwh, 0.001)
        assertEquals(4.0, s.maxKw, 0.001)
        assertNull(s.recommendedPowerKva) // período curto: não baixar já
    }

    @Test fun parserXlsxSinteticoMensalEAnualMultiFolha() {
        fun sheet(date: String) = """<?xml version="1.0"?><worksheet><sheetData>
        <row r="1"><c r="A1" t="inlineStr"><is><t>Data</t></is></c><c r="B1" t="inlineStr"><is><t>Hora</t></is></c><c r="C1" t="inlineStr"><is><t>Consumo medido na IC, Ativa (kW)</t></is></c><c r="D1" t="inlineStr"><is><t>Estado</t></is></c><c r="E1" t="inlineStr"><is><t>Injeção na rede medida na IC, Ativa (kW)</t></is></c><c r="F1" t="inlineStr"><is><t>Estado</t></is></c></row>
        <row r="2"><c r="A2" t="inlineStr"><is><t>$date</t></is></c><c r="B2" t="inlineStr"><is><t>00:15</t></is></c><c r="C2" t="inlineStr"><is><t>2,0</t></is></c><c r="D2" t="inlineStr"><is><t>Real</t></is></c><c r="E2" t="inlineStr"><is><t>0</t></is></c><c r="F2" t="inlineStr"><is><t>Real</t></is></c></row>
        </sheetData></worksheet>"""
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                listOf("xl/worksheets/sheet1.xml" to sheet("2026/01/01"),
                       "xl/worksheets/sheet2.xml" to sheet("2026/02/01")).forEach { (name, xml) ->
                    zip.putNextEntry(ZipEntry(name)); zip.write(xml.toByteArray()); zip.closeEntry()
                }
            }
        }.toByteArray()
        val parsed = EredesXlsxParser.parse(ByteArrayInputStream(bytes))
        assertEquals(2, parsed.size)
        assertTrue(parsed.all { it.consumptionReal && it.consumptionKw == 2.0 })
    }

    @Test fun parserAnualComContadorEEstimadaSintetico() {
        // Formato do relatório anual: coluna Contador extra à esquerda,
        // estados "Estimada" (feminino) e muitas linhas. Dados inventados.
        val sb = StringBuilder("""<?xml version="1.0"?><worksheet><sheetData>""")
        fun cell(ref: String, v: String) =
            """<c r="$ref" t="inlineStr"><is><t>$v</t></is></c>"""
        val header = listOf("Contador", "Data", "Hora", "Consumo medido na IC, Ativa (kW)", "Estado",
            "Injeção na rede medida na IC, Ativa (kW)", "Estado",
            "Consumo registado, Ativa (kW)", "Estado", "Injeção registada, Ativa (kW)", "Estado")
        sb.append("<row r=\"1\">")
        header.forEachIndexed { i, h -> sb.append(cell("${'A' + i}1", h)) }
        sb.append("</row>")
        var row = 2
        // 70 dias x 96 intervalos reais a 1,0 kW + 57 picos a 6,0 e 1 a 6,212
        var peaks = 0
        for (day in 0 until 70) {
            val date = LocalDate.of(2026, 1, 1).plusDays(day.toLong())
            for (q in 1..96) {
                val time = LocalTime.of((q / 4) % 24, (q % 4) * 15)
                val kw = when {
                    day == 0 && q == 1 -> "6,212"
                    peaks < 57 && q == 2 -> { peaks++; "6,0" }
                    else -> "1,0"
                }
                val vals = listOf("0000000000000000000", date.toString().replace('-', '/'),
                    "%02d:%02d".format(time.hour, time.minute), kw, "Real", "0", "Real", kw, "Real", "0", "Real")
                sb.append("<row r=\"$row\">")
                vals.forEachIndexed { i, v -> sb.append(cell("${'A' + i}$row", v)) }
                sb.append("</row>")
                row++
            }
        }
        // Linha estimada com pico falso: nunca pode contar.
        val est = listOf("0000000000000000000", "2026/03/20", "00:15", "9,9", "Estimada",
            "0", "Estimada", "0", "Estimada", "0", "Estimada")
        sb.append("<row r=\"$row\">")
        est.forEachIndexed { i, v -> sb.append(cell("${'A' + i}$row", v)) }
        sb.append("</row></sheetData></worksheet>")
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
                zip.write(sb.toString().toByteArray()); zip.closeEntry()
                zip.putNextEntry(ZipEntry("xl/comments1.xml"))
                zip.write("<comments/>".toByteArray()); zip.closeEntry()
            }
        }.toByteArray()
        val parsed = EredesXlsxParser.parse(ByteArrayInputStream(bytes))
        assertEquals(70 * 96 + 1, parsed.size)
        val s = EredesAnalyzer.analyze(parsed, 6.9)
        assertEquals(70 * 96, s.realIntervals)
        assertEquals(6.212, s.maxKw, 0.001)
        assertEquals(58, s.peakCountAbove575)
        assertEquals(6.9, s.recommendedPowerKva!!, 0.001)
        assertTrue(s.recommendationNote.contains("Mantém 6.9"))
        assertTrue(s.recommendationNote.contains("gestão"))
    }

    @Test fun simulacoesSemInventarPrecos() {
        assertEquals(3.0, EnergySimulations.shiftLoad(100.0, 30.0, 0.20, 0.10).monthlySavingEur, 0.001)
        assertEquals(0.0, EnergySimulations.ev(100.0, 0.20, 0.10).monthlySavingEur, 0.001)
    }
}
class InvoiceBreakdownTest {
    @Test fun reconciliaEPesosSomam100() {
        val inv = InvoiceData("X", 6.9, CountingCycle.BI_HORARIO, 0.30, 0.10, 0.20, 100.0, 100.0)
        val b = InvoiceBreakdownCalculator.calculate(inv, declaredTotalEur = 60.0, monthlyServiceCostEur = 5.0)
        assertEquals(100.0, b.slices.sumOf { it.percent }, 0.01)
        assertEquals(b.calculatedTotalEur, b.slices.sumOf { it.eur }, 0.001)
        assertEquals(60.0 - b.calculatedTotalEur, b.reconciliationDifferenceEur!!, 0.001)
        assertTrue(b.slices.any { it.label.contains("IVA") })
    }
}
