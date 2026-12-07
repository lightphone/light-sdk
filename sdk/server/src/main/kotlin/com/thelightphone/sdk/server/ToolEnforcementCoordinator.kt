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
    private enum class State {
        // no reconciliation has finished yet; nothing from this process needs cleanup
        Starting,
        Ready,
        // the last reconciliation failed
        Failed,
    }

    // read without the lock, so SDK calls never wait for a reconciliation in progress
    @Volatile private var permitted: Set<String> = emptySet()
    @Volatile private var state = State.Starting

    /**
     * Called after the caller's trust evaluation allowed [packageName]. Until the first
     * reconciliation finishes, that evaluation alone decides; then the tool must also be in the
     * last reconciliation's allowed set. After a failed reconciliation no tool has access.
     */
    fun permitsAccess(packageName: String): Boolean =
        when (state) {
            State.Starting -> true
            State.Ready -> packageName in permitted
            State.Failed -> false
        }

    @Synchronized
    fun invalidate() {
        state = State.Failed
    }

    /**
     * Tools allowed by the previous reconciliation keep access while this one runs; a denied tool
     * loses it before its cleanup, and tools missing from [evaluations] lose it at the end.
     */
    @Synchronized
    fun reconcileAll(evaluations: List<Pair<String, ToolEvaluation>>): List<ToolEnforcementResult> {
        val results = evaluations.map { (packageName, evaluation) -> reconcile(packageName, evaluation) }
        permitted = results.filter { it.containment == ToolContainment.Allowed }.map { it.packageName }.toSet()
        state = State.Ready
        return results
    }

    /**
     * Closes access for an uninstalled package without waiting for the next reconciliation. A
     * package being replaced keeps its place: the reconciliation its update triggers decides for
     * the new APK, and every SDK call evaluates the installed APK before this check.
     */
    @Synchronized
    fun forget(packageName: String, replacing: Boolean) {
        if (!replacing) permitted -= packageName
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
