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

/**
 * Approves every Light-built build of [toolId] signed with [signerSha256].
 * [minVersionCode] is the tool's first approved `versionCode`; it is not enforced yet.
 */
data class TrustApproval(val toolId: String, val signerSha256: String, val minVersionCode: Long)

data class TrustPurge(val toolId: String, val reason: String)
