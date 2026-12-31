package pt.mafarricos.luzcerta.ai

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream

enum class AiEngine { GEMINI_NANO, GEMMA_LOCAL }

class LocalLlmManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("luzcerta_ai", Context.MODE_PRIVATE)
    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
    private val modelFile = File(modelsDir, "gemma_local.litertlm")
    private val inferenceMutex = Mutex()

    var selectedEngine: AiEngine
        get() = runCatching {
            AiEngine.valueOf(prefs.getString("engine", AiEngine.GEMINI_NANO.name) ?: AiEngine.GEMINI_NANO.name)
        }.getOrDefault(AiEngine.GEMINI_NANO)
        set(value) = prefs.edit().putString("engine", value.name).apply()

    fun isGemmaDownloaded(): Boolean = modelFile.exists() && modelFile.length() > 1_000_000L

    // ---- Safe mode Gemma ----
    // Marker síncrono (commit) antes de qualquer inferência nativa: se o
    // processo morrer (crash nativo não apanhável), no arranque seguinte o
    // marker denuncia-o, o Gemma fica FAILED/desativado e nunca volta a
    // arrancar sozinho. Marker só guarda etapa+timestamp, sem dados.
    private val crashMarker = File(modelsDir, "gemma_running.marker")

    var gemmaTestState: GemmaTestState
        get() = runCatching {
            GemmaTestState.valueOf(prefs.getString("gemma_test_state", GemmaTestState.UNTESTED.name)!!)
        }.getOrDefault(GemmaTestState.UNTESTED)
        private set(value) = prefs.edit().putString("gemma_test_state", value.name).commit().let { }

    private fun appVersionCode(): Long = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }.getOrDefault(0L)

    private fun currentFingerprint(): String = GemmaModelPolicy.fingerprint(
        gemmaOriginalFileName(), modelFile.length(), modelFile.lastModified(), appVersionCode())

    /**
     * True se o teste passou para ESTE ficheiro, nesta versão da app, e não
     * há crash marker por consumir. O marker bloqueia o gate mesmo antes de
     * consumeCrashMarker() correr no arranque.
     */
    fun gemmaTestPassed(): Boolean =
        gemmaTestState == GemmaTestState.PASSED && !crashMarker.exists() &&
            prefs.getString("gemma_test_fingerprint", null) == currentFingerprint()

    fun gemmaUsableAutomatically(): Boolean = GemmaModelPolicy.canUseAutomatically(
        selectedEngine == AiEngine.GEMMA_LOCAL, isGemmaDownloaded(),
        if (gemmaTestPassed()) GemmaTestState.PASSED else gemmaTestState,
        crashMarkerPresent = crashMarker.exists())

    /** Falha em fluxo automático despromove: sem isto, cada PDF/análise repetia o Engine que falhou. */
    private fun demoteAfterAutomaticFailure(reason: String) {
        runCatching {
            gemmaTestState = GemmaTestState.FAILED
            if (selectedEngine == AiEngine.GEMMA_LOCAL) selectedEngine = AiEngine.GEMINI_NANO
        }
        Log.w("LuzCertaAI", "gemma_demoted reason=$reason safe_mode=on")
    }

    /**
     * Chamar no arranque: se ficou marker, a sessão anterior morreu durante
     * inferência Gemma. Desativa e devolve descrição segura p/ mostrar ao utilizador.
     */
    fun consumeCrashMarker(): String? {
        if (!crashMarker.exists()) return null
        val stage = runCatching { crashMarker.readText().substringBefore('|') }.getOrDefault("inferência")
        crashMarker.delete()
        gemmaTestState = GemmaTestState.FAILED
        if (selectedEngine == AiEngine.GEMMA_LOCAL) selectedEngine = AiEngine.GEMINI_NANO
        Log.w("LuzCertaAI", "gemma_crash_marker stage=$stage safe_mode=on")
        return "A app fechou durante $stage do Gemma. Safe mode ativo: Gemma desativado, a usar Gemini Nano/leitura local. Podes testar o modelo isoladamente nas definições de IA."
    }

    fun disableGemma() { selectedEngine = AiEngine.GEMINI_NANO }
    fun gemmaSizeMb(): Long = if (modelFile.exists()) modelFile.length() / (1024 * 1024) else 0L
    fun gemmaOriginalFileName(): String? = prefs.getString("gemma_file_name", null)

    fun clearGemmaModel(): Boolean {
        val deleted = if (modelFile.exists()) modelFile.delete() else true
        crashMarker.delete()
        gemmaTestState = GemmaTestState.UNTESTED
        prefs.edit().remove("gemma_file_name").remove("gemma_test_fingerprint").apply()
        if (selectedEngine == AiEngine.GEMMA_LOCAL) selectedEngine = AiEngine.GEMINI_NANO
        return deleted
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    suspend fun importModelFromUri(uri: Uri): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = queryDisplayName(uri)
            require(displayName.isNullOrBlank() || displayName.endsWith(".litertlm", true)) {
                "Ficheiro tem de ser .litertlm"
            }
            val tmp = File(modelsDir, "gemma_local.tmp")
            val backup = File(modelsDir, "gemma_local.bak")
            try {
                if (tmp.exists()) tmp.delete()
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmp).use { output ->
                        input.copyTo(output, 1024 * 1024)
                        output.fd.sync()
                    }
                } ?: error("Não foi possível ler o ficheiro do modelo")
                require(tmp.length() > 1_000_000L) { "Ficheiro de modelo inválido ou incompleto" }
                require(modelsDir.usableSpace > 64L * 1024 * 1024) { "Sem espaço livre suficiente" }
                if (backup.exists()) backup.delete()
                if (modelFile.exists() && !modelFile.renameTo(backup)) error("Não foi possível substituir o modelo")
                if (!tmp.renameTo(modelFile)) {
                    if (backup.exists()) backup.renameTo(modelFile)
                    error("Não foi possível guardar o modelo")
                }
                if (backup.exists()) backup.delete()
            } finally { if (tmp.exists()) tmp.delete() }
            prefs.edit().putString("gemma_file_name", displayName)
                .remove("gemma_test_fingerprint").apply()
            // Safe mode: importar NÃO ativa; só após "Testar modelo" passar.
            gemmaTestState = GemmaTestState.UNTESTED
            selectedEngine = AiEngine.GEMINI_NANO
            gemmaSizeMb()
        }
    }

    /** Teste isolado mínimo; só isto pode correr Gemma sem teste prévio aprovado. */
    suspend fun testGemmaModel(): Result<String> {
        if (!isGemmaDownloaded()) return Result.failure(IllegalStateException("Modelo não importado"))
        // Fingerprint ANTES: importar/remover durante o teste não pode fazer
        // o modelo novo herdar a aprovação do modelo que foi testado.
        val fingerprintAtStart = currentFingerprint()
        gemmaTestState = GemmaTestState.TESTING
        return try {
            val out = generateWithGemmaInternal("Responde apenas: OK", stage = "teste do modelo")
            when {
                !GemmaModelPolicy.approvalStillValid(fingerprintAtStart, currentFingerprint()) -> {
                    gemmaTestState = GemmaTestState.UNTESTED
                    Result.failure(IllegalStateException("Modelo mudou durante o teste; testa novamente"))
                }
                out.isNullOrBlank() -> {
                    gemmaTestState = GemmaTestState.FAILED
                    Result.failure(IllegalStateException("Resposta vazia no teste"))
                }
                else -> {
                    prefs.edit().putString("gemma_test_fingerprint", fingerprintAtStart).commit()
                    gemmaTestState = GemmaTestState.PASSED
                    Log.i("LuzCertaAI", "gemma_test=passed")
                    Result.success(out.take(40))
                }
            }
        } catch (t: Throwable) {
            // Se o modelo mudou entretanto, o estado já é UNTESTED do novo; não sobrepor FAILED.
            if (GemmaModelPolicy.approvalStillValid(fingerprintAtStart, currentFingerprint())) {
                gemmaTestState = GemmaTestState.FAILED
                if (selectedEngine == AiEngine.GEMMA_LOCAL) selectedEngine = AiEngine.GEMINI_NANO
            } else gemmaTestState = GemmaTestState.UNTESTED
            val msg = t.message?.replace('\n', ' ')?.take(600).orEmpty()
            Log.w("LuzCertaAI", "gemma_test=failed type=${t.javaClass.simpleName} msg=$msg")
            Result.failure(t)
        }
    }

    suspend fun generateWithGemma(prompt: String): String? {
        // Safe mode: fluxos automáticos (PDF/análise/chat) nunca arrancam
        // Gemma sem teste isolado aprovado para este ficheiro.
        if (!gemmaTestPassed()) {
            Log.w("LuzCertaAI", "gemma_blocked_safe_mode state=${gemmaTestState.name}")
            return null
        }
        return try {
            val out = withTimeoutOrNull(GemmaModelPolicy.AUTOMATIC_TIMEOUT_MS) {
                generateWithGemmaInternal(prompt, stage = "inferência")
            }
            if (out.isNullOrBlank()) {
                // Timeout/resposta vazia: despromover p/ os retries seguintes
                // (análise tenta até 4 prompts) irem para Nano, não repetir Engine.
                demoteAfterAutomaticFailure(if (out == null) "timeout_or_missing" else "empty_output")
                null
            } else out
        } catch (t: CancellationException) {
            throw t // cancelamento do utilizador/scope não despromove
        } catch (t: Throwable) {
            demoteAfterAutomaticFailure("error_${t.javaClass.simpleName}")
            throw t
        }
    }

    private suspend fun generateWithGemmaInternal(prompt: String, stage: String): String? = inferenceMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!isGemmaDownloaded()) return@withContext null
            // Marker síncrono antes de tocar no motor nativo. Se não der para
            // gravar, NÃO correr: sem marker, um crash nativo não despromovia
            // e o próximo PDF repetia o crash em loop.
            FileOutputStream(crashMarker).use { out ->
                out.write("$stage|${System.currentTimeMillis()}".toByteArray())
                out.fd.sync()
            }
            try {
            val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else null
            val kind = GemmaModelPolicy.backendFor(gemmaOriginalFileName(), soc, modelFile.length())
            val backend = when (kind) {
                GemmaBackendKind.GOOGLE_TENSOR_NPU ->
                    Backend.NPU(nativeLibraryDir = context.applicationInfo.nativeLibraryDir)
                GemmaBackendKind.CPU -> Backend.CPU()
            }
            Log.i("LuzCertaAI", "gemma_backend=${kind.name} soc=${soc.orEmpty()} file=${gemmaOriginalFileName().orEmpty()} sizeMb=${modelFile.length() / (1024 * 1024)} max_tokens=${GemmaModelPolicy.MAX_NUM_TOKENS}")
            val config = EngineConfig(
                modelPath = modelFile.absolutePath,
                backend = backend,
                maxNumTokens = GemmaModelPolicy.MAX_NUM_TOKENS,
                cacheDir = File(context.cacheDir, "litertlm").apply { mkdirs() }.absolutePath
            )
            Engine(config).use { engine ->
                engine.initialize()
                val conversationConfig = ConversationConfig(
                    samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0)
                )
                engine.createConversation(conversationConfig).use { conversation ->
                    val chunks = conversation.sendMessageAsync(
                        GemmaModelPolicy.boundedPrompt(prompt)
                    ).toList()
                    GemmaModelPolicy.boundedOutput(chunks.joinToString("")).trim().ifBlank { null }
                }
            }
            } finally {
                // Só limpa se sobrevivemos; crash nativo deixa o marker.
                crashMarker.delete()
            }
        }
    }
}
