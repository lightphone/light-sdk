import com.thelightphone.sdk.server.*
import com.thelightphone.sdk.trust.*
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class SdkCallerVerificationTest {
    private val signer = "a".repeat(64)
    private val stamp = "b".repeat(64)
    private val excludeAll = ClientFilterLevel.ExcludeAllApks

    private fun statement(packageName: String) =
        """{"schemaVersion":1,"tool":{"id":"$packageName","versionCode":7,"versionName":"1","gitUrl":"https://example.test","gitCommit":"abc"},"sdkGitRef":"sdk","devId":"dev","signerSha256":"$signer","buildId":"build-$packageName","issuedAt":"2026-11-17T00:00:00Z"}"""

    private fun apk(directory: File, packageName: String) =
        directory.resolve("$packageName.apk").apply {
            ZipOutputStream(outputStream()).use {
                it.putNextEntry(ZipEntry("META-INF/light-trust.json"))
                it.write(statement(packageName).toByteArray())
                it.closeEntry()
            }
        }

    private fun bundle(version: Long, approved: List<String>) =
        LightTrustBundle(
            schemaVersion = 1,
            version = version,
            issuedAt = "2026-11-17T00:00:00Z",
            allow = approved.map {
                TrustApproval(it, signer, listOf(ApprovedArtifact.BuildId("build-$it")))
            },
            purge = emptyList(),
            trustedStampCerts = setOf(stamp),
            revokedStampCerts = emptySet(),
        )

    private class Memory : AdmissionPersistence {
        var values = emptyList<AdmissionRecord>()

        override fun read() = values

        override fun write(records: List<AdmissionRecord>) {
            values = records
        }
    }

    @Test
    fun `exclude all keeps SDK access for admitted tools and refuses the rest`() {
        val directory = Files.createTempDirectory("caller-").toFile()
        val previousRuntime = LightSdkServer.toolTrustRuntime
        val previousEnforcement = LightSdkServer.toolEnforcement
        try {
            val admitted = "example.admitted"
            val newcomer = "example.newcomer"
            fun meta(packageName: String) =
                LightSdkServer.ApkMetadata(
                    packageName, "1", 7, listOf(signer),
                    listOf(apk(directory, packageName).path), 20, firstInstallTime = 10,
                )
            val installed = mapOf(admitted to meta(admitted), newcomer to meta(newcomer))

            var state = TrustState(bundle(1, listOf(admitted)), setOf(stamp))
            LightSdkServer.toolTrustRuntime =
                ToolTrustRuntime(
                    StampVerifier { StampResult.Verified(stamp, emptyList()) },
                    { state },
                    AdmissionStore(Memory()),
                )
            LightSdkServer.toolEnforcement = NoToolEnforcement
            // admitted while approved, at the default level
            assertTrue(
                LightSdkServer.isPackageAllowed(
                    ClientFilterLevel.AllowLightApprovedApks, installed.getValue(admitted),
                )
            )
            // the newcomer is approved now, but was never admitted
            state = TrustState(bundle(2, listOf(newcomer)), setOf(stamp))

            fun allowedAt(level: ClientFilterLevel, packages: List<String>, marker: Boolean = true) =
                LightSdkServer.isCallerAllowed(
                    packages,
                    hasSdkMarker = { marker },
                    isAllowed = { LightSdkServer.isPackageAllowed(level, installed.getValue(it)) },
                )

            assertTrue(allowedAt(excludeAll, listOf(admitted)))
            assertFalse(allowedAt(excludeAll, listOf(newcomer)))
            assertFalse(allowedAt(excludeAll, listOf(admitted), marker = false))
            assertFalse(allowedAt(excludeAll, listOf(admitted, newcomer)))
            assertFalse(allowedAt(excludeAll, emptyList()))

            val changed = installed.getValue(admitted).copy(lastUpdateTime = 21)
            assertFalse(
                LightSdkServer.isCallerAllowed(listOf(admitted), { true }) {
                    LightSdkServer.isPackageAllowed(excludeAll, changed)
                }
            )

            // the default level admits the approved newcomer, so it keeps access at exclude all too
            assertTrue(allowedAt(ClientFilterLevel.AllowLightApprovedApks, listOf(newcomer)))
            assertTrue(allowedAt(excludeAll, listOf(newcomer)))

            LightSdkServer.toolEnforcement =
                object : ToolEnforcement {
                    override fun permitsAccess(packageName: String, evaluation: ToolEvaluation) =
                        packageName != admitted
                }
            assertFalse(allowedAt(excludeAll, listOf(admitted)))
        } finally {
            LightSdkServer.toolTrustRuntime = previousRuntime
            LightSdkServer.toolEnforcement = previousEnforcement
            directory.deleteRecursively()
        }
    }
}
