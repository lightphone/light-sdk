package com.thelightphone.sdk.emulator

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.thelightphone.backup.BackupPreferences
import com.thelightphone.sdk.emulator.Nav.*
import com.thelightphone.sdk.server.LightSdkServer
import com.thelightphone.sdk.server.LightSdkServer.queryEnabledClients
import com.thelightphone.sdk.server.LightSdkServer.runningAsSystemApp
import com.thelightphone.sdk.server.LightSdkServerSettings
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightModalManager
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeColors
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.gridUnitsAsDp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {

    val lightAudioManager get() = (application as EmulatorApplication).lightAudioManager
    val platformMediaSessions get() = (application as EmulatorApplication).platformMediaSessions
    val homeScreenSettings get() = (application as EmulatorApplication).homeScreenSettings
    val backupSettingsViewModel get() = (application as EmulatorApplication).backupSettingsViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (!runningAsSystemApp) {
            Log.w(
                "LightEmulator",
                "WARNING: LightOS emulator is NOT running as a system app and may not work."
            )
        }
        val serverSettings = LightSdkServer.provideSdkSettings(this)
        setContent {
            val themeColors by LightThemeController.colors.collectAsState()
            LightTheme(colors = themeColors) {
                Box(Modifier.fillMaxSize()) {
                    PrimaryUI(serverSettings, lightAudioManager)
                    val modal by LightModalManager.activeModal.collectAsState()
                    modal?.Content()
                }
            }
        }
    }

    @Composable
    private fun PrimaryUI(
        serverSettings: LightSdkServerSettings,
        lightAudioManager: LightAudioManager
    ) {
        val currentNav by EmulatorNavController.currentNav.collectAsState()
        when (val navSnapshot = currentNav) {
            Nav.LockScreen -> {
                val mediaSession by platformMediaSessions.state.collectAsState()
                val dateDisplayed by homeScreenSettings.dateDisplayed.collectAsState()
                val audioDetailsEnabled by homeScreenSettings.audioDetailsEnabled.collectAsState()
                LightLockscreen(
                    mediaSession = mediaSession,
                    dateDisplayed = dateDisplayed,
                    audioDetailsEnabled = audioDetailsEnabled,
                    onMediaControl = { it.send(platformMediaSessions) },
                    onMediaOpen = platformMediaSessions::open,
                ) {
                    EmulatorNavController.navigateTo(Nav.Toolbox)
                }
            }

            Nav.Toolbox -> {
                ToolList(
                    fetchExternalTools = {
                        queryEnabledClients(serverSettings).map {
                            val appInfo = it.packageInfo.applicationInfo!!
                            val label = LightSdkServer
                                .getToolLabel(appInfo.packageName)
                                .toString()
                            ExternalTool(label, it.packageInfo.packageName)
                        }
                    }, launchPackage = {
                        packageManager.getLaunchIntentForPackage(it)?.let { intent ->
                            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                            val options =
                                android.app.ActivityOptions.makeCustomAnimation(
                                    this@MainActivity,
                                    0,
                                    0
                                )
                            startActivity(intent, options.toBundle())
                        }
                    }, launchDefaultTool = {
                        when (it) {
                            DefaultTool.Settings -> EmulatorNavController.navigateTo(Settings())
                            DefaultTool.ToolManager -> LightSdkServer.foregroundToolManagerUi(this, null)
                        }
                    })
            }

            is Nav.Settings -> {
                val emulator = application as EmulatorApplication
                val emulatorSettingsAudio = object : EmulatorSettingsAudio {
                    override fun setRingerVolume(normalized: Float) =
                        lightAudioManager.setRingerVolume(normalized)

                    override val ringerVolume: StateFlow<Float> = lightAudioManager.ringerVolume
                }
                EmulatorSettings(
                    serverSettings,
                    emulatorSettingsAudio,
                    homeScreenSettings,
                    navSnapshot,
                    backupSettingsViewModel,
                    toolTrustEnabled = emulator.toolTrustEnabled,
                    toolTrustOnRestart = emulator.enableToolTrustOnRestart,
                    onToolTrustOnRestartChanged = { emulator.enableToolTrustOnRestart = it },
                ) {
                    EmulatorNavController.navigateTo(Nav.Toolbox)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val screenTurnedOff =
            intent.extras?.getBoolean(LightSdkServer.SCREEN_OFF_FLAG, false) == true
        if (screenTurnedOff) {
            EmulatorNavController.navigateTo(Nav.LockScreen)
        }
    }
}

private sealed class Tool(val label: String)
private class ExternalTool(label: String, val packageName: String) : Tool(label)
private sealed class DefaultTool(label: String) : Tool(label) {
    object Settings : DefaultTool("Settings")
    object ToolManager : DefaultTool("Tool Manager")
}


private val defaultTools: List<Tool> = listOf(
    DefaultTool.Settings,
    DefaultTool.ToolManager
)

@Composable
private fun ToolList(
    fetchExternalTools: suspend () -> List<Tool>,
    launchPackage: (String) -> Unit,
    launchDefaultTool: (DefaultTool) -> Unit
) {
    // TODO page indicator
    val toolPageSize = 6
    var currentPageIndex by remember { mutableIntStateOf(0) }
    var pages by remember { mutableStateOf(defaultTools.chunked(toolPageSize)) }
    val currentPage by remember {
        derivedStateOf {
            pages.getOrNull(currentPageIndex) ?: pages.first()
        }
    }
    val refreshCount by EmulatorApplication.installedToolsRefreshCount.collectAsState()
    LaunchedEffect(refreshCount) {
        val externalTools = fetchExternalTools()
        pages = (defaultTools + externalTools).chunked(toolPageSize)
    }
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState {},
                onDragStopped = { velocity ->
                    if (velocity < -200f && currentPageIndex < pages.size - 1) {
                        currentPageIndex++
                    } else if (velocity > 200f && currentPageIndex > 0) {
                        currentPageIndex--
                    }
                }
            ),
            verticalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            for (tool in currentPage) {
                LightText(
                    text = tool.label,
                    variant = LightTextVariant.Subtitle,
                    modifier = Modifier.clickable {
                        when (tool) {
                            is DefaultTool -> launchDefaultTool(tool)
                            is ExternalTool -> launchPackage(tool.packageName)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun LightLockscreen(
    mediaSession: PlatformMediaSession?,
    dateDisplayed: Boolean,
    audioDetailsEnabled: Boolean,
    onMediaControl: (MediaControl) -> Unit,
    onMediaOpen: () -> Unit,
    onUnlockClicked: () -> Unit,
) {
    Surface {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .padding(1f.gridUnitsAsDp())
        ) {
            Row(Modifier.fillMaxWidth()) {
                LightIcon(icon = LightIcons.WIFI, size = 1f)
                Spacer(Modifier.width(0.5f.gridUnitsAsDp()))
                LightIcon(icon = LightIcons.BLUETOOTH, size = 1f)
                Spacer(Modifier.weight(1f))
                LightIcon(icon = LightIcons.BATTERY_CHARGING, size = 1f)
            }
            var time by remember { mutableStateOf(LocalTime.now()) }
            LaunchedEffect(Unit) {
                while (true) {
                    time = LocalTime.now()
                    delay(1000)
                }
            }
            val formatter = remember { DateTimeFormatter.ofPattern("h:mm") }
            val dateFormatter = remember { DateTimeFormatter.ofPattern("EEEE, MMMM d") }
            var date by remember { mutableStateOf(LocalDate.now()) }
            LaunchedEffect(Unit) {
                while (true) {
                    date = LocalDate.now()
                    delay(60_000)
                }
            }
            val clock = @Composable { LightText(time.format(formatter), variant = LightTextVariant.Title) }
            // Like LightOS, the clock's position follows whether a session existed when the lock
            // screen opened, so stopping playback doesn't reflow the screen until it reopens.
            val hadMediaSessionAtOpen = remember { mediaSession != null }
            // the date line keeps its space while hidden, so nothing moves when it's toggled
            val dateLine = @Composable {
                LightText(if (dateDisplayed) date.format(dateFormatter) else " ", variant = LightTextVariant.Copy)
            }
            if (hadMediaSessionAtOpen) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 1f.gridUnitsAsDp())
                        .padding(top = (1f + 1.69f).gridUnitsAsDp(), bottom = 2f.gridUnitsAsDp())
                ) {
                    dateLine()
                    Spacer(Modifier.height(0.29f.gridUnitsAsDp()))
                    clock()
                    PlatformMediaSessionControls(mediaSession, audioDetailsEnabled, onMediaControl, onMediaOpen)
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 1f.gridUnitsAsDp())
                        .padding(top = (1f + 2f).gridUnitsAsDp(), bottom = 2f.gridUnitsAsDp())
                ) {
                    dateLine()
                    Box(Modifier.padding(bottom = 1.25f.gridUnitsAsDp())) { clock() }
                    Box(Modifier.fillMaxWidth().padding(bottom = 1.5f.gridUnitsAsDp())) {
                        if (mediaSession == null) {
                            Spacer(Modifier.height(3f.gridUnitsAsDp()))
                        } else {
                            PlatformMediaSessionControls(mediaSession, audioDetailsEnabled, onMediaControl, onMediaOpen)
                        }
                    }
                }
            }
            Box(Modifier.clickable(onClick = onUnlockClicked)) {
                LightIcon(
                    icon = LightIcons.CIRCLE,
                    size = 2f
                )
            }
        }
    }
}

@Preview(widthDp = 1080 / 3, heightDp = 1240 / 3, showBackground = true)
@Composable
fun LockScreenPreview() {
    LightTheme(colors = LightThemeColors.Dark) {
        LightLockscreen(null, dateDisplayed = false, audioDetailsEnabled = true, {}, {}) { }
    }
}

@Preview(widthDp = 1080 / 3, heightDp = 1240 / 3, showBackground = true)
@Composable
fun LockScreenPreviewLight() {
    LightTheme(colors = LightThemeColors.Light) {
        LightLockscreen(previewSession("music", playing = true), dateDisplayed = true, audioDetailsEnabled = true, {}, {}) { }
    }
}
