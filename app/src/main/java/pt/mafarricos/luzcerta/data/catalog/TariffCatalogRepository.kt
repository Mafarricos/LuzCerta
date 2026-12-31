package pt.mafarricos.luzcerta.data.catalog
import android.content.Context
import kotlinx.coroutines.*
import okhttp3.*
import pt.mafarricos.luzcerta.data.erse.ErseRepository
import pt.mafarricos.luzcerta.domain.model.*
import java.io.File
import java.util.zip.GZIPInputStream
import java.time.*
import java.time.format.DateTimeFormatter

data class CatalogLoadResult(val catalog: TariffCatalog, val origin: String,
    val warning: String? = null, val diff: CatalogDiff? = null, val collectedAt: String = "")

/** Cadeia testável: falha da fonte enriquecida nunca bloqueia o fallback. */
internal object CatalogFallback {
    suspend fun <T> load(primary: suspend () -> T, fallback: suspend (Exception) -> T): T =
        try { primary() } catch (e: Exception) { fallback(e) }
}

/**
 * Sem servidor/pipeline: a app recolhe localmente das fontes públicas
 * originais (ERSE/OMIE/comercializadores), guarda cache com data e
 * atualiza ao analisar quando a cache tem mais de 24h (ou a pedido).
 * Fallback: cache → snapshot incluído na APK → ERSE oficial ao vivo.
 */
class TariffCatalogRepository(private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(90, java.util.concurrent.TimeUnit.SECONDS).build()) {
    private val cacheFile = File(context.filesDir, "tariff-catalog.json")
    private val metaFile = File(context.filesDir, "tariff-catalog.meta")

    fun cached(): TariffCatalog? = runCatching {
        if (cacheFile.exists()) TariffCatalogCodec.decode(cacheFile.readText()) else null }.getOrNull()
    fun cacheCollectedAt(): Instant? = runCatching {
        if (metaFile.exists()) Instant.parse(metaFile.readText().trim()) else null }.getOrNull()
    fun cacheAgeHours(): Long? = cacheCollectedAt()?.let { Duration.between(it, Instant.now()).toHours() }

    private fun save(c: TariffCatalog, collectedAt: Instant = Instant.now()) {
        // Cache é só fallback: falhar a gravar nunca pode bloquear a comparação.
        runCatching {
            val tmp = File(context.filesDir, "tariff-catalog.tmp")
            tmp.writeText(TariffCatalogCodec.encode(c)); tmp.renameTo(cacheFile)
            metaFile.writeText(collectedAt.toString())
        }
    }
    private fun fmt(i: Instant?): String = i?.atZone(ZoneId.of("Europe/Lisbon"))
        ?.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")) ?: "data desconhecida"

    /** Saneia por oferta: inválidas são descartadas/corrigidas sem bloquear as restantes. */
    private fun sanitizedOrThrow(catalog: TariffCatalog, label: String): SanitizedCatalog {
        val result = CatalogValidator.sanitize(catalog)
        require(result.accepted) { "$label sem ofertas válidas: ${result.summary}" }
        return result
    }
    private fun shortError(e: Exception): String = LocalCollectors.friendlyError(e)

    suspend fun load(forceRefresh: Boolean = false): CatalogLoadResult = withContext(Dispatchers.IO) {
        val oldRaw = cached(); val collectedAt = cacheCollectedAt()
        val oldSanitized = oldRaw?.let { CatalogValidator.sanitize(it) }
            ?.takeIf { it.accepted }
        val old = oldSanitized?.catalog
        val fresh = old != null && collectedAt != null &&
            Duration.between(collectedAt, Instant.now()) < Duration.ofHours(24)
        // Proteção anti-repetição: mesmo forçando, não martelar as fontes
        // se houve recolha há menos de 15 minutos; cache continua válida.
        val veryRecent = old != null && collectedAt != null &&
            Duration.between(collectedAt, Instant.now()) < Duration.ofMinutes(15)
        if (veryRecent && forceRefresh)
            return@withContext CatalogLoadResult(old!!, "cache local (recolhido ${fmt(collectedAt)})",
                "Recolha recente; a evitar pedidos repetidos às fontes.", collectedAt = fmt(collectedAt))
        if (fresh && !forceRefresh)
            return@withContext CatalogLoadResult(old!!, "cache local (recolhido ${fmt(collectedAt)})",
                oldSanitized.summary.takeIf { it.isNotBlank() },
                collectedAt = fmt(collectedAt))
        // Recolha local das fontes públicas originais.
        try {
            val report = LocalCollectors.collectAll(context, client)
            val now = Instant.now()
            val catalog = TariffCatalog(1, "local-${LocalDate.now()}", now.toString(),
                Provenance("Recolha local LuzCerta — fontes públicas originais",
                    "https://simuladorprecos.erse.pt", LocalDate.now().toString(), now.toString(),
                    report.sources.joinToString("; ")), report.offers)
            val sanitized = sanitizedOrThrow(catalog, "recolha local")
            val clean = sanitized.catalog
            save(clean, now)
            val notes = (report.failures + listOfNotNull(
                sanitized.summary.takeIf { it.isNotBlank() }))
            return@withContext CatalogLoadResult(clean,
                "recolha local agora (${fmt(now)}): " + report.sources.joinToString("; "),
                notes.takeIf { it.isNotEmpty() }?.joinToString("; "),
                CatalogDiffer.diff(old, clean), fmt(now))
        } catch (e: Exception) {
            val warning = "Recolha local falhou (${shortError(e)}); a usar dados guardados."
            if (old != null)
                return@withContext CatalogLoadResult(old,
                    "cache local (recolhido ${fmt(collectedAt)})", warning, collectedAt = fmt(collectedAt))
            runCatching { return@withContext snapshot(warning) }
            return@withContext erseFallback(warning)
        }
    }

