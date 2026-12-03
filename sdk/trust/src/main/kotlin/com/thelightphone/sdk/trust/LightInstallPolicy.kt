package com.thelightphone.sdk.trust

import com.thelightphone.sdk.shared.ToolFilterLevel
import com.thelightphone.sdk.trust.LightInstallDecision.Allow
import com.thelightphone.sdk.trust.LightInstallDecision.Deny
import com.thelightphone.sdk.trust.LightInstallDecision.Purge

/** Closed so callers assert on *why* an APK was refused and render a stable UI key. */
enum class DenyReason {
    /**
     * The stamp verifies, but its certificate is not a trusted Light stamp cert (untrusted or
     * revoked).
     */
    UntrustedStampCert,

    /** The trust statement is present but malformed and could not be parsed. */
    MalformedStatement,

    /**
     * Trust inputs (bundle or stamp verifier) are unavailable, so the APK could not be evaluated.
     */
    TrustUnavailable,

    /** The APK artifact could not be read or hashed. */
    ArtifactUnavailable,

    /** The admission record could not be read or confirmed. */
    AdmissionUnavailable,

    /** No Light stamp, or no trust statement: not something the SDK produced. */
    NotLightBuilt,

    /** A stamp that does not verify, or a verifier that could not run. */
    BadAttestation,

    /** The statement describes a different APK than the one being installed. */
    StatementNotForThisApk,

    /** The statement and the manifest disagree about `versionCode`. */
    VersionCodeMismatch,

    /** The level admits no third-party APKs at all. */
    FilteredOut,

    /** No approval for this tool, or none covering this artifact. */
    NotApproved,

    /** The tool is approved, but under a different app key than this APK carries. */
    SignerNotApprovedForTool,
}

sealed interface LightInstallDecision {
    data object Allow : LightInstallDecision

    data class Deny(val reason: DenyReason) : LightInstallDecision

    data class Purge(val reason: String, val bundleVersion: Long) : LightInstallDecision
}

object LightInstallPolicy {
    /**
     * Pure method that answers "can this APK be installed?"
     *
     * `AllowAllApks` installs anything without consulting the rules. To tell a user what a stricter
     * level would have done with the same APK, call this again with that level. The reason is in
     * the returned `Deny` or `Purge`.
     */
    fun decide(
        stamp: StampResult,
        statement: LightTrustStatement?,
        packageName: String,
        signerSha256: String,
        apkSha256: () -> String,
        manifestVersionCode: Long,
        bundle: LightTrustBundle?,
        level: ToolFilterLevel,
    ): LightInstallDecision {
        // allowing all apks bypasses every check
        if (level == ToolFilterLevel.AllowAllApks) {
            return Allow
        }

        // Use the APK's manifest package, not an unauthenticated statement claim.
        // A purged package stays purged even if repackaged without its Light stamp.
        purgeFor(bundle, packageName)?.let { return it }

        when (stamp) {
            is StampResult.Verified -> Unit
            // a self-signed build carries no stamp
            StampResult.NotPresent -> return Deny(DenyReason.NotLightBuilt)
            // edited after signing, re-signed by someone else, or unverifiable
            StampResult.NotVerified,
            is StampResult.Unavailable -> return Deny(DenyReason.BadAttestation)
        }

        // past this point the stamp has been verified so the statement can be trusted
        if (statement == null) {
            return Deny(DenyReason.NotLightBuilt)
        }

        if (statement.tool.id != packageName || statement.signerSha256 != signerSha256) {
            return Deny(DenyReason.StatementNotForThisApk)
        }

        // checking if version in the statement matches the manifest
        if (statement.tool.versionCode != manifestVersionCode) {
            return Deny(DenyReason.VersionCodeMismatch)
        }

        return when (level) {
            ToolFilterLevel.AllowLightSignedApks -> Allow
            ToolFilterLevel.ExcludeAllApks -> Deny(DenyReason.FilteredOut)
            ToolFilterLevel.AllowLightApprovedApks ->
                checkApproval(statement, signerSha256, apkSha256, bundle)
            ToolFilterLevel.AllowAllApks -> Allow
        }
    }

    /** Checks the allowlist only. The caller must first authenticate the statement. */
    internal fun checkApproval(
        statement: LightTrustStatement,
        signerSha256: String,
        apkSha256: () -> String,
        bundle: LightTrustBundle?,
    ): LightInstallDecision {
        val approval = bundle?.allow?.firstOrNull { it.toolId == statement.tool.id }
        if (approval == null) {
            return Deny(DenyReason.NotApproved)
        }

        if (approval.signerSha256 != signerSha256) {
            return Deny(DenyReason.SignerNotApprovedForTool)
        }

        // `buildId` comes with the statement, so it is free to compare
        val artifacts = approval.approvedArtifacts
        if (artifacts.any { it is ApprovedArtifact.BuildId && it.value == statement.buildId }) {
            return Allow
        }

        // only now is the full apk hash worth paying for
        val hash by lazy(LazyThreadSafetyMode.NONE, apkSha256)
        if (artifacts.any { it is ApprovedArtifact.ApkSha256 && it.value == hash }) {
            return Allow
        }

        return Deny(DenyReason.NotApproved)
    }

    internal fun purgeFor(bundle: LightTrustBundle?, packageName: String): Purge? =
        bundle?.purge?.asSequence()
            ?.filter { it.toolId == packageName }
            ?.minByOrNull { it.reason }
            ?.let { Purge(it.reason, bundle.version) }
}
