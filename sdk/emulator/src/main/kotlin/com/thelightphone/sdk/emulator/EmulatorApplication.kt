package com.thelightphone.sdk.emulator

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Environment
import android.util.Log
import androidx.work.Configuration
import com.thelightphone.backup.BackupScheduler
import com.thelightphone.backup.BackupWorkerFactory
import com.thelightphone.backup.RemoteBackupProvider
import com.thelightphone.lp3Keyboard.textentry.TextEntryProtocol
import com.thelightphone.sdk.emulator.backup.DefaultBackupDependencyProvider
import com.thelightphone.sdk.emulator.backup.dummyCloudBackupLeafView
import com.thelightphone.sdk.emulator.http.EmulatorHttpServer
import com.thelightphone.sdk.server.ClientFilterLevel
import com.thelightphone.sdk.server.DefaultLightSdkServerSettings
import com.thelightphone.sdk.server.LightSdkServer
import com.thelightphone.sdk.server.LightSdkServerSettings
import com.thelightphone.sdk.server.ToolEnforcementController
import com.thelightphone.sdk.server.ToolTrustRuntime
import com.thelightphone.sdk.server.backup.BackupPackageAllowList
import com.thelightphone.sdk.server.backup.BackupScheduleSyncer
import com.thelightphone.sdk.server.backup.DefaultBackupSettingsViewModel
import com.thelightphone.sdk.server.backup.DefaultObservableBackupPreferences
import com.thelightphone.sdk.server.backup.InternalToolBackupSpec
import com.thelightphone.sdk.server.backup.webDavBackupLeafView
import com.thelightphone.sdk.server.toolmanager.developerModeDataView
import com.thelightphone.sdk.server.toolmanager.getApkInboxSignaturesDirectory
import com.thelightphone.sdk.server.toolmanager.readSigningKeyHash
import com.thelightphone.sdk.server.toolmanager.toolInfoFallbackSpec
import com.thelightphone.sdk.shared.LightResult
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.trust.AdmissionStore
import com.thelightphone.sdk.trust.FileAdmissionPersistence
import com.thelightphone.sdk.trust.FileTrustPersistence
import com.thelightphone.sdk.trust.LightTrustBundleVerifier
import com.thelightphone.sdk.trust.LightTrustStore
import com.thelightphone.sdk.trust.TrustBundleCandidateStaging
import com.thelightphone.sdk.trust.TrustResult
import com.thelightphone.sdk.trust.UnavailableTrustStore
import com.thelightphone.sdk.trust.apksig.ApkSigStampVerifier
import com.thelightphone.sdk.ui.LightModalManager
import com.thelightphone.toolmanager.BranchView
import com.thelightphone.toolmanager.DiscoveredToolsBranchProvider
import com.thelightphone.toolmanager.Logger
import com.thelightphone.toolmanager.RootViewSpec
import com.thelightphone.toolmanager.datatree.RootDataTree
import com.thelightphone.toolmanager.datatree.StaticBranchProvider
import java.io.File
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// SHA-256 fingerprint of sdk/keys/lightsdk-dev.jks (alias: lightsdk-dev).
internal const val LIGHTSDK_DEV_CERT_SHA256 =
    "b9c33e29b0ccad2bff11acab55f65a3c517ef4bc92cd9c77785366fa353d5f28"

// Base64 DER SubjectPublicKeyInfo of sdk/emulator/dev-keys/INSECURE-trust-bundle-public.pem.
// Throwaway, emulator-only trust bundle key; see that directory's README.
internal const val EMULATOR_DEV_TRUST_BUNDLE_PUBLIC_KEY =
    "MCowBQYDK2VwAyEAzOvW4GDLmhLQuFHyo+r6xrvQGxyAyZgabdwOAg3PSBc="

private val SIGNER_FINGERPRINT = Regex("[0-9a-f]{64}")

internal fun canonicalSignerFingerprint(value: String): String? =
    value.trim().lowercase().takeIf(SIGNER_FINGERPRINT::matches)

private const val BACKUP_ROOT_PATH = "backup"

class EmulatorApplication : Application(), Configuration.Provider {
    companion object {
        // bumped whenever installed tools may have changed (e.g. an APK finished installing via
        // the SDK), so MainActivity's tool list can re-fetch. safe to update from any thread.
        private val _installedToolsRefreshCount = MutableStateFlow(0)
        val installedToolsRefreshCount = _installedToolsRefreshCount.asStateFlow()
    }