    private fun snapshot(warning: String?): CatalogLoadResult {
        val text = GZIPInputStream(context.assets.open("catalog.json.gz")).bufferedReader().readText()
        val decoded = TariffCatalogCodec.decode(text)
        val sanitized = sanitizedOrThrow(decoded, "snapshot")
        val catalog = sanitized.catalog
        runCatching { save(catalog, Instant.parse(catalog.generatedAt)) }
        val notes = listOfNotNull(warning, sanitized.summary.takeIf { it.isNotBlank() })
        return CatalogLoadResult(catalog,
            "snapshot incluído na APK (${catalog.generatedAt.take(10)})",
            notes.takeIf { it.isNotEmpty() }?.joinToString("; "),
            collectedAt = catalog.generatedAt.take(10))
    }

    /**
     * Para comparar ofertas: recolha enriquecida nunca bloqueia o ranking.
     * Cadeia: recolha local → cache → snapshot APK → ERSE oficial ao vivo.
     * Só falha se nem snapshot nem ERSE produzirem ofertas válidas.
     */
    suspend fun loadForComparison(): CatalogLoadResult =
        CatalogFallback.load(primary = { load() }) { e ->
            val warning = "Recolha enriquecida indisponível (${shortError(e)}); a usar fallback."
            runCatching { snapshot(warning) }.getOrElse {
                try {
                    erseFallback(warning)
                } catch (e2: Exception) {
                    throw IllegalStateException(
                        "Sem ofertas disponíveis (snapshot e ERSE falharam: ${shortError(e2)})")
                }
            }
        }

    private suspend fun erseFallback(warning: String?): CatalogLoadResult {
        val offers = ErseRepository(client).fetchLatestOffers().map { o -> CatalogOffer(
            id = "erse-${o.code}-${o.powerKva}-${o.cycle}", supplier = o.supplier, name = o.proposalName,
            type = TariffType.FIXED, powerKva = o.powerKva, cycle = o.cycle,
            fixedTermPerDay = o.fixedTermPerDay, priceVazio = o.priceVazio, priceForaVazio = o.priceForaVazio,
            supplyType = o.supplyType, modality = o.modality, contractDuration = o.contractDuration,
            annualServiceCostEur = o.annualServiceCostEur,
            provenance = Provenance("ERSE — Simulador de Preços", "https://simuladorprecos.erse.pt",
                LocalDate.now().toString(), Instant.now().toString(),
                "Fallback oficial; condições enriquecidas podem estar incompletas")) }
        val now = Instant.now()
        val catalog = TariffCatalog(1, "erse-${LocalDate.now()}", now.toString(),
            Provenance("ERSE — Simulador de Preços", "https://simuladorprecos.erse.pt",
                LocalDate.now().toString(), now.toString()), offers)
        val sanitized = sanitizedOrThrow(catalog, "fallback ERSE")
        val clean = sanitized.catalog
        save(clean, now)
        val notes = listOfNotNull(warning, sanitized.summary.takeIf { it.isNotBlank() })
        return CatalogLoadResult(clean, "ERSE (fallback oficial ao vivo)",
            notes.takeIf { it.isNotEmpty() }?.joinToString("; "), collectedAt = fmt(now))
    }
}
