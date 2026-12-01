package com.thelightphone.sdk.server

import com.thelightphone.sdk.trust.InstallationFingerprint
import com.thelightphone.sdk.trust.LightInstallDecision
import com.thelightphone.sdk.trust.ToolEvaluation

data class OwnedToolRestriction(
    val packageName: String,
    val priorEnabledState: PackageEnabledSetting,
    val ownerToken: String,
    val installationFingerprint: InstallationFingerprint? = null,
    val applied: Boolean = false,
)

/** Host implementations own atomic persistence, platform privileges and ownership evidence. */
interface ToolRestrictionBackend {
    fun ownedRestriction(packageName: String): OwnedToolRestriction?

    fun revokeSdkAuthorization(packageName: String)

    fun cleanupHostResources(packageName: String)

    /**
     * Persist ownership/prior state before changing an enabled package; never adopt another owner's
     * restriction.
     */
    fun disable(packageName: String)

    fun restrictionStillOwned(record: OwnedToolRestriction): Boolean

    fun restore(record: OwnedToolRestriction)

    fun purge(packageName: String): String

    fun allowSdkAuthorization(packageName: String) {}
}

enum class ToolContainment {
    Allowed,
    Disabled,
    PurgeRequested,
    PurgeSkipped,
    OwnershipConflict,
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
class ToolEnforcementCoordinator(private val backend: ToolRestrictionBackend) {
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
            // don't grant SDK access until any restriction we own has been lifted
            val result = restoreAccess(packageName, evaluation)
            if (result.containment == ToolContainment.Allowed) permitted += packageName
            else permitted -= packageName
            return result
        }

        // close the SDK gate before cleanup or changes to the package
        permitted -= packageName
        return restrictAccess(packageName, evaluation)
    }

    private fun restoreAccess(packageName: String, evaluation: ToolEvaluation): ToolEnforcementResult {
        val failures = mutableListOf<String>()
        fun result(containment: ToolContainment) =
            ToolEnforcementResult(packageName, evaluation, containment, failures.toList())

        val owned =
            try {
                backend.ownedRestriction(packageName)
            } catch (error: Exception) {
                failures += "read restriction: ${error.message ?: error.javaClass.simpleName}"
                return result(ToolContainment.Failed)
            }
        if (owned != null) {
            // don't undo a restriction if we can't prove we still own it
            val stillOwned =
                try {
                    backend.restrictionStillOwned(owned)
                } catch (_: Exception) {
                    false
                }
            if (!stillOwned) return result(ToolContainment.OwnershipConflict)
            if (!attempt(failures, "restore") { backend.restore(owned) })
                return result(ToolContainment.Failed)
        }
        if (!attempt(failures, "allow SDK authorization") { backend.allowSdkAuthorization(packageName) })
            return result(ToolContainment.Failed)
        return result(ToolContainment.Allowed)
    }

    private fun restrictAccess(packageName: String, evaluation: ToolEvaluation): ToolEnforcementResult {
        val failures = mutableListOf<String>()
        attempt(failures, "revoke SDK authorization") { backend.revokeSdkAuthorization(packageName) }
        attempt(failures, "cleanup host resources") { backend.cleanupHostResources(packageName) }

        // a purge without a bundle version can disable the tool, not uninstall it
        val hasPurgeDecision = evaluation.decision is LightInstallDecision.Purge
        val canRequestPurge = hasPurgeDecision && evaluation.bundleVersion != null
        if (hasPurgeDecision && !canRequestPurge) {
            failures += "purge lacks matching accepted policy evidence"
        }
        val disableOperation = if (canRequestPurge) "disable pending purge" else "disable"
        attempt(failures, disableOperation) { backend.disable(packageName) }

        // still ask for removal if disabling failed
        var purgeAttemptId: String? = null
        if (canRequestPurge) {
            attempt(failures, "purge") { purgeAttemptId = backend.purge(packageName) }
        }
        val containment =
            when {
                failures.isNotEmpty() -> ToolContainment.Failed
                canRequestPurge -> ToolContainment.PurgeRequested
                else -> ToolContainment.Disabled
            }
        return ToolEnforcementResult(
            packageName,
            evaluation,
            containment,
            failures.toList(),
            purgeAttemptId,
        )
    }

    private fun attempt(failures: MutableList<String>, operation: String, action: () -> Unit): Boolean =
        try {
            action()
            true
        } catch (error: Exception) {
            failures += "$operation: ${error.message ?: error.javaClass.simpleName}"
            false
        }
}
