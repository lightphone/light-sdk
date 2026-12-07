package com.thelightphone.sdk.emulator

import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightBarButton.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** LightOS's Settings > Home Screen toggles that change the lock screen, with LightOS's defaults. */
class HomeScreenSettings(private val prefs: SharedPreferences) {
    private val _dateDisplayed = MutableStateFlow(prefs.getBoolean(DATE_DISPLAYED, false))
    val dateDisplayed: StateFlow<Boolean> = _dateDisplayed.asStateFlow()

    private val _audioDetailsEnabled = MutableStateFlow(prefs.getBoolean(AUDIO_DETAILS_ENABLED, true))
    val audioDetailsEnabled: StateFlow<Boolean> = _audioDetailsEnabled.asStateFlow()

    fun setDateDisplayed(displayed: Boolean) {
        prefs.edit().putBoolean(DATE_DISPLAYED, displayed).apply()
        _dateDisplayed.value = displayed
    }

    fun setAudioDetailsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(AUDIO_DETAILS_ENABLED, enabled).apply()
        _audioDetailsEnabled.value = enabled
    }

    private companion object {
        const val DATE_DISPLAYED = "date_displayed"
        const val AUDIO_DETAILS_ENABLED = "audio_details_enabled"
    }
}

@Composable
fun HomeScreenSettingsScreen(settings: HomeScreenSettings, onBackPressed: () -> Unit) {
    val dateDisplayed by settings.dateDisplayed.collectAsState()
    val audioDetailsEnabled by settings.audioDetailsEnabled.collectAsState()
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            LightTopBar(
                leftButton = LightIcon(icon = LightIcons.BACK, onClick = onBackPressed),
                center = LightTopBarCenter.Text("Home Screen"),
                modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
            )
            Column(Modifier.padding(horizontal = 16.dp)) {
                Toggle("DISPLAY DATE", dateDisplayed) { settings.setDateDisplayed(!dateDisplayed) }
                Toggle("AUDIO DETAILS", audioDetailsEnabled) {
                    settings.setAudioDetailsEnabled(!audioDetailsEnabled)
                }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, onToggle: () -> Unit) {
    LightText(
        text = "$label: ${if (on) "ON" else "OFF"}",
        variant = LightTextVariant.Copy,
        modifier = Modifier
            .clickable(onClick = onToggle)
            .padding(vertical = 0.75f.gridUnitsAsDp()),
    )
}
