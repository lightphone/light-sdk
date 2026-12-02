package com.thelightphone.sdk.trust

/**
 * The tool a [LightTrustStatement] describes. [id] and [versionCode] must match the APK manifest
 * before the statement can be used for approval. The other fields are for reference.
 */
data class LightTrustTool(
    val id: String,
    val versionCode: Long,
    val versionName: String,
    val gitUrl: String,
    val gitCommit: String,
)

/**
 * The claim a Light build embeds in an APK (`META-INF/light-trust.json`).
 *
 * [LightTrustStatementReader] can parse it without authenticating it. Policy trusts it only
 * after checking the source stamp and matching the statement to the APK. Approval comes from
 * the trust bundle, not the statement.
 */
data class LightTrustStatement(
    /** Always `1` today; parsing rejects anything else. */
    val schemaVersion: Int,
    val tool: LightTrustTool,
    /** SDK commit this tool was built against — informational, not trust-bearing. */
    val sdkGitRef: String,
    /** Developer identity recorded at build time — informational, not trust-bearing. */
    val devId: String,
    /**
     * Must match the APK's actual signing certificate, or [LightInstallPolicy] rejects the install
     * as [DenyReason.StatementNotForThisApk].
     */
    val signerSha256: String,
    /** Matched against a bundle approval's `ApprovedArtifact.BuildId` entries. */
    val buildId: String,
    /** ISO-8601 instant recorded at signing time; not currently checked for expiry. */
    val issuedAt: String,
)
