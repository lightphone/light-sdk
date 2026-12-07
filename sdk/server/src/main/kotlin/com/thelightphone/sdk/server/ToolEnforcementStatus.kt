package com.thelightphone.sdk.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ToolEnforcementSnapshot(
    val revision: Long = 0,
    val checking: Boolean = true,
    val results: List<ToolEnforcementResult> = emptyList(),
    val failed: Boolean = false,
)

internal class ToolEnforcementStatus {
    private val failedPurges = mutableMapOf<Pair<String, String>, String>()
    private val current = MutableStateFlow(ToolEnforcementSnapshot())
    val snapshot = current.asStateFlow()

    @Synchronized
    fun request(): Long {
        val revision = current.value.revision + 1
        current.value = ToolEnforcementSnapshot(revision)
        return revision
    }

    @Synchronized
    fun complete(revision: Long, results: List<ToolEnforcementResult>) {
        if (revision != current.value.revision) return
        val currentAttempts = results.associate { it.packageName to it.purgeAttemptId }
        failedPurges.keys.removeAll { (packageName, attemptId) ->
            currentAttempts[packageName] != attemptId
        }
        current.value =
            ToolEnforcementSnapshot(
                revision,
                checking = false,
                results = results.map(::withPurgeOutcome),
            )
    }

    @Synchronized
    fun fail(revision: Long) {
        if (revision == current.value.revision)
            current.value = ToolEnforcementSnapshot(revision, checking = false, failed = true)
    }

    @Synchronized
    fun purgeFailed(packageName: String, attemptId: String, reason: String) {
        val before = current.value
        val result = before.results.firstOrNull { it.packageName == packageName }
        if (result?.purgeAttemptId == attemptId || before.checking) {
            failedPurges[packageName to attemptId] = reason
            current.value = before.copy(results = before.results.map(::withPurgeOutcome))
        }
    }

    private fun withPurgeOutcome(result: ToolEnforcementResult): ToolEnforcementResult {
        val attemptId = result.purgeAttemptId ?: return result
        if (result.containment != ToolContainment.PurgeRequested) return result
        val reason = failedPurges[result.packageName to attemptId] ?: return result
        return result.copy(containment = ToolContainment.Failed, failures = result.failures + reason)
    }
}
