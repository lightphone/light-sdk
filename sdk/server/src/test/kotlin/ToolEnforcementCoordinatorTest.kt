import com.thelightphone.sdk.server.*
import com.thelightphone.sdk.trust.*
import kotlin.test.*

class ToolEnforcementCoordinatorTest {
    private val denied = ToolTrustRuntime.unavailable(DenyReason.TrustUnavailable)
    private val allowed = ToolTrustRuntime.exceptionWithoutArtifact(AdmissionException.AllowAll)

    private class Backend : ToolEnforcementBackend {
        val events = mutableListOf<String>()
        var failCleanup = false
        var failAllow = false
        var duringCleanup: (String) -> Unit = {}

        override fun revokeSdkAuthorization(packageName: String) {
            events += "revoke"
        }

        override fun cleanupHostResources(packageName: String) {
            events += "cleanup"
            duringCleanup(packageName)
            if (failCleanup) error("active session cleanup failed")
        }

        override fun allowSdkAuthorization(packageName: String) {
            events += "allow"
            if (failAllow) error("authorization failed")
        }

        override fun purge(packageName: String): String {
            events += "purge"
            return "attempt"
        }
    }

    @Test
    fun `a denial revokes SDK access and cleans resources without removing the app`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        val result = coordinator.reconcileAll(listOf("tool" to denied)).single()
        assertEquals(listOf("revoke", "cleanup"), backend.events)
        assertEquals(ToolContainment.AccessDenied, result.containment)
        assertFalse(coordinator.permitsAccess("tool"))
        assertFalse(coordinator.permitsAccess("new-unevaluated-package"))
    }

    @Test
    fun `retained admission keeps ordinary access even with trust unavailable`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        val retained = ToolEvaluation(
            ToolProvenance.LightStamped,
            approvedByBundle = false,
            trustContext = ToolTrustContext.TrustUnavailable,
            outcome = ToolEvaluationOutcome.PreviouslyAdmitted,
        )
        val result = coordinator.reconcileAll(listOf("tool" to retained)).single()
        assertEquals(ToolContainment.Allowed, result.containment)
        assertTrue(coordinator.permitsAccess("tool"))
        assertFalse(result.evaluation.mayUseApprovalProtectedApi)
        assertEquals(listOf("allow"), backend.events)
    }

    @Test
    fun `allow after denial reopens the SDK gate only if authorization succeeds`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        coordinator.reconcileAll(listOf("tool" to denied))
        assertEquals(ToolContainment.Allowed, coordinator.reconcile("tool", allowed).containment)
        assertEquals("allow", backend.events.last())
        assertTrue(coordinator.permitsAccess("tool"))
        backend.failAllow = true
        assertEquals(
            ToolContainment.Failed,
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
        assertEquals(listOf("revoke", "cleanup", "purge"), backend.events)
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
        assertEquals(listOf("allow"), backend.events)
        assertTrue(coordinator.permitsAccess("tool"))
    }

    @Test
    fun `failed cleanup still requests purge but reports the failure`() {
        val backend = Backend().apply { failCleanup = true }
        val purge =
            denied.copy(
                outcome = ToolEvaluationOutcome.PolicyDecision(
                    LightInstallDecision.Purge("withdrawn", bundleVersion = 7),
                ),
                trustContext = ToolTrustContext.FromBundle(7),
            )
        val result = ToolEnforcementCoordinator(backend).reconcile("tool", purge)
        assertEquals(listOf("revoke", "cleanup", "purge"), backend.events)
        assertEquals(ToolContainment.Failed, result.containment)
        assertEquals("attempt", result.purgeAttemptId)
        assertEquals(listOf("cleanup host resources: active session cleanup failed"), result.failures)
    }

    @Test
    fun `cleanup failure after denial still keeps the SDK gate closed`() {
        val backend = Backend().apply { failCleanup = true }
        val coordinator = ToolEnforcementCoordinator(backend)
        coordinator.reconcileAll(listOf("tool" to allowed))
        assertTrue(coordinator.permitsAccess("tool"))
        val result = coordinator.reconcile("tool", denied)
        assertEquals(listOf("allow", "revoke", "cleanup"), backend.events)
        assertEquals(ToolContainment.Failed, result.containment)
        assertTrue(result.failures.single().contains("cleanup"))
        assertFalse(coordinator.permitsAccess("tool"))
    }

    @Test
    fun `tools allowed by the previous check keep access while the next one runs`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        coordinator.reconcileAll(listOf("kept" to allowed))
        val seen = mutableMapOf<String, Boolean>()
        backend.duringCleanup = {
            seen["kept"] = coordinator.permitsAccess("kept")
            seen["new"] = coordinator.permitsAccess("new")
            seen["denied"] = coordinator.permitsAccess("denied")
        }

        coordinator.reconcileAll(listOf("denied" to denied, "kept" to allowed, "new" to allowed))

        assertEquals(mapOf("kept" to true, "new" to false, "denied" to false), seen)
        assertTrue(coordinator.permitsAccess("kept"))
        assertTrue(coordinator.permitsAccess("new"))
        assertFalse(coordinator.permitsAccess("denied"))
    }

    @Test
    fun `a tool denied by the next check loses access before its cleanup`() {
        val backend = Backend()
        val coordinator = ToolEnforcementCoordinator(backend)
        coordinator.reconcileAll(listOf("tool" to allowed))
        var accessDuringCleanup: Boolean? = null
        backend.duringCleanup = { accessDuringCleanup = coordinator.permitsAccess("tool") }

        coordinator.reconcileAll(listOf("tool" to denied))

        assertEquals(false, accessDuringCleanup)
        assertFalse(coordinator.permitsAccess("tool"))
    }

    @Test
    fun `a tool missing from the next check loses access`() {
        val coordinator = ToolEnforcementCoordinator(Backend())
        coordinator.reconcileAll(listOf("gone" to allowed, "kept" to allowed))

        coordinator.reconcileAll(listOf("kept" to allowed))

        assertFalse(coordinator.permitsAccess("gone"))
        assertTrue(coordinator.permitsAccess("kept"))
    }

    @Test
    fun `an uninstalled tool loses access at once`() {
        val coordinator = ToolEnforcementCoordinator(Backend())
        coordinator.reconcileAll(listOf("tool" to allowed, "other" to allowed))

        coordinator.forget("tool", replacing = false)

        assertFalse(coordinator.permitsAccess("tool"))
        assertTrue(coordinator.permitsAccess("other"))
    }

    @Test
    fun `a tool being updated keeps access until the next reconciliation decides`() {
        val coordinator = ToolEnforcementCoordinator(Backend())
        coordinator.reconcileAll(listOf("tool" to allowed))

        coordinator.forget("tool", replacing = true)
        assertTrue(coordinator.permitsAccess("tool"))

        coordinator.reconcileAll(listOf("tool" to denied))
        assertFalse(coordinator.permitsAccess("tool"))
    }

    @Test
    fun `before the first check the trust evaluation alone decides`() {
        val coordinator = ToolEnforcementCoordinator(Backend())
        assertTrue(coordinator.permitsAccess("tool"))
        assertTrue(coordinator.permitsAccess("unknown"))

        coordinator.reconcileAll(listOf("tool" to allowed))

        assertTrue(coordinator.permitsAccess("tool"))
        assertFalse(coordinator.permitsAccess("unknown"))
    }

    @Test
    fun `a tool denied by the first check loses access when it finishes`() {
        val coordinator = ToolEnforcementCoordinator(Backend())

        coordinator.reconcileAll(listOf("tool" to denied))

        assertFalse(coordinator.permitsAccess("tool"))
    }

    @Test
    fun `no tool has access after a failed check until one succeeds`() {
        val coordinator = ToolEnforcementCoordinator(Backend())
        coordinator.reconcileAll(listOf("tool" to allowed))

        coordinator.invalidate()

        assertFalse(coordinator.permitsAccess("tool"))
        coordinator.reconcileAll(listOf("tool" to allowed))
        assertTrue(coordinator.permitsAccess("tool"))
    }
}
