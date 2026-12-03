package com.thelightphone.sdk.trust

import com.thelightphone.sdk.shared.ToolFilterLevel
import kotlin.test.*
import kotlin.time.Instant

class LightToolEvaluatorTest {
    private val signer = "a".repeat(64)
    private val stampCert = "b".repeat(64)
    private val hash = "c".repeat(64)
    private val statement =
        LightTrustStatement(
            1,
            LightTrustTool("example.tool", 7, "1", "https://example.test", "abc"),
            "sdk",
            "dev",
            signer,
            "build",
            "2026-11-17T00:00:00Z",
        )
    private val fingerprint = InstallationFingerprint("/data/app/example/base.apk", 1, 1)
    private val artifact =
        ToolArtifact(
            "example.tool",
            hash,
            signer,
            7,
            StampResult.Verified(stampCert, emptyList()),
            StatementReadResult.Present(statement),
            fingerprint,
        )
    private val bundle =
        LightTrustBundle(
            1,
            4,
            "2026-11-17T00:00:00Z",
            listOf(
                TrustApproval("example.tool", signer, listOf(ApprovedArtifact.BuildId("build")))
            ),
            emptyList(),
            setOf(stampCert),
            emptySet(),
        )
    private val state = TrustState(bundle, setOf(stampCert))
    private val record =
        AdmissionRecord(
            "example.tool",
            hash,
            signer,
            "example.tool",
            7,
            3,
            ToolFilterLevel.AllowLightSignedApks,
            Instant.fromEpochSeconds(0),
            installationFingerprint = fingerprint,
        )

    private fun evaluate(
        artifact: ToolArtifact = this.artifact,
        state: TrustState? = this.state,
        level: ToolFilterLevel = ToolFilterLevel.AllowLightApprovedApks,
        admission: AdmissionRecord? = null,
        developer: Boolean = false,
        emulator: Boolean = false,
        light: Boolean = false,
    ) = LightToolEvaluator.evaluate(artifact, state, level, admission, developer, emulator, light)

    @Test
    fun `each filter enforces its intended boundary`() {
        for (level in ToolFilterLevel.entries) {
            assertEquals(
                level != ToolFilterLevel.ExcludeAllApks,
                evaluate(level = level).decision == LightInstallDecision.Allow,
            )
        }
        val policy = evaluate()
        assertEquals(
            ToolEvaluationOutcome.PolicyDecision(LightInstallDecision.Allow),
            policy.outcome,
        )
        val bypass = evaluate(developer = true)
        assertEquals(
            ToolEvaluationOutcome.ExceptionGranted(AdmissionException.DeveloperHash),
            bypass.outcome,
        )
        assertTrue(bypass.mayUseApprovalProtectedApi)

        val unapproved = state.copy(bundle = bundle.copy(allow = emptyList()))
        assertEquals(
            LightInstallDecision.Deny(DenyReason.NotApproved),
            evaluate(state = unapproved).decision,
        )
        assertEquals(
            LightInstallDecision.Allow,
            evaluate(state = unapproved, level = ToolFilterLevel.AllowLightSignedApks)
                .decision,
        )
    }

    @Test
    fun `revocation refuses fresh artifact but preserves normal admission`() {
        val revoked = TrustState(bundle.copy(revokedStampCerts = setOf(stampCert)), emptySet())
        assertEquals(
            LightInstallDecision.Deny(DenyReason.UntrustedStampCert),
            evaluate(state = revoked).decision,
        )
        assertEquals(
            LightInstallDecision.Allow,
            evaluate(state = revoked, admission = record).decision,
        )
        assertEquals(
            LightInstallDecision.Deny(DenyReason.UntrustedStampCert),
            evaluate(state = revoked, admission = record.copy(apkSha256 = "d".repeat(64))).decision,
        )
    }

    @Test
    fun `historical exception cannot launder revoked provenance when exception ends`() {
        val revoked = TrustState(bundle, emptySet())
        for (exception in AdmissionException.entries) {
            assertEquals(
                LightInstallDecision.Deny(DenyReason.UntrustedStampCert),
                evaluate(state = revoked, admission = record.copy(exception = exception)).decision,
            )
        }
    }

