package pt.mafarricos.luzcerta.ai

enum class GemmaBackendKind { CPU, GOOGLE_TENSOR_NPU }

/** Safe mode: Gemma só entra em fluxos automáticos (PDF/análise) após teste isolado OK. */
enum class GemmaTestState { UNTESTED, TESTING, PASSED, FAILED }

object GemmaModelPolicy {
    const val MAX_NUM_TOKENS = 2048
    const val MAX_PROMPT_CHARS = 2400
    const val MAX_OUTPUT_CHARS = 4096

    fun backendFor(originalFileName: String?, socModel: String?, sizeBytes: Long): GemmaBackendKind {
        val name = originalFileName.orEmpty().lowercase()
        val soc = socModel.orEmpty().lowercase().replace(' ', '_')
        val tensorModel = "google_tensor" in name || "tensor_g5" in name || "tensor_g6" in name
        // Modelos importados antes de guardarmos o nome original: no Pixel
        // Tensor G5/G6, um bundle E2B desta dimensão é o compilado p/ NPU.
        val legacyTensorBundle = originalFileName.isNullOrBlank() &&
            (soc.contains("tensor_g5") || soc.contains("tensor_g6")) && sizeBytes >= 1_500_000_000L
        return if (tensorModel || legacyTensorBundle) GemmaBackendKind.GOOGLE_TENSOR_NPU
        else GemmaBackendKind.CPU
    }

    fun canUseAutomatically(
        selected: Boolean, downloaded: Boolean, state: GemmaTestState,
        crashMarkerPresent: Boolean = false
    ): Boolean =
        selected && downloaded && state == GemmaTestState.PASSED && !crashMarkerPresent

    /**
     * Identidade do que foi testado: ficheiro + versão da app. Trocar de
     * modelo OU atualizar a APK (runtime LiteRT/backend podem mudar)
     * invalida o teste anterior; PDF continua via Nano até retestar.
     */
    fun fingerprint(fileName: String?, sizeBytes: Long, lastModified: Long, appVersionCode: Long): String =
        "v$appVersionCode|${fileName.orEmpty()}|$sizeBytes|$lastModified"

    /** Aprovação do teste só vale se o modelo não mudou durante o teste. */
    fun approvalStillValid(fingerprintAtTestStart: String, currentFingerprint: String): Boolean =
        fingerprintAtTestStart.isNotBlank() && fingerprintAtTestStart == currentFingerprint

    /** Timeout da inferência automática (< timeout do chamador, p/ despromover antes de retry). */
    const val AUTOMATIC_TIMEOUT_MS = 55_000L

    fun boundedPrompt(prompt: String): String = prompt.take(MAX_PROMPT_CHARS)
    fun boundedOutput(text: String): String = text.take(MAX_OUTPUT_CHARS)
}
