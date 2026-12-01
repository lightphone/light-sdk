import com.thelightphone.sdk.server.*
import com.thelightphone.sdk.trust.*
import kotlin.test.*

class ToolEnforcementStatusTest {
    private fun result(containment: ToolContainment = ToolContainment.Disabled) =
        ToolEnforcementResult(
            "tool",
            ToolEvaluation(
                provenance = ToolProvenance.Unverified,
                approvedByBundle = false,
                trustContext = ToolTrustContext.FromBundle(4),
                outcome = ToolEvaluationOutcome.PolicyDecision(LightInstallDecision.Deny(DenyReason.NotApproved)),
            ),
            containment,
        )

    @Test
    fun `new requests immediately hide old results and ignore stale completion and failure`() {
        val status = ToolEnforcementStatus()
        val first = status.request()
        status.complete(first, listOf(result()))
        assertFalse(status.snapshot.value.checking)
        assertEquals(1, status.snapshot.value.results.size)
        val second = status.request()
        assertTrue(status.snapshot.value.checking)
        assertTrue(status.snapshot.value.results.isEmpty())
        status.complete(first, listOf(result()))
        status.fail(first)
        assertTrue(status.snapshot.value.checking)
        status.fail(second)
        assertTrue(status.snapshot.value.failed)
        assertFalse(status.snapshot.value.checking)
        assertTrue(status.snapshot.value.results.isEmpty())
    }

    @Test
    fun `pre-callback purge failure survives checking and is attached to its attempt`() {
        val status = ToolEnforcementStatus()
        val revision = status.request()
        status.purgeFinished("tool", "attempt", ToolPurgeOutcome.Failed("Uninstall request failed"))
        status.purgeFinished("tool", "older", ToolPurgeOutcome.Failed("Late callback"))
        status.complete(
            revision,
            listOf(result(ToolContainment.PurgeRequested).copy(purgeAttemptId = "attempt")),
        )
        val failed = status.snapshot.value.results.single()
        assertEquals(ToolContainment.Failed, failed.containment)
        assertEquals(listOf("Uninstall request failed"), failed.failures)
    }

    @Test
    fun `same-bundle late failure cannot overwrite a newer attempt and skip has its own status`() {
        val status = ToolEnforcementStatus()
        val pending = result(ToolContainment.PurgeRequested).copy(purgeAttemptId = "new")
        status.complete(status.request(), listOf(pending))
        status.purgeFinished("tool", "old", ToolPurgeOutcome.Failed("Late callback"))
        assertEquals(pending, status.snapshot.value.results.single())

        status.purgeFinished("tool", "new", ToolPurgeOutcome.Skipped)
        val skipped = status.snapshot.value.results.single()
        assertEquals(ToolContainment.PurgeSkipped, skipped.containment)
        assertEquals("Removal skipped", skipped.describeStatus().state)
    }

    @Test
    fun `policy text remains visible but failure never claims successful disable or removal`() {
        val failed = result(ToolContainment.Failed)
        val result =
            failed.copy(
                evaluation = failed.evaluation.copy(
                    outcome = ToolEvaluationOutcome.PolicyDecision(
                        LightInstallDecision.Purge("Unsafe tool", bundleVersion = 4),
                    ),
                ),
            )
        val description = result.describeStatus()
        assertEquals("Needs attention", description.state)
        assertEquals("Unsafe tool", description.reason)
        assertNotNull(description.attention)
        assertFalse(description.reason.contains("null"))
    }

    @Test
    fun `previously admitted status explains why the installed version remains allowed`() {
        val retained = result(ToolContainment.Allowed)
        val description =
            retained.copy(
                evaluation = retained.evaluation.copy(outcome = ToolEvaluationOutcome.PreviouslyAdmitted),
            ).describeStatus()
        assertEquals("Allowed", description.state)
        assertEquals(
            "This installed version was previously admitted and can keep running.",
            description.reason,
        )
        assertNull(description.attention)
    }

    @Test
    fun `every denial has a readable reason and ownership conflicts explain restoration refusal`() {
        for (reason in DenyReason.entries) {
            val description =
                result()
                    .copy(
                        evaluation =
                            ToolTrustRuntime.unavailable()
                                .copy(
                                    outcome =
                                        ToolEvaluationOutcome.PolicyDecision(
                                            LightInstallDecision.Deny(reason),
                                        ),
                                ),
                    )
                    .describeStatus()
            assertTrue(description.reason.isNotBlank())
            assertEquals("Disabled", description.state)
        }
        assertTrue(
            result(ToolContainment.OwnershipConflict)
                .describeStatus()
                .attention!!
                .contains("restored"),
        )
    }
}
