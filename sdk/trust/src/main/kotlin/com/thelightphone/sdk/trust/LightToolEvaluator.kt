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

/** The trust state available to the evaluator, independent of the APK's verdict. */
sealed interface ToolTrustContext {
    data object TrustUnavailable : ToolTrustContext

    data object NoBundle : ToolTrustContext

    data class FromBundle(val version: Long) : ToolTrustContext

    companion object {
        fun from(state: TrustState?): ToolTrustContext =
            when {
                state == null -> TrustUnavailable
                state.bundle == null -> NoBundle
                else -> FromBundle(state.bundle.version)
            }
    }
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
    val trustContext: ToolTrustContext,
    val outcome: ToolEvaluationOutcome,
) {
    init {
        val purge =
            when (outcome) {
                is ToolEvaluationOutcome.PolicyDecision -> outcome.decision as? LightInstallDecision.Purge
                is ToolEvaluationOutcome.PurgeOverridden -> outcome.purge
                else -> null
            }
        // a purge and its evaluation must refer to the same bundle
        if (purge != null) {
            require(trustContext == ToolTrustContext.FromBundle(purge.bundleVersion)) {
                "Purge must match the evaluation's trust bundle version"
            }
        }
    }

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
     * Decides what can happen to this [artifact] and whether the bundle approves it.
     *
     * Null [state] means unavailable trust, not an available state with no bundle yet.
     *
     * @param lightSigner the APK is signed with Light's own key: admitted at every level without a
     *   stamp. A matching purge is overridden; purges only target community tools, which are never
     *   Light-signed.
     */
    fun evaluate(
        artifact: ToolArtifact,
        state: TrustState?,
        level: ToolFilterLevel,
        admission: AdmissionRecord? = null,
        developerSignerBypass: Boolean = false,
        emulatorDevelopmentSigner: Boolean = false,
        lightSigner: Boolean = false,
    ): ToolEvaluation {
        val previouslyAdmitted = admission?.matchesNormalAdmission(artifact) == true
        val stamp = artifact.stamp
        // a prior admission can keep a verified stamp usable after its cert is revoked
        val untrustedStampCert =
            stamp is StampResult.Verified &&
                !previouslyAdmitted &&
                stamp.certSha256 !in state?.trustedStampCerts.orEmpty()
        val statement = (artifact.statement as? StatementReadResult.Present)?.statement
        val policyDecision = evaluatePolicy(artifact, statement, state, level, untrustedStampCert)

        val allowAll = level == ToolFilterLevel.AllowAllApks
        // All Tools can let a purged APK run, but protected APIs still need to know about the purge
        val purge =
            if (allowAll) LightInstallPolicy.purgeFor(state?.bundle, artifact.packageName)
            else policyDecision as? LightInstallDecision.Purge

        // only use the statement for approval if the stamp checks out and the statement matches
        val verifiedStatement =
            statement?.takeIf {
                stamp is StampResult.Verified &&
                    !untrustedStampCert &&
                    it.tool.id == artifact.packageName &&
                    it.signerSha256 == artifact.signerSha256 &&
                    it.tool.versionCode == artifact.versionCode
            }
        val approvedByBundle =
            verifiedStatement != null &&
                LightInstallPolicy.checkApproval(
                    verifiedStatement,
                    artifact.signerSha256,
                    { artifact.apkSha256 },
                    state?.bundle,
                ) == LightInstallDecision.Allow

        // All Tools, the developer key and the Light key can override a purge; the emulator key can't
        val exception =
            when {
                allowAll -> AdmissionException.AllowAll
                developerSignerBypass -> AdmissionException.DeveloperHash
                lightSigner -> AdmissionException.LightSigned
                level == ToolFilterLevel.AllowLightSignedApks &&
                    emulatorDevelopmentSigner &&
                    state != null &&
                    purge == null ->
                    AdmissionException.EmulatorDevelopmentKey
                else -> null
            }
        val outcome =
            when {
                exception != null && purge != null ->
                    ToolEvaluationOutcome.PurgeOverridden(exception, purge)
                exception != null -> ToolEvaluationOutcome.ExceptionGranted(exception)
                previouslyAdmitted &&
                    verifiedStatement != null &&
                    policyDecision is LightInstallDecision.Deny &&
                    policyDecision.reason in admissionRetentionDenials ->
                    ToolEvaluationOutcome.PreviouslyAdmitted
                else -> ToolEvaluationOutcome.PolicyDecision(policyDecision)
            }
        val provenance =
            when {
                verifiedStatement != null -> ToolProvenance.LightStamped
                emulatorDevelopmentSigner -> ToolProvenance.EmulatorDevelopment
                else -> ToolProvenance.Unverified
            }
        return ToolEvaluation(provenance, approvedByBundle, ToolTrustContext.from(state), outcome)
    }

    // an update, a reinstall, or an earlier bypass can't borrow a normal admission
    private fun AdmissionRecord.matchesNormalAdmission(artifact: ToolArtifact): Boolean =
        exception == null &&
            packageName == artifact.packageName &&
            apkSha256 == artifact.apkSha256 &&
            signerSha256 == artifact.signerSha256 &&
            versionCode == artifact.versionCode &&
            installationFingerprint != null &&
            installationFingerprint == artifact.installationFingerprint

    private fun evaluatePolicy(
        artifact: ToolArtifact,
        statement: LightTrustStatement?,
        state: TrustState?,
        level: ToolFilterLevel,
        untrustedStampCert: Boolean,
    ): LightInstallDecision {
        if (state == null) return LightInstallDecision.Deny(DenyReason.TrustUnavailable)

        val decision =
            LightInstallPolicy.decide(
                stamp = if (untrustedStampCert) StampResult.NotVerified else artifact.stamp,
                statement = statement,
                packageName = artifact.packageName,
                signerSha256 = artifact.signerSha256,
                apkSha256 = { artifact.apkSha256 },
                manifestVersionCode = artifact.versionCode,
                bundle = state.bundle,
                level = level,
            )
        if (decision !is LightInstallDecision.Deny) return decision

        // policy sees a failed stamp or a missing statement
        // keep the more specific reason if we know it
        return when (decision.reason) {
            DenyReason.BadAttestation ->
                if (untrustedStampCert) LightInstallDecision.Deny(DenyReason.UntrustedStampCert)
                else decision
            DenyReason.NotLightBuilt ->
                if (artifact.statement == StatementReadResult.Malformed)
                    LightInstallDecision.Deny(DenyReason.MalformedStatement)
                else decision
            else -> decision
        }
    }

    // a matching admission covers policy changes or missing trust, not a bad APK or a purge
    private val admissionRetentionDenials =
        setOf(
            DenyReason.TrustUnavailable,
            DenyReason.FilteredOut,
            DenyReason.NotApproved,
            DenyReason.SignerNotApprovedForTool,
        )
}
