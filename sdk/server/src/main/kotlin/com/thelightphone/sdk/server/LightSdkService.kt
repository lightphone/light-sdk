package com.thelightphone.sdk.server

import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PERMISSION_DENIED
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.media.RingtoneManager
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import com.thelightphone.sdk.shared.LightConstants
import com.thelightphone.sdk.shared.LightResult
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.allMethods

class LightSdkService : Service() {

    companion object {
        private const val TAG = "LightSdkService"
    }

    private val settings by lazy { LightSdkServer.provideSdkSettings(this) }

    private fun verifyCallerIsInstalledClient(callingId: Int): Boolean {
        val clientFilterLevel = settings.clientFilterLevel
        return LightSdkServer.isCallerAllowed(
            packageManager.getPackagesForUid(callingId)?.toList().orEmpty(),
            hasSdkMarker = { packageName ->
                packageManager
                    .queryBroadcastReceivers(
                        Intent(LightConstants.ACTION_SDK_MARKER).setPackage(packageName),
                        PackageManager.GET_META_DATA,
                    )
                    .isNotEmpty()
            },
            isAllowed = { packageName ->
                LightSdkServer.isPackageAllowed(clientFilterLevel, this, packageName)
            },
        )
    }

    private fun issueToken(uid: Int): String {
        return LightSdkServer.clientAuthorizations.issue(uid)
    }

    private fun validateToken(uid: Int, token: String?): Boolean {
        return LightSdkServer.clientAuthorizations.validate(uid, token) {
            verifyCallerIsInstalledClient(uid)
        }
    }

    private val binder =
        object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                return when (code) {
                    LightConstants.TRANSACTION_REQUEST -> {
                        data.enforceInterface(LightConstants.ACTION_BIND_SDK_SERVICE)
                        val methodId = data.readString()
                        val payload = data.readString()
                        val token = data.readString()
                        val callingUid = getCallingUid()
                        val callingPid = getCallingPid()
                        val isGetToken = methodId == LightServiceMethod.GetToken.id
                        if (isGetToken) {
                            if (!verifyCallerIsInstalledClient(callingUid)) {
                                Log.w(
                                    TAG,
                                    "Rejected GetToken from unverified caller uid=$callingUid",
                                )
                                reply?.apply {
                                    writeNoException()
                                    writeInt(LightResult.ErrorCode.NoPermission.ordinal)
                                    writeString("caller not verified")
                                }
                                return true
                            }
                        } else {
                            if (!validateToken(callingUid, token)) {
                                Log.w(
                                    TAG,
                                    "Rejected request with invalid token from uid=$callingUid",
                                )
                                reply?.apply {
                                    writeNoException()
                                    writeInt(LightResult.ErrorCode.InvalidToken.ordinal)
                                    writeString("invalid token")
                                }
                                return true
                            }
                        }

                        val result =
                            if (methodId != null) {
                                runCatching { handleRequest(callingUid, callingPid, methodId, payload) }
                                    .getOrElse {
                                        Log.e(TAG, "Error handling request: $methodId", it)
                                        LightResult.Error(LightResult.ErrorCode.Unknown)
                                    }
                            } else
                                LightResult.Error(
                                    LightResult.ErrorCode.InvalidParameters,
                                    "missing method id",
                                )
                        reply?.writeNoException()
                        when (result) {
                            is LightResult.Success -> {
                                reply?.writeInt(-1) // success sentinel
                                reply?.writeString(result.data)
                            }

                            is LightResult.Error -> {
                                reply?.writeInt(result.code.ordinal)
                                reply?.writeString(result.extra)
                            }
                        }
                        true
                    }