    val lightAudioManager by lazy { LightAudioManager(this) }
    val deviceKeyHandler by lazy { EmulatorDeviceKeyHandler(lightAudioManager) }
    val homeScreenSettings by lazy {
        HomeScreenSettings(getSharedPreferences("emulator-home-screen", MODE_PRIVATE))
    }
    lateinit var platformMediaSessions: PlatformMediaSessionObserver
        private set

    val backupSharedPrefs: SharedPreferences by lazy {
        getSharedPreferences("emulator-backup", MODE_PRIVATE)
    }

    val backupObservablePreferences by lazy {
        DefaultObservableBackupPreferences(backupSharedPrefs)
    }

    private val emulatorPreferences by lazy { getSharedPreferences("emulator", MODE_PRIVATE) }

    internal var enableToolTrustOnRestart: Boolean
        get() = emulatorPreferences.getBoolean("enable_tool_trust", false)
        set(value) {
            emulatorPreferences.edit().putBoolean("enable_tool_trust", value).apply()
        }

    internal val toolTrustEnabled by lazy { enableToolTrustOnRestart }

    val settings: LightSdkServerSettings by lazy {
        val stored = DefaultLightSdkServerSettings(this)
        object : LightSdkServerSettings by stored {
            override var clientFilterLevel: ClientFilterLevel
                get() = if (toolTrustEnabled) stored.clientFilterLevel else ClientFilterLevel.AllowAllApks
                set(value) {
                    stored.clientFilterLevel = value
                }
        }
    }

    private val backupDependencyProvider by lazy {
        val cipher = LightSdkServer.getToolManagerKeyCipher()
        DefaultBackupDependencyProvider(this, toolManagerLogger, cipher, BACKUP_ROOT_PATH)
    }

    private val backupPackageAllowList by lazy { BackupPackageAllowList(backupSharedPrefs) }

    // SHA-256 signer certs that should always be treated as Light-signed for this emulator -
    // the dev cert plus any hash a developer has dropped into the apk inbox signatures dir.
    @Volatile private var validSignatures: List<String> = listOf(LIGHTSDK_DEV_CERT_SHA256)

    private val trustStoreResult by lazy {
        LightTrustStore.open(
            verifier =
                LightTrustBundleVerifier(
                    listOf(Base64.getDecoder().decode(EMULATOR_DEV_TRUST_BUNDLE_PUBLIC_KEY))
                ),
            persistence = FileTrustPersistence(File(filesDir, "trust/bundle.dat").toPath()),
            imagePins = emptySet(),
        )
    }

