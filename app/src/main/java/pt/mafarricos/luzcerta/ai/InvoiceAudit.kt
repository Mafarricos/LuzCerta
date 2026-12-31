package pt.mafarricos.luzcerta.ai

object InvoiceAudit {
    fun audit(ocrText: String): List<String> {
        if (ocrText.isBlank()) return emptyList()
        val alerts = mutableListOf<String>()
        if (ocrText.contains("Estimad", ignoreCase = true)) {
            alerts.add("⚠️ Fatura pode incluir leituras estimadas.")
        }
        val extras = listOf("Assistência", "Seguro", "Manutenção", "Proteção", "Pack")
        val foundExtras = extras.filter { ocrText.contains(it, ignoreCase = true) }
        if (foundExtras.isNotEmpty()) {
            alerts.add("🔍 Possíveis serviços extra detetados: ${foundExtras.joinToString(", ")}.")
        }
        if (ocrText.contains("Fideliza", ignoreCase = true)) {
            alerts.add("📄 Menção a fidelização encontrada — confirma se há penalização de saída.")
        }
        return alerts
    }
}