    @Test
    fun `changed or missing installation evidence cannot grandfather a revoked stamp`() {
        val revoked = state.copy(trustedStampCerts = emptySet())
        for (current in
            listOf(
                null,
                fingerprint.copy(baseApkPath = "/data/app/reinstalled/base.apk"),
                fingerprint.copy(firstInstallTimeMillis = 2),
                fingerprint.copy(lastUpdateTimeMillis = 2),
            )) {
            assertEquals(
                LightInstallDecision.Deny(DenyReason.UntrustedStampCert),
                evaluate(
                        artifact = artifact.copy(installationFingerprint = current),
                        state = revoked,
                        admission = record,
                    )
                    .decision,
            )
        }
        assertEquals(
            LightInstallDecision.Allow,
            evaluate(state = revoked, admission = record).decision,
        )
        assertEquals(
            LightInstallDecision.Deny(DenyReason.UntrustedStampCert),
            evaluate(state = revoked, admission = record.copy(installationFingerprint = null))
                .decision,
        )
    }

    @Test
    fun `matching normal admission keeps execution but never freezes approval`() {
        val unapproved = state.copy(bundle = bundle.copy(allow = emptyList()))
        for (level in ToolFilterLevel.entries) {
            val retained = evaluate(state = unapproved, admission = record, level = level)
            assertEquals(LightInstallDecision.Allow, retained.decision, level.name)
            assertFalse(retained.approvedByBundle, level.name)
            assertFalse(retained.mayUseApprovalProtectedApi, level.name)
        }
        for (level in listOf(ToolFilterLevel.AllowLightApprovedApks, ToolFilterLevel.ExcludeAllApks)) {
            assertEquals(
                ToolEvaluationOutcome.PreviouslyAdmitted,
                evaluate(state = unapproved, admission = record, level = level).outcome,
            )
        }
        val filtered = evaluate(admission = record, level = ToolFilterLevel.ExcludeAllApks)
        assertEquals(ToolEvaluationOutcome.PreviouslyAdmitted, filtered.outcome)
        assertTrue(filtered.mayUseApprovalProtectedApi)

        val newApprovalSigner = state.copy(
            bundle = bundle.copy(allow = bundle.allow.map { it.copy(signerSha256 = "d".repeat(64)) }),
        )
        val retained = evaluate(state = newApprovalSigner, admission = record)
        assertEquals(ToolEvaluationOutcome.PreviouslyAdmitted, retained.outcome)
        assertFalse(retained.mayUseApprovalProtectedApi)
    }

    @Test
    fun `wrong installation and bypass evidence do not retain admission`() {
        val unapproved = state.copy(bundle = bundle.copy(allow = emptyList()))
        for (mismatched in listOf(
            record.copy(apkSha256 = "d".repeat(64)),
            record.copy(packageName = "another.tool"),
            record.copy(installationFingerprint = null),
            record.copy(installationFingerprint = fingerprint.copy(lastUpdateTimeMillis = 2)),
            record.copy(exception = AdmissionException.DeveloperHash),
        )) {
            assertEquals(
                LightInstallDecision.Deny(DenyReason.NotApproved),
                evaluate(state = unapproved, admission = mismatched).decision,
            )
        }
        assertEquals(
            LightInstallDecision.Deny(DenyReason.BadAttestation),
            evaluate(artifact = artifact.copy(stamp = StampResult.NotVerified), admission = record).decision,
        )
    }

    @Test
    fun `manifest package cannot borrow another tool identity under the same signer`() {
        val result = evaluate(artifact = artifact.copy(packageName = "another.tool"))
        assertEquals(LightInstallDecision.Deny(DenyReason.StatementNotForThisApk), result.decision)
        assertFalse(result.approvedByBundle)
        assertFalse(result.mayUseApprovalProtectedApi)
    }

