package com.thelightphone.sdk.server.toolmanager

import android.content.Context
import android.content.pm.PackageInfo
import com.thelightphone.sdk.shared.LightConstants
import com.thelightphone.toolmanager.DataViewSpec
import com.thelightphone.toolmanager.TextSpec
import java.text.DateFormat
import java.util.Date

fun Context.toolInfoFallbackSpec(toolManagerPath: String): DataViewSpec? {
    // if this path is an authority, strip the trailing authority segment to get the package name
    val authoritySuffix = ".${LightConstants.LIGHT_FILE_PROVIDER_AUTHORITY}"
    val packageName = toolManagerPath.removeSuffix(authoritySuffix)
    if (packageName.isBlank()) return null

    val info = installedPackageInfo(packageName) ?: return null
    val appLabel = info.applicationInfo
        ?.loadLabel(packageManager)
        ?.toString()
        ?.takeIf { it.isNotBlank() }
        ?: packageName

    return TextSpec(
        label = appLabel,
        path = packageName,
        headerText = packageSummary(info),
    )
}

private fun Context.installedPackageInfo(packageName: String): PackageInfo? = try {
    packageManager.getPackageInfo(packageName, 0)
} catch (_: Exception) {
    null
}

private fun packageSummary(info: PackageInfo): String {
    val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    return buildString {
        appendLine("Package Name: ${info.packageName}")
        appendLine("Version: ${info.versionName ?: "unknown"} (${info.longVersionCode})")
        appendLine("Installed: ${dateFormat.format(Date(info.firstInstallTime))}")
        append("Updated: ${dateFormat.format(Date(info.lastUpdateTime))}")
    }
}
