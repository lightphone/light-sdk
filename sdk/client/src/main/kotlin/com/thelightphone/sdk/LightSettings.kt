package com.thelightphone.sdk

import com.thelightphone.sdk.shared.LightResult
import com.thelightphone.sdk.shared.LightServiceMethod

suspend fun openBluetoothSettings(): LightResult<Unit> =
    callRemoteServiceMethod(LightServiceMethod.OpenBluetoothSettings, Unit)
