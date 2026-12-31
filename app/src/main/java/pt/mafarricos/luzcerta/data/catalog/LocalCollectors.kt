package pt.mafarricos.luzcerta.data.catalog

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import okhttp3.OkHttpClient
import okhttp3.Request
import pt.mafarricos.luzcerta.domain.model.*
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipInputStream

/**
 * Recolha local na app, sem servidor/pipeline: fontes públicas originais
 * (ERSE, OMIE via OmieRepository, documentos oficiais de comercializadores).
 * Nunca lê bases curadas de terceiros. Fonte que falhar é reportada e
 * nenhuma oferta é inventada.
 */
data class CollectionReport(val offers: List<CatalogOffer>, val sources: List<String>, val failures: List<String>)

object LocalCollectors {
    // Headers HTTP têm de ser ASCII: "públicas" fazia o OkHttp rejeitar o pedido.
    internal const val UA = "LuzCerta/Android (local collection; public sources)"
    const val ERSE_SETTINGS = "https://simuladorprecos.erse.pt/config/Settings.json"
    const val GALP_FLEX = "https://www.galp.com/pt/casa/system/files/2026-09/galp-plano-flexivel-tabela-precos-descontos-0926.pdf"
    const val GALP_RES = "https://www.galp.com/pt/casa/system/files/2026-09/galp-residencial-tabela-precos-descontos-0926.pdf"
    const val COOP_FAQ = "https://www.coopernico.org/faq"
    const val COOP_FIN = "https://www.coopernico.org/storage/files/FIN%20sem%20assinaturas.pdf"
    const val ENDESA_DYNAMIC = "https://www.endesa.pt/content/dam/endesa-pt/precos/tarifa-dinamica.pdf"
    const val REPSOL_LEVE = "https://www.repsol.pt/content/dam/repsol-portugal/eletricidade-e-g%C3%A1s/04-06-26/planos/repsol-tarifas-eletricidade-leve-sm-v20260603-hq.pdf"
    val POWERS = listOf(1.15, 2.3, 3.45, 4.6, 5.75, 6.9, 10.35, 13.8, 17.25, 20.7)

    internal fun request(url: String): Request =
        Request.Builder().url(url).header("User-Agent", UA)
            .header("Accept", "application/json, application/zip, application/pdf, text/html;q=0.9, */*;q=0.8")
            .header("Accept-Language", "pt-PT,pt;q=0.9").build()

    /** Mensagem segura para UI: nunca expõe IP, porta, URL completa nem stack. */
    internal fun friendlyError(e: Throwable): String = when {
        e.message?.contains("HTTP 429") == true -> "a fonte pediu para aguardar (limite de pedidos)"
        e.message?.contains("HTTP 403") == true -> "a fonte recusou o pedido"
        e is SocketTimeoutException || e.message?.contains("timed out", true) == true ||
            e.message?.contains("failed to connect", true) == true ->
            "a fonte demorou demasiado a responder"
        e is IOException -> "falha de ligação à fonte"
        else -> (e.message ?: "erro inesperado")
            .replace(Regex("""https?://\S+"""), "fonte")
            .replace(Regex("""\b\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?\b"""), "")
            .replace(Regex("\\s+"), " ").trim().take(180)
            .ifBlank { "erro inesperado" }
    }

    internal fun fetch(client: OkHttpClient, url: String, attempts: Int = 3,
                       sleeper: (Long) -> Unit = { Thread.sleep(it) }): ByteArray {
        var last: Exception? = null
        for (attempt in 1..attempts) {
            try {
                client.newCall(request(url)).execute().use { r ->
                    if (r.code in listOf(502, 503, 504)) { // 403/429 nunca: respeitar proteção/rate-limit
                        // Resposta transitória do servidor: retry com backoff.
                    } else {
                        if (!r.isSuccessful) throw IllegalStateException(friendlyError(IllegalStateException("HTTP ${r.code}")))
                        val bytes = r.body?.bytes() ?: error("resposta vazia da fonte")
                        require(bytes.size < 25_000_000) { "resposta demasiado grande" }
                        return bytes
                    }
                }
                last = IllegalStateException("fonte temporariamente indisponível")
            } catch (e: IOException) {
                last = e
                if (attempt == attempts) break
            }
            if (attempt < attempts) sleeper(if (attempt == 1) 2_000L else 5_000L)
        }
        throw IllegalStateException(friendlyError(last ?: IllegalStateException()), last)
    }

