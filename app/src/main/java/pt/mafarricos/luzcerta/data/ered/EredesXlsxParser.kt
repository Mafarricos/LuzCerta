package pt.mafarricos.luzcerta.data.ered

import pt.mafarricos.luzcerta.domain.energy.EnergyInterval
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalTime
import java.util.zip.ZipInputStream

/**
 * Parser XLSX leve (sem dependências), mensal ou anual, uma ou várias folhas.
 *
 * Relatório anual E-REDES: ~35 mil linhas, folha XML ~25 MB. Por isso a
 * leitura é por varrimento (indexOf) linha a linha, convertendo cada linha
 * diretamente em EnergyInterval, sem materializar todas as linhas/células
 * nem regex DOTALL sobre a folha inteira. Colunas são localizadas pelo
 * cabeçalho, logo a coluna extra "Contador" do relatório anual (e qualquer
 * ordem) é tolerada. Só estados "Real" contam; "Estimado"/"Estimada"/"-"
 * ficam marcados como não reais e são ignorados na análise.
 */
object EredesXlsxParser {
    private val dateYmd = Regex("""(\d{4})[/-](\d{1,2})[/-](\d{1,2})""")
    private val dateDmy = Regex("""(\d{1,2})[/-](\d{1,2})[/-](\d{4})""")
    private val timeHm = Regex("""(\d{1,2}):(\d{2})""")
    private val numericEntity = Regex("""&#(\d+);""")
    private val refAttr = Regex("""r="([A-Z]+\d+)"""")
    private val typeAttr = Regex("""t="([^"]+)"""")

    fun parse(input: InputStream): List<EnergyInterval> {
        // Guardar só o necessário (folhas + sharedStrings); desenhos/comentários
        // do relatório anual são descartados sem ficar em memória.
        val sheets = sortedMapOf<String, ByteArray>()
        var sharedBytes: ByteArray? = null
        ZipInputStream(input).use { zip ->
            var e = zip.nextEntry
            while (e != null) {
                when {
                    e.isDirectory -> Unit
                    e.name == "xl/sharedStrings.xml" -> sharedBytes = zip.readBytes()
                    e.name.startsWith("xl/worksheets/") && e.name.endsWith(".xml") ->
                        sheets[e.name] = zip.readBytes()
                    else -> zip.readBytes() // drenar entrada ignorada
                }
                e = zip.nextEntry
            }
        }
        require(sheets.isNotEmpty()) { "Ficheiro XLSX sem folhas reconhecíveis." }
        val shared = sharedBytes?.let { parseShared(it.decodeToString()) } ?: emptyList()
        val intervals = ArrayList<EnergyInterval>(4096)
        sheets.values.forEach { sheet ->
            parseSheet(sheet.decodeToString(), shared, intervals)
        }
        require(intervals.isNotEmpty()) { "Não encontrei linhas E-REDES (Data/Hora/Consumo/Estado) no ficheiro." }
        return intervals.distinctBy { it.date to it.endTime }
            .sortedWith(compareBy({ it.date }, { it.endTime }))
    }

    private class Columns(val date: Int, val time: Int, val cons: Int, val inj: Int)

    private fun columnsFromHeader(row: List<String>): Columns? {
        val header = row.map { it.trim().lowercase() }
        if (header.none { it == "data" } || header.none { it.contains("consumo medido") }) return null
        val cDate = header.indexOf("data")
        val cTime = header.indexOf("hora")
        val cCons = header.indexOfFirst { it.contains("consumo medido") }
        val cInj = header.indexOfFirst { it.contains("inje") && it.contains("medida") }
        if (cDate < 0 || cTime < 0 || cCons < 0) return null
        return Columns(cDate, cTime, cCons, cInj)
    }

    private fun rowToInterval(r: List<String>, c: Columns): EnergyInterval? {
        val date = parseDate(r.getOrNull(c.date).orEmpty()) ?: return null
        val time = parseTime(r.getOrNull(c.time).orEmpty()) ?: return null
        // Estado imediatamente a seguir a cada indicador no relatório completo.
        val consState = r.getOrNull(c.cons + 1).orEmpty().trim()
        val injState = if (c.inj >= 0) r.getOrNull(c.inj + 1).orEmpty().trim() else ""
        return EnergyInterval(
            date, time,
            parseNumber(r.getOrNull(c.cons).orEmpty()),
            if (c.inj >= 0) parseNumber(r.getOrNull(c.inj).orEmpty()) else null,
            consState.equals("Real", true),
            injState.equals("Real", true)
        )
    }

    internal fun rowsToIntervals(rows: List<List<String>>): List<EnergyInterval> {
        var cols: Columns? = null
        val out = mutableListOf<EnergyInterval>()
        for (r in rows) {
            val c = cols
            if (c == null) {
                cols = columnsFromHeader(r)
            } else {
                rowToInterval(r, c)?.let { out += it }
            }
        }
        return out
    }

    private fun parseDate(s: String): LocalDate? {
        val t = s.trim()
        dateYmd.matchEntire(t)?.let {
            return runCatching {
                LocalDate.of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt())
            }.getOrNull()
        }
        dateDmy.matchEntire(t)?.let {
            return runCatching {
                LocalDate.of(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1].toInt())
            }.getOrNull()
        }
        // Serial Excel
        t.replace(',', '.').toDoubleOrNull()?.let {
            if (it > 20000) return LocalDate.of(1899, 12, 30).plusDays(it.toLong())
        }
        return null
    }

