package com.thelightphone.sdk.server.blocklist

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.thelightphone.sdk.server.LightSdkServer
import com.thelightphone.sdk.server.installer.LightApkUninstallWorker
import com.thelightphone.sdk.trust.BlockAction
import com.thelightphone.sdk.trust.BlockMatch
import com.thelightphone.sdk.trust.LightTrustBundleVerifier
import com.thelightphone.sdk.trust.TrustResult
import java.util.concurrent.TimeUnit

private const val TAG = "ToolBlocklistWorker"

class ToolBlocklistWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    companion object {
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ToolBlocklistWorker>(6, TimeUnit.HOURS).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("tool_blocklist", ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }

    override fun doWork(): Result {
        val signed = runCatching { LightSdkServer.fetchTrustBundle() }.getOrNull()
            ?: return Result.success()
        val verifier = LightTrustBundleVerifier(LightSdkServer.trustBundlePublicKeys())
        val bundle = when (val result = verifier.verify(signed.bytes, signed.signature)) {
            is TrustResult.Success -> result.value
            is TrustResult.Failure -> {
                Log.e(TAG, "trust bundle rejected: ${result.reason}")
                return Result.success()
            }
        }

        val blocked = bundle.block
            .filter { it.action == BlockAction.Purge }
            .mapNotNull { (it.match as? BlockMatch.ToolId)?.value }
            .toSet()

        val hostUid = applicationContext.applicationInfo.uid
        for (pkg in blocked) {
            val info = try {
                applicationContext.packageManager.getApplicationInfo(pkg, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                continue
            }
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem || info.uid == hostUid || info.uid == Process.SYSTEM_UID) continue

            Log.i(TAG, "queueing removal of blocked tool $pkg")
            LightApkUninstallWorker.enqueue(applicationContext, pkg)
        }
        return Result.success()
    }
}
