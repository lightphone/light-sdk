package com.thelightphone.uidemo

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.LightCamera
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightCameraController
import com.thelightphone.sdk.ui.LightCameraExposure
import com.thelightphone.sdk.ui.LightCameraPhoto
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class UiDemoCameraViewModel : LightViewModel<Unit>()

class UiDemoCameraScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, UiDemoCameraViewModel>(sealedActivity) {

    override val viewModelClass: Class<UiDemoCameraViewModel>
        get() = UiDemoCameraViewModel::class.java

    override fun createViewModel() = UiDemoCameraViewModel()

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val controller = remember { LightCameraController() }
        val scope = rememberCoroutineScope()
        var exposure by remember { mutableStateOf<LightCameraExposure?>(null) }
        var photo by remember { mutableStateOf<LightCameraPhoto?>(null) }
        var takingPhoto by remember { mutableStateOf(false) }

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Camera"),
                )
                val shown = photo
                if (shown == null) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        LightCamera(
                            controller = controller,
                            onExposure = { exposure = it },
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (takingPhoto) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(LightThemeTokens.colors.background.copy(alpha = 0.5f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(color = LightThemeTokens.colors.content)
                            }
                        }
                    }
                    LightText(text = exposure?.let(::describe) ?: " ", variant = LightTextVariant.Detail)
                    LightText(
                        text = "TAKE PHOTO",
                        variant = LightTextVariant.Copy,
                        lighten = takingPhoto,
                        modifier = Modifier
                            .lightClickable(enabled = !takingPhoto) {
                                takingPhoto = true
                                scope.launch {
                                    try {
                                        photo = controller.takePhoto()
                                    } finally {
                                        takingPhoto = false
                                    }
                                }
                            }
                            .padding(vertical = 0.75f.gridUnitsAsDp()),
                    )
                } else {
                    Image(
                        bitmap = shown.image,
                        contentDescription = "photo",
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    LightText(
                        text = "${shown.image.width}×${shown.image.height} " +
                            (shown.exposure?.let(::describe) ?: ""),
                        variant = LightTextVariant.Detail,
                    )
                    LightText(
                        text = "BACK TO CAMERA",
                        variant = LightTextVariant.Copy,
                        modifier = Modifier
                            .lightClickable { photo = null }
                            .padding(vertical = 0.75f.gridUnitsAsDp()),
                    )
                }
            }
        }
    }

    private fun describe(exposure: LightCameraExposure): String {
        val seconds = exposure.exposureTimeSeconds
        val time = if (seconds >= 1) "${seconds.roundToInt()}s" else "1/${(1 / seconds).roundToInt()}"
        val aperture = (exposure.aperture * 10).roundToInt() / 10.0
        return "$time f/$aperture ISO ${exposure.iso}"
    }
}
