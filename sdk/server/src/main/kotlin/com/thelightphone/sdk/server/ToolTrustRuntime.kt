package com.thelightphone.sdk.server

import com.thelightphone.sdk.trust.*
import java.io.File
import kotlin.time.Clock

data class StampCacheKey(
    val packageName: String,
    val lastUpdateTime: Long,
    val paths: List<String>,
    val versionCode: Long,
    val signerSha256: String,
    val fileSizes: List<Long>,
    val fileModifiedTimes: List<Long>,
)

interface StampCache {
    fun get(key: StampCacheKey): ToolArtifact?

    fun put(key: StampCacheKey, artifact: ToolArtifact)

    fun invalidate(packageName: String)
}

class InMemoryStampCache : StampCache {
    private val entries = mutableMapOf<StampCacheKey, ToolArtifact>()

    @Synchronized override fun get(key: StampCacheKey) = entries[key]

    @Synchronized
    override fun put(key: StampCacheKey, artifact: ToolArtifact) {
        invalidate(key.packageName)
        entries[key] = artifact
    }

    @Synchronized
    override fun invalidate(packageName: String) {
        entries.keys.removeAll { it.packageName == packageName }
    }
}

/**
 * Host-side glue between artifact verification and the pure [LightToolEvaluator] policy.
 *
 * [evaluate] reads and verifies the on-disk APK, runs it through [LightToolEvaluator] and persists
 * a fresh [AdmissionRecord] via [admissionStore]. Only installed APKs can use a matching record
 * to keep running after an install policy change.
 *
 * @param verifier checks the APK's Light source stamp.
 * @param trustState current trust bundle + trusted stamp certs (`null` means trust is unavailable)
 * @param admissionStore durable record of past successful admissions (`null` means no persistence
 *   is configured)
 * @param developerSignerBypass returns true for a (package, signer cert) pair that should always
 *   install, e.g. a developer's own signing key.
 * @param emulatorDevelopmentSigner returns true for a signer cert recognized as an
 *   emulator/dev-build signer.
 */
