package pt.mafarricos.luzcerta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.mafarricos.luzcerta.ai.GemmaBackendKind
import pt.mafarricos.luzcerta.ai.GemmaModelPolicy
import pt.mafarricos.luzcerta.ai.GemmaTestState

class GemmaModelPolicyTest {
    @Test fun tensorBundleUsesNpu() {
        assertEquals(GemmaBackendKind.GOOGLE_TENSOR_NPU,
            GemmaModelPolicy.backendFor("gemma-4-E2B-it_Google_Tensor_G6.litertlm", "Tensor_G6", 2_700_000_000))
    }
    @Test fun legacyLargeBundleOnTensorUsesNpu() {
        assertEquals(GemmaBackendKind.GOOGLE_TENSOR_NPU,
            GemmaModelPolicy.backendFor(null, "Tensor_G6", 2_700_000_000))
    }
    @Test fun genericBundleUsesCpu() {
        assertEquals(GemmaBackendKind.CPU,
            GemmaModelPolicy.backendFor("gemma-4-E2B-it.litertlm", "Tensor_G6", 2_700_000_000))
    }
    @Test fun promptAndOutputBounded() {
        assertEquals(GemmaModelPolicy.MAX_PROMPT_CHARS, GemmaModelPolicy.boundedPrompt("x".repeat(9999)).length)
        assertEquals(GemmaModelPolicy.MAX_OUTPUT_CHARS, GemmaModelPolicy.boundedOutput("x".repeat(9999)).length)
    }

    @Test fun safeModeBlocksUntestedAndFailed() {
        assertFalse(GemmaModelPolicy.canUseAutomatically(true, true, GemmaTestState.UNTESTED))
        assertFalse(GemmaModelPolicy.canUseAutomatically(true, true, GemmaTestState.TESTING))
        assertFalse(GemmaModelPolicy.canUseAutomatically(true, true, GemmaTestState.FAILED))
        assertTrue(GemmaModelPolicy.canUseAutomatically(true, true, GemmaTestState.PASSED))
        assertFalse(GemmaModelPolicy.canUseAutomatically(false, true, GemmaTestState.PASSED))
        assertFalse(GemmaModelPolicy.canUseAutomatically(true, false, GemmaTestState.PASSED))
    }
    @Test fun fingerprintChangesWithFile() {
        val a = GemmaModelPolicy.fingerprint("m.litertlm", 100, 1, 23)
        assertTrue(a != GemmaModelPolicy.fingerprint("m.litertlm", 101, 1, 23))
        assertTrue(a != GemmaModelPolicy.fingerprint("outro.litertlm", 100, 1, 23))
        assertTrue(a != GemmaModelPolicy.fingerprint("m.litertlm", 100, 2, 23))
    }
    @Test fun fingerprintChangesWithAppVersion() {
        // Update da APK invalida aprovação: runtime/backend podem ter mudado.
        assertTrue(GemmaModelPolicy.fingerprint("m.litertlm", 100, 1, 23) !=
            GemmaModelPolicy.fingerprint("m.litertlm", 100, 1, 24))
    }
    @Test fun crashMarkerBlocksEvenWhenPassed() {
        assertFalse(GemmaModelPolicy.canUseAutomatically(
            true, true, GemmaTestState.PASSED, crashMarkerPresent = true))
    }
    @Test fun approvalDoesNotTransferToModelSwappedDuringTest() {
        val tested = GemmaModelPolicy.fingerprint("a.litertlm", 100, 1, 24)
        assertTrue(GemmaModelPolicy.approvalStillValid(tested, tested))
        assertFalse(GemmaModelPolicy.approvalStillValid(tested,
            GemmaModelPolicy.fingerprint("b.litertlm", 200, 2, 24)))
        // Modelo removido durante o teste (ficheiro ausente) também não aprova.
        assertFalse(GemmaModelPolicy.approvalStillValid(tested,
            GemmaModelPolicy.fingerprint(null, 0, 0, 24)))
        assertFalse(GemmaModelPolicy.approvalStillValid("", ""))
    }
}
