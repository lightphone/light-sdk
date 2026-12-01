package com.thelightphone.sdk.trust

import com.thelightphone.sdk.shared.ToolFilterLevel

/** A verified-or-not snapshot of one on-disk APK, ready for policy evaluation. */
data class ToolArtifact(
    val packageName: String,
    val apkSha256: String,
    val signerSha256: String,
    val versionCode: Long,
    val stamp: StampResult,
    val statement: StatementReadResult,
    /**
     * Continuity evidence for an installed package; `null` for an archive that isn't installed yet.
     */
    val installationFingerprint: InstallationFingerprint? = null,
)

/**
 * How an artifact's identity was established. [LightStamped]: a verified, trusted Light stamp with
 * a statement matching this exact APK. [EmulatorDevelopment]: not stamped, but signed by a
 * recognized emulator/dev-build key. [Unverified]: neither — a plain third-party APK.
 */
enum class ToolProvenance {
    LightStamped,
    EmulatorDevelopment,
    Unverified,
}

/**
 * Result of evaluating one [ToolArtifact].
 *
 * @property decision The effective verdict, including exceptions and prior admission.
 * @property approvedByBundle Whether the bundle's allowlist covers this exact artifact, even if a
 *   purge also matches.
 */
data class ToolEvaluation(
    val provenance: ToolProvenance,
    val approvedByBundle: Boolean,
    val bundleVersion: Long?,
    val outcome: ToolEvaluationOutcome,
) {
    val decision: LightInstallDecision
        get() =
            when (val result = outcome) {
                is ToolEvaluationOutcome.PolicyDecision -> result.decision
                is ToolEvaluationOutcome.Bypass -> LightInstallDecision.Allow
                ToolEvaluationOutcome.PreviouslyAdmitted -> LightInstallDecision.Allow
            }

    /**
     * Requires current bundle approval and no matching purge. An admission exception alone grants
     * no access to protected APIs.
     */
    val mayUseApprovalProtectedApi: Boolean
        get() =
            approvedByBundle &&
                decision !is LightInstallDecision.Purge &&
                outcome !is ToolEvaluationOutcome.PurgeOverridden
}

sealed interface ToolEvaluationOutcome {
    /** A policy [LightInstallDecision.Allow] is eligible for normal admission recording. */
    data class PolicyDecision(val decision: LightInstallDecision) : ToolEvaluationOutcome

    /** The current policy would refuse a fresh install, but the exact installation can keep running. */
    data object PreviouslyAdmitted : ToolEvaluationOutcome

    /** An exception granted admission, so normal admission recording is skipped. */
    sealed interface Bypass : ToolEvaluationOutcome {
        val exception: AdmissionException
    }

    /**
     * An exception grants admission without overriding a known purge. This includes fallback paths
     * where purge evaluation was unavailable.
     */
    data class ExceptionGranted(override val exception: AdmissionException) : Bypass

    /**
     * An exception grants admission despite a matching purge. The purge still prevents
     * access to approval-protected APIs.
     */
    data class PurgeOverridden(
        override val exception: AdmissionException,
        val purge: LightInstallDecision.Purge,
    ) : Bypass
}

