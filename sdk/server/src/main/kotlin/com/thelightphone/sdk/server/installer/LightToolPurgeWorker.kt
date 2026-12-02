package com.thelightphone.sdk.server.installer

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Process
import androidx.work.*
import com.thelightphone.sdk.server.LightSdkServer
import com.thelightphone.sdk.server.LightSdkServer.queryInstalledClients
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

internal enum class PurgeUninstallCheck {
    // the package was already uninstalled
    AlreadyRemoved,

    // being extra-careful here: the package is LightOS or has system UID
    Protected,

    // the package is not a Light SDK tool (it was when the purge was queued)
    NotAnSdkTool,

    // none of the above, the tool can be uninstalled
    Removable,
}

/**
 * Runs at the start of every purge attempt, after the bundle has already decided the tool must go,
 * and answers if it's safe to ask Android to uninstall this package.
 *
 * Purges are irreversible, so it doesn't hurt to run a check before requesting the uninstall.
 */
internal fun checkPurgeUninstall(
    packageName: String,
    hostPackageName: String,
    hostUid: Int,
    uid: Int?,
    isInstalledSdkTool: () -> Boolean,
): PurgeUninstallCheck =
    when {
        uid == null -> PurgeUninstallCheck.AlreadyRemoved
        packageName == hostPackageName || uid == hostUid || uid == Process.SYSTEM_UID ->
            PurgeUninstallCheck.Protected
        !isInstalledSdkTool() -> PurgeUninstallCheck.NotAnSdkTool
        else -> PurgeUninstallCheck.Removable
    }

class LightToolPurgeWorker(context: Context, parameters: WorkerParameters) :
    Worker(context, parameters) {
    override fun doWork(): Result {
        val packageName = inputData.getString(PACKAGE) ?: return Result.failure()
        val attemptId = id.toString()
        fun failed(reason: String): Result {
            LightSdkServer.toolEnforcement.onPurgeFailed(
                packageName,
                attemptId,
                reason,
            )
            return Result.failure()
        }

        return try {
            val uid =
                try {
                    applicationContext.packageManager.getApplicationInfo(packageName, 0).uid
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            val isInstalledSdkTool = {
                applicationContext.queryInstalledClients().any {
                    it.packageInfo.packageName == packageName
                }
            }
            val check =
                checkPurgeUninstall(
                    packageName,
                    hostPackageName = applicationContext.packageName,
                    hostUid = applicationContext.applicationInfo.uid,
                    uid = uid,
                    isInstalledSdkTool = isInstalledSdkTool,
                )
            when (check) {
                // an earlier attempt already removed it, e.g. a purge queued again before Android
                // finished uninstalling
                PurgeUninstallCheck.AlreadyRemoved -> return Result.success()
                PurgeUninstallCheck.Protected -> return failed("Package is protected from removal")
                PurgeUninstallCheck.NotAnSdkTool -> return failed("Package is no longer an installed SDK tool")
                PurgeUninstallCheck.Removable -> Unit
            }
            // a queued purge always goes through: purges are permanent, and switching to All Tools
            // or a developer signer afterwards doesn't cancel it
            val callback =
                Intent(applicationContext, LightToolPurgeResultReceiver::class.java)
                    .setData(android.net.Uri.parse("light-tool-purge:$packageName/$attemptId"))
                    .putExtra(PACKAGE, packageName)
                    .putExtra(ATTEMPT, attemptId)
            val pending =
                PendingIntent.getBroadcast(
                    applicationContext,
                    0,
                    callback,
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            applicationContext.packageManager.packageInstaller.uninstall(
                packageName,
                pending.intentSender,
            )
            Result.success()
        } catch (error: Exception) {
            LightSdkServer.reportError(
                "ToolEnforcement",
                error,
                "Purge request failed for $packageName",
            )
            failed("Uninstall request failed")
        }
    }

    companion object {
        const val PACKAGE = "purge_package"
        const val ATTEMPT = "purge_attempt"

        internal fun enqueue(context: Context, packageName: String): String = runBlocking {
            val workManager = WorkManager.getInstance(context)
            val name = "tool_policy_purge_$packageName"
            workManager
                .getWorkInfosForUniqueWorkFlow(name)
                .first()
                .firstOrNull { !it.state.isFinished }
                ?.let {
                    return@runBlocking it.id.toString()
                }
            val request =
                OneTimeWorkRequestBuilder<LightToolPurgeWorker>()
                    .setInputData(workDataOf(PACKAGE to packageName))
                    .build()
            workManager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).await()
            request.id.toString()
        }
    }
}

class LightToolPurgeResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val packageName = intent.getStringExtra(LightToolPurgeWorker.PACKAGE) ?: return
        val status =
            intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_SUCCESS) {
            LightSdkServer.toolTrustRuntime.onPackageRemoved(packageName, false)
            LightSdkServer.toolEnforcement.onPackageRemoved(packageName, false)
            LightSdkServer.onApkUninstalled(packageName)
        } else {
            intent.getStringExtra(LightToolPurgeWorker.ATTEMPT)?.let { attemptId ->
                LightSdkServer.toolEnforcement.onPurgeFailed(
                    packageName,
                    attemptId,
                    "Uninstall failed: status=$status",
                )
            }
            LightSdkServer.reportError(
                "ToolEnforcement",
                null,
                "Purge not completed for $packageName: status=$status",
            )
        }
    }
}
