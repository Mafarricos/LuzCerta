package pt.mafarricos.luzcerta.data.local

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import pt.mafarricos.luzcerta.domain.model.InvoiceData
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HistoryEntry(
    val date: String,
    val supplier: String,
    val powerKva: Double,
    val totalKwh: Double,
    val monthlyCostEur: Double,
    val bestOffer: String = "",
    val bestMonthlyCostEur: Double = 0.0
)

class InvoiceHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("luzcerta_history", Context.MODE_PRIVATE)

    fun save(invoice: InvoiceData, monthlyCostEur: Double, bestOffer: String = "", bestMonthlyCostEur: Double = 0.0) {
        val arr = runCatching { JSONArray(prefs.getString("entries", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val dateStr = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())
        val obj = JSONObject().apply {
            put("date", dateStr)
            put("supplier", invoice.supplier.ifBlank { "Atual" })
            put("powerKva", invoice.powerKva)
            put("totalKwh", invoice.consumptionVazioKwh + invoice.consumptionForaVazioKwh)
            put("monthlyCostEur", monthlyCostEur)
            put("bestOffer", bestOffer)
            put("bestMonthlyCostEur", bestMonthlyCostEur)
        }
        arr.put(obj)
        while (arr.length() > 50) arr.remove(0)
        prefs.edit().putString("entries", arr.toString()).apply()
    }

    fun list(): List<HistoryEntry> {
        val arr = runCatching { JSONArray(prefs.getString("entries", "[]") ?: "[]") }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            HistoryEntry(
                date = o.optString("date"),
                supplier = o.optString("supplier"),
                powerKva = o.optDouble("powerKva"),
                totalKwh = o.optDouble("totalKwh"),
                monthlyCostEur = o.optDouble("monthlyCostEur"),
                bestOffer = o.optString("bestOffer"),
                bestMonthlyCostEur = o.optDouble("bestMonthlyCostEur")
            )
        }.reversed()
    }
}