class ToolTrustRuntime(
    private val verifier: StampVerifier,
    private val trustState: () -> TrustState?,
    private val admissionStore: AdmissionStore?,
    val cache: StampCache = InMemoryStampCache(),
    private val developerSignerBypass: (String, String) -> Boolean = { _, _ -> false },
    private val emulatorDevelopmentSigner: (String) -> Boolean = { false },
) : ToolTrustEvaluation {
    override fun invalidatePackage(packageName: String) = cache.invalidate(packageName)

    override fun onPackageRemoved(packageName: String, replacing: Boolean): AdmissionRemovalOutcome? {
        invalidatePackage(packageName)
        return if (replacing) null
        else
            admissionStore?.removeAdmission(packageName)
                ?: AdmissionRemovalOutcome.PersistenceFailed
    }

    /** Reads the APK, evaluates it, and confirms admission for installed APKs when required. */
    override fun evaluate(meta: LightSdkServer.ApkMetadata, level: ClientFilterLevel): ToolEvaluation {
        val signer =
            meta.signingCertSha256.singleOrNull()
                ?: return unavailableOrAllowAll(level, DenyReason.ArtifactUnavailable)
        val state =
            try {
                trustState()
            } catch (_: Exception) {
                null
            }
        val trustContext = ToolTrustContext.from(state)
        try {
            val developerBypass = developerSignerBypass(meta.packageName, signer)
            val emulatorSigner = emulatorDevelopmentSigner(signer)

            val artifact =
                try {
                    val fingerprint = meta.installationFingerprint()
                    readArtifact(meta, signer).copy(installationFingerprint = fingerprint)
                } catch (error: Exception) {
                    // try to read the APK even with a bypass so we can still report approval and purge
                    val exception =
                        when {
                            level == ClientFilterLevel.AllowAllApks -> AdmissionException.AllowAll
                            developerBypass -> AdmissionException.DeveloperHash
                            else -> throw error
                        }
                    return exceptionWithoutArtifact(exception, trustContext)
                }

            fun evaluateWithAdmission(admission: AdmissionRecord?) =
                LightToolEvaluator.evaluate(
                    artifact = artifact,
                    state = state,
                    level = level,
                    admission = admission,
                    developerSignerBypass = developerBypass,
                    emulatorDevelopmentSigner = emulatorSigner,
                )

            // an install or update candidate can't borrow the installed APK's admission
            if (!meta.isInstalled) return evaluateWithAdmission(null)

            val initial = evaluateWithAdmission(admissionStore?.admissionOf(artifact.packageName))
            // a bypass or retained admission can't earn a new record
            if (!initial.isAllowedByPolicy()) return initial
            return confirmAdmission(artifact, level, initial, ::evaluateWithAdmission)
        } catch (_: Exception) {
            // only All Tools can allow an APK after an unexpected evaluation failure
            return unavailableOrAllowAll(level, DenyReason.ArtifactUnavailable, trustContext)
        }
    }

    private fun confirmAdmission(
        artifact: ToolArtifact,
        level: ClientFilterLevel,
        initial: ToolEvaluation,
        evaluate: (AdmissionRecord?) -> ToolEvaluation,
    ): ToolEvaluation {
        val outcome =
            admissionStore?.admitInstalled(
                artifact.packageName,
                artifact.apkSha256,
                artifact.installationFingerprint,
            ) {
                // if the store has no matching record, the APK has to pass on its own
                val fresh = evaluate(null)
                val record =
                    if (fresh.isAllowedByPolicy())
                        AdmissionRecord(
                            packageName = artifact.packageName,
                            apkSha256 = artifact.apkSha256,
                            signerSha256 = artifact.signerSha256,
                            toolId = (artifact.statement as? StatementReadResult.Present)?.statement?.tool?.id,
                            versionCode = artifact.versionCode,
                            admittedUnderBundleVersion =
                                (fresh.trustContext as? ToolTrustContext.FromBundle)?.version,
                            admittedUnderLevel = level,
                            admittedAt = Clock.System.now(),
                            installationFingerprint = artifact.installationFingerprint,
                        )
                    else null
                AdmissionEvaluation(fresh.decision, record)
            }
        val refusal =
            when (outcome) {
                is AdmissionOutcome.Admitted -> return evaluate(outcome.record)
                is AdmissionOutcome.Refused -> outcome.decision
                // don't allow the APK if the store couldn't confirm admission
                else -> LightInstallDecision.Deny(DenyReason.AdmissionUnavailable)
            }
        return initial.copy(outcome = ToolEvaluationOutcome.PolicyDecision(refusal))
    }

    private fun ToolEvaluation.isAllowedByPolicy(): Boolean =
        (outcome as? ToolEvaluationOutcome.PolicyDecision)?.decision == LightInstallDecision.Allow

    private fun LightSdkServer.ApkMetadata.installationFingerprint(): InstallationFingerprint? =
        if (isInstalled) InstallationFingerprint(apkPaths.single(), firstInstallTime, lastUpdateTime)
        else null

    /**
     * Reads, hashes, and verifies the APK named by [meta], reusing the cached [ToolArtifact] is
     * possible. Installed artifacts are cached and archives are always read fresh, because a
     * pre-install APK file could have been replaced on disk and there's no signal to invalidate its
     * cache entry.
     */
    private fun readArtifact(meta: LightSdkServer.ApkMetadata, signer: String): ToolArtifact {
        // Split artifact binding is deliberately unsupported until a whole-install hash is
        // specified.
        require(meta.apkPaths.size == 1) { "Split APK admission is unsupported" }
        val files = meta.apkPaths.map(::File)
        require(files.all { it.isFile })
        fun key() =
            StampCacheKey(
                meta.packageName,
                meta.lastUpdateTime,
                meta.apkPaths.toList(),
                meta.versionCode,
                signer,
                files.map { it.length() },
                files.map { it.lastModified() },
            )
        val before = key()
        if (meta.isInstalled)
            cache.get(before)?.let {
                // the cache key alone doesn't establish identity, so we confirm the hit actually
                // matches
                // before trusting a verification result computed for a different
                // package/signer/version.
                require(
                    it.packageName == meta.packageName &&
                        it.signerSha256 == signer &&
                        it.versionCode == meta.versionCode
                )
                return it
            }
        val artifact =
            ToolArtifact(
                meta.packageName,
                apkSha256(files.single()),
                signer,
                meta.versionCode,
                verifier.verify(meta.apkPaths),
                LightTrustStatementReader.read(files.single()),
            )
        // if the file changed underneath verification, the key computed now differs from `before`,
        // so this result must not be cached (or returned) as if it were stable
        require(before == key()) { "Artifact changed during verification" }
        if (meta.isInstalled && artifact.stamp !is StampResult.Unavailable)
            cache.put(before, artifact)
        return artifact
    }

    companion object {
        fun unavailable(reason: DenyReason = DenyReason.TrustUnavailable) =
            unavailable(reason, ToolTrustContext.TrustUnavailable)

        internal fun unavailable(reason: DenyReason, trustContext: ToolTrustContext) =
            ToolEvaluation(
                provenance = ToolProvenance.Unverified,
                approvedByBundle = false,
                trustContext = trustContext,
                outcome = ToolEvaluationOutcome.PolicyDecision(LightInstallDecision.Deny(reason)),
            )

        internal fun exceptionWithoutArtifact(
            exception: AdmissionException,
            trustContext: ToolTrustContext = ToolTrustContext.TrustUnavailable,
        ) =
            ToolEvaluation(
                provenance = ToolProvenance.Unverified,
                approvedByBundle = false,
                trustContext = trustContext,
                outcome = ToolEvaluationOutcome.ExceptionGranted(exception),
            )
    }
}