    /** Respeita robots.txt simples (User-agent: * / Disallow) para sites de comercializadores. */
    private fun robotsAllows(client: OkHttpClient, url: String): Boolean = runCatching {
        val u = java.net.URL(url)
        val txt = fetch(client, "${u.protocol}://${u.host}/robots.txt").decodeToString()
        var applies = false
        for (line in txt.lineSequence()) {
            val l = line.trim()
            if (l.startsWith("User-agent:", true)) applies = l.substringAfter(':').trim() == "*"
            else if (applies && l.startsWith("Disallow:", true)) {
                val path = l.substringAfter(':').trim()
                if (path.isNotEmpty() && u.path.startsWith(path)) return false
            }
        }
        true
    }.getOrDefault(true)

    fun num(s: String?): Double? {
        if (s.isNullOrBlank()) return null
        var t = s.trim().replace("\u00A0", " ").replace("€", "").replace("%", "").trim()
        t = if (Regex("""-?\d{1,3}(\.\d{3})+(,\d+)?""").matches(t)) t.replace(".", "").replace(",", ".")
            else t.replace(",", ".")
        return t.toDoubleOrNull()
    }

    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60)
    private fun prov(name: String, url: String, updated: String = "", note: String = "") =
        Provenance(name, url, updated, Instant.now().toString(), note)
    private fun date(s: String?): String {
        val m = Regex("""(\d{2})/(\d{2})/(\d{4})""").matchEntire((s ?: "").trim()) ?: return ""
        return "${m.groupValues[3]}-${m.groupValues[2]}-${m.groupValues[1]}"
    }

    // ---------- ERSE (enriquecido, igual ao coletor de referência) ----------
    private val SUPPLIERS = mapOf(
        "EDPC" to "EDP Comercial", "GOLD" to "Goldenergy", "IBD" to "Iberdrola", "END" to "Endesa",
        "GALP" to "Galp", "REPSOL" to "Repsol", "TUR" to "SU Eletricidade", "COOP" to "Coopérnico",
        "ENIPLENITUDE" to "Plenitude", "MEOENERGIA" to "MEO Energia", "LUZIGAS" to "Luzigás",
        "LUZBOA" to "Luzboa", "ALFAENERGIA" to "Alfa Energia", "AUDAX" to "Audax",
        "EZUENERGIA" to "EZU Energia", "JAFPLUS" to "JafPlus", "LOGICA" to "Lógica",
        "NABALIAENERGIA" to "Nabalia Energia", "NOSSAENERGIA" to "NossaEnergia",
        "OENEO" to "Oeneo Energy", "PORTULOGOS" to "Portulogos", "YESENERGY" to "YesEnergy")

    fun parseCsv(text: String): List<Map<String, String>> {
        val lines = text.removePrefix("\uFEFF").lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return emptyList()
        val header = lines.first().split(";").map { it.trim() }
        return lines.drop(1).map { line ->
            val cols = line.split(";")
            header.mapIndexed { i, h -> h to (cols.getOrNull(i)?.trim() ?: "") }.toMap()
        }
    }

    /** Devolve (fixas, indexadasEstimadasExcluídas). Indexadas ERSE sem fórmula não são inventadas. */
    fun parseErse(condRows: List<Map<String, String>>, priceRows: List<Map<String, String>>,
                  sourceUrl: String, updated: String = "", indexedBase: MutableList<CatalogOffer>? = null): Pair<List<CatalogOffer>, Int> {
        val conds = condRows.filter { !it["COD_Proposta"].isNullOrBlank() }
            .associateBy { it["COD_Proposta"]!!.trim() }
        val out = mutableListOf<CatalogOffer>(); var indexedExcluded = 0
        for (r in priceRows) {
            val code = (r["COD_Proposta"] ?: "").trim(); val cond = conds[code] ?: continue
            val power = num(r["Pot_Cont"]); val fixed = num(r["TF"])
            val fora = num(r["TV|TVFV|TVP"]); val vazio = num(r["TVV|TVC"])
            if (power == null || power !in POWERS || fixed == null || fora == null) continue
            val segment = (cond["Segmento"] ?: "").trim()
            val supply = (cond["Fornecimento"] ?: "").trim().uppercase()
            val name = (cond["NomeProposta"] ?: "").trim()
            if (segment !in listOf("Dom", "Tod") || supply !in listOf("ELE", "DUAL") || name.isBlank()) continue
            val cycle = when ((r["Contagem"] ?: "").trim()) {
                "1" -> CountingCycle.SIMPLES; "2" -> CountingCycle.BI_HORARIO; else -> continue }
            fun flag(k: String) = (cond[k] ?: "").trim().uppercase() == "S"
            val isIndexed = flag("FiltroPrecosIndex_ELE"); if (isIndexed) indexedExcluded++
            val conditions = mutableListOf<OfferCondition>()
            if (flag("FiltroFidelização")) conditions += OfferCondition(ConditionKind.LOYALTY,
                (cond["TxTFidelização"] ?: "Fidelização").trim().ifBlank { "Fidelização" })
            if (flag("FiltroNovosClientes")) conditions += OfferCondition(ConditionKind.NEW_CUSTOMERS, "Só novos clientes")
            if (flag("FiltroRestrições")) conditions += OfferCondition(ConditionKind.CONDITIONAL,
                (cond["Detalhe restrições"] ?: "Oferta condicionada").trim().ifBlank { "Oferta condicionada" })
            val promotions = mutableListOf<Promotion>(); val discounts = mutableListOf<OfferDiscount>()
            num(cond["DescontNovoCliente_c/IVA (€/ano)"])?.takeIf { it != 0.0 }?.let {
                promotions += Promotion("Desconto novo cliente (ERSE)", 12, oneOffCreditEur = it) }
            val tfp = num(cond["Desc. TF_ELE (%) - Novo Cliente"]) ?: 0.0
            val twp = num(cond["Desc. TW_ELE (%) - Novo Cliente"]) ?: 0.0
            if (tfp != 0.0 || twp != 0.0) promotions += Promotion("Desconto novo cliente % (ERSE)", 12,
                energyDiscountPercent = twp, fixedDiscountPercent = tfp)
            num(cond["ReembFixo (€/ano)"])?.takeIf { it != 0.0 }?.let {
                discounts += OfferDiscount("Reembolso fixo anual (ERSE)", months = 12, oneOffEur = it) }
            val service = num(cond["CustoServicos_s/IVA (€/ano)"]) ?: 0.0
            val serviceText = (cond["TxTServicoAdic"] ?: "").trim()
            // ERSE regista aquisição única (ex. bateria/painel solar pronto pagamento)
            // no campo anual; não é custo recorrente nem deve descartar a oferta.
            val oneOffEquipment = service > 1000 || Regex("aquisição|pronto pagamento|bateria solar|painel solar", RegexOption.IGNORE_CASE).containsMatchIn(serviceText)
            if (oneOffEquipment && service > 0) conditions += OfferCondition(ConditionKind.CONDITIONAL,
                "Equipamento/serviço adicional único não incluído no custo mensal: ${serviceText.take(160)}")
            val packs = if (!oneOffEquipment && flag("FiltroServicosAdic") && service > 0 && service / 12 <= 50)
                listOf(ServicePack("Serviços adicionais (ERSE)", service / 12, true,
                    serviceText.take(160))) else emptyList()
            var link = (cond["LinkFichaPadrao"] ?: cond["LinkOfertaCom"] ?: "").trim()
            if (!link.startsWith("https://")) link = "https://simuladorprecos.erse.pt"
            val validTo = date(cond["Data fim"])
            if (validTo.isNotEmpty() && validTo < LocalDate.now().toString()) continue
            val supplier = SUPPLIERS[(r["COM"] ?: "").trim()] ?: (r["COM"] ?: "").trim()
            val offer = CatalogOffer(
                id = "erse-${slug(code)}-$power-${cycle.name.lowercase()}", supplier = supplier, name = name,
                type = TariffType.FIXED, powerKva = power, cycle = cycle, fixedTermPerDay = fixed,
                priceVazio = vazio ?: fora, priceForaVazio = fora, supplyType = supply,
                modality = (cond["TxTModalidade"] ?: "").trim(),
                contractDuration = (cond["DuracaoContrato"] ?: "").trim(),
                annualServiceCostEur = if (!oneOffEquipment && packs.isEmpty()) maxOf(service, 0.0) else 0.0,
                conditions = conditions, promotions = promotions, packs = packs, discounts = discounts,
                validFrom = date(cond["Data ini"]), validTo = validTo,
                provenance = prov("ERSE — Simulador de Preços (dados dos comercializadores)", link, updated,
                    "Pacote CSV oficial ERSE recolhido localmente na app"))
            if (isIndexed) indexedBase?.add(offer) else out += offer
        }
        return out to indexedExcluded
    }

    var lastErseIndexedBase: List<CatalogOffer> = emptyList()
    fun collectErse(client: OkHttpClient): Pair<List<CatalogOffer>, String> {
        val settings = fetch(client, ERSE_SETTINGS).decodeToString()
        val zipUrl = Regex(""""csvPath"\s*:\s*"([^"]+)"""").find(settings)
            ?.groupValues?.get(1)?.replace("\\/", "/")?.replace(" ", "%20")
            ?: error("ERSE: csvPath em falta nas Settings")
        var cond: List<Map<String, String>>? = null; var price: List<Map<String, String>>? = null
        ZipInputStream(ByteArrayInputStream(fetch(client, zipUrl))).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                val text = zis.readBytes().decodeToString()
                if (e.name.endsWith("CondComerciais.csv")) cond = parseCsv(text)
                else if (e.name.endsWith("Precos_ELEGN.csv")) price = parseCsv(text)
                e = zis.nextEntry
            }
        }
        if (cond == null || price == null) error("ERSE: CSVs esperados em falta")
        val updated = Regex("""(20\d{2})(\d{2})(\d{2})""").find(zipUrl)
            ?.let { "${it.groupValues[1]}-${it.groupValues[2]}-${it.groupValues[3]}" } ?: ""
        val indexedBase = mutableListOf<CatalogOffer>(); val (offers, excluded) = parseErse(cond!!, price!!, zipUrl, updated, indexedBase); lastErseIndexedBase = indexedBase
        if (offers.isEmpty()) error("ERSE sem ofertas domésticas")
        return offers to "ERSE ${offers.size} ofertas (atualizado $updated; $excluded indexadas estimadas sem fórmula excluídas)"
    }

    // ---------- Comercializadores (documentos oficiais) ----------
    data class Tar(val simples: Double, val fora: Double, val vazio: Double, val source: String)

    /**
     * TAR energia BTN. O PDFBox extrai tabelas por colunas (cada valor repetido
     * por potência) ou por linhas; por isso não assumimos ordem nem valores fixos.
     * Na secção de acesso às redes, os três valores repetidos por potência são
     * vazio < simples < fora de vazio.
     */
    fun parseTar(text: String): Tar? {
        val start = text.indexOf("TARIFAS DE ACESSO", ignoreCase = true)
        val segment = if (start >= 0) text.substring(start, minOf(text.length, start + 6000)) else text
        val counts = Regex("""\b0,\d{4}\b""").findAll(segment)
            .mapNotNull { num(it.value) }.filter { it in 0.005..0.15 }
            .groupingBy { it }.eachCount()
        val repeated = counts.filterValues { it >= 3 }.keys.sorted()
        if (repeated.size >= 3) {
            val (vazio, simples, fora) = Triple(repeated.first(), repeated[repeated.size / 2], repeated.last())
            if (vazio < simples && simples < fora) return Tar(simples, fora, vazio, GALP_RES)
        }
        // Fixtures/texto corrido com os três valores uma única vez.
        val values = Regex("""\b0,\d{4}\b""").findAll(segment).mapNotNull { num(it.value) }
            .filter { it in 0.005..0.15 }.distinct().sorted().toList()
        return if (values.size == 3) Tar(values[1], values[2], values[0], GALP_RES) else null
    }

    fun powerTable(text: String): Map<Double, Double> {
        // Linhas (layout): "6,90 0,4743".
        val rows = POWERS.mapNotNull { p ->
            val pat = Regex("""(?m)^\s*""" + Regex.escape("%.2f".format(p).replace(".", ",")) +
                """(?:\s*kVA)?\s+(\d,\d{4})\b""")
            pat.find(text)?.let { p to (num(it.groupValues[1]) ?: return@let null) }
        }.toMap()
        if (rows.size >= 6) return rows
        // Colunas (PDFBox): lista de potências seguida da lista de termos fixos.
        val tokens = Regex("""\b\d+,\d{2,4}\b""").findAll(text).map { it.value }.toList()
        val allPowers = POWERS + listOf(27.6, 34.5, 41.4)
        val labels = allPowers.map { "%.2f".format(it).replace(".", ",") }
        for (i in tokens.indices) {
            // Repsol lista 13 potências (até 41,40) e depois 13 termos fixos.
            val n = when {
                tokens.drop(i).take(labels.size) == labels -> labels.size
                tokens.drop(i).take(POWERS.size) == labels.take(POWERS.size) -> POWERS.size
                else -> continue
            }
            val fixed = tokens.drop(i + n)
                .dropWhile { it.matches(Regex("""\d+,\d{2}""")) }
                .takeWhile { it.matches(Regex("""\d,\d{4}""")) }.take(n)
                .mapNotNull { num(it) }
            if (fixed.size >= 6 && fixed.zipWithNext().all { (a, b) -> b > a })
                return POWERS.zip(fixed.take(POWERS.size)).toMap()
        }
        return rows
    }

    fun parseGalp(text: String, tar: Tar): List<CatalogOffer> {
        require(Regex("""0,0191\s*€/kWh""").containsMatchIn(text)) { "Galp: Ci não encontrado" }
        val table = powerTable(text); require(table.size >= 6) { "Galp: só ${table.size} potências" }
        val valid = if ("31 de dezembro de 2026" in text) "2026-12-31" else ""
        return table.flatMap { (power, fixed) ->
            listOf(CountingCycle.SIMPLES, CountingCycle.BI_HORARIO).map { cycle ->
                CatalogOffer(id = "galp-flexivel-$power-${cycle.name.lowercase()}", supplier = "Galp",
                    name = "Plano Flexível", type = TariffType.INDEXED_QUARTER_HOURLY, powerKva = power,
                    cycle = cycle, fixedTermPerDay = fixed, validTo = valid,
                    conditions = listOf(OfferCondition(ConditionKind.ELECTRONIC_INVOICE, "Fatura eletrónica obrigatória")),
                    packs = listOf(ServicePack("360 Casa (opcional)", 4.90, false, "Serviço opcional Galp")),
                    indexed = IndexedFormula(alpha = 1.0, adderEurKwh = 0.0191, lossesPercent = 15.0,
                        tarVazioEurKwh = tar.vazio,
                        tarForaVazioEurKwh = if (cycle == CountingCycle.SIMPLES) tar.simples else tar.fora,
                        socialTariffFinancingEurKwh = 0.0020666,
                        formulaText = "(OMIE 15min + Ci 0,0191) × (1+perdas ERSE) + TAR; perdas médias 15% (estimativa)"),
                    provenance = prov("Galp — tabela oficial Plano Flexível", GALP_FLEX, "2026-10-01",
                        "TAR de ${tar.source}; Ci revisto trimestralmente"))
            }
        }
    }

    fun parseCoopernico(htmlText: String, tar: Tar): List<CatalogOffer> {
        val text = htmlText.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ")
        require(Regex("""k\s*[–-]\s*Margem da Coopérnico \(0,009""").containsMatchIn(text)) { "Coopérnico: margem k não encontrada" }
        val table = POWERS.mapNotNull { p ->
            Regex(Regex.escape("%.2f".format(p).replace(".", ",")) + """\s*(?:kVA)?\s*\|?\s*(\d,\d{4})""")
                .find(text)?.let { p to (num(it.groupValues[1]) ?: return@let null) }
        }.toMap()
        require(table.size >= 6) { "Coopérnico: só ${table.size} potências" }
        return table.flatMap { (power, fixed) ->
            listOf(CountingCycle.SIMPLES, CountingCycle.BI_HORARIO).map { cycle ->
                CatalogOffer(id = "coopernico-unico-$power-${cycle.name.lowercase()}", supplier = "Coopérnico",
                    name = "COOPÉRNICO ÚNICO", type = TariffType.INDEXED_QUARTER_HOURLY, powerKva = power,
                    cycle = cycle, fixedTermPerDay = fixed,
                    conditions = listOf(OfferCondition(ConditionKind.GREEN, "100% renovável; adesão como cooperante pode aplicar-se")),
                    indexed = IndexedFormula(alpha = 1.0, adderEurKwh = 0.009, lossesPercent = 15.0,
                        tarVazioEurKwh = tar.vazio,
                        tarForaVazioEurKwh = if (cycle == CountingCycle.SIMPLES) tar.simples else tar.fora,
                        regulationEurKwh = 0.009, socialTariffFinancingEurKwh = 0.0020666,
                        formulaText = "OMIE × (1+FP 15%) + k 0,009 + (CR+CS) + TSE + TAR; CR/CS indicativos"),
                    provenance = prov("Coopérnico — FAQ oficial", COOP_FAQ, "", "CGS mensal indicativo; confirmar na ficha"))
            }
        }
    }

    /** Coopérnico sem violar robots: FIN oficial + termos fixos ERSE das indexadas. */
    fun parseCoopernicoFin(text: String, tar: Tar, erseIndexed: List<CatalogOffer>): List<CatalogOffer> {
        require(Regex("""Indexado, a 0,0090""").containsMatchIn(text)) { "Coopérnico FIN: margem k não encontrada" }
        val base = erseIndexed.filter { it.supplier == "Coopérnico" }
        require(base.size >= 6) { "Coopérnico: ERSE só ${base.size} indexadas" }
        return base.map { o -> o.copy(id = "coopernico-erse-fin-${o.powerKva}-${o.cycle.name.lowercase()}",
            name = o.name.ifBlank { "COOPÉRNICO ÚNICO" }, type = TariffType.INDEXED_QUARTER_HOURLY,
            indexed = IndexedFormula(alpha = 1.0, adderEurKwh = 0.009, lossesPercent = 15.0,
                tarVazioEurKwh = tar.vazio,
                tarForaVazioEurKwh = if (o.cycle == CountingCycle.SIMPLES) tar.simples else tar.fora,
                regulationEurKwh = 0.009, socialTariffFinancingEurKwh = 0.002067,
                formulaText = "OMIE × (1+FP 15%) + k 0,009 + CGS indicativo 0,009 + TSE + TAR"),
            provenance = prov("Coopérnico FIN oficial + ERSE (termo fixo)", COOP_FIN, "2026-05-12",
                "Sem usar FAQ bloqueada por robots.txt; CGS mensal indicativo")) }
    }

    fun parseEndesaDynamic(text: String): List<CatalogOffer> {
        require("Tarifa Dinâmica" in text && "Fatura = (CG + TP)" in text) { "Endesa: fórmula não encontrada" }
        val out = mutableListOf<CatalogOffer>()
        // Linhas simples: potência TP CG A B; A inclui TAR/sistema/perdas/margem.
        val row = Regex("""(?m)^\s*(1,15|2,3|3,45|4,6|5,75|6,9|10,35|13,8|17,25|20,7)\s+(0,\d{4})\s+(0,\d{4})\s+(0,\d{6})\s+(0,\d{6})""")
        val seen = mutableSetOf<Double>()
        for (m in row.findAll(text)) {
            val power = num(m.groupValues[1]) ?: continue; if (!seen.add(power)) continue
            val fixed = (num(m.groupValues[2]) ?: continue) + (num(m.groupValues[3]) ?: continue)
            val a = num(m.groupValues[4]) ?: continue
            out += CatalogOffer(id = "endesa-dinamica-$power-simples", supplier = "Endesa", name = "Tarifa Dinâmica",
                type = TariffType.INDEXED_QUARTER_HOURLY, powerKva = power, cycle = CountingCycle.SIMPLES,
                fixedTermPerDay = fixed, validTo = "2026-12-31",
                conditions = listOf(OfferCondition(ConditionKind.CONDITIONAL, "Contador inteligente a comunicar curvas quarto-horárias")),
                indexed = IndexedFormula(alpha = 1.0, adderEurKwh = a, lossesPercent = 0.0,
                    formulaText = "OMIE quarto-horário + A $a (TAR, sistema, perdas e margem incluídos)"),
                provenance = prov("Endesa — Tarifa Dinâmica oficial", ENDESA_DYNAMIC, "", "A inclui TAR; não somar TAR outra vez"))
        }
        require(out.size >= 6) { "Endesa: só ${out.size} potências" }
        return out
    }

    fun parseRepsol(text: String, tar: Tar): List<CatalogOffer> {
        require(Regex("""FA\s*=\s*Fator de adequação.*?1,03""", RegexOption.DOT_MATCHES_ALL).containsMatchIn(text)) { "Repsol: FA não encontrado" }
        val q = Regex("""QTarifa\s*=\s*(0,\d+)""").find(text)?.let { num(it.groupValues[1]) }
            ?: error("Repsol: QTarifa não encontrado")
        val table = powerTable(text); require(table.size >= 6) { "Repsol: só ${table.size} potências" }
        return table.flatMap { (power, fixed) ->
            listOf(CountingCycle.SIMPLES, CountingCycle.BI_HORARIO).map { cycle ->
                CatalogOffer(id = "repsol-leve-sem-mais-$power-${cycle.name.lowercase()}", supplier = "Repsol",
                    name = "Leve Sem Mais", type = TariffType.INDEXED_QUARTER_HOURLY, powerKva = power,
                    cycle = cycle, fixedTermPerDay = fixed,
                    indexed = IndexedFormula(alpha = 1.03, adderEurKwh = q, lossesPercent = 15.0,
                        tarVazioEurKwh = tar.vazio,
                        tarForaVazioEurKwh = if (cycle == CountingCycle.SIMPLES) tar.simples else tar.fora,
                        socialTariffFinancingEurKwh = 0.0020666,
                        formulaText = "OMIE 15min × (1+perdas) × FA 1,03 + QTarifa + FinTarifaSocial + TAR; perdas médias 15%"),
                    provenance = prov("Repsol — condições particulares oficiais", REPSOL_LEVE, "2026-06-03"))
            }
        }
    }

    private fun pdfText(context: Context, bytes: ByteArray): String {
        PDFBoxResourceLoader.init(context.applicationContext)
        PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
            val text = PDFTextStripper().getText(doc)
            require(text.length > 500) { "PDF sem texto extraível" }
            return text
        }
    }

    /** Recolha completa local. ERSE é obrigatória; comercializadores falham fechado. */
    fun collectAll(context: Context, client: OkHttpClient): CollectionReport {
        val offers = mutableListOf<CatalogOffer>(); val sources = mutableListOf<String>(); val failures = mutableListOf<String>()
        val (erse, erseInfo) = collectErse(client); offers += erse; sources += erseInfo
        // Endesa não precisa da TAR (o coeficiente A já a inclui): recolhe
        // mesmo se a tabela TAR falhar, em vez de desaparecer com as outras.
        runCatching { parseEndesaDynamic(pdfText(context, fetch(client, ENDESA_DYNAMIC))) }
            .onSuccess { offers += it; sources += "Endesa ${it.size} indexadas" }
            .onFailure { failures += "Endesa: ${friendlyError(it)}" }
        val tar = runCatching { parseTar(pdfText(context, fetch(client, GALP_RES))) }.getOrNull()
        if (tar == null) failures += "TAR: tabela oficial não parseável (Galp/Coopérnico/Repsol omitidas)"
        else {
            runCatching { parseGalp(pdfText(context, fetch(client, GALP_FLEX)), tar) }
                .onSuccess { offers += it; sources += "Galp ${it.size} indexadas" }
                .onFailure { failures += "Galp: ${friendlyError(it)}" }
            runCatching { parseCoopernicoFin(pdfText(context, fetch(client, COOP_FIN)), tar, lastErseIndexedBase) }
                .onSuccess { offers += it; sources += "Coopérnico ${it.size} indexadas (FIN+ERSE)" }
                .onFailure { failures += "Coopérnico: ${friendlyError(it)}" }
            runCatching { parseRepsol(pdfText(context, fetch(client, REPSOL_LEVE)), tar) }
                .onSuccess { offers += it; sources += "Repsol ${it.size} indexadas" }
             .onFailure { failures += "Repsol: ${friendlyError(it)}" }
        }
        val deduped = offers.associateBy { it.id }.values.toList()
        return CollectionReport(deduped, sources, failures)
    }
}
