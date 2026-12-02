package com.thelightphone.sdk.emulator

import android.media.session.PlaybackState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIconConfiguration
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeColors
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

private const val ICON_SIZE = 1.8f

enum class MediaControl(
    val action: Long,
    val icon: LightIconConfiguration,
    val send: PlatformMediaSessionObserver.() -> Unit,
) {
    Stop(PlaybackState.ACTION_STOP, LightIcons.STOP, PlatformMediaSessionObserver::stop),
    Play(PlaybackState.ACTION_PLAY, LightIcons.PLAY, PlatformMediaSessionObserver::play),
    Pause(PlaybackState.ACTION_PAUSE, LightIcons.PAUSE, PlatformMediaSessionObserver::pause),
    Previous(PlaybackState.ACTION_SKIP_TO_PREVIOUS, LightIcons.REWIND, PlatformMediaSessionObserver::previous),
    Next(PlaybackState.ACTION_SKIP_TO_NEXT, LightIcons.FAST_FORWARD, PlatformMediaSessionObserver::next),
    Rewind(PlaybackState.ACTION_REWIND, LightIcons.SKIP_BACKWARD_FIFTEEN, PlatformMediaSessionObserver::rewind),
    FastForward(PlaybackState.ACTION_FAST_FORWARD, LightIcons.SKIP_FORWARD_FIFTEEN, PlatformMediaSessionObserver::fastForward),
}

/**
 * Transport controls above now-playing metadata, modeled after LightOS's
 * Standby controls: ±15s for speech, previous/next otherwise, and Stop while
 * paused. Slots the session doesn't support stay blank, and both metadata
 * lines always take their space, so nothing moves as the session changes.
 * [showMetadata] follows LightOS's Audio Details setting.
 * Renders nothing without a [session].
 */
@Composable
fun PlatformMediaSessionControls(
    session: PlatformMediaSession?,
    showMetadata: Boolean,
    onControl: (MediaControl) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (session == null) return
    val (firstLine, secondLine) = metadataLines(session)
    Column(modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().height(2.6f.gridUnitsAsDp())
        ) {
            controlSlots(session).forEach { control ->
                Box(Modifier.width(ICON_SIZE.gridUnitsAsDp()), contentAlignment = Alignment.Center) {
                    if (control != null) {
                        LightIcon(
                            icon = control.icon,
                            size = ICON_SIZE,
                            modifier = Modifier.lightClickable { onControl(control) }
                        )
                    }
                }
            }
        }
        if (showMetadata) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .lightClickable(onClick = onOpen)
                    .padding(top = 1.7f.gridUnitsAsDp())
            ) {
                MetadataLine(firstLine)
                MetadataLine(secondLine)
            }
        }
    }
}

/**
 * The control slots, left to right; a null slot is one the session doesn't
 * support and stays blank. Stop shows while paused whether or not the session
 * advertises it, as LightOS sends it regardless.
 */
internal fun controlSlots(session: PlatformMediaSession): List<MediaControl?> {
    val speech = session.usage == "speech"
    return listOfNotNull(
        if (speech) MediaControl.Rewind else MediaControl.Previous,
        MediaControl.Stop.takeIf { session.isPaused },
        if (session.isPlaying) MediaControl.Pause else MediaControl.Play,
        if (speech) MediaControl.FastForward else MediaControl.Next,
    ).map { control -> control.takeIf { it == MediaControl.Stop || session.supports(it.action) } }
}

/** Artist over title; a lone title moves up to the first line. */
internal fun metadataLines(session: PlatformMediaSession): Pair<String?, String?> {
    val artist = session.artist?.trim()?.ifEmpty { null }
    val title = session.title?.trim()?.ifEmpty { null }
    return (artist ?: title) to title.takeIf { artist != null }
}

@Composable
private fun MetadataLine(text: String?) {
    LightText(
        text = text ?: " ",
        variant = LightTextVariant.Fine,
        align = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth()
    )
}

internal fun previewSession(usage: String, playing: Boolean) = PlatformMediaSession(
    packageName = "com.example.tool",
    title = "A very long episode title that does not fit on one line",
    artist = "Some Artist",
    playbackState = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
    actions = MediaControl.entries.fold(0L) { actions, control -> actions or control.action },
    usage = usage,
)

@Preview(widthDp = 1080 / 3, showBackground = true)
@Composable
fun PlatformMediaSessionControlsMusicPreview() {
    LightTheme(colors = LightThemeColors.Dark) {
        Surface { PlatformMediaSessionControls(previewSession("music", playing = true), true, {}, {}) }
    }
}

@Preview(widthDp = 1080 / 3, showBackground = true)
@Composable
fun PlatformMediaSessionControlsSpeechPreview() {
    LightTheme(colors = LightThemeColors.Light) {
        Surface { PlatformMediaSessionControls(previewSession("speech", playing = false), true, {}, {}) }
    }
}