    @Test
    fun `purge denies protected access even when overridden and approved`() {
        val purge = LightInstallDecision.Purge("recalled", bundleVersion = 4)
        val purged =
            state.copy(bundle = bundle.copy(purge = listOf(TrustPurge(artifact.packageName, purge.reason))))
        val policy = evaluate(state = purged, admission = record)
        assertEquals(ToolEvaluationOutcome.PolicyDecision(purge), policy.outcome)
        assertEquals(ToolTrustContext.FromBundle(purge.bundleVersion), policy.trustContext)
        assertTrue(policy.approvedByBundle)
        assertFalse(policy.mayUseApprovalProtectedApi)

        for ((level, exception) in
            listOf(
                ToolFilterLevel.AllowAllApks to AdmissionException.AllowAll,
                ToolFilterLevel.AllowLightApprovedApks to AdmissionException.DeveloperHash,
            )) {
            val result =
                evaluate(state = purged, level = level, admission = record, developer = true)
            assertEquals(LightInstallDecision.Allow, result.decision)
            assertTrue(result.approvedByBundle)
            assertEquals(ToolEvaluationOutcome.PurgeOverridden(exception, purge), result.outcome)
            assertEquals(policy.trustContext, result.trustContext)
            assertFalse(result.mayUseApprovalProtectedApi)
        }
    }

    @Test
    fun `unapproved tool cannot use protected access even when allowed to run`() {
        val unapproved = state.copy(bundle = bundle.copy(allow = emptyList()))
        for (result in listOf(
            evaluate(state = unapproved, level = ToolFilterLevel.AllowLightSignedApks),
            evaluate(state = unapproved, level = ToolFilterLevel.AllowAllApks),
            evaluate(state = unapproved, developer = true),
        )) {
            assertEquals(LightInstallDecision.Allow, result.decision)
            assertFalse(result.approvedByBundle)
            assertFalse(result.mayUseApprovalProtectedApi)
        }
    }

    @Test
    fun `bypass cannot grant approval to unsigned or mismatched artifacts`() {
        for (input in
            listOf(
                artifact.copy(stamp = StampResult.NotPresent),
                artifact.copy(signerSha256 = "d".repeat(64)),
                artifact.copy(versionCode = 8),
            )) {
            val result = evaluate(artifact = input, developer = true)
            assertEquals(LightInstallDecision.Allow, result.decision)
            assertFalse(result.approvedByBundle)
            assertFalse(result.mayUseApprovalProtectedApi)
        }
    }

    @Test
    fun `an evaluation distinguishes unavailable trust from a store with no bundle`() {
        val level = ToolFilterLevel.AllowLightSignedApks
        val unavailable = evaluate(state = null, level = level)
        val noBundle = evaluate(state = TrustState(null, setOf(stampCert)), level = level)
        val fromBundle = evaluate(level = level)

        assertEquals(ToolTrustContext.TrustUnavailable, unavailable.trustContext)
        assertEquals(LightInstallDecision.Deny(DenyReason.TrustUnavailable), unavailable.decision)
        assertEquals(ToolTrustContext.NoBundle, noBundle.trustContext)
        assertEquals(LightInstallDecision.Allow, noBundle.decision)
        assertEquals(ToolTrustContext.FromBundle(4), fromBundle.trustContext)
        assertEquals(LightInstallDecision.Allow, fromBundle.decision)
    }

    @Test
    fun `purges and overrides cannot be paired with a different trust context`() {
        val purge = LightInstallDecision.Purge("recalled", bundleVersion = 4)
        val outcomes =
            listOf(
                ToolEvaluationOutcome.PolicyDecision(purge),
                ToolEvaluationOutcome.PurgeOverridden(AdmissionException.AllowAll, purge),
            )
        for (outcome in outcomes) {
            val evaluation = ToolEvaluation(
                ToolProvenance.Unverified,
                approvedByBundle = false,
                trustContext = ToolTrustContext.FromBundle(4),
                outcome = outcome,
            )
            for (invalidContext in listOf(
                ToolTrustContext.TrustUnavailable,
                ToolTrustContext.NoBundle,
                ToolTrustContext.FromBundle(5),
            )) {
                assertFailsWith<IllegalArgumentException> {
                    evaluation.copy(trustContext = invalidContext)
                }
            }
        }
    }