    private fun parseTime(s: String): LocalTime? {
        val t = s.trim()
        timeHm.find(t)?.let {
            return runCatching {
                LocalTime.of(it.groupValues[1].toInt() % 24, it.groupValues[2].toInt())
            }.getOrNull()
        }
        t.replace(',', '.').toDoubleOrNull()?.let {
            if (it in 0.0..1.0) {
                val mins = (it * 1440).toInt()
                return LocalTime.of((mins / 60) % 24, mins % 60)
            }
        }
        return null
    }

    private fun parseNumber(s: String): Double? =
        s.trim().replace(" ", "").replace(',', '.').toDoubleOrNull()

    private fun decodeXml(s: String): String {
        if ('&' !in s) return s
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&amp;", "&")
            .replace(numericEntity) { it.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: "" }
    }

    /** Texto entre <tag...> e </tag> a partir de [from]; null se não existir. */
    private fun tagText(xml: String, tag: String, from: Int, until: Int): String? {
        val open = xml.indexOf("<$tag", from)
        if (open < 0 || open >= until) return null
        val gt = xml.indexOf('>', open)
        if (gt < 0 || gt >= until) return null
        if (xml[gt - 1] == '/') return ""
        val close = xml.indexOf("</$tag>", gt)
        if (close < 0 || close > until) return null
        return xml.substring(gt + 1, close)
    }

    private fun parseShared(xml: String): List<String> {
        val out = ArrayList<String>()
        var pos = 0
        while (true) {
            val si = xml.indexOf("<si>", pos)
            if (si < 0) break
            val end = xml.indexOf("</si>", si)
            if (end < 0) break
            val sb = StringBuilder()
            var p = si
            while (true) {
                val t = tagText(xml, "t", p, end) ?: break
                sb.append(decodeXml(t))
                val close = xml.indexOf("</t>", p)
                if (close < 0 || close >= end) break
                p = close + 4
            }
            out += sb.toString()
            pos = end + 5
        }
        return out
    }

    private fun colIndex(ref: String): Int {
        var n = 0
        for (c in ref) {
            if (c.isLetter()) n = n * 26 + (c.uppercaseChar() - 'A' + 1) else break
        }
        return n - 1
    }

    private fun parseSheet(xml: String, shared: List<String>, out: MutableList<EnergyInterval>) {
        var cols: Columns? = null
        var pos = 0
        while (true) {
            val rowStart = xml.indexOf("<row", pos)
            if (rowStart < 0) break
            val tagEnd = xml.indexOf('>', rowStart)
            if (tagEnd < 0) break
            if (xml[tagEnd - 1] == '/') { // <row .../> vazia
                pos = tagEnd + 1
                continue
            }
            val rowEnd = xml.indexOf("</row>", tagEnd)
            if (rowEnd < 0) break
            val row = parseRow(xml, tagEnd + 1, rowEnd, shared)
            val c = cols
            if (c == null) {
                cols = columnsFromHeader(row)
            } else if (row.isNotEmpty()) {
                rowToInterval(row, c)?.let { out += it }
            }
            pos = rowEnd + 6
        }
    }

    private fun parseRow(xml: String, from: Int, until: Int, shared: List<String>): List<String> {
        val cells = HashMap<Int, String>(12)
        var maxCol = -1
        var nextCol = 0
        var pos = from
        while (true) {
            val cellStart = xml.indexOf("<c", pos)
            if (cellStart < 0 || cellStart >= until) break
            // Garantir que é <c ...> e não outra tag começada por c.
            val after = xml.getOrNull(cellStart + 2)
            if (after != ' ' && after != '>' && after != '/') {
                pos = cellStart + 2
                continue
            }
            val tagEnd = xml.indexOf('>', cellStart)
            if (tagEnd < 0 || tagEnd > until) break
            val attrs = xml.substring(cellStart, tagEnd)
            val ref = refAttr.find(attrs)?.groupValues?.get(1)
            val idx = if (ref != null) colIndex(ref) else nextCol
            nextCol = idx + 1
            if (xml[tagEnd - 1] == '/') { // <c .../>
                cells[idx] = ""
                if (idx > maxCol) maxCol = idx
                pos = tagEnd + 1
                continue
            }
            val cellEnd = xml.indexOf("</c>", tagEnd)
            if (cellEnd < 0 || cellEnd > until) break
            val type = typeAttr.find(attrs)?.groupValues?.get(1)
            val value = when (type) {
                "inlineStr" -> {
                    val sb = StringBuilder()
                    var p = tagEnd
                    while (true) {
                        val t = tagText(xml, "t", p, cellEnd) ?: break
                        sb.append(decodeXml(t))
                        val close = xml.indexOf("</t>", p)
                        if (close < 0 || close >= cellEnd) break
                        p = close + 4
                    }
                    sb.toString()
                }
                "s" -> tagText(xml, "v", tagEnd, cellEnd)?.trim()?.toIntOrNull()
                    ?.let { shared.getOrNull(it) } ?: ""
                "str" -> tagText(xml, "v", tagEnd, cellEnd)?.let { decodeXml(it) } ?: ""
                else -> tagText(xml, "v", tagEnd, cellEnd)?.trim() ?: ""
            }
            cells[idx] = value
            if (idx > maxCol) maxCol = idx
            pos = cellEnd + 4
        }
        if (maxCol < 0) return emptyList()
        return List(maxCol + 1) { cells[it] ?: "" }
    }
}
