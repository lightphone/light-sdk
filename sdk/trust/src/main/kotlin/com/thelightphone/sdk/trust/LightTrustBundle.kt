package com.thelightphone.sdk.trust

data class LightTrustBundle(
    val schemaVersion: Int,
    val version: Long,
    val issuedAt: String,
    val allow: List<TrustApproval>,
    val purge: List<TrustPurge>,
    val trustedStampCerts: Set<String>,
    val revokedStampCerts: Set<String>,
)

data class TrustApproval(val toolId: String, val signerSha256: String, val approvedArtifacts: List<ApprovedArtifact>)
sealed interface ApprovedArtifact {
    data class BuildId(val value: String) : ApprovedArtifact
    data class ApkSha256(val value: String) : ApprovedArtifact
}

data class TrustPurge(val toolId: String, val reason: String)