    @Test
    fun `trust unavailable retains a matching normal admission but not protected access`() {
        val retained = evaluate(state = null, admission = record)
        assertEquals(LightInstallDecision.Allow, retained.decision)
        assertEquals(ToolEvaluationOutcome.PreviouslyAdmitted, retained.outcome)
        assertEquals(ToolTrustContext.TrustUnavailable, retained.trustContext)
        assertFalse(retained.mayUseApprovalProtectedApi)

        val denied = LightInstallDecision.Deny(DenyReason.TrustUnavailable)
        assertEquals(denied, evaluate(state = null).decision)
        assertEquals(
            denied,
            evaluate(state = null, admission = record.copy(exception = AdmissionException.AllowAll)).decision,
        )
        assertEquals(
            denied,
            evaluate(state = null, admission = record, artifact = artifact.copy(stamp = StampResult.NotVerified)).decision,
        )
        assertEquals(LightInstallDecision.Allow, evaluate(state = null, developer = true).decision)
        assertEquals(
            LightInstallDecision.Allow,
            evaluate(state = null, level = ToolFilterLevel.AllowAllApks).decision,
        )
    }

    @Test
    fun `emulator development support is Signed only and cannot override purge`() {
        val unsigned =
            artifact.copy(stamp = StampResult.NotPresent, statement = StatementReadResult.Absent)
        val result =
            evaluate(
                artifact = unsigned,
                emulator = true,
                level = ToolFilterLevel.AllowLightSignedApks,
            )
        assertEquals(LightInstallDecision.Allow, result.decision)
        assertFalse(result.approvedByBundle)
        assertNotEquals(
            LightInstallDecision.Allow,
            evaluate(artifact = unsigned, emulator = true).decision,
        )
        val purged =
            state.copy(bundle = bundle.copy(purge = listOf(TrustPurge(artifact.packageName, "recalled"))))
        assertIs<LightInstallDecision.Purge>(
            evaluate(
                    artifact = unsigned,
                    emulator = true,
                    level = ToolFilterLevel.AllowLightSignedApks,
                    state = purged,
                )
                .decision
        )
    }

    @Test
    fun `Light-signed tools need no stamp at any level`() {
        val unstamped =
            artifact.copy(stamp = StampResult.NotPresent, statement = StatementReadResult.Absent)
        for (level in ToolFilterLevel.entries) {
            val result = evaluate(artifact = unstamped, light = true, level = level)
            assertEquals(LightInstallDecision.Allow, result.decision, "$level")
            assertFalse(result.approvedByBundle)
        }
        assertEquals(
            ToolEvaluationOutcome.ExceptionGranted(AdmissionException.LightSigned),
            evaluate(artifact = unstamped, light = true, level = ToolFilterLevel.ExcludeAllApks).outcome,
        )
        assertEquals(
            LightInstallDecision.Allow,
            evaluate(artifact = unstamped, light = true, state = null).decision,
        )
        assertNotEquals(LightInstallDecision.Allow, evaluate(artifact = unstamped).decision)
    }

    @Test
    fun `Light-signed tools override a purge`() {
        val unstamped =
            artifact.copy(stamp = StampResult.NotPresent, statement = StatementReadResult.Absent)
        val purged =
            state.copy(bundle = bundle.copy(purge = listOf(TrustPurge(artifact.packageName, "recalled"))))
        for (level in ToolFilterLevel.entries - ToolFilterLevel.AllowAllApks) {
            val result = evaluate(artifact = unstamped, light = true, level = level, state = purged)
            assertEquals(LightInstallDecision.Allow, result.decision, "$level")
            assertEquals(
                AdmissionException.LightSigned,
                (result.outcome as ToolEvaluationOutcome.PurgeOverridden).exception,
                "$level",
            )
            assertFalse(result.mayUseApprovalProtectedApi)
        }
        assertIs<LightInstallDecision.Purge>(
            evaluate(artifact = unstamped, level = ToolFilterLevel.AllowLightSignedApks, state = purged).decision
        )
        assertEquals(
            AdmissionException.AllowAll,
            (evaluate(artifact = unstamped, light = true, level = ToolFilterLevel.AllowAllApks, state = purged)
                    .outcome as ToolEvaluationOutcome.PurgeOverridden)
                .exception,
        )
    }

    @Test
    fun `malformed statement is distinguished and cannot grant approval`() {
        val result = evaluate(artifact = artifact.copy(statement = StatementReadResult.Malformed))
        assertEquals(LightInstallDecision.Deny(DenyReason.MalformedStatement), result.decision)
        assertFalse(result.approvedByBundle)
    }
}
