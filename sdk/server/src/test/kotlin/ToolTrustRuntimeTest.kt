import com.thelightphone.sdk.server.*
import com.thelightphone.sdk.trust.*
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class ToolTrustRuntimeTest {
    @Test
    fun `missed uninstall with identical bytes and timestamps at a new path needs fresh admission`() {
        val directory = Files.createTempDirectory("runtime-fingerprint-")
        val original = directory.resolve("original.apk").toFile()
        val reinstalled = directory.resolve("reinstalled.apk").toFile()
        try {
            ZipOutputStream(original.outputStream()).use {
                it.putNextEntry(ZipEntry("META-INF/light-trust.json"))
                it.write(json.toByteArray())
                it.closeEntry()
            }
            Files.copy(original.toPath(), reinstalled.toPath())
            val backend = Memory()
            var state = TrustState(null, setOf(stamp))
            fun runtime() =
                ToolTrustRuntime(
                    StampVerifier { StampResult.Verified(stamp, emptyList()) },
                    { state },
                    AdmissionStore(backend),
                )
            val meta =
                LightSdkServer.ApkMetadata(
                    "example.tool",
                    "1",
                    7,
                    listOf(signer),
                    listOf(original.path),
                    20,
                    firstInstallTime = 10,
                )
            assertEquals(
                LightInstallDecision.Allow,
                runtime().evaluate(meta, ClientFilterLevel.AllowLightSignedApks).decision,
            )
            assertEquals(
                InstallationFingerprint(original.path, 10, 20),
                backend.values.single().installationFingerprint,
            )
            state = TrustState(null, emptySet())
            val restarted = runtime()
            assertEquals(
                LightInstallDecision.Allow,
                restarted.evaluate(meta, ClientFilterLevel.AllowLightSignedApks).decision,
            )
            for (current in
                listOf(
                    meta.copy(apkPaths = listOf(reinstalled.path)),
                    meta.copy(firstInstallTime = 11),
                    meta.copy(lastUpdateTime = 21),
                )) {
                assertEquals(
                    LightInstallDecision.Deny(DenyReason.UntrustedStampCert),
                    restarted.evaluate(current, ClientFilterLevel.AllowLightSignedApks).decision,
                )
            }
            assertEquals(
                LightInstallDecision.Deny(DenyReason.ArtifactUnavailable),
                restarted
                    .evaluate(
                        meta.copy(firstInstallTime = 0),
                        ClientFilterLevel.AllowLightSignedApks,
                    )
                    .decision,
            )
            assertEquals(
                LightInstallDecision.Allow,
                restarted
                    .evaluate(meta.copy(firstInstallTime = 0), ClientFilterLevel.AllowAllApks)
                    .decision,
            )
            assertEquals(apkSha256(original), apkSha256(reinstalled))
        } finally {
            original.delete()
            reinstalled.delete()
            Files.deleteIfExists(directory)
        }
    }

    @Test
    fun `explicit bypass survives artifact read failure without granting approval`() {
        val meta =
            LightSdkServer.ApkMetadata(
                "example.tool",
                "1",
                7,
                listOf("a".repeat(64)),
                listOf("/does-not-exist"),
                1,
            )
        val bundle = LightTrustBundle(
            schemaVersion = 1,
            version = 42,
            issuedAt = "2026-11-17T00:00:00Z",
            allow = emptyList(),
            purge = emptyList(),
            trustedStampCerts = emptySet(),
            revokedStampCerts = emptySet(),
        )
        val contexts =
            listOf(
                null to ToolTrustContext.TrustUnavailable,
                TrustState(null, emptySet()) to ToolTrustContext.NoBundle,
                TrustState(bundle, emptySet()) to ToolTrustContext.FromBundle(42),
            )
        for ((state, context) in contexts) {
            val runtime =
                ToolTrustRuntime(
                    StampVerifier { error("must not verify missing artifact") },
                    { state },
                    null,
                    developerSignerBypass = { _, _ -> true },
                )
            for (level in ClientFilterLevel.entries) {
                val result = runtime.evaluate(meta, level)
                assertEquals(LightInstallDecision.Allow, result.decision)
                val exception =
                    if (level == ClientFilterLevel.AllowAllApks) AdmissionException.AllowAll
                    else AdmissionException.DeveloperHash
                assertEquals(ToolEvaluationOutcome.ExceptionGranted(exception), result.outcome)
                assertEquals(context, result.trustContext)
                assertFalse(result.mayUseApprovalProtectedApi)
            }
        }
    }

    @Test
    fun `Light signer admits an unstamped tool without recording admission`() {
        val directory = Files.createTempDirectory("runtime-light-signed-")
        val apk = directory.resolve("base.apk").toFile()
        try {
            ZipOutputStream(apk.outputStream()).use {
                it.putNextEntry(ZipEntry("classes.dex"))
                it.closeEntry()
            }
            val backend = Memory()
            val meta =
                LightSdkServer.ApkMetadata(
                    "example.tool",
                    "1",
                    7,
                    listOf(signer),
                    listOf(apk.path),
                    20,
                    firstInstallTime = 10,
                )
            fun runtime(light: Boolean) =
                ToolTrustRuntime(
                    StampVerifier { StampResult.NotPresent },
                    { TrustState(null, setOf(stamp)) },
                    AdmissionStore(backend),
                    lightSigner = { light && it == signer },
                )
            for (level in ClientFilterLevel.entries - ClientFilterLevel.AllowAllApks) {
                assertEquals(
                    ToolEvaluationOutcome.ExceptionGranted(AdmissionException.LightSigned),
                    runtime(light = true).evaluate(meta, level).outcome,
                )
                assertNotEquals(
                    LightInstallDecision.Allow,
                    runtime(light = false).evaluate(meta, level).decision,
                )
            }
            assertTrue(backend.values.isEmpty())
        } finally {
            apk.delete()
            Files.deleteIfExists(directory)
        }
    }

    private val signer = "a".repeat(64)
    private val stamp = "b".repeat(64)
    private val json =
        """{"schemaVersion":1,"tool":{"id":"example.tool","versionCode":7,"versionName":"1","gitUrl":"https://example.test","gitCommit":"abc"},"sdkGitRef":"sdk","devId":"dev","signerSha256":"$signer","buildId":"build","issuedAt":"2026-11-17T00:00:00Z"}"""

    private class Memory : AdmissionPersistence {
        var values = emptyList<AdmissionRecord>()
        var fail = false

        override fun read() = values

        override fun write(records: List<AdmissionRecord>) {
            if (fail) error("disk unavailable")
            values = records
        }
    }

    @Test
    fun `cache avoids repeated verification but current trust and admission remain separate`() {
        val file = Files.createTempFile("runtime-", ".apk").toFile()
        try {
            ZipOutputStream(file.outputStream()).use {
                it.putNextEntry(ZipEntry("META-INF/light-trust.json"))
                it.write(json.toByteArray())
                it.closeEntry()
            }
            val backend = Memory()
            var state = TrustState(null, setOf(stamp))
            var verifications = 0
            val runtime =
                ToolTrustRuntime(
                    StampVerifier {
                        verifications++
                        StampResult.Verified(stamp, emptyList())
                    },
                    { state },
                    AdmissionStore(backend),
                )
            val meta =
                LightSdkServer.ApkMetadata(
                    "example.tool",
                    "1",
                    7,
                    listOf(signer),
                    listOf(file.path),
                    1,
                    firstInstallTime = 1,
                )
            repeat(2) {
                assertEquals(
                    LightInstallDecision.Allow,
                    runtime.evaluate(meta, ClientFilterLevel.AllowLightSignedApks).decision,
                )
            }
            assertEquals(1, verifications)
            assertEquals(1, backend.values.size)
            state = TrustState(null, emptySet())
            assertEquals(
                LightInstallDecision.Allow,
                runtime.evaluate(meta, ClientFilterLevel.AllowLightSignedApks).decision,
            )
            assertNull(runtime.onPackageRemoved(meta.packageName, replacing = true))
            assertEquals(
                LightInstallDecision.Allow,
                runtime.evaluate(meta, ClientFilterLevel.AllowLightSignedApks).decision,
            )
            val retained = runtime.evaluate(meta, ClientFilterLevel.AllowLightApprovedApks)
            assertEquals(ToolEvaluationOutcome.PreviouslyAdmitted, retained.outcome)
            assertFalse(retained.mayUseApprovalProtectedApi)
            assertEquals(
                LightInstallDecision.Deny(DenyReason.UntrustedStampCert),
                runtime
                    .evaluate(
                        meta.copy(isInstalled = false),
                        ClientFilterLevel.AllowLightSignedApks,
                    )
                    .decision,
            )
            runtime.cache.invalidate(meta.packageName)
            runtime.evaluate(meta, ClientFilterLevel.AllowLightSignedApks)
            assertEquals(4, verifications)
            assertEquals(
                AdmissionRemovalOutcome.Removed,
                runtime.onPackageRemoved(meta.packageName, replacing = false),
            )
            assertEquals(
                LightInstallDecision.Deny(DenyReason.UntrustedStampCert),
                runtime.evaluate(meta, ClientFilterLevel.AllowLightSignedApks).decision,
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun `an APK changed during verification is refused and not cached`() {
        val apk = Files.createTempFile("runtime-changing-", ".apk").toFile()
        try {
            ZipOutputStream(apk.outputStream()).use {
                it.putNextEntry(ZipEntry("META-INF/light-trust.json"))
                it.write(json.toByteArray())
                it.closeEntry()
            }
            val original = apk.readBytes()
            val originalModified = Files.getLastModifiedTime(apk.toPath())
            val backend = Memory()
            var verifies = 0
            val runtime =
                ToolTrustRuntime(
                    StampVerifier { paths ->
                        assertEquals(listOf(apk.path), paths)
                        if (++verifies == 1) apk.appendBytes(byteArrayOf(0))
                        StampResult.Verified(stamp, emptyList())
                    },
                    { TrustState(null, setOf(stamp)) },
                    AdmissionStore(backend),
                )
            val meta =
                LightSdkServer.ApkMetadata(
                    "example.tool", "1", 7, listOf(signer), listOf(apk.path), 1, firstInstallTime = 1,
                )
            val level = ClientFilterLevel.AllowLightSignedApks
            assertEquals(
                LightInstallDecision.Deny(DenyReason.ArtifactUnavailable),
                runtime.evaluate(meta, level).decision,
            )
            assertTrue(backend.values.isEmpty())

            apk.writeBytes(original)
            Files.setLastModifiedTime(apk.toPath(), originalModified)
            assertEquals(LightInstallDecision.Allow, runtime.evaluate(meta, level).decision)
            assertEquals(2, verifies)
            assertEquals(1, backend.values.size)
        } finally {
            apk.delete()
        }
    }

    @Test
    fun `approval withdrawal keeps the installed artifact but does not admit an update`() {
        val directory = Files.createTempDirectory("runtime-update-").toFile()
        try {
            fun apk(name: String, statement: String) =
                directory.resolve(name).apply {
                    ZipOutputStream(outputStream()).use {
                        it.putNextEntry(ZipEntry("META-INF/light-trust.json"))
                        it.write(statement.toByteArray())
                        it.closeEntry()
                    }
                }
            val original = apk("original.apk", json)
            val next =
                apk(
                    "update.apk",
                    json.replace("\"versionCode\":7", "\"versionCode\":8")
                        .replace("\"buildId\":\"build\"", "\"buildId\":\"next\""),
                )
            val packageName = "example.tool"
            val approvedLevel = ClientFilterLevel.AllowLightApprovedApks
            val bundle =
                LightTrustBundle(
                    schemaVersion = 1,
                    version = 1,
                    issuedAt = "2026-11-17T00:00:00Z",
                    allow = listOf(
                        TrustApproval(packageName, signer, listOf(ApprovedArtifact.BuildId("build"))),
                    ),
                    purge = emptyList(),
                    trustedStampCerts = setOf(stamp),
                    revokedStampCerts = emptySet(),
                )
            var state: TrustState? = TrustState(bundle, setOf(stamp))
            val backend = Memory()
            val runtime = ToolTrustRuntime(
                StampVerifier { StampResult.Verified(stamp, emptyList()) },
                { state },
                AdmissionStore(backend),
            )
            val installed = LightSdkServer.ApkMetadata(
                packageName, "1", 7, listOf(signer), listOf(original.path), 10, firstInstallTime = 5,
            )
            val initial = runtime.evaluate(installed, approvedLevel)
            assertEquals(LightInstallDecision.Allow, initial.decision)
            assertTrue(initial.mayUseApprovalProtectedApi)
            val admission = backend.values.single()
            assertEquals(1L, admission.admittedUnderBundleVersion)

            val withdrawn = bundle.copy(version = 2, allow = emptyList())
            state = TrustState(withdrawn, setOf(stamp))
            for (level in ClientFilterLevel.entries) {
                val retained = runtime.evaluate(installed, level)
                assertEquals(LightInstallDecision.Allow, retained.decision, level.name)
                assertFalse(retained.mayUseApprovalProtectedApi, level.name)
            }
            val update =
                installed.copy(
                    versionCode = 8,
                    apkPaths = listOf(next.path),
                    lastUpdateTime = 20,
                    isInstalled = false,
                )
            val unapproved = LightInstallDecision.Deny(DenyReason.NotApproved)
            assertEquals(unapproved, runtime.evaluate(update, approvedLevel).decision)
            assertEquals(
                unapproved,
                runtime.evaluate(update.copy(isInstalled = true), approvedLevel).decision,
            )
            assertEquals(
                unapproved,
                runtime.evaluate(installed.copy(isInstalled = false), approvedLevel).decision,
            )
            assertEquals(admission, backend.values.single())

            val updateApproved = withdrawn.copy(
                version = 3,
                allow = listOf(
                    TrustApproval(packageName, signer, listOf(ApprovedArtifact.BuildId("next"))),
                ),
            )
            state = TrustState(updateApproved, setOf(stamp))
            assertEquals(LightInstallDecision.Allow, runtime.evaluate(update, approvedLevel).decision)
            assertEquals(admission, backend.values.single(), "archive checks must not write admission")

            state = null
            val offline = runtime.evaluate(installed, approvedLevel)
            assertEquals(ToolEvaluationOutcome.PreviouslyAdmitted, offline.outcome)
            assertEquals(LightInstallDecision.Allow, offline.decision)
            assertEquals(ToolTrustContext.TrustUnavailable, offline.trustContext)
            assertFalse(offline.mayUseApprovalProtectedApi)
            assertEquals(
                LightInstallDecision.Deny(DenyReason.TrustUnavailable),
                runtime.evaluate(update, approvedLevel).decision,
            )
            assertEquals(
                LightInstallDecision.Deny(DenyReason.TrustUnavailable),
                runtime.evaluate(installed.copy(isInstalled = false), approvedLevel).decision,
            )
            assertEquals(
                LightInstallDecision.Deny(DenyReason.TrustUnavailable),
                runtime.evaluate(update.copy(isInstalled = true), approvedLevel).decision,
            )
            assertEquals(admission, backend.values.single(), "offline checks must not write admission")
            state = TrustState(
                withdrawn.copy(version = 4, purge = listOf(TrustPurge(packageName, "recalled"))),
                setOf(stamp),
            )
            assertEquals(
                LightInstallDecision.Purge("recalled", bundleVersion = 4),
                runtime.evaluate(installed, approvedLevel).decision,
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `admission failure refuses ordinary execution without granting protected access`() {
        val file = Files.createTempFile("runtime-", ".apk").toFile()
        try {
            ZipOutputStream(file.outputStream()).use {
                it.putNextEntry(ZipEntry("META-INF/light-trust.json"))
                it.write(json.toByteArray())
                it.closeEntry()
            }
            val backend = Memory().apply { fail = true }
            val runtime =
                ToolTrustRuntime(
                    StampVerifier { StampResult.Verified(stamp, emptyList()) },
                    { TrustState(null, setOf(stamp)) },
                    AdmissionStore(backend),
                )
            val meta =
                LightSdkServer.ApkMetadata(
                    "example.tool",
                    "1",
                    7,
                    listOf(signer),
                    listOf(file.path),
                    1,
                    firstInstallTime = 1,
                )
            assertEquals(
                LightInstallDecision.Deny(DenyReason.AdmissionUnavailable),
                runtime.evaluate(meta, ClientFilterLevel.AllowLightSignedApks).decision,
            )
            assertTrue(backend.values.isEmpty())
            assertEquals(
                LightInstallDecision.Allow,
                runtime.evaluate(meta, ClientFilterLevel.AllowAllApks).decision,
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun `archive evaluation never writes admission`() {
        val file = Files.createTempFile("runtime-", ".apk").toFile()
        try {
            ZipOutputStream(file.outputStream()).use {
                it.putNextEntry(ZipEntry("META-INF/light-trust.json"))
                it.write(json.toByteArray())
                it.closeEntry()
            }
            val backend = Memory()
            val runtime =
                ToolTrustRuntime(
                    StampVerifier { StampResult.Verified(stamp, emptyList()) },
                    { TrustState(null, setOf(stamp)) },
                    AdmissionStore(backend),
                )
            val meta =
                LightSdkServer.ApkMetadata(
                    "example.tool",
                    "1",
                    7,
                    listOf(signer),
                    listOf(file.path),
                    1,
                    false,
                )
            assertEquals(
                LightInstallDecision.Allow,
                runtime.evaluate(meta, ClientFilterLevel.AllowLightSignedApks).decision,
            )
            assertTrue(backend.values.isEmpty())
        } finally {
            file.delete()
        }
    }
}
