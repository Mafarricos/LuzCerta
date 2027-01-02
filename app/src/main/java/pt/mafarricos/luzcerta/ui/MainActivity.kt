package pt.mafarricos.luzcerta.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import pt.mafarricos.luzcerta.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import pt.mafarricos.luzcerta.ai.AdviceResult
import pt.mafarricos.luzcerta.ai.AiEngine
import pt.mafarricos.luzcerta.ai.GeminiNanoService
import pt.mafarricos.luzcerta.ai.GeminiNanoStatus
import pt.mafarricos.luzcerta.ai.InvoiceAudit
import pt.mafarricos.luzcerta.ai.InvoiceRegexParser
import pt.mafarricos.luzcerta.ai.GemmaTestState
import pt.mafarricos.luzcerta.ai.LocalLlmManager
import pt.mafarricos.luzcerta.ai.OcrHelper
import pt.mafarricos.luzcerta.data.ered.EredesXlsxParser
import pt.mafarricos.luzcerta.data.erse.ErseRepository
import pt.mafarricos.luzcerta.data.catalog.TariffCatalogRepository
import pt.mafarricos.luzcerta.data.omie.OmieRepository
import pt.mafarricos.luzcerta.domain.calculator.compareCatalog
import pt.mafarricos.luzcerta.domain.model.CatalogFilters
import pt.mafarricos.luzcerta.domain.model.TariffType
import pt.mafarricos.luzcerta.domain.energy.EnergySimulations
import pt.mafarricos.luzcerta.domain.energy.EredesAnalyzer
import pt.mafarricos.luzcerta.domain.energy.EredesSummary
import pt.mafarricos.luzcerta.domain.energy.EnergyInterval
import pt.mafarricos.luzcerta.domain.energy.InvoiceCrossChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pt.mafarricos.luzcerta.data.local.HistoryEntry
import pt.mafarricos.luzcerta.data.local.InvoiceHistoryStore
import pt.mafarricos.luzcerta.domain.calculator.InvoiceBreakdownCalculator
import pt.mafarricos.luzcerta.domain.calculator.TariffCalculator
import pt.mafarricos.luzcerta.domain.model.ComparisonResult
import pt.mafarricos.luzcerta.domain.model.CountingCycle
import pt.mafarricos.luzcerta.domain.model.InvoiceData
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) darkColorScheme(
                primary = Color(0xFF7DD3FC), secondary = Color(0xFFFDE68A),
                background = Color(0xFF0B1220), surface = Color(0xFF111C2E)
            ) else lightColorScheme(
                primary = Color(0xFF0369A1), secondary = Color(0xFFB45309),
                background = Color(0xFFF6F8FB), surface = Color.White,
                primaryContainer = Color(0xFFE0F2FE), secondaryContainer = Color(0xFFFEF3C7)
            )
            MaterialTheme(colorScheme = scheme) { LuzCertaScreen() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LuzCertaScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { ErseRepository() }
    val catalogRepo = remember { TariffCatalogRepository(context) }
    val omieRepo = remember { OmieRepository(context) }
    val llmManager = remember { LocalLlmManager(context) }
    val aiService = remember { GeminiNanoService(context, llmManager) }
    val historyStore = remember { InvoiceHistoryStore(context) }

    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) {
        val engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("pt", "PT")
            }
        }
        tts = engine
        onDispose { engine.shutdown() }
    }

    var supplier by remember { mutableStateOf("") }
    var powerStr by remember { mutableStateOf("6.9") }
    var fixedTermStr by remember { mutableStateOf("") }
    var vazioPriceStr by remember { mutableStateOf("") }
    var fvPriceStr by remember { mutableStateOf("") }
    var vazioKwhStr by remember { mutableStateOf("") }
    var fvKwhStr by remember { mutableStateOf("") }

    var ocrStatus by remember { mutableStateOf<String?>(null) }
    var powerExpanded by remember { mutableStateOf(false) }
    val powerOptions = listOf("1.15", "2.3", "3.45", "4.6", "5.75", "6.9", "10.35", "13.8", "17.25", "20.7")
    var isLoading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<ComparisonResult>>(emptyList()) }
    var advice by remember { mutableStateOf<AdviceResult?>(null) }
    var selectedOffer by remember { mutableStateOf<ComparisonResult?>(null) }

    var showConfigDialog by remember { mutableStateOf(false) }
    var aiCoreInstalled by remember { mutableStateOf(false) }
    var geminiNanoStatus by remember { mutableStateOf<GeminiNanoStatus?>(null) }
    var selectedEngine by remember { mutableStateOf(llmManager.selectedEngine) }
    var gemmaDownloaded by remember { mutableStateOf(llmManager.isGemmaDownloaded()) }
    var gemmaSizeMb by remember { mutableStateOf(llmManager.gemmaSizeMb()) }
    var gemmaTestState by remember { mutableStateOf(llmManager.gemmaTestState) }
    var gemmaTestMsg by remember { mutableStateOf<String?>(null) }
    var gemmaTesting by remember { mutableStateOf(false) }

    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                llmManager.importModelFromUri(uri).onSuccess { mb ->
                    gemmaDownloaded = true
                    gemmaSizeMb = mb
                    // Safe mode: importar não ativa; testar primeiro.
                    selectedEngine = AiEngine.GEMINI_NANO
                    gemmaTestState = GemmaTestState.UNTESTED
                    gemmaTestMsg = "Modelo importado. Safe mode: testa o modelo antes de o ativar."
                }.onFailure { gemmaTestMsg = "Falha ao importar modelo: ${it.message}" }
            }
        }
    }

    var showChatDialog by remember { mutableStateOf(false) }
    var chatInput by remember { mutableStateOf("") }
    var chatMessages by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var speakReplies by remember { mutableStateOf(true) }
    var includeDual by remember { mutableStateOf(false) }
    var includeTaxes by remember { mutableStateOf(true) }
    var catalogStatus by remember { mutableStateOf<String?>(null) }
    var typeFilter by remember { mutableStateOf<TariffType?>(null) }
    var hideLoyalty by remember { mutableStateOf(false) }
    var hideConditional by remember { mutableStateOf(false) }
    var hideNewCustomers by remember { mutableStateOf(false) }
    var hidePacks by remember { mutableStateOf(false) }
    var pendingSuggestion by remember { mutableStateOf<InvoiceData?>(null) }
    var auditAlerts by remember { mutableStateOf<List<String>>(emptyList()) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var historyEntries by remember { mutableStateOf<List<HistoryEntry>>(emptyList()) }
    var negotiationDraft by remember { mutableStateOf<String?>(null) }
    var eredSummary by remember { mutableStateOf<EredesSummary?>(null) }
    var eredIntervals by remember { mutableStateOf<List<EnergyInterval>>(emptyList()) }
    var importedInvoice by remember { mutableStateOf<InvoiceData?>(null) }
    var eredStatus by remember { mutableStateOf<String?>(null) }
    var exportPriceStr by remember { mutableStateOf("0.05") }
    var shiftPercentStr by remember { mutableStateOf("30") }
    var batteryKwhStr by remember { mutableStateOf("5") }
    var evKwhStr by remember { mutableStateOf("150") }
    var alertMsg by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        llmManager.consumeCrashMarker()?.let {
            alertMsg = it
            selectedEngine = AiEngine.GEMINI_NANO
            gemmaTestState = GemmaTestState.FAILED
        }
    }
    var declaredTotalStr by remember { mutableStateOf("") }
    var serviceCostStr by remember { mutableStateOf("") }
    var billingDaysStr by remember { mutableStateOf("30") }
    var taxesStr by remember { mutableStateOf("") }
    var vatStr by remember { mutableStateOf("") }

    fun currentInvoice() = InvoiceData(
        supplier = supplier,
        powerKva = powerStr.replace(",", ".").toDoubleOrNull() ?: 6.9,
        cycle = importedInvoice?.cycle ?: CountingCycle.BI_HORARIO,
        fixedTermPerDay = fixedTermStr.replace(",", ".").toDoubleOrNull() ?: 0.0,
        energyPriceVazio = vazioPriceStr.replace(",", ".").toDoubleOrNull() ?: 0.0,
        energyPriceForaVazio = fvPriceStr.replace(",", ".").toDoubleOrNull() ?: 0.0,
        consumptionVazioKwh = vazioKwhStr.replace(",", ".").toDoubleOrNull() ?: 0.0,
        consumptionForaVazioKwh = fvKwhStr.replace(",", ".").toDoubleOrNull() ?: 0.0,
        billingDays = billingDaysStr.toIntOrNull(),
        declaredTotalEur = declaredTotalStr.replace(",", ".").toDoubleOrNull(),
        taxesAndFeesEur = taxesStr.replace(",", ".").toDoubleOrNull(),
        vatTotalEur = vatStr.replace(",", ".").toDoubleOrNull(),
        serviceCostEur = serviceCostStr.replace(",", ".").toDoubleOrNull() ?: 0.0,
        billingStart = importedInvoice?.billingStart,
        billingEnd = importedInvoice?.billingEnd,
        cycleLabel = importedInvoice?.cycleLabel
    )

    fun consumptionFromEredes(invoice: InvoiceData): Boolean {
        val sum = eredSummary
        return sum != null && sum.realIntervals > 0 &&
            kotlin.math.abs(invoice.consumptionVazioKwh - sum.monthlyVazioKwh) < 0.15 &&
            kotlin.math.abs(invoice.consumptionForaVazioKwh - sum.monthlyForaVazioKwh) < 0.15
    }

    fun rankingBasis(invoice: InvoiceData): String {
        val sum = eredSummary
        val fromEredes = consumptionFromEredes(invoice)
        return if (fromEredes && sum != null) {
            val dates = if (sum.firstDate != null && sum.lastDate != null) " de ${sum.firstDate} a ${sum.lastDate}" else ""
            "equivalente mensal (30 dias) dos intervalos reais E-REDES$dates " +
            "(${sum.realIntervals} intervalos reais, cobertura ${"%.1f".format(sum.coveragePercent)}%; estimados ignorados). " +
            "É daqui que vêm os kWh de Vazio/fora de vazio do ranking, não da última fatura."
        } else {
            val days = invoice.billingDays
            "campos de consumo atuais (fatura importada ou introdução manual" +
            (days?.let { ", fatura de $it dias" } ?: "") +
            ")" + if (days != null && days != 30 && days in 1..366)
                "; kWh normalizados de $days para 30 dias (×30/$days) para o ranking mensal."
            else "; o ranking compara esses kWh num período de 30 dias."
        }
    }

    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                chatInput = spoken
            }
        }
    }

    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isLoading = true
                errorMsg = null
                ocrStatus = "A extrair texto (OCR). A tentar Gemini Nano; sem AICore usa leitura local/manual..."
                OcrHelper.extractTextFromUri(context, uri)
                    .onSuccess { text ->
                        val regex = InvoiceRegexParser.parse(text)
                        val extraction = aiService.extractInvoiceFieldsDetailed(text)
                        geminiNanoStatus = extraction.modelStatus
                        // Nano já vem saneado por campo; determinístico continua a mandar.
                        pendingSuggestion = InvoiceRegexParser.mergeDeterministic(regex, extraction.data)
                        auditAlerts = InvoiceAudit.audit(text)
                        ocrStatus = extraction.userMessage
                    }
                    .onFailure { e ->
                        ocrStatus = null
                        errorMsg = "Erro OCR: ${e.message}"
                    }
                isLoading = false
            }
        }
    }

    val eredPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            isLoading = true; errorMsg = null; eredStatus = "A ler relatório E-REDES (só valores reais)..."
            try {
                val (intervals, summary) = withContext(Dispatchers.IO) {
                    val parsed = context.contentResolver.openInputStream(uri)?.use { EredesXlsxParser.parse(it) }
                        ?: error("Não consegui abrir o ficheiro.")
                    parsed to EredesAnalyzer.analyze(parsed, powerStr.replace(",", ".").toDoubleOrNull() ?: 6.9)
                }
                eredIntervals = intervals
                eredSummary = summary
                if (summary.realIntervals > 0) {
                    vazioKwhStr = "%.1f".format(summary.monthlyVazioKwh)
                    fvKwhStr = "%.1f".format(summary.monthlyForaVazioKwh)
                    results = emptyList(); advice = null
                }
                eredStatus = "Relatório importado. Consumos mensais equivalentes aplicados aos campos."
            } catch (e: Exception) {
                eredSummary = null
                eredIntervals = emptyList()
                eredStatus = null
                errorMsg = "Erro E-REDES: ${e.message ?: "ficheiro inválido"}"
            }
            isLoading = false
        }
    }

    if (showConfigDialog) {
        AlertDialog(
            onDismissRequest = { showConfigDialog = false },
            title = { Text("Estado IA Local (AICore)") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("AICore instalado: ${if (aiCoreInstalled) "Sim ✅" else "Não ❌"}")
                    Text("Gemini Nano: ${geminiNanoStatus?.label ?: "A verificar… (máx. 5 s)"}")
                    geminiNanoStatus?.fallbackNote?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                            geminiNanoStatus = null
                            aiCoreInstalled = aiService.isAiCoreInstalled()
                            scope.launch { geminiNanoStatus = aiService.checkGeminiNanoStatus() }
                        }) { Text("Verificar novamente", maxLines = 1, softWrap = false) }
                        if (geminiNanoStatus == GeminiNanoStatus.DOWNLOADABLE) {
                            Button(modifier = Modifier.fillMaxWidth(), onClick = {
                                // Consentimento explícito para descarregar o modelo desta app.
                                aiService.startModelDownload()
                                geminiNanoStatus = GeminiNanoStatus.DOWNLOADING
                            }) { Text("Descarregar modelo", maxLines = 1, softWrap = false) }
                        }
                    }
                    Text(
                        "Ao tocar em Comparar, se o modelo ainda não estiver descarregado, a app inicia o download e aguarda até ficar disponível.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    HorizontalDivider()
                    Text("Motor de IA ativo:", fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = selectedEngine == AiEngine.GEMINI_NANO,
                            onClick = {
                                selectedEngine = AiEngine.GEMINI_NANO
                                llmManager.selectedEngine = AiEngine.GEMINI_NANO
                            },
                            label = { Text("Gemini Nano") }
                        )
                        FilterChip(
                            selected = selectedEngine == AiEngine.GEMMA_LOCAL,
                            onClick = {
                                if (gemmaDownloaded && llmManager.gemmaTestPassed()) {
                                    selectedEngine = AiEngine.GEMMA_LOCAL
                                    llmManager.selectedEngine = AiEngine.GEMMA_LOCAL
                                } else if (gemmaDownloaded) {
                                    gemmaTestMsg = "Safe mode: o Gemma só ativa depois de \"Testar modelo\" passar."
                                }
                            },
                            enabled = gemmaDownloaded,
                            label = { Text("Gemma Local") }
                        )
                    }
                    Text(
                        if (gemmaDownloaded) "Gemma Local: ${gemmaSizeMb} MB em disco"
                        else "Gemma Local: não importado (0 MB)",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (gemmaDownloaded) {
                        Text(
                            "Safe mode Gemma: " + when {
                                gemmaTesting -> "a testar isoladamente…"
                                llmManager.gemmaTestPassed() -> "teste aprovado ✅ pode ser ativado"
                                gemmaTestState == GemmaTestState.FAILED ->
                                    "teste/crash falhou ❌ desativado (Nano/leitura local)"
                                else -> "por testar — não arranca no PDF/análise"
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        gemmaTestMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !gemmaTesting && !isLoading, onClick = { modelPicker.launch(arrayOf("*/*")) }) {
                            Text("Importar .litertlm", maxLines = 1, softWrap = false)
                        }
                        if (gemmaDownloaded) {
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !gemmaTesting,
                                onClick = {
                                    gemmaTesting = true
                                    gemmaTestMsg = "A testar modelo (prompt mínimo)… se a app fechar, no próximo arranque fica desativado."
                                    scope.launch {
                                        val r = llmManager.testGemmaModel()
                                        gemmaTesting = false
                                        gemmaTestState = llmManager.gemmaTestState
                                        gemmaTestMsg = r.fold(
                                            onSuccess = { "Teste aprovado ✅ Agora podes ativar o Gemma Local." },
                                            onFailure = {
                                                val detail = it.message?.replace('\n', ' ')?.take(600)?.takeIf(String::isNotBlank)?.let { m -> ": $m" }.orEmpty()
                                                "Teste falhou (${it.javaClass.simpleName}$detail). Gemma desativado; Nano/leitura local ativos."
                                            }
                                        )
                                    }
                                }
                            ) { Text(if (gemmaTesting) "A testar…" else "Testar modelo", maxLines = 1, softWrap = false) }
                        }
                    }
                    if (gemmaDownloaded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                llmManager.disableGemma()
                                selectedEngine = AiEngine.GEMINI_NANO
                                gemmaTestMsg = "Gemma desativado. A usar Gemini Nano/leitura local."
                            }) { Text("Desativar Gemma", maxLines = 1, softWrap = false) }
                            OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !gemmaTesting && !isLoading, onClick = {
                                llmManager.clearGemmaModel()
                                gemmaDownloaded = false
                                gemmaSizeMb = 0L
                                gemmaTestState = GemmaTestState.UNTESTED
                                selectedEngine = AiEngine.GEMINI_NANO
                                gemmaTestMsg = null
                            }) { Text("🗑️ Remover modelo", maxLines = 1, softWrap = false) }
                        }
                    }
                    TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://huggingface.co/litert-community")))
                            }
                    }) { Text("⬇️ Gemma 4 E2B / 3 1B (HuggingFace)", maxLines = 1, softWrap = false) }
                    HorizontalDivider()
                    Text("Como ativar AICore:", fontWeight = FontWeight.Bold)
                    Text(
                        "1. Atualiza o 'Android AICore' na Play Store.\n" +
                        "2. Em Opções de Programador > AICore Settings, ativa 'Enable on-device GenAI'.\n" +
                        "3. Aguarda o download automático do modelo por Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.aicore"))
                    runCatching { context.startActivity(intent) }
                }) { Text("Abrir Play Store") }
            },
            dismissButton = {
                TextButton(onClick = { showConfigDialog = false }) { Text("Fechar") }
            }
        )
    }

    if (showChatDialog) {
        AlertDialog(
            onDismissRequest = { showChatDialog = false },
            title = { Text("Agente Especialista (Voz & Texto)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Ler respostas em voz", modifier = Modifier.weight(1f))
                        TextButton(onClick = { tts?.stop() }) { Text("⏹️ Calar") }
                        Switch(
                            checked = speakReplies,
                            onCheckedChange = {
                                speakReplies = it
                                if (!it) tts?.stop()
                            }
                        )
                    }
                    LazyColumn(modifier = Modifier.heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(chatMessages) { (who, msg) ->
                            Text("$who: $msg", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    OutlinedTextField(
                        value = chatInput,
                        onValueChange = { chatInput = it },
                        label = { Text("Pergunta sobre a fatura...") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-PT")
                                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                            }
                            runCatching { speechLauncher.launch(intent) }
                        }) { Text("🎙️ Falar") }
                        Button(onClick = {
                            val q = chatInput.trim()
                            if (q.isNotEmpty()) {
                                chatInput = ""
                                chatMessages = chatMessages + ("Tu" to q)
                                scope.launch {
                                    // Mesma normalização do ranking: sem isto o chat
                                    // misturava kWh de 31 dias com custos de 30 dias.
                                    val rawChat = currentInvoice()
                                    val ans = aiService.chatWithSpecialist(q,
                                        TariffCalculator.normalizedForRanking(rawChat, consumptionFromEredes(rawChat)),
                                        results)
                                    chatMessages = chatMessages + ("Agente" to ans.text)
                                    if (speakReplies) {
                                        tts?.speak(ans.text, TextToSpeech.QUEUE_FLUSH, null, "luzcerta_tts")
                                    }
                                }
                            }
                        }, modifier = Modifier.weight(1f)) { Text("Enviar") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    tts?.stop()
                    showChatDialog = false
                }) { Text("Fechar") }
            }
        )
    }

    pendingSuggestion?.let { data ->
        var useSupplier by remember(data) { mutableStateOf(data.supplier.isNotBlank()) }
        var usePower by remember(data) { mutableStateOf(data.powerKva > 0) }
        var useFixed by remember(data) { mutableStateOf(data.fixedTermPerDay > 0) }
        var useVazio by remember(data) { mutableStateOf(data.energyPriceVazio > 0) }
        var useFv by remember(data) { mutableStateOf(data.energyPriceForaVazio > 0) }
        var useConsVazio by remember(data) { mutableStateOf(data.consumptionVazioKwh > 0) }
        var useConsFv by remember(data) { mutableStateOf(data.consumptionForaVazioKwh > 0) }
        var useTotal by remember(data) { mutableStateOf(data.declaredTotalEur != null) }
        var useDays by remember(data) { mutableStateOf(data.billingDays != null) }
        var useTaxes by remember(data) { mutableStateOf(data.taxesAndFeesEur != null) }
        var useVat by remember(data) { mutableStateOf(data.vatTotalEur != null) }

        AlertDialog(
            onDismissRequest = { pendingSuggestion = null },
            title = { Text("Sugestões extraídas da fatura") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (data.supplier.isNotBlank()) CheckRow("Comercializador: ${data.supplier}", useSupplier) { useSupplier = it }
                    if (data.powerKva > 0) CheckRow("Potência: ${data.powerKva} kVA", usePower) { usePower = it }
                    if (data.fixedTermPerDay > 0) CheckRow("Termo Fixo: ${data.fixedTermPerDay} €/dia", useFixed) { useFixed = it }
                    if (data.energyPriceVazio > 0) CheckRow("Vazio: ${data.energyPriceVazio} €/kWh", useVazio) { useVazio = it }
                    if (data.energyPriceForaVazio > 0) CheckRow("Fora Vazio: ${data.energyPriceForaVazio} €/kWh", useFv) { useFv = it }
                    if (data.consumptionVazioKwh > 0) CheckRow("Consumo Vazio: ${data.consumptionVazioKwh} kWh", useConsVazio) { useConsVazio = it }
                    if (data.consumptionForaVazioKwh > 0) CheckRow("Consumo FV: ${data.consumptionForaVazioKwh} kWh", useConsFv) { useConsFv = it }
                    data.billingDays?.let { CheckRow("Período: $it dias", useDays) { v -> useDays = v } }
                    if (data.billingStart != null && data.billingEnd != null)
                        Text("Datas: ${data.billingStart} a ${data.billingEnd}" + (data.cycleLabel?.let { " • $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall)
                    data.declaredTotalEur?.let { CheckRow("Total fatura: ${"%.2f".format(it)} €", useTotal) { v -> useTotal = v } }
                    data.taxesAndFeesEur?.let { CheckRow("Taxas/impostos (s/IVA): ${"%.2f".format(it)} €", useTaxes) { v -> useTaxes = v } }
                    data.vatTotalEur?.let { CheckRow("IVA total: ${"%.2f".format(it)} €", useVat) { v -> useVat = v } }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (useSupplier) supplier = data.supplier
                    if (usePower) powerStr = data.powerKva.toString()
                    if (useFixed) fixedTermStr = data.fixedTermPerDay.toString()
                    if (useVazio) vazioPriceStr = data.energyPriceVazio.toString()
                    if (useFv) fvPriceStr = data.energyPriceForaVazio.toString()
                    if (useConsVazio) vazioKwhStr = data.consumptionVazioKwh.toString()
                    if (useConsFv) fvKwhStr = data.consumptionForaVazioKwh.toString()
                    if (useDays) data.billingDays?.let { billingDaysStr = it.toString() }
                    if (useTotal) data.declaredTotalEur?.let { declaredTotalStr = "%.2f".format(it) }
                    if (useTaxes) data.taxesAndFeesEur?.let { taxesStr = "%.2f".format(it) }
                    if (useVat) data.vatTotalEur?.let { vatStr = "%.2f".format(it) }
                    // Sem serviços na fatura extraída: manter 0, não inventar.
                    serviceCostStr = "%.2f".format(data.serviceCostEur)
                    importedInvoice = data
                    pendingSuggestion = null
                }) { Text("Aplicar selecionados") }
            },
            dismissButton = {
                TextButton(onClick = { pendingSuggestion = null }) { Text("Cancelar") }
            }
        )
    }

    if (showHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showHistoryDialog = false },
            title = { Text("Histórico de Faturas") },
            text = {
                if (historyEntries.isEmpty()) {
                    Text("Ainda não há simulações guardadas.")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(historyEntries) { h ->
                            Text("${h.date} • ${h.supplier} (${h.powerKva} kVA): ${"%.0f".format(h.totalKwh)} kWh → ${"%.2f".format(h.monthlyCostEur)} €/mês" + if (h.bestOffer.isNotBlank()) "\nMelhor então: ${h.bestOffer} ${"%.2f".format(h.bestMonthlyCostEur)} €/mês" else "")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHistoryDialog = false }) { Text("Fechar") } }
        )
    }

    negotiationDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { negotiationDraft = null },
            title = { Text("Email de Negociação") },
            text = { Text(draft, style = MaterialTheme.typography.bodySmall) },
            confirmButton = { TextButton(onClick = { negotiationDraft = null }) { Text("Fechar") } }
        )
    }

    selectedOffer?.let { item ->
        AlertDialog(
            onDismissRequest = { selectedOffer = null },
            title = { Text("${item.offer.supplier} — ${item.offer.proposalName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Código ERSE: ${item.offer.code}")
                    Text("Ciclo: ${item.offer.cycle}")
                    Text("Termo Fixo: ${item.offer.fixedTermPerDay} €/dia")
                    Text("Vazio: ${item.offer.priceVazio} €/kWh | Fora Vazio: ${item.offer.priceForaVazio} €/kWh")
                    Text("Como se forma o preço: ${item.explanation}")
                    item.offer.catalog?.let { c ->
                        Text("Tipo: ${c.type.label} • ${c.badges.joinToString(" • ")}")
                        c.indexed?.let { Text("Fórmula indexada: ${it.formulaText.ifBlank { "alpha=${it.alpha}, adder=${it.adderEurKwh} €/kWh, perdas=${it.lossesPercent}%" }}") }
                        c.conditions.forEach { Text("Condição: ${it.description}") }
                        c.promotions.forEach { Text("Promoção: ${it.description} (${it.months ?: 12} meses; valor mensal equivalente no 1.º ano)") }
                        c.packs.forEach { Text("Pack ${if (it.mandatory) "obrigatório" else "opcional"}: ${it.name} ${"%.2f".format(it.monthlyCostEur)} €/mês ${it.description}") }
                        c.discounts.forEach { Text("Desconto: ${it.description}") }
                        Text("Proveniência: ${c.provenance.sourceName} • ${c.provenance.updatedAt} • ${c.provenance.sourceUrl}")
                        if (c.provenance.note.isNotBlank()) Text(c.provenance.note, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("Duração Contrato: ${item.offer.contractDuration.ifBlank { "Sem fidelização / N/D" }}")
                    if (item.offer.modality.isNotBlank()) {
                        Text("Condições / Promoção: ${item.offer.modality}")
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    val annual = item.differenceVsCurrentEur * 12
                    Text(
                        "Custo estimado: ${"%.2f".format(item.monthlyCostEur)} €/mês (${"%.2f".format(annual)} €/ano vs atual)",
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Para aderir: procura '${item.offer.proposalName}' no site da ${item.offer.supplier} com o teu CPE e IBAN.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        scope.launch {
                            negotiationDraft = aiService.generateNegotiationEmail(currentInvoice(), item)
                            selectedOffer = null
                        }
                    }) { Text("✉️ Negociar") }
                    TextButton(onClick = { selectedOffer = null }) { Text("Fechar") }
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Image(
                            painter = painterResource(R.drawable.ic_luzcerta_logo),
                            contentDescription = "Logotipo LuzCerta",
                            modifier = Modifier.size(36.dp)
                        )
                        Text("LuzCerta", fontWeight = FontWeight.Bold)
                    }
                },
                actions = {
                    TextButton(onClick = {
                        historyEntries = historyStore.list()
                        showHistoryDialog = true
                    }) { Text("📅") }
                    TextButton(onClick = { showChatDialog = true }) { Text("💬") }
                    TextButton(onClick = {
                        showConfigDialog = true
                        aiCoreInstalled = aiService.isAiCoreInstalled()
                        geminiNanoStatus = null
                        scope.launch { geminiNanoStatus = aiService.checkGeminiNanoStatus() }
                    }) { Text("⚙️") }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { docPicker.launch(arrayOf("application/pdf", "image/*")) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Fatura (PDF/Foto)") }
                    OutlinedButton(
                        onClick = { docPicker.launch(arrayOf("image/*")) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Foto Tarifário") }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Resumo LuzCerta" }) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Paga só a luz certa ⚡", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("Compara ERSE com fatura ou dados reais E-REDES. No Pixel usa Gemini Nano quando disponível; noutros Android mantém OCR, leitura local e introdução manual.")
                    }
                }
            }
            item {
                OutlinedButton(onClick = { eredPicker.launch(arrayOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "*/*")) },
                    modifier = Modifier.fillMaxWidth()) { Text("Importar relatório E-REDES (mensal/anual .xlsx)") }
                if (eredStatus != null) Text(eredStatus!!, style = MaterialTheme.typography.bodySmall)
            }
            eredSummary?.let { sum ->
                item { EredesCard(sum, exportPriceStr, { exportPriceStr = it }, shiftPercentStr, { shiftPercentStr = it },
                    batteryKwhStr, { batteryKwhStr = it }, evKwhStr, { evKwhStr = it },
                    vazioPriceStr.replace(",", ".").toDoubleOrNull() ?: 0.0,
                    fvPriceStr.replace(",", ".").toDoubleOrNull() ?: 0.0) }
            }
            if (ocrStatus != null) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Text(ocrStatus!!, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = supplier,
                    onValueChange = { supplier = it },
                    label = { Text("Comercializador Atual") },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExposedDropdownMenuBox(
                        expanded = powerExpanded,
                        onExpandedChange = { powerExpanded = !powerExpanded },
                        modifier = Modifier.weight(1f)
                    ) {
                        OutlinedTextField(
                            value = "$powerStr kVA",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Potência") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = powerExpanded) },
                            modifier = Modifier.menuAnchor().fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = powerExpanded,
                            onDismissRequest = { powerExpanded = false }
                        ) {
                            powerOptions.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text("$option kVA") },
                                    onClick = {
                                        powerStr = option
                                        powerExpanded = false
                                    }
                                )
                            }
                        }
                    }
                    NumberField("Termo Fixo (€/dia)", fixedTermStr, { fixedTermStr = it }, Modifier.weight(1f))
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Vazio (€/kWh)", vazioPriceStr, { vazioPriceStr = it }, Modifier.weight(1f))
                    NumberField("Fora Vazio (€/kWh)", fvPriceStr, { fvPriceStr = it }, Modifier.weight(1f))
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Consumo Vazio (kWh)", vazioKwhStr, { vazioKwhStr = it }, Modifier.weight(1f))
                    NumberField("Consumo FV (kWh)", fvKwhStr, { fvKwhStr = it }, Modifier.weight(1f))
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Total fatura € (opcional)", declaredTotalStr, { declaredTotalStr = it }, Modifier.weight(1f))
                    NumberField("Serviços €/mês", serviceCostStr, { serviceCostStr = it }, Modifier.weight(1f))
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Dias da fatura", billingDaysStr, { billingDaysStr = it }, Modifier.weight(1f))
                    NumberField("Taxas s/IVA €", taxesStr, { taxesStr = it }, Modifier.weight(1f))
                    NumberField("IVA total €", vatStr, { vatStr = it }, Modifier.weight(1f))
                }
            }
            item {
                InvoiceBreakdownCard(
                    invoice = currentInvoice(),
                    declaredTotal = declaredTotalStr.replace(",", ".").toDoubleOrNull(),
                    serviceCost = serviceCostStr.replace(",", ".").toDoubleOrNull() ?: 0.0,
                    consumptionEstimated = (eredSummary?.coveragePercent ?: 100.0) < 90.0
                )
            }
            if (eredIntervals.isNotEmpty() || importedInvoice != null) {
                item {
                    // Snapshot da fatura importada: os campos podem já ter o
                    // equivalente mensal E-REDES, que não serve para validar.
                    val inv = importedInvoice ?: currentInvoice()
                    val cross = InvoiceCrossChecker.check(inv, eredIntervals)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Validação fatura vs E-REDES", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (!cross.available) {
                                Text(cross.reason, style = MaterialTheme.typography.bodySmall)
                            } else {
                                Text("Período ${cross.start} a ${cross.end} • cobertura real ${"%.1f".format(cross.coveragePercent)}% " +
                                    "(${cross.realIntervals}/${cross.expectedIntervals} intervalos; ${cross.estimatedIntervals} estimados ignorados)")
                                Text("Fatura: ${"%.1f".format(cross.invoiceKwh)} kWh • E-REDES (só reais): ${"%.1f".format(cross.eredKwh)} kWh")
                                Text("Diferença: ${"%+.1f".format(cross.differenceKwh)} kWh (${"%+.1f".format(cross.differencePercent)}%)",
                                    fontWeight = FontWeight.SemiBold)
                                if (cross.eredVazioKwh != null) {
                                    Text("Vazio fatura ${"%.1f".format(cross.invoiceVazioKwh ?: 0.0)} vs E-REDES ${"%.1f".format(cross.eredVazioKwh)} kWh; " +
                                        "fora de vazio ${"%.1f".format(cross.invoiceForaVazioKwh ?: 0.0)} vs ${"%.1f".format(cross.eredForaVazioKwh ?: 0.0)} kWh",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                cross.periodSplitNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                Text(cross.verdict, fontWeight = FontWeight.SemiBold)
                                cross.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Incluir ofertas Gás + Luz (DUAL)", modifier = Modifier.weight(1f))
                    Switch(checked = includeDual, onCheckedChange = { includeDual = it; results = emptyList(); advice = null })
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Incluir IVA e Taxas (valor final)", modifier = Modifier.weight(1f))
                    Switch(checked = includeTaxes, onCheckedChange = { includeTaxes = it; results = emptyList(); advice = null })
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Base tarifária enriquecida", fontWeight = FontWeight.Bold)
                    Text("Recolha local na app, sem servidor: ERSE, OMIE e documentos oficiais dos comercializadores. Cache com data; atualiza ao analisar se tiver mais de 24h. Se falhar, usa cache/snapshot e, em último caso, ERSE oficial ao vivo.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { scope.launch { isLoading = true; try {
                        val loaded = catalogRepo.load(forceRefresh = true)
                        catalogStatus = "Dados: ${loaded.origin} • ${loaded.catalog.offers.size} ofertas" +
                            (loaded.warning?.let { " • $it" } ?: "")
                    } catch (e: Exception) { errorMsg = "Não foi possível atualizar agora; a comparação continua com cache/snapshot/ERSE." }; isLoading = false } },
                        enabled = !isLoading) { Text("Atualizar dados agora (recolha local)") }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(typeFilter == null, { typeFilter = null }, label = { Text("Todos") })
                        FilterChip(typeFilter == TariffType.FIXED, { typeFilter = TariffType.FIXED }, label = { Text("Fixo") })
                        FilterChip(typeFilter == TariffType.INDEXED_AVERAGE, { typeFilter = TariffType.INDEXED_AVERAGE }, label = { Text("Index. média") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(typeFilter == TariffType.INDEXED_QUARTER_HOURLY, { typeFilter = TariffType.INDEXED_QUARTER_HOURLY }, label = { Text("Index. quarto-horário") })
                        FilterChip(hideLoyalty, { hideLoyalty = !hideLoyalty }, label = { Text("Sem fidelização") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(hideConditional, { hideConditional = !hideConditional }, label = { Text("Sem condicionadas") })
                        FilterChip(hideNewCustomers, { hideNewCustomers = !hideNewCustomers }, label = { Text("Sem só novos") })
                        FilterChip(hidePacks, { hidePacks = !hidePacks }, label = { Text("Sem packs") })
                    }
                    catalogStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
            item {
                Button(
                    onClick = {
                        scope.launch {
                            isLoading = true
                            errorMsg = null
                            try {
                                val rawInvoice = currentInvoice()
                                // Ranking mensal de 30 dias: fatura de N dias
                                // entra com kWh normalizados (E-REDES já é mensal).
                                val invoice = TariffCalculator.normalizedForRanking(
                                    rawInvoice, consumptionFromEredes(rawInvoice))
                                if (invoice.consumptionVazioKwh + invoice.consumptionForaVazioKwh <= 0 ||
                                    invoice.fixedTermPerDay < 0 || invoice.energyPriceVazio < 0 ||
                                    invoice.energyPriceForaVazio < 0 || invoice.consumptionVazioKwh < 0 ||
                                    invoice.consumptionForaVazioKwh < 0) {
                                    errorMsg = "Preenche consumos (>0 kWh) e preços válidos antes de comparar."
                                    isLoading = false
                                    return@launch
                                }
                                val loaded = catalogRepo.loadForComparison()
                                val filters = CatalogFilters(
                                    types = typeFilter?.let { setOf(it) } ?: TariffType.entries.toSet(),
                                    hideLoyalty = hideLoyalty, hideConditional = hideConditional,
                                    hideNewCustomers = hideNewCustomers, hidePacks = hidePacks)
                                val filteredCatalog = loaded.catalog.copy(offers = loaded.catalog.offers.filter {
                                    (includeDual || it.supplyType == "ELE") && filters.accepts(it) })
                                val needsOmie = filteredCatalog.offers.any { it.type != TariffType.FIXED && it.indexed?.omieReferenceEurMwh == null }
                                // OMIE falhar nunca bloqueia: indexadas sem referência são excluídas.
                                val omie = if (needsOmie) runCatching { omieRepo.recent(30) }.getOrNull() else null
                                catalogStatus = "Catálogo ${loaded.catalog.catalogVersion} (${loaded.origin}) • ${filteredCatalog.offers.size}/${loaded.catalog.offers.size} ofertas após filtros • fonte: ${loaded.catalog.provenance.sourceName} ${loaded.catalog.provenance.updatedAt}" +
                                    (loaded.diff?.let { " • diff: +${it.added.size} -${it.removed.size} ~${it.changed.size}" } ?: "") +
                                    (omie?.let { " • OMIE PT média ${"%.1f".format(it.averageEurMwh)} €/MWh (${it.days} dias, ${it.firstDate} a ${it.lastDate})" } ?: "") +
                                    (loaded.warning?.let { " • $it" } ?: "")
                                val compared = TariffCalculator.compareCatalog(invoice, filteredCatalog, omie,
                                    eredSummary?.hourlyAverageKw ?: emptyList(), includeTaxes = includeTaxes).take(10)
                                results = compared
                                if (compared.isEmpty()) {
                                    // Estado vazio explícito: sem advice contraditório
                                    // ("ainda sem comparação") nem histórico vazio.
                                    advice = null
                                    alertMsg = null
                                    errorMsg = "Sem ofertas para comparar com estes filtros/potência" +
                                        (if (needsOmie && omie == null)
                                            " e sem OMIE disponível para as indexadas" else "") +
                                        ". Alarga os filtros ou confirma a potência (${invoice.powerKva} kVA)."
                                    isLoading = false
                                    return@launch
                                }
                                advice = aiService.generateAdvice(invoice, compared, rankingBasis(invoice))
                                val curCost = TariffCalculator.calculateMonthlyCost(
                                    invoice.fixedTermPerDay, invoice.energyPriceVazio,
                                    invoice.energyPriceForaVazio, invoice.consumptionVazioKwh,
                                    invoice.consumptionForaVazioKwh,
                                    powerKva = invoice.powerKva,
                                    includeTaxes = includeTaxes
                                )
                                val prevBest = historyStore.list().firstOrNull()?.bestMonthlyCostEur ?: 0.0
                                val best = compared.firstOrNull()
                                alertMsg = when {
                                    best != null && best.differenceVsCurrentEur < -5.0 ->
                                        "🔔 Alerta: poupança potencial de ${"%.2f".format(-best.differenceVsCurrentEur)} €/mês (${"%.0f".format(-best.differenceVsCurrentEur * 12)} €/ano)."
                                    best != null && prevBest > 0 && best.monthlyCostEur < prevBest - 2.0 ->
                                        "🔔 Alerta: melhor oferta baixou ${"%.2f".format(prevBest - best.monthlyCostEur)} €/mês desde a última comparação guardada."
                                    else -> null
                                }
                                historyStore.save(invoice, curCost,
                                    best?.let { "${it.offer.supplier} ${it.offer.proposalName}" } ?: "",
                                    best?.monthlyCostEur ?: 0.0)
                            } catch (e: Exception) {
                                errorMsg = "Erro: " + (e.message ?: "falha inesperada")
                                    .replace(Regex("\\s+"), " ").take(240)
                            }
                            isLoading = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isLoading
                ) {
                    Text(if (isLoading) "A analisar..." else "Comparar ofertas")
                }
            }

            if (errorMsg != null) {
                item { Text(errorMsg!!, color = MaterialTheme.colorScheme.error) }
            }

            if (auditAlerts.isNotEmpty()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1), contentColor = Color(0xFF17202B))) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Auditoria da Fatura", fontWeight = FontWeight.Bold)
                            auditAlerts.forEach { alert -> Text(alert, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }

            if (alertMsg != null) {
                item { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Text(alertMsg!!, Modifier.padding(12.dp), fontWeight = FontWeight.Bold) } }
            }
            if (results.isEmpty() && !isLoading) {
                item { Card(modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) {
                    Text("Ainda sem comparação", fontWeight = FontWeight.Bold)
                    Text("Importa fatura/E-REDES ou preenche os campos e toca em Comparar ofertas.")
                } } }
            }
            if (advice != null) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(Modifier.padding(12.dp)) {
                            val badge = if (advice!!.poweredByGeminiNano) "Análise IA local (validada)" else "Análise calculada (fallback local)"
                            Text(badge, fontWeight = FontWeight.Bold)
                            Text(
                                if (advice!!.poweredByGeminiNano) "Motivo: ${advice!!.diagnosticMessage}"
                                else "Motivo do fallback: ${advice!!.diagnosticMessage}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(advice!!.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            if (results.isNotEmpty()) {
                item {
                    // Mesma normalização do ranking, para o cartão da fatura
                    // atual não contradizer advice/diferenças.
                    val rawInv = currentInvoice()
                    val inv = TariffCalculator.normalizedForRanking(
                        rawInv, consumptionFromEredes(rawInv))
                    val curCost = TariffCalculator.calculateMonthlyCost(
                        inv.fixedTermPerDay,
                        inv.energyPriceVazio,
                        inv.energyPriceForaVazio,
                        inv.consumptionVazioKwh,
                        inv.consumptionForaVazioKwh,
                        powerKva = inv.powerKva,
                        includeTaxes = includeTaxes
                    )
                    val taxLabel = if (includeTaxes) "c/ IVA e taxas" else "s/ IVA"
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                        Text(
                            text = "Fatura atual estimada (30 dias, $taxLabel): ${"%.2f".format(curCost)} €/mês",
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            items(results) { item ->
                val isCheaper = item.differenceVsCurrentEur < 0
                val cardBg = if (isCheaper) Color(0xFFE8F5E9) else Color(0xFFFFEBEE)
                val cardContent = Color(0xFF17202B) // texto escuro sobre fundo claro, também no tema escuro
                val diffColor = if (isCheaper) Color(0xFF1B5E20) else Color(0xFFB71C1C)
                Card(
                    colors = CardDefaults.cardColors(containerColor = cardBg, contentColor = cardContent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedOffer = item }
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${item.offer.supplier} — ${item.offer.proposalName}", fontWeight = FontWeight.Bold, color = cardContent)
                        val diffSign = if (item.differenceVsCurrentEur >= 0) "+" else ""
                        Text(
                            text = "${"%.2f".format(item.monthlyCostEur)} €/mês ($diffSign${"%.2f".format(item.differenceVsCurrentEur)} €) • ${item.offer.cycle}",
                            color = diffColor,
                            fontWeight = FontWeight.SemiBold
                        )
                        item.offer.catalog?.let { c ->
                            Text(c.badges.joinToString(" • "), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = cardContent)
                            Text("Fonte: ${c.provenance.sourceName} ${c.provenance.updatedAt}", style = MaterialTheme.typography.bodySmall, color = cardContent)
                        }
                        Text(item.explanation, style = MaterialTheme.typography.bodySmall, color = cardContent)
                        Text("Toca para ver detalhes e condições", style = MaterialTheme.typography.bodySmall, color = cardContent)
                    }
                }
            }

            item {
                Text(
                    text = "Fontes públicas originais: ERSE, OMIE e comercializadores; confirma condições na fonte de cada oferta.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = modifier
    )
}

@Composable
private fun EredesCard(
    sum: EredesSummary,
    exportPrice: String, onExportPrice: (String) -> Unit,
    shiftPercent: String, onShiftPercent: (String) -> Unit,
    batteryKwh: String, onBatteryKwh: (String) -> Unit,
    evKwh: String, onEvKwh: (String) -> Unit,
    vazioPrice: Double, fvPrice: Double
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Dados reais E-REDES", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (sum.realIntervals == 0) {
                Text("Sem intervalos reais neste ficheiro. Valores estimados foram ignorados.", color = MaterialTheme.colorScheme.error)
                return@Column
            }
            Text("${sum.firstDate} a ${sum.lastDate} • cobertura real ${"%.1f".format(sum.coveragePercent)}% (${sum.realIntervals}/${sum.totalIntervals} intervalos)")
            if (sum.coveragePercent < 90) Text("⚠️ Cobertura incompleta: mensal equivalente é extrapolação só dos intervalos reais.", color = MaterialTheme.colorScheme.error)
            Text("Consumo real ${"%.1f".format(sum.consumptionKwh)} kWh • Injeção real ${"%.1f".format(sum.injectionKwh)} kWh")
            Text("Repartição estimada ciclo diário: Vazio ${"%.1f".format(sum.vazioKwh)} • Fora vazio ${"%.1f".format(sum.foraVazioKwh)} (Ponta ${"%.1f".format(sum.pontaKwh)}, Cheia ${"%.1f".format(sum.cheiaKwh)}) kWh")
            Text("Equivalente mensal: Vazio ${"%.0f".format(sum.monthlyVazioKwh)} • Fora vazio ${"%.0f".format(sum.monthlyForaVazioKwh)} • Injeção ${"%.0f".format(sum.monthlyInjectionKwh)} kWh")
            Text("Autoconsumo total não é calculável só com injeção (falta produção solar total); mostramos apenas excedente exportado.")
            HorizontalDivider()
            Text("Potência e picos", fontWeight = FontWeight.Bold)
            Text("Máximo ${"%.3f".format(sum.maxKw)} kW • p99 ${"%.3f".format(sum.p99Kw)} • p95 ${"%.3f".format(sum.p95Kw)} kW")
            Text("Intervalos >4,6 kW: ${sum.peakCountAbove46} • >5,75 kW: ${sum.peakCountAbove575}")
            Text(sum.recommendationNote)
            sum.topPeaks.take(3).forEach { Text("Pico ${it.date} ${it.endTime}: ${"%.3f".format(it.consumptionKw ?: 0.0)} kW", style = MaterialTheme.typography.bodySmall) }
            HorizontalDivider()
            Text("Consumo diário real (kWh)", fontWeight = FontWeight.Bold)
            BarChart(sum.dailyConsumption.takeLast(31).map { it.second }, Color(0xFF0284C7), "Gráfico de consumo diário")
            Text("Injeção diária real (kWh)", fontWeight = FontWeight.Bold)
            BarChart(sum.dailyInjection.takeLast(31).map { it.second }, Color(0xFFF59E0B), "Gráfico de injeção diária")
            Text("Perfil horário médio (kW)", fontWeight = FontWeight.Bold)
            BarChart(sum.hourlyAverageKw, Color(0xFF7C3AED), "Gráfico do perfil horário médio")
            HorizontalDivider()
            Text("Simulações (pressupostos teus)", fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Preço injeção €/kWh", exportPrice, onExportPrice, Modifier.weight(1f))
                NumberField("Deslocar % injeção", shiftPercent, onShiftPercent, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Bateria kWh", batteryKwh, onBatteryKwh, Modifier.weight(1f))
                NumberField("VE kWh/mês", evKwh, onEvKwh, Modifier.weight(1f))
            }
            val exportP = exportPrice.replace(",", ".").toDoubleOrNull() ?: 0.0
            val importP = if (fvPrice > 0) fvPrice else vazioPrice
            listOf(
                EnergySimulations.shiftLoad(sum.monthlyInjectionKwh, shiftPercent.replace(",", ".").toDoubleOrNull() ?: 0.0, importP, exportP),
                EnergySimulations.battery(sum.monthlyInjectionKwh, batteryKwh.replace(",", ".").toDoubleOrNull() ?: 0.0, 90.0, importP, exportP),
                EnergySimulations.ev(evKwh.replace(",", ".").toDoubleOrNull() ?: 0.0, vazioPrice, fvPrice)
            ).forEach {
                Text("${it.title}: até ${"%.2f".format(it.monthlySavingEur)} €/mês", fontWeight = FontWeight.SemiBold)
                Text(it.note, style = MaterialTheme.typography.bodySmall)
            }
            if (importP <= 0) Text("Preenche preços da fatura para valorizar simulações solares/bateria.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun BarChart(values: List<Double>, color: Color, description: String) {
    if (values.isEmpty() || values.all { it <= 0 }) {
        Text("Sem dados reais para gráfico.", style = MaterialTheme.typography.bodySmall); return
    }
    val max = values.max().coerceAtLeast(0.001)
    Canvas(Modifier.fillMaxWidth().height(110.dp).semantics { contentDescription = "$description. Máximo ${"%.2f".format(max)}" }) {
        val gap = 2f
        val barW = (size.width - gap * (values.size - 1)) / values.size
        values.forEachIndexed { i, v ->
            val h = (v / max).toFloat() * size.height
            drawRect(color, topLeft = Offset(i * (barW + gap), size.height - h), size = Size(barW.coerceAtLeast(1f), h))
        }
        drawLine(Color.Gray, Offset(0f, size.height - 1f), Offset(size.width, size.height - 1f), strokeWidth = 1f)
    }
    Text("Máx. ${"%.2f".format(max)}", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun InvoiceBreakdownCard(invoice: InvoiceData, declaredTotal: Double?, serviceCost: Double, consumptionEstimated: Boolean) {
    val days = invoice.billingDays?.takeIf { it in 1..366 } ?: 30
    val b = InvoiceBreakdownCalculator.calculate(invoice, days = days, declaredTotalEur = declaredTotal,
        monthlyServiceCostEur = serviceCost, consumptionEstimated = consumptionEstimated,
        actualTaxesAndFeesEur = invoice.taxesAndFeesEur, actualVatEur = invoice.vatTotalEur)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Análise da fatura", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            val hasValidInvoice = invoice.consumptionVazioKwh + invoice.consumptionForaVazioKwh > 0 &&
                invoice.fixedTermPerDay > 0 && invoice.energyPriceForaVazio > 0 &&
                (invoice.cycle == CountingCycle.SIMPLES || invoice.energyPriceVazio > 0)
            if (!hasValidInvoice) {
                Text("Sem fatura para analisar")
                Text("Importa uma fatura ou preenche consumos, termo fixo e preços. Até lá não mostramos valores estimados.", style = MaterialTheme.typography.bodySmall)
                return@Column
            }
            Text("Total calculado: ${"%.2f".format(b.calculatedTotalEur)} €/$days dias", fontWeight = FontWeight.Bold)
            Text("Energia, potência, serviços e taxas sem IVA; IVA em linha separada.", style = MaterialTheme.typography.bodySmall)
            if (b.declaredTotalEur != null) {
                Text("Total declarado: ${"%.2f".format(b.declaredTotalEur)} € • Diferença: ${"%.2f".format(b.reconciliationDifferenceEur ?: 0.0)} €")
            }
            // Três leituras, sem dupla contagem: a barra só tem fixo+variável;
            // o IVA total é um memo já incluído nos dois, repartido entre eles.
            Text("Fixo vs variável (com IVA)", fontWeight = FontWeight.Bold)
            Canvas(Modifier.fillMaxWidth().height(22.dp).semantics {
                contentDescription = "Fixo ${"%.0f".format(b.fixedPercent)}%, variável ${"%.0f".format(b.variablePercent)}%"
            }) {
                val fixedW = (b.fixedPercent / 100.0).toFloat() * size.width
                drawRect(Color(0xFFF59E0B), topLeft = Offset(0f, 0f), size = Size(fixedW, size.height))
                drawRect(Color(0xFF0284C7), topLeft = Offset(fixedW, 0f), size = Size(size.width - fixedW, size.height))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Text("■ Inevitável / fixo c/IVA\npotência + taxas + serviços + IVA respetivo",
                    color = Color(0xFFF59E0B), modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text("${"%.2f".format(b.fixedEur)} € • ${"%.1f".format(b.fixedPercent)}%",
                    fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, textAlign = TextAlign.End)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Text("■ Variável energia c/IVA\nenergia + IVA da energia",
                    color = Color(0xFF0284C7), modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text("${"%.2f".format(b.variableEur)} € • ${"%.1f".format(b.variablePercent)}%",
                    fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, textAlign = TextAlign.End)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Text("IVA total (já incluído acima, repartido entre fixo e variável" +
                    (if (b.vatSplitEstimated) "; repartição estimada" else "") + ")",
                    modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
                Text("${"%.2f".format(b.vatTotalEur)} €",
                    fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, textAlign = TextAlign.End)
            }
            HorizontalDivider()
            val colors = listOf(Color(0xFF0284C7), Color(0xFFF59E0B), Color(0xFF7C3AED),
                Color(0xFFDC2626), Color(0xFF059669), Color(0xFF64748B))
            Canvas(Modifier.fillMaxWidth().height(28.dp).semantics {
                contentDescription = "Gráfico de pesos da fatura: " + b.slices.joinToString { "${it.label} ${"%.0f".format(it.percent)}%" }
            }) {
                var x = 0f
                b.slices.forEachIndexed { i, slice ->
                    val w = (slice.percent / 100.0).toFloat() * size.width
                    drawRect(colors[i % colors.size], topLeft = Offset(x, 0f), size = Size(w, size.height))
                    x += w
                }
            }
            b.slices.forEachIndexed { i, slice ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    // O rótulo ocupa apenas o espaço restante e pode quebrar em
                    // várias linhas; nunca empurra o valor para fora do cartão.
                    Text(
                        "■ ${slice.label}" + if (slice.estimated) " (estimado)" else "",
                        color = colors[i % colors.size],
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    // Valor reservado e sempre numa linha, mesmo em ecrãs estreitos
                    // ou com fonte do sistema ampliada.
                    Text(
                        "${"%.2f".format(slice.eur)} € • ${"%.1f".format(slice.percent)}%",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        textAlign = TextAlign.End
                    )
                }
            }
            b.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        }
    }
}
