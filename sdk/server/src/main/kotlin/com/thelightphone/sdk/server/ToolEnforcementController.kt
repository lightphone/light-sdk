package com.thelightphone.sdk.server

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import com.thelightphone.sdk.server.LightSdkServer.queryInstalledClients
import com.thelightphone.sdk.server.installer.LightToolPurgeWorker
import com.thelightphone.sdk.trust.ToolEvaluation
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking

class ToolEnforcementController private constructor(
    hostContext: Context,
    private val onReconciled: () -> Unit = {},
) : ToolEnforcement {
    private val context = hostContext.applicationContext
    private val pending = AtomicBoolean(false)
    private val status = ToolEnforcementStatus()
    val snapshot = status.snapshot
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "tool-enforcement").apply { isDaemon = true }
    }
    @Volatile private var lastUids: Map<String, Int> = emptyMap()

    private val backend =
        object : ToolEnforcementBackend {
            override fun revokeSdkAuthorization(packageName: String) {
                val uid =
                    context.packageManager
                        .getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
                        .uid
                LightSdkServer.clientAuthorizations.revoke(uid)
            }

            override fun cleanupHostResources(packageName: String) {
                val failures = mutableListOf<Exception>()
                fun attempt(action: () -> Unit) {
                    try {
                        action()
                    } catch (error: Exception) {
                        failures += error
                    }
                }
                attempt { LightSdkServer.toolResources.revoke(packageName) }
                attempt {
                    runBlocking {
                        LightPushRegistry.removePackage(
                            context,
                            packageName,
                        )
                    }
                }
                attempt { LightSdkServer.onRevokeToolResources(context, packageName) }
                if (failures.isNotEmpty())
                    throw IllegalStateException("Host cleanup incomplete", failures.first()).also {
                        failures.drop(1).forEach(it::addSuppressed)
                    }
            }

            override fun allowSdkAuthorization(packageName: String) {
                LightSdkServer.toolResources.allow(packageName)
            }

            override fun purge(packageName: String): String {
                val app = context.packageManager.getApplicationInfo(packageName, 0)
                require(
                    packageName != context.packageName &&
                        app.uid != context.applicationInfo.uid &&
                        app.uid != Process.SYSTEM_UID,
                ) { "Refusing to purge the host or a core shared UID" }
                return LightToolPurgeWorker.enqueue(context, packageName)
            }
        }
    private val coordinator = ToolEnforcementCoordinator(backend)

    private fun registerPackageEvents() {
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addDataScheme("package")
            }
        val receiver = ToolPackageChangeReceiver()
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }

    override fun permitsAccess(packageName: String, evaluation: ToolEvaluation): Boolean {
        val observed = snapshot.value
        return !observed.checking &&
            !observed.failed &&
            coordinator.permitsAccess(packageName) &&
            snapshot.value.revision == observed.revision
    }

    override fun requestReconciliation() {
        status.request()
        pending.set(true)
        executor.execute {
            while (pending.getAndSet(false)) {
                val revision = snapshot.value.revision
                try {
                    val clients = context.queryInstalledClients()
                    lastUids =
                        lastUids +
                            clients
                                .mapNotNull { client ->
                                    client.packageInfo.applicationInfo?.uid?.let {
                                        client.packageInfo.packageName to it
                                    }
                                }
                                .toMap()
                    val level = LightSdkServer.provideSdkSettings(context).clientFilterLevel
                    val evaluations =
                        clients
                            .map { it.packageInfo.packageName }
                            .distinct()
                            .filter { it != context.packageName }
                            .map { it to LightSdkServer.evaluateTool(level, context, it) }
                    val results = coordinator.reconcileAll(evaluations)
                    status.complete(revision, results)
                    for (result in results.filter { it.containment == ToolContainment.Failed }) {
                        LightSdkServer.reportError(
                            "ToolEnforcement",
                            null,
                            "${result.packageName}: ${result.containment}: ${result.failures.joinToString()}",
                        )
                    }
                    if (revision == snapshot.value.revision) onReconciled()
                } catch (error: Exception) {
                    coordinator.invalidate()
                    status.fail(revision)
                    LightSdkServer.reportError(
                        "ToolEnforcement",
                        error,
                        "Reconciliation failed; access remains restricted",
                    )
                }
            }
        }
    }

    override fun onPackageRemoved(packageName: String, replacing: Boolean) {
        executor.execute {
            lastUids[packageName]?.let { uid ->
                LightSdkServer.clientAuthorizations.revoke(uid)
                try {
                    LightSdkServer.onRevokeToolUid(uid)
                } catch (error: Exception) {
                    LightSdkServer.reportError(
                        "ToolEnforcement",
                        error,
                        "Removed UID cleanup failed",
                    )
                }
            }
            try {
                LightSdkServer.toolResources.revoke(packageName)
            } catch (error: Exception) {
                LightSdkServer.reportError(
                    "ToolEnforcement",
                    error,
                    "Removed package resource cleanup failed",
                )
            }
            try {
                runBlocking { LightPushRegistry.removePackage(context, packageName) }
            } catch (error: Exception) {
                LightSdkServer.reportError(
                    "ToolEnforcement",
                    error,
                    "Removed package push cleanup failed",
                )
            }
        }
        requestReconciliation()
    }

    override fun onPurgeOutcome(packageName: String, attemptId: String, outcome: ToolPurgeOutcome) {
        executor.execute { status.purgeFinished(packageName, attemptId, outcome) }
    }

    companion object {
        @Synchronized
        fun start(context: Context, onReconciled: () -> Unit = {}): ToolEnforcementController? {
            (LightSdkServer.toolEnforcement as? ToolEnforcementController)?.let {
                it.requestReconciliation()
                return it
            }
            LightSdkServer.toolEnforcement = RequiredToolEnforcement
            return try {
                ToolEnforcementController(context, onReconciled)
                    .also {
                        it.registerPackageEvents()
                        LightSdkServer.toolEnforcement = it
                        it.requestReconciliation()
                    }
            } catch (error: Exception) {
                LightSdkServer.reportError(
                    "ToolEnforcement",
                    error,
                    "Could not start tool enforcement",
                )
                null
            }
        }
    }
}