object LightToolEvaluator {
    /**
     * Evaluates [artifact] against the current trust bundle and filter, with historical admission
     * for an unchanged installation and explicit exceptions for otherwise refused artifacts.
     *
     * Null [state] means unavailable trust, not an available state with no bundle yet.
     */
    fun evaluate(
        artifact: ToolArtifact,
        state: TrustState?,
        level: ToolFilterLevel,
        admission: AdmissionRecord? = null,
        developerSignerBypass: Boolean = false,
        emulatorDevelopmentSigner: Boolean = false,
    ): ToolEvaluation {
        val statement = (artifact.statement as? StatementReadResult.Present)?.statement

        // True when `admission` was earned by this exact artifact on this exact installation
        // (same hash, signer, version, and installation fingerprint) with no bypass involved.
        // Only this installation may retain admission across policy changes. A fresh install or
        // update must stand on its own, and a bypass is not evidence of normal admission.
        val historicalNormalAdmission =
            admission?.let {
                it.packageName == artifact.packageName &&
                    it.apkSha256 == artifact.apkSha256 &&
                    it.signerSha256 == artifact.signerSha256 &&
                    it.versionCode == artifact.versionCode &&
                    artifact.installationFingerprint != null &&
                    it.installationFingerprint == artifact.installationFingerprint &&
                    it.exception == null
            } == true

        val verified = artifact.stamp as? StampResult.Verified
        val stampTrusted =
            verified != null &&
                (historicalNormalAdmission ||
                    verified.certSha256 in state?.trustedStampCerts.orEmpty())
        // From here on, a verified-but-untrusted stamp (revoked cert, not grandfathered) is
        // treated exactly like a stamp that never verified: it must not read as "Light built".
        val effectiveStamp =
            if (verified != null && !stampTrusted) StampResult.NotVerified else artifact.stamp

        val normal =
            if (state == null) LightInstallDecision.Deny(DenyReason.TrustUnavailable)
            else
                LightInstallPolicy.decide(
                    effectiveStamp,
                    statement,
                    artifact.packageName,
                    artifact.signerSha256,
                    { artifact.apkSha256 },
                    artifact.versionCode,
                    state.bundle,
                    level,
                )
        // All Tools skips policy, but a known purge must still bar protected access.
        val purge =
            if (level == ToolFilterLevel.AllowAllApks)
                LightInstallPolicy.purgeFor(state?.bundle, artifact.packageName)
            else normal as? LightInstallDecision.Purge

        // A "real" Light-built artifact: trusted stamp, and the statement actually describes this
        // exact package/signer/version (not just any statement that happens to verify).
        val verifiedStatement = statement?.takeIf {
            stampTrusted &&
                it.tool.id == artifact.packageName &&
                it.signerSha256 == artifact.signerSha256 &&
                it.tool.versionCode == artifact.versionCode
        }
        // Report allowlist membership separately from the execution decision and its exceptions.
        val approved =
            state != null &&
                verifiedStatement != null &&
                LightInstallPolicy.checkApproval(
                    verifiedStatement,
                    artifact.signerSha256,
                    { artifact.apkSha256 },
                    state.bundle,
                ) == LightInstallDecision.Allow

        // Precedence: an explicit "allow all" always wins, then a developer's own signer, then
        // the narrower emulator-signer exception (Signed level only, and never over a purge).
        val exception =
            when {
                level == ToolFilterLevel.AllowAllApks -> AdmissionException.AllowAll
                developerSignerBypass -> AdmissionException.DeveloperHash
                state != null &&
                    emulatorDevelopmentSigner &&
                    purge == null &&
                    level == ToolFilterLevel.AllowLightSignedApks ->
                    AdmissionException.EmulatorDevelopmentKey
                else -> null
            }
        val decision =
            when {
                // Distinguishes "stamp verified but its cert isn't trusted" from a generic bad
                // attestation, so callers can tell revocation apart from a broken/forged stamp.
                normal is LightInstallDecision.Deny &&
                    normal.reason == DenyReason.BadAttestation &&
                    verified != null &&
                    !stampTrusted -> LightInstallDecision.Deny(DenyReason.UntrustedStampCert)
                // Distinguishes "no statement at all" from "a statement that failed to parse".
                normal is LightInstallDecision.Deny &&
                    normal.reason == DenyReason.NotLightBuilt &&
                    artifact.statement == StatementReadResult.Malformed ->
                    LightInstallDecision.Deny(DenyReason.MalformedStatement)
                else -> normal
            }
        val provenance =
            when {
                verifiedStatement != null -> ToolProvenance.LightStamped
                emulatorDevelopmentSigner -> ToolProvenance.EmulatorDevelopment
                else -> ToolProvenance.Unverified
            }
        val outcome =
            when {
                exception != null && purge != null ->
                    ToolEvaluationOutcome.PurgeOverridden(exception, purge)
                exception != null -> ToolEvaluationOutcome.ExceptionGranted(exception)
                historicalNormalAdmission && decision is LightInstallDecision.Deny &&
                    decision.reason in installOnlyDenials -> ToolEvaluationOutcome.PreviouslyAdmitted
                else -> ToolEvaluationOutcome.PolicyDecision(decision)
            }
        return ToolEvaluation(provenance, approved, state?.version, outcome)
    }

    // Never retain an install on missing trust, invalid provenance, or a purge decision.
    private val installOnlyDenials =
        setOf(DenyReason.FilteredOut, DenyReason.NotApproved, DenyReason.SignerNotApprovedForTool)
}
