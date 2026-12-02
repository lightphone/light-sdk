import com.thelightphone.sdk.server.*
import com.thelightphone.sdk.trust.*
import kotlin.test.*

class ToolEnforcementCoordinatorTest {
    private val denied = ToolTrustRuntime.unavailable(DenyReason.TrustUnavailable)
    private val allowed = ToolTrustRuntime.exceptionWithoutArtifact(AdmissionException.AllowAll)

    private class Backend : ToolRestrictionBackend {
        val events = mutableListOf<String>()
        var owned: OwnedToolRestriction? = null
        var ownerChanged = false
        var failCleanup = false
        var failDisable = false

        override fun ownedRestriction(packageName: String) = owned

        override fun revokeSdkAuthorization(packageName: String) {
            events += "revoke"
        }

        override fun cleanupHostResources(packageName: String) {
            events += "cleanup"
            if (failCleanup) error("active session cleanup failed")
        }

        override fun disable(packageName: String) {
            events += "disable"
            if (failDisable) error("permission denied")
            if (owned == null) {
                owned =
                    OwnedToolRestriction(packageName, PackageEnabledSetting.Default, "owner")
            }
        }

        override fun restrictionStillOwned(record: OwnedToolRestriction) =
            !ownerChanged && owned == record

        override fun restore(record: OwnedToolRestriction) {
            events += "restore"
            owned = null
        }

        override fun purge(packageName: String): String {
            events += "purge"
            return "attempt"
        }
    }

    @Test
    fun `all denials revoke and clean before reversible disabling`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        assertFalse(coordinator.permitsAccess("tool"))
        assertFalse(coordinator.permitsAccess("new-unevaluated-package"))
        val result = coordinator.reconcileAll(listOf("tool" to denied)).single()
        assertEquals(listOf("revoke", "cleanup", "disable"), backend.events)
        assertEquals(ToolContainment.Disabled, result.containment)
        assertFalse(coordinator.permitsAccess("tool"))
        assertFalse(coordinator.permitsAccess("new-unevaluated-package"))
    }

    @Test
    fun `retained admission keeps ordinary access without disabling or cleanup`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        val retained = ToolEvaluation(
            ToolProvenance.LightStamped,
            approvedByBundle = false,
            trustContext = ToolTrustContext.FromBundle(7),
            outcome = ToolEvaluationOutcome.PreviouslyAdmitted,
        )
        val result = coordinator.reconcileAll(listOf("tool" to retained)).single()
        assertEquals(ToolContainment.Allowed, result.containment)
        assertTrue(coordinator.permitsAccess("tool"))
        assertFalse(result.evaluation.mayUseApprovalProtectedApi)
        assertTrue(backend.events.isEmpty(), "must not disable or clean up an admitted tool")
    }

    @Test
    fun `bypass releases only owned reversible restriction`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        coordinator.reconcileAll(listOf("tool" to denied))
        assertEquals(ToolContainment.Allowed, coordinator.reconcile("tool", allowed).containment)
        assertEquals("restore", backend.events.last())
        assertTrue(coordinator.permitsAccess("tool"))
        backend.ownerChanged = true
        coordinator.reconcile("tool", denied)
        assertEquals(
            ToolContainment.OwnershipConflict,
            coordinator.reconcile("tool", allowed).containment,
        )
        assertFalse(coordinator.permitsAccess("tool"))
    }

    @Test
    fun `effective purge reports a request rather than completed uninstall`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        val purge = LightInstallDecision.Purge("withdrawn", bundleVersion = 7)
        val evaluation =
            denied.copy(
                trustContext = ToolTrustContext.FromBundle(7),
                outcome = ToolEvaluationOutcome.PolicyDecision(purge),
            )
        val result = coordinator.reconcileAll(listOf("tool" to evaluation)).single()
        assertEquals(ToolContainment.PurgeRequested, result.containment)
        assertEquals(listOf("revoke", "cleanup", "disable", "purge"), backend.events)
        assertFalse(coordinator.permitsAccess("tool"))
    }

    @Test
    fun `overridden purge does not request removal`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        val purge = LightInstallDecision.Purge("withdrawn", bundleVersion = 7)
        val evaluation =
            allowed.copy(
                trustContext = ToolTrustContext.FromBundle(7),
                outcome = ToolEvaluationOutcome.PurgeOverridden(AdmissionException.AllowAll, purge),
            )
        val result = coordinator.reconcileAll(listOf("tool" to evaluation)).single()
        assertEquals(ToolContainment.Allowed, result.containment)
        assertTrue(backend.events.isEmpty())
        assertTrue(coordinator.permitsAccess("tool"))
    }

    @Test
    fun `failed disable still requests purge but does not report successful containment`() {
        val backend = Backend().apply { failDisable = true }
        val purge =
            denied.copy(
                outcome = ToolEvaluationOutcome.PolicyDecision(
                    LightInstallDecision.Purge("withdrawn", bundleVersion = 7),
                ),
                trustContext = ToolTrustContext.FromBundle(7),
            )
        val result = ToolEnforcementCoordinator(backend).reconcile("tool", purge)
        assertEquals(listOf("revoke", "cleanup", "disable", "purge"), backend.events)
        assertEquals(ToolContainment.Failed, result.containment)
        assertEquals("attempt", result.purgeAttemptId)
        assertEquals(listOf("disable pending purge: permission denied"), result.failures)
    }

    @Test
    fun `cleanup failure does not skip disabling or pretend containment succeeded`() {
        val backend = Backend().apply { failCleanup = true }
        val result = ToolEnforcementCoordinator(backend).reconcile("tool", denied)
        assertEquals(listOf("revoke", "cleanup", "disable"), backend.events)
        assertEquals(ToolContainment.Failed, result.containment)
        assertTrue(result.failures.single().contains("cleanup"))
        backend.failCleanup = false
        backend.failDisable = true
        assertEquals(
            ToolContainment.Failed,
            ToolEnforcementCoordinator(backend).reconcile("tool", denied).containment,
        )
    }
}
