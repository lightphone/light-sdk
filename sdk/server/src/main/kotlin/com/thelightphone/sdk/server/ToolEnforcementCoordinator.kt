package com.thelightphone.sdk.server

import com.thelightphone.sdk.trust.LightInstallDecision
import com.thelightphone.sdk.trust.ToolEvaluation

/** Host operations for SDK access and package removal. */
interface ToolEnforcementBackend {
    fun revokeSdkAuthorization(packageName: String)

    fun cleanupHostResources(packageName: String)

    fun purge(packageName: String): String

    fun allowSdkAuthorization(packageName: String) {}
}

enum class ToolContainment {
    Allowed,
    AccessDenied,
    PurgeRequested,
    PurgeSkipped,
    Failed,
}

data class ToolEnforcementResult(
    val packageName: String,
    val evaluation: ToolEvaluation,
    val containment: ToolContainment,
    val failures: List<String> = emptyList(),
    val purgeAttemptId: String? = null,
)

/** Gate changes precede potentially slow cleanup/platform operations. */
class ToolEnforcementCoordinator(private val backend: ToolEnforcementBackend) {
    private val permitted = mutableSetOf<String>()
    @Volatile
    var initialReconciliationComplete: Boolean = false
        private set

    @Synchronized
    fun permitsAccess(packageName: String): Boolean =
        initialReconciliationComplete && packageName in permitted

    @Synchronized
    fun invalidate() {
        initialReconciliationComplete = false
    }

    @Synchronized
    fun reconcileAll(evaluations: List<Pair<String, ToolEvaluation>>): List<ToolEnforcementResult> {
        initialReconciliationComplete = false
        permitted.clear()
        return evaluations
            .map { (packageName, evaluation) -> reconcile(packageName, evaluation) }
            .also { initialReconciliationComplete = true }
    }

    @Synchronized
    fun reconcile(packageName: String, evaluation: ToolEvaluation): ToolEnforcementResult {
        if (evaluation.decision == LightInstallDecision.Allow) {
            val failures = mutableListOf<String>()
            attempt(failures, "allow SDK authorization") { backend.allowSdkAuthorization(packageName) }
            val containment =
                if (failures.isEmpty()) {
                    permitted += packageName
                    ToolContainment.Allowed
                } else {
                    permitted -= packageName
                    ToolContainment.Failed
                }
            return ToolEnforcementResult(packageName, evaluation, containment, failures.toList())
        }

        // close the SDK gate before cleanup or an uninstall request
        permitted -= packageName
        return restrictAccess(packageName, evaluation)
    }

    private fun restrictAccess(packageName: String, evaluation: ToolEvaluation): ToolEnforcementResult {
        val failures = mutableListOf<String>()
        attempt(failures, "revoke SDK authorization") { backend.revokeSdkAuthorization(packageName) }
        attempt(failures, "cleanup host resources") { backend.cleanupHostResources(packageName) }

        // only an effective purge can request removal; a bypass comes through as Allow
        val canRequestPurge = evaluation.decision is LightInstallDecision.Purge
        // still request removal if SDK cleanup failed
        var purgeAttemptId: String? = null
        if (canRequestPurge) {
            attempt(failures, "purge") { purgeAttemptId = backend.purge(packageName) }
        }
        val containment =
            when {
                failures.isNotEmpty() -> ToolContainment.Failed
                canRequestPurge -> ToolContainment.PurgeRequested
                else -> ToolContainment.AccessDenied
            }
        return ToolEnforcementResult(
            packageName,
            evaluation,
            containment,
            failures.toList(),
            purgeAttemptId,
        )
    }

    private fun attempt(failures: MutableList<String>, operation: String, action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            failures += "$operation: ${error.message ?: error.javaClass.simpleName}"
        }
    }
}
