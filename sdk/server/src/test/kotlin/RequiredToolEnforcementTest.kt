import com.thelightphone.sdk.server.RequiredToolEnforcement
import com.thelightphone.sdk.server.ToolTrustRuntime
import com.thelightphone.sdk.trust.*
import kotlin.test.*

class RequiredToolEnforcementTest {
    private fun permits(evaluation: ToolEvaluation) = RequiredToolEnforcement.permitsAccess("tool", evaluation)

    @Test
    fun `admission exceptions other than the emulator key get access`() {
        for (exception in AdmissionException.entries - AdmissionException.EmulatorDevelopmentKey) {
            assertTrue(permits(ToolTrustRuntime.exceptionWithoutArtifact(exception)), "$exception")
        }
        assertFalse(
            permits(ToolTrustRuntime.exceptionWithoutArtifact(AdmissionException.EmulatorDevelopmentKey))
        )
    }

    @Test
    fun `a policy allow without an exception gets no access`() {
        val allowed =
            ToolEvaluation(
                ToolProvenance.LightStamped,
                approvedByBundle = true,
                trustContext = ToolTrustContext.FromBundle(2),
                outcome = ToolEvaluationOutcome.PolicyDecision(LightInstallDecision.Allow),
            )
        assertFalse(permits(allowed))
    }
}