    val backupSettingsViewModel by lazy {
        object :
            DefaultBackupSettingsViewModel(backupObservablePreferences, backupPackageAllowList) {
            override suspend fun getBackupCapablePackages() =
                backupDependencyProvider.getBackupCapableTools()

            override fun labelForPackage(packageName: String) =
                LightSdkServer.getToolLabel(packageName).toString()

            override fun kickoffBackupWorker() =
                BackupScheduler.enqueueImmediateBackup(this@EmulatorApplication)

            override suspend fun removeStoredCredentials(provider: RemoteBackupProvider) {
                when (provider) {
                    RemoteBackupProvider.WebDav ->
                        backupDependencyProvider.webDavCredentialStorage.removeWebDavCredentials()
                    else -> backupDependencyProvider.tokenStorage.removeOAuthDetails(provider.name)
                }
            }

            override suspend fun cancelBackupWork() {
                BackupScheduler.cancelPeriodic(this@EmulatorApplication)
                BackupScheduler.cancelImmediate(this@EmulatorApplication)
            }

            override fun launchToolManagerForLogin(activity: Activity) {
                LightSdkServer.foregroundToolManagerUi(activity, BACKUP_ROOT_PATH)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Capture the process mode before any settings screen can change the saved preference.
        val enableToolTrust = toolTrustEnabled
        val mollySocketUriString = BuildConfig.MOLLYSOCKET_URI
        with(LightSdkServer) {
            registerLockReceiver(MainActivity::class.java, settings)
            enableNotificationListener()
            customServiceMethodResolver = { _, methodId, _ ->
                if (methodId == "GetMollySocketUri" && mollySocketUriString.isNotEmpty()) {
                    val json = "{\"mollySocketUri\":\"$mollySocketUriString\"}"
                    LightResult.Success(json)
                } else {
                    LightResult.Error(LightResult.ErrorCode.Unknown)
                }
            }
            val pushDomain = BuildConfig.PUSH_DOMAIN.ifEmpty { "http://localhost:8090" }
            pushEndpointFetcher = { _, token, vapid ->
                Log.d("LightEmulator", "getting push endpoint for token: $token, vapid: $vapid")
                "$pushDomain/push/$token"
            }
            provideSdkSettings = { settings }
            if (enableToolTrust) configureToolTrust()
            onRevokeToolResources = { context, packageName ->
                val uid = context.packageManager.getApplicationInfo(packageName, 0).uid
                EmulatorLocationHelper.revokeUid(uid)
            }
            onRevokeToolUid = EmulatorLocationHelper::revokeUid
            permissionActivity = LightSdkPermissionActivity::class.java
            onDeviceKeyEvent = { callingUid, request -> handleDeviceKeyEvent(callingUid, request) }
            onOpenBluetoothSettings = {
                EmulatorNavController.navigateTo(
                    Nav.Settings(startingScreen = EmulatorSettingsNav.Bluetooth)
                )
                foregroundEmulator()
            }
            getKeyboardPackage = ::installedLp3Keyboard
            // emulator is running on local device, automatically approve network
            isNetworkApprovedForToolManager = { true }
            foregroundToolManagerUi = { activity, path ->
                if (activity !is ToolManagerActivity) {
                    val intent =
                        Intent(activity, ToolManagerActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            .putExtra(LightSdkServer.TOOL_MANAGER_PATH_EXTRA, path)
                    activity.startActivity(intent)
                }
            }
            rootToolManagerDataProvider = ::buildToolManagerRoot
            canBeUninstalledByToolManager = { true }
            onApkUninstalled = {
                updateValidSignatures()
                notifyToolTrustChanged()
                _installedToolsRefreshCount.value++
            }
            onApkInstalled = {
                updateValidSignatures()
                notifyToolTrustChanged()
                backupSettingsViewModel.refreshAllowList()
                _installedToolsRefreshCount.value++
            }
            getToolLabel = { packageName ->
                // internal tools don't use typical android package names, check matches here first
                InternalToolBackupSpec.fromPackageName(packageName)?.defaultLabel
                    ?: try {
                        packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager)
                    } catch (_: PackageManager.NameNotFoundException) {
                        packageName
                    }
            }

            canBackUpFromPackage = { tool -> backupPackageAllowList.userAllowedTool(tool) }
            getAlbumPhotoBackupDirs = {
                listOf(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                )
            }
            getAlbumVideoBackupDirs = {
                listOf(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES))
            }

            with(EmulatorLocationHelper) { initLocationHelper(this@EmulatorApplication) }
        }
        updateValidSignatures()
        if (enableToolTrust) {
            ToolEnforcementController.start(this) { _installedToolsRefreshCount.value++ }
        }
        EmulatorHttpServer(
                context = this,
                trustStore = LightSdkServer.trustStore,
                trustBundleCandidateStaging =
                    TrustBundleCandidateStaging(
                        FileTrustPersistence(File(filesDir, "trust/bundle-candidate.dat").toPath())
                    ),
                onTrustChanged = LightSdkServer::notifyToolTrustChanged,
            )
            .start()
        platformMediaSessions = PlatformMediaSessionObserver(this, MainScope())

        val backupScheduleSyncer = BackupScheduleSyncer(this, backupObservablePreferences)
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch { backupScheduleSyncer.run() }
    }

    private fun configureToolTrust() {
        val store = when (val result = trustStoreResult) {
            is TrustResult.Success -> {
                Log.i("LightEmulator", "Trust store opened: ${result.value.state()}")
                result.value
            }
            is TrustResult.Failure -> {
                Log.e("LightEmulator", "Trust store unavailable: ${result.reason}")
                UnavailableTrustStore
            }
        }
        LightSdkServer.trustStore = store
        LightSdkServer.toolTrustRuntime =
            ToolTrustRuntime(
                verifier = ApkSigStampVerifier(),
                trustState = store::state,
                admissionStore =
                    AdmissionStore(
                        FileAdmissionPersistence(File(filesDir, "trust/admission.dat").toPath())
                    ),
                developerSignerBypass = { _, signer -> signer in validSignatures },
                emulatorDevelopmentSigner = { it == LIGHTSDK_DEV_CERT_SHA256 },
            )
    }

    override val workManagerConfiguration: Configuration
        get() =
            Configuration.Builder()
                .setWorkerFactory(
                    BackupWorkerFactory(backupObservablePreferences, backupDependencyProvider)
                )
                .build()

    // text entry goes to the stock LP3 keyboard, if it's been installed on the emulator
    private fun installedLp3Keyboard(): String? =
        try {
            packageManager.getPackageInfo(TextEntryProtocol.LP3_KEYBOARD_PACKAGE, 0)
            TextEntryProtocol.LP3_KEYBOARD_PACKAGE
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }

    // refreshes validSignatures from the dev cert plus any signer hash a developer has dropped
    // into the apk inbox signatures directory (see LightSdkServer.getApkInboxSignaturesDirectory).
    private fun updateValidSignatures() {
        val userAdded =
            LightSdkServer.getApkInboxSignaturesDirectory(this)
                .listFiles { file -> file.isFile }
                ?.mapNotNull { it.readSigningKeyHash()?.let(::canonicalSignerFingerprint) }
                .orEmpty()
        validSignatures = listOf(LIGHTSDK_DEV_CERT_SHA256) + userAdded
    }

    private val toolManagerLogger =
        object : Logger {
            override fun log(tag: String, message: String) {
                Log.d(tag, message)
            }

            override fun reportError(tag: String, exception: Throwable?, message: String) {
                Log.e(tag, message, exception)
            }
        }

    private fun buildToolManagerRoot(): RootDataTree {
        return RootDataTree(
            // when you try to navigate directly to a tool's page but it doesn't have any tool manager
            // functionality, we can fall back to a basic info page
            deepLinkFallback = { toolInfoFallbackSpec(it) }
        ) {
            val developerMode =
                developerModeDataView(this, LightSdkServer.getToolManagerKeyCipher())
            val onBackupLinked: suspend (RemoteBackupProvider) -> Unit = {
                backupObservablePreferences.setActiveProvider(it)
            }
            val backupBranch =
                BranchView(
                    RootViewSpec("Backup", BACKUP_ROOT_PATH),
                    StaticBranchProvider(
                        listOf(
                            dummyCloudBackupLeafView(
                                backupDependencyProvider.tokenStorage,
                                BuildConfig.BACKUP_WORKER_HOST,
                                onLinked = onBackupLinked,
                            ),
                            webDavBackupLeafView(
                                backupDependencyProvider.webDavCredentialStorage,
                                onLinked = onBackupLinked,
                            ),
                        )
                    ),
                )
            val toolBranch =
                DiscoveredToolsBranchProvider(this, toolManagerLogger) {
                    LightSdkServer.isPackageAllowed(settings.clientFilterLevel, this, it)
                }
            BranchView(
                RootViewSpec("root", ""),
                StaticBranchProvider(listOf(developerMode, backupBranch) + toolBranch.getChildren()),
            )
        }
    }

    private fun handleDeviceKeyEvent(
        callingUid: Int,
        request: LightServiceMethod.DeviceKeyEvent.Request,
    ) {
        deviceKeyHandler.onDeviceKeyEventRequest(callingUid, request)?.let { modal ->
            // when the server is done handling the key press, server should re-foreground
            // the app that sent it, if desired
            fun relaunchSender() {
                val componentToRelaunch =
                    request.componentToRelaunch?.let(ComponentName::unflattenFromString)
                startActivity(
                    Intent()
                        .setComponent(componentToRelaunch)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                EmulatorNavController.navigateTo(Nav.Toolbox)
            }

            val keyModal =
                DeviceKeyModal(
                    modal,
                    onMoreClick = {
                        EmulatorNavController.navigateTo(
                            Nav.Settings(backButtonOverride = ::relaunchSender)
                        )
                    },
                    onExpired = { relaunchSender() },
                )
            // show the modal, and then pull this app into focus over the client
            LightModalManager.show(keyModal)
            foregroundEmulator()
        }
    }

    private fun foregroundEmulator() {
        val intent =
            Intent(this.applicationContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }
}