                    else -> super.onTransact(code, data, reply, flags)
                }
            }
        }

    private fun handleRequest(
        callingUid: Int,
        callingPid: Int,
        methodId: String,
        payload: String?,
    ): LightResult<String> = runCatching {
        when (allMethods[methodId]) {
            LightServiceMethod.GetToken -> {
                val token = issueToken(callingUid)
                LightResult.Success(
                    LightServiceMethod.GetToken.encodeResponse(
                        LightServiceMethod.GetToken.Response(token = token),
                    ),
                )
            }

            LightServiceMethod.GetVersion -> {
                LightResult.Success(
                    LightServiceMethod.GetVersion.encodeResponse(
                        LightServiceMethod.GetVersion.Response(version = BuildConfig.SDK_VERSION),
                    ),
                )
            }

            LightServiceMethod.SetRingtone -> {
                val request = LightServiceMethod.SetRingtone.decodeRequest(payload!!)
                RingtoneManager.setActualDefaultRingtoneUri(
                    this,
                    request.type,
                    Uri.parse(request.uri),
                )
                LightResult.Success(LightServiceMethod.SetRingtone.encodeResponse(Unit))
            }

            LightServiceMethod.GetKeyboardOptions -> {
                val optionsSnapshot = settings.keyboardOptions
                LightResult.Success(
                    LightServiceMethod.GetKeyboardOptions.encodeResponse(optionsSnapshot),
                )
            }

            LightServiceMethod.GetPermission -> {
                val request = LightServiceMethod.GetPermission.decodeRequest(payload!!)
                val permissionName = request.permissionName
                val permissionResult = runCatching {
                    if (!LightSdkServer.androidPermissionAllowed(callingUid, permissionName)) {
                        return@runCatching LightServiceMethod.GetPermission.Result.BlockedByServer
                    }
                    val androidResult =
                        checkPermission(permissionName, Binder.getCallingPid(), callingUid)
                    when (androidResult) {
                        PERMISSION_GRANTED -> LightServiceMethod.GetPermission.Result.Granted
                        PERMISSION_DENIED -> LightServiceMethod.GetPermission.Result.Denied
                        else -> LightServiceMethod.GetPermission.Result.Unknown
                    }
                }
                    .getOrElse {
                        Log.e(TAG, "GetPermission error", it)
                        LightServiceMethod.GetPermission.Result.Unknown
                    }

                LightResult.Success(
                    LightServiceMethod.GetPermission.encodeResponse(
                        LightServiceMethod.GetPermission.Response(
                            permissionResult = permissionResult,
                        ),
                    ),
                )
            }

            LightServiceMethod.RequestPermissionComponent -> {
                val component = LightSdkServer.permissionActivity
                if (component == null) {
                    Log.e(
                        TAG,
                        "No permissions activity defined by server! Set LightSdkServer.permissionActivity",
                    )
                    LightResult.Error(
                        LightResult.ErrorCode.Unknown,
                        "Server has not defined a component to allow permission acceptance.",
                    )
                } else {
                    val componentName =
                        ComponentName(
                                this@LightSdkService,
                                component,
                            )
                            .flattenToString()
                    val response =
                        LightServiceMethod.RequestPermissionComponent.Response(componentName)
                    LightResult.Success(
                        LightServiceMethod.RequestPermissionComponent.encodeResponse(
                            response,
                        ),
                    )
                }
            }

            LightServiceMethod.GetUserPreferences -> {
                val preferencesSnapshot = settings.userPreferences
                LightResult.Success(
                    LightServiceMethod.GetUserPreferences.encodeResponse(preferencesSnapshot),
                )
            }

            LightServiceMethod.DeviceKeyEvent -> {
                val request = LightServiceMethod.DeviceKeyEvent.decodeRequest(payload!!)
                LightSdkServer.audioVolumeRouting.setLowLevelAudio(
                    callingUid,
                    declaresLowLevelAudio(callingUid),
                )
                LightSdkServer.audioVolumeRouting.keyFrom(callingUid, callingPid)
                LightSdkServer.onDeviceKeyEvent(callingUid, request)
                LightResult.Success(
                    LightServiceMethod.DeviceKeyEvent.encodeResponse(Unit),
                )
            }

            LightServiceMethod.OpenDialer -> {
                val request = LightServiceMethod.OpenDialer.decodeRequest(payload!!)
                val phoneNumber = request.phoneNumber.trim()
                if (phoneNumber.isEmpty()) {
                    return@runCatching LightResult.Error(
                        LightResult.ErrorCode.InvalidParameters,
                        "missing phoneNumber",
                    )
                }
                LightSdkServer.onOpenDialer(callingUid, phoneNumber)
                LightResult.Success(
                    LightServiceMethod.OpenDialer.encodeResponse(Unit),
                )
            }

            LightServiceMethod.OpenBluetoothSettings -> {
                LightSdkServer.onOpenBluetoothSettings(callingUid)
                LightResult.Success(
                    LightServiceMethod.OpenBluetoothSettings.encodeResponse(Unit),
                )
            }

            LightServiceMethod.GetCurrentLocation -> {
                when (val result = LightSdkServer.onGetCurrentLocation(callingUid)) {
                    is LightResult.Success ->
                        LightResult.Success(
                            LightServiceMethod.GetCurrentLocation.encodeResponse(result.data),
                        )
                    is LightResult.Error -> result
                }
            }

            LightServiceMethod.GetDefaultLocation -> {
                when (val result = LightSdkServer.onGetDefaultLocation(callingUid)) {
                    is LightResult.Success ->
                        LightResult.Success(
                            LightServiceMethod.GetDefaultLocation.encodeResponse(result.data),
                        )
                    is LightResult.Error -> result
                }
            }

            LightServiceMethod.RequestLocationUpdates -> {
                when (val result = LightSdkServer.onRequestLocationUpdates(callingUid)) {
                    is LightResult.Success ->
                        LightResult.Success(
                            LightServiceMethod.RequestLocationUpdates.encodeResponse(Unit),
                        )
                    is LightResult.Error -> result
                }
            }

            LightServiceMethod.ReleaseLocationUpdates -> {
                when (val result = LightSdkServer.onReleaseLocationUpdates(callingUid)) {
                    is LightResult.Success ->
                        LightResult.Success(
                            LightServiceMethod.ReleaseLocationUpdates.encodeResponse(Unit),
                        )
                    is LightResult.Error -> result
                }
            }

            LightServiceMethod.GetKeyboardPackage -> {
                val response =
                    LightServiceMethod.GetKeyboardPackage.Response(
                        LightSdkServer.getKeyboardPackage(),
                    )
                LightResult.Success(
                    LightServiceMethod.GetKeyboardPackage.encodeResponse(response),
                )
            }

            LightServiceMethod.ReportAudioUsage -> {
                val request = LightServiceMethod.ReportAudioUsage.decodeRequest(payload!!)
                LightSdkServer.audioVolumeRouting.report(callingUid, callingPid, request.usage)
                LightResult.Success(LightServiceMethod.ReportAudioUsage.encodeResponse(Unit))
            }

            null,
            is LightServiceMethod.CustomServiceMethod<*, *> -> {
                // The app that wraps this server may be able to handle custom methods
                LightSdkServer.customServiceMethodResolver.invoke(callingUid, methodId, payload)
            }
        }
    }
        .getOrElse {
            Log.e(TAG, "Error handling client request:", it)
            LightResult.Error(LightResult.ErrorCode.Unknown)
        }

    @Suppress("DEPRECATION")
    private fun declaresLowLevelAudio(uid: Int): Boolean =
        packageManager.getPackagesForUid(uid).orEmpty().any { packageName ->
            try {
                packageManager
                    .getApplicationInfo(packageName, PackageManager.GET_META_DATA)
                    .metaData
                    ?.getBoolean(LightConstants.CAPABILITY_LOW_LEVEL_AUDIO_MARKER) == true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

    override fun onBind(intent: Intent?): IBinder = binder
}
