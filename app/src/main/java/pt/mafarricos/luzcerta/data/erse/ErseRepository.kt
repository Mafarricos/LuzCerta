package pt.mafarricos.luzcerta.data.erse

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import pt.mafarricos.luzcerta.domain.model.CountingCycle
import pt.mafarricos.luzcerta.domain.model.ErseOffer
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

class ErseRepository(private val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS).readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()) {

    companion object {
        private const val SETTINGS_URL = "https://simuladorprecos.erse.pt/config/Settings.json"
    }

    suspend fun fetchLatestOffers(): List<ErseOffer> = withContext(Dispatchers.IO) {
        val settingsReq = Request.Builder().url(SETTINGS_URL).build()
        val csvZipUrl = client.newCall(settingsReq).execute().use { resp ->
            if (!resp.isSuccessful) error("ERSE Settings.json HTTP ${resp.code}")
            val body = resp.body?.string() ?: error("Empty Settings.json")
            JSONObject(body).getString("csvPath").replace(" ", "%20")
        }

        val condMap = mutableMapOf<String, List<String>>() // code -> [name, modality, segment, duration]
        val priceRows = mutableListOf<List<String>>()

        val zipReq = Request.Builder().url(csvZipUrl).build()
        client.newCall(zipReq).execute().use { resp ->
            if (!resp.isSuccessful) error("ERSE zip HTTP ${resp.code}")
            val stream = resp.body?.byteStream() ?: error("Empty ERSE zip")
            ZipInputStream(stream).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val reader = BufferedReader(InputStreamReader(zis, Charsets.UTF_8))
                    if (entry.name.endsWith("CondComerciais.csv")) {
                        reader.readLine() // header
                        while (true) {
                            val line = reader.readLine() ?: break
                            val cols = line.split(";")
                            if (cols.size > 11) {
                                condMap[cols[1]] = listOf(cols[2], cols[3], cols[4], cols[10], cols[11], cols.getOrElse(26) { "" })
                            }
                        }
                    } else if (entry.name.endsWith("Precos_ELEGN.csv")) {
                        reader.readLine() // header
                        while (true) {
                            val line = reader.readLine() ?: break
                            priceRows.add(line.split(";"))
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        }

        val offers = priceRows.mapNotNull { cols ->
            if (cols.size < 9) return@mapNotNull null
            val code = cols[4]
            val cond = condMap[code] ?: return@mapNotNull null
            val name = cond[0]
            val modality = cond[1]
            val segment = cond[2]
            val supplyType = cond[3].uppercase()
            val duration = cond[4]
            if (!segment.equals("Dom", true) && !segment.equals("Tod", true)) return@mapNotNull null
            if (supplyType != "ELE" && supplyType != "DUAL") return@mapNotNull null

            val power = cols[1].replace(",", ".").toDoubleOrNull() ?: return@mapNotNull null
            val tf = cols[6].replace(",", ".").toDoubleOrNull() ?: return@mapNotNull null
            val tvFv = cols[7].replace(",", ".").toDoubleOrNull() ?: return@mapNotNull null
            val tvV = cols[8].replace(",", ".").toDoubleOrNull()

            val cycle = when (cols[5]) {
                "1" -> CountingCycle.SIMPLES
                "2" -> CountingCycle.BI_HORARIO
                else -> return@mapNotNull null
            }

            ErseOffer(
                code = code,
                supplier = cols[0],
                proposalName = name,
                modality = modality,
                contractDuration = duration,
                supplyType = supplyType,
                powerKva = power,
                cycle = cycle,
                fixedTermPerDay = tf,
                priceVazio = tvV ?: tvFv,
                priceForaVazio = tvFv,
                annualServiceCostEur = cond.getOrElse(5) { "" }.replace(",", ".").toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
            )
        }
        if (offers.isEmpty()) error("ERSE sem ofertas domésticas (formato mudou?)")
        offers
    }
}
