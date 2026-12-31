package com.thelightphone.sdk

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.thelightphone.sdk.shared.LightResult
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.getOrNull

suspend fun openBluetoothSettings(): LightResult<Unit> =
    callRemoteServiceMethod(LightServiceMethod.OpenBluetoothSettings, Unit)

suspend fun getLightSetting(name: String): Boolean? {
    val names = listOf(name)
    val request = LightServiceMethod.GetSettings.Request(names)
    val result = callRemoteServiceMethod(LightServiceMethod.GetSettings, request)
    val response = result.getOrNull()

    if (response == null) {
        return null
    }

    return response.settings[name]
}

@Composable
fun rememberLightSetting(name: String): State<Boolean> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember(name) { mutableStateOf(false) }

    LaunchedEffect(name, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val isEnabled = getLightSetting(name)

            if (isEnabled != null) {
                state.value = isEnabled
            }
        }
    }

    return state
}
