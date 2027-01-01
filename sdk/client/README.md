# `:sdk:client`

The client library that every Light tool compiles against. It re-maps/simplifies the default Android app lifecycles, hands you a Compose-friendly screen/view-model framework, and brokers communication with LightOS (or the [emulator](../emulator)) over the SDK service binding.


## Building blocks

### Screens

A screen is a piece of UI plus its lifecycle hooks. Most tools subclass `LightScreen<R, VM>`, which pairs a `SimpleLightScreen<R>` with a `LightViewModel<R>`:

```kotlin
@InitialScreen
class HomeScreen(activity: SealedLightActivity)
    : LightScreen<Unit, HomeScreenViewModel>(activity) {

    override val viewModelClass = HomeScreenViewModel::class.java
    override fun createViewModel() = HomeScreenViewModel(fileShare)

    @Composable
    override fun Content() {
        // your Compose UI
    }
}
```

- `R` is the *result type* the screen can return to whoever opened it (`Unit` if it doesn't return anything).
- The class annotated with `@InitialScreen` is the boot screen. The SDK scans for it at startup; excluding it (or having more than one) will fail the build.
- `SimpleLightScreen` is the no-view-model variant if you don't need one.
- Override `willShow`, `willHide`, `onAppPause`, `onScreenDestroy` for lifecycle hooks.

### View models

Model-View-ViewModel architecture is relatively popular for standard Android application development, so we included some classes that wrap standard Android MVVM APIs. You do not have to use them! Have your tool's Screens extend `SimpleLightScreen` if you want to avoid MVVM. Otherwise extend `LightScreen` and specify your `LightViewModel` class.

`LightViewModel<R>` extends [`androidx.lifecycle.ViewModel`](https://developer.android.com/topic/libraries/architecture/viewmodel) and adds Light-specific hooks:

```kotlin
class HomeScreenViewModel(private val fileShare: LightFileShare)
    : LightViewModel<Unit>() {

    val items = MutableStateFlow<List<String>>(emptyList())

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        items.value = fileShare.list("ringtones")
    }

    override fun onBackPressed(): Boolean = false  // true to consume the back press
}
```

### Navigation

From any screen:

```kotlin
navigateTo(::DetailScreen) { result ->
    // called when DetailScreen.goBack(result) fires
}
```

`navigateTo` takes a `(SealedLightActivity) -> SimpleLightScreen<R>` factory and an optional result callback. To return a value, call `goBack(result)` on the child screen.

The SDK manages its own back stack and renders a back bar at the bottom of the screen. The system back gesture is wired to the same logic; you don't need to handle it yourself.

### Per-screen storage and files

Every screen gets:

- `dataStore: DataStore<Preferences>` — a shared Preferences DataStore (named `DEFAULT_DATASTORE`) for the whole tool.
- `filesDir: File` — the standard app private files directory.
- `fileShare: LightFileShare` — files written here can be read by LightOS via a content provider (e.g., ringtones, wallpapers).
- `textEntry: LightTextEntry` — low-level access to the keyboard app; most tools want `editText` instead (see [Text entry](#text-entry)).

### Audio

`LightAudio` provides a minimal and opinionated API for dealing with sound input and output, both at the file (`LightAudioPlayer`,  `LightAudioRecorder`) and buffer levels (`LightAudioVoice`, `LightAudioCapture`).
[`:examples:audio-demo`](../../examples/audio-demo) has a complete app demo of the current functionality.

Attached players follow the tool screen lifecycle. Detached players opt into
service-owned playback that can continue after the screen leaves.

#### Setup and lifecycle

`LightAudio` is constructed from the `SealedLightActivity` the screen already receives.
Pass it into your view model, create players, recorders, capture sources, and PCM voices there, and release their handles in `onCleared()`.

`newPlayer()` creates an attached player by default.
Its playback belongs to the tool screen and `release()` stops it.
A detached player moves playback ownership to an SDK service, so `release()` disconnects the tool handle but does not stop playback.
Call `stop()` before `release()` when the tool intends to end detached playback.

```kotlin
class PlayerViewModel(audio: LightAudio) : LightViewModel<Unit>() {
    private val player: LightAudioPlayer = audio.newPlayer()

    override fun onCleared() {
        player.release()
        super.onCleared()
    }
}

class PlayerScreen(private val sealedActivity: SealedLightActivity) : LightScreen<Unit, PlayerViewModel>(sealedActivity) {
    override val viewModelClass = PlayerViewModel::class.java
    override fun createViewModel() = PlayerViewModel(DefaultLightAudio(sealedActivity))

    @Composable
    override fun Content() {
        // your UI
    }
}
```

#### Player

`LightAudioPlayer` plays files, bundled assets, and local or remote URLs. A player owns one queue and exposes its state through `StateFlow` objects: `positionMs`, `durationMs`, `isPlaying`, `playWhenReady`, `playbackState`, `currentMediaItemIndex`, `queue`, `error`, and `availability`.
`currentMediaItemIndex` is `NO_MEDIA_ITEM` while the queue is empty.

```kotlin
player.setMediaQueue(
    listOf(
        LightAudioItem(
            source = LightAudioSource.AssetSource("audio/example.mp3"),
            metadata = LightMediaMetadata(title = "Example"),
        ),
    ),
)
player.play()
```

- Use `pause` and `stop` for transport; `seekTo` jumps within an item, `seekToDefaultPosition(index)` selects a queue item, and `skipToPrevious()` or `skipToNext()` selects an adjacent item.
- Edit the queue in place with `addMediaItem`, `removeMediaItem`, `moveMediaItem`, and `replaceMediaItem`. For large edits, such as a shuffle, use `addMediaItems` and `replaceMediaItems`: each makes one queue update, however many items change. `queue.value` exposes item IDs and metadata; `queue.value.size` reports its length.
- Pass `startPositionMs` to `setMediaQueue` to resume partway through an item. Calling `seekTo` straight afterwards goes to `0`, because the duration isn't known yet.
- Set `speed` to change playback rate; values at or below zero clamp to the minimum supported rate.
- Set `repeatMode` to repeat the current item or the whole queue.
- Set `volume`, from `0` to `1`, to turn this player down without changing the phone's volume.
- Observe `deviceVolume` and call `setDeviceVolume` to show and change the phone's media volume, also from `0` to `1`.
- Use `setSource(File)` as a convenience for a one-item local-file queue.
- Observe `streamMetadata` for the current item's raw ICY `StreamTitle` and `StreamUrl` on progressive HTTP radio streams (such as Icecast/SHOUTcast). It starts at `null` for each item, and an explicit empty title is preserved. This works in both playback modes and is independent of the lock-screen display.
- For detached radio, create the player with `LightPlayerSpec(playback = LightAudioPlayback.Detached, streamDisplay = LightStreamDisplay.IcyTitle)` to show the whole live title while keeping the current item's original artist. An explicit blank title restores the item's original title; no title update leaves the display unchanged. Playback continues uninterrupted, and the lock screen keeps updating if the tool releases its handle while audio is still playing. The option defaults to `Off`, has no effect in attached playback, and must match when reconnecting to a live detached session.
- Playback requests audio focus automatically.
- If focus is unavailable, `play()` does nothing.
- Observe `isPlaying` for the actual state. While a stream buffers it is `false`, but `playWhenReady` stays `true`, so a tool can tell waiting from paused.
- `playbackState` becomes `Ended` when the queue finishes.
- Transient focus loss pauses and later resumes playback, while duckable loss lowers the volume.
- `Music` and `Speech` pause when headphones or a Bluetooth device disconnect.

##### Editing the queue

A negative index is a mistake and throws. An index past the end is not: a queue can change underneath a tool, so `addMediaItem` and `addMediaItems` append, `moveMediaItem` and `replaceMediaItems` clamp their `toIndex` to the end, and everything else does nothing.

`replaceMediaItem` replaces an item's source, which is how to hand the player a re-resolved URL. Replacing the current item can restart it from the beginning; save its position and seek afterward if you need to resume there. Give both items the same `LightAudioItem.id` so they name the same audio:

```kotlin
val track = LightAudioItem(
    id = "track-1",
    source = LightAudioSource.UrlSource(freshUrl),
    metadata = LightMediaMetadata(title = "Example"),
)
player.replaceMediaItem(index, track)
```

An item without an `id` is identified and cached by its location. Rotating signed URLs need a stable explicit ID to reuse cached bytes. IDs must be globally unique for distinct audio, including across playlists.

##### Caching what you stream

A player can read through a cache the tool describes. The SDK opens the store under your tool's private cache storage, shares one per directory across your process, and keeps it when the player is released:

```kotlin
val player = audio.newPlayer(LightPlayerSpec(
    cache = LightMediaCache("stream", sizeBytes = 256L * 1024 * 1024),
))
```

The cache is consulted before the network, and newly streamed bytes are written to it. When it is full, the bytes read longest ago are discarded.

Cached bytes are filed under `LightAudioItem.id`, so an item whose URL is re-resolved still finds what it already cached. Files and bundled assets bypass caching, since they are already on the device. DASH segments are filed under their own URLs, so re-resolved DASH URLs do not reuse what the old ones cached.

A detached session's cache is fixed when its player is built. Reconnecting with a different cache throws `LightAudioPlayerException`, the same way a conflicting `LightAudioUsage` does.
Reusing a cache name with a different `sizeBytes` in the same process throws
`IllegalArgumentException` when creating a player, regardless of playback mode.

##### Streaming DASH

media3 plays DASH only when a source for it is on the classpath, which the SDK does not ship to every tool. Ask for it in `lighttool.toml`:

```toml
[tool]
capabilities = ["audio-dash"]
```

Nothing else changes: pass the manifest URL as a `LightAudioSource.UrlSource` and the player selects the DASH source itself.

##### Playback failures

Player creation failures and playback failures use different mechanisms.

`LightAudioPlayerException` is **thrown** when you create a player, for things the tool got wrong: a missing capability, a second detached handle, or a usage that conflicts with a live detached session.
Correct the cause, then create the player again.

`LightAudioError` is **observed** while playing, for things the content or the device got wrong. Playback stopped, but the player still works; select another item to continue.

```kotlin
player.error.collect { error ->
    when (error?.kind) {
        LightAudioErrorKind.Source -> // network or file I/O; worth retrying
        LightAudioErrorKind.Unsupported -> // bad container or codec; skip it
        LightAudioErrorKind.Output -> // the audio device could not be opened
        LightAudioErrorKind.Unknown -> // unclassified
        null -> // no current failure
    }
}
```

`error.diagnostic` carries the underlying platform error name for logs, and `error.itemIndex` is the queue position that failed, or `-1` when unavailable.

When an item fails, playback stops rather than skipping to the next item.
The SDK does not advance automatically, because unplayable content would advance in a loop.
Setting a queue again or replacing a failed item and calling `play()` clears `error` through re-preparation. Queue edits alone do not start playback.

##### Detached playback and reconnecting

Create a detached player when playback must continue after its tool screen is released.
Enable detached audio in `lighttool.toml`:

```toml
[tool]
capabilities = ["detached-audio"]
```

Wait for its controller before deciding whether the session is fresh:

```kotlin
val player = audio.newPlayer(LightPlayerSpec(playback = LightAudioPlayback.Detached))
if (player.awaitReady() && player.currentMediaItemIndex.value == NO_MEDIA_ITEM) {
    player.setMediaQueue(items)
}
```

The player `availability` field exposes the connection lifecycle:

- `Initializing` — the detached controller is connecting.
- `Ready` — commands can be handled. Attached players start here.
- `Refused` — the detached controller connection was rejected or failed.
- `Released` — the handle is closed and cannot accept commands.

`awaitReady()` suspends through initialization and returns `true` only when the player reaches `Ready`. It returns `false` if the connection is refused or the player is released first.

A non-empty queue belongs to the surviving service. Reuse it instead of setting the queue again, which would replace live playback. Position, duration, playing state, `playWhenReady`, `playbackState`, `repeatMode`, `volume`, queue, queue index, and playback error are populated when the controller connects.
Once the service stops, the next player is fresh and restoring its queue and position is the tool's responsibility.

`release()` disconnects a detached handle but does not stop its playback.
To end detached playback, call `stop()` before `release()`. Calling `release()`
alone only disconnects the handle; playback may continue.
Only one detached handle may exist per tool process.

A live session must be reopened with the same `LightAudioUsage`; requesting a different usage throws `LightAudioPlayerException`.

For more details on the detached playback design, refer to [Design Decisions - Detached audio](../../docs/design_decisions/detached_audio.md).

#### Volume keys

While your tool is open, the volume keys adjust the stream its audio plays on:
media for `Music` and `Speech`, alarm for `Alarm`, and call volume for
`VoiceCall`, which Android plays on the call stream even outside a call. The SDK
tells LightOS which audio your tool has open:

- A `LightAudioPlayer` while it is playing.
- A `LightAudioVoice` from creation until `release()`, including the silence
  between plays.
- A `LightAudioTrack` from `buildAudioTrack` until `release()`.

With several open, the one that started most recently decides. When none is
open, the keys stay on the same stream for 5 seconds, then follow LightOS's
usual rules, which usually means the ringer. Release voices and tracks when the
screen that plays them goes away. During a phone call the keys adjust call
volume, whatever the tool plays.

#### PCM voice

`LightAudioVoice` plays short mono signed 16-bit PCM buffers.
Use it for synthesized sounds or short samples that don't require playback controls.

```kotlin
val voice = audio.newVoice()
voice.play(pcm)
```

- One voice is monophonic: calling `play()` re-triggers it.
- Create and release multiple voices when sounds need to overlap.
- Generate or resample buffers for the voice's sample rate. The preferred output rate is available from `audio.capabilities.sampleRate`.

#### Low-level track

`buildAudioTrack` gives a tool that renders its own audio, such as a synthesizer
or a sequencer with its own mixer, a platform `AudioTrack` to stream into. It
requires this capability in `lighttool.toml`:

```toml
capabilities = ["low-level-audio"]
```

Configure the format, buffer, transfer and performance modes in the lambda. The
SDK sets the audio attributes from the usage you pass, replacing any set in the
lambda, so the track and the volume keys agree on its stream.

```kotlin
val track = lightContext.buildAudioTrack(LightAudioUsage.Music) {
    setAudioFormat(
        AudioFormat.Builder()
            .setSampleRate(audio.capabilities.sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .build()
    )
    setTransferMode(AudioTrack.MODE_STREAM)
    setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
}
if (track.play()) {
    // on your writer thread:
    track.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING)
}
```

- `LightAudioTrack` exposes the parts of `AudioTrack` a streaming renderer
  needs: `write`, `getTimestamp`, `underrunCount`, buffer sizing, and
  `play`/`pause`/`stop`/`flush`/`release`.
- `play()` takes audio focus and returns `false` if it is denied. Losing focus
  to a call, an alarm or another app stops the track and turns `playing` false;
  watch it to stop your renderer.
- `stop()` and `release()` return a writer blocked in `write`.
- Constructing `AudioTrack` directly fails the build, as do `MediaPlayer`,
  `SoundPool`, `ToneGenerator` and `JetPlayer`. Use `LightAudioPlayer`,
  `LightAudioVoice` or `buildAudioTrack` instead.

The audio demo's Metronome screen streams a click this way.

#### Recorder

`LightAudioRecorder` writes microphone input to an MPEG-4 file containing AAC audio.
Add `android.permission.RECORD_AUDIO` to `lighttool.toml` and request the runtime permission before recording:

```toml
permissions = ["android.permission.RECORD_AUDIO"]
```

```kotlin
try {
    recorder.start(File(filesDir, "recording.m4a"))
} catch (error: LightAudioException) {
    // show error.message
}

val durationMs = recorder.stop()
```

- Starting a recording cancels any active recording.
- `stop()` finalizes the file and returns its elapsed duration, or `0` if no valid recording was produced.
- `cancel()` stops recording and deletes its output.
- Set `RecorderConfig.source` to `Unprocessed` to request raw input when supported; `Mic` uses the standard processed microphone path.

#### Capture

`LightAudioCapture` provides microphone input as a `Flow<ShortArray>` of mono signed 16-bit PCM buffers.
It also requires the record-audio permission.

Use it for functionality that requires real-time processing of audio input, rather than recording it to a file.

```toml
permissions = ["android.permission.RECORD_AUDIO"]
```

```kotlin
val capture = audio.newCapture()
capture.asFlow().collect { pcm ->
    // analyze the newest PCM buffer
}
```

- Collection owns the microphone lifetime: starting collection starts capture, and cancelling stops it.
- Use one active collector per capture instance.
- A capture startup failure throws `LightAudioCaptureException` from collection.
- Set `CaptureConfig.source` to `Unprocessed` to request raw input when supported; `Mic` uses the standard processed microphone path.

### Vibration

Use `sealedActivity.vibrator` for touch feedback or vibration waveforms. It holds only the application context, so it can outlive the screen.

```kotlin
import kotlin.time.Duration.Companion.milliseconds

val vibrator: LightVibrator = sealedActivity.vibrator

vibrator.click() // short touch feedback
vibrator.vibrate(100.milliseconds) // default intensity
vibrator.vibrate(100.milliseconds, VibrationAmplitude(128)) // custom intensity

vibrator.vibrate(
    LightVibrationWaveform(
        durations = listOf(100.milliseconds, 400.milliseconds, 500.milliseconds),
        amplitudes = vibrationAmplitudesOf(255, 120, 40),
    ),
    usage = LightVibrationUsage.Alarm,
)
```

- Segment `i` lasts `durations[i]` at `amplitudes[i]`, where `0` is off and `255` is the motor's maximum.
- Without motor amplitude control, each segment becomes an on/off pulse whose on-time is proportional to its amplitude.
- `LightVibrationUsage.Touch` is for direct touch feedback. `LightVibrationUsage.Alarm` is for alarms and timers the user set, and vibrates while the screen is off.
- `cancel()` stops the current vibration. Devices without a vibrator ignore all calls.
- The `android.permission.VIBRATE` permission is merged from the SDK; listing it in `lighttool.toml` documents the tool's intent.

### NFC

`LightNfc` reads NFC tags — and other phones presenting a tag — while your tool is in the foreground.
Declare the permission in `lighttool.toml`; the plugin emits the matching `<uses-feature android:name="android.hardware.nfc" android:required="false" />` for you, so phones without NFC are never filtered out of the store listing.

```toml
permissions = ["android.permission.NFC"]
```

#### Availability

`LightNfc` is a factory constructed from the `SealedLightActivity` your screen already receives. `availability` is read again on every access, because NFC can be switched on or off in Settings while your tool is backgrounded.

```kotlin
val nfc: LightNfc = DefaultLightNfc(sealedActivity)

val prompt = when (nfc.availability) {
    LightNfcAvailability.Ready -> "Hold your phone near the other device."
    LightNfcAvailability.Disabled -> "Turn on NFC in Settings, then try again."
    LightNfcAvailability.PermissionMissing -> "This tool doesn't have access to NFC."
    LightNfcAvailability.Unsupported -> "This phone can't use NFC."
}
```

- `availability.isReady` is the short form. Gate any tap affordance on it, so a phone without NFC never shows the button.
- `Unsupported` means no NFC hardware; `Disabled` means the user turned NFC off; `PermissionMissing` means the tool omitted `android.permission.NFC` from `lighttool.toml`, and is logged with that detail.
- Screens can refresh it from `willShow()`, which runs every time the screen comes back to the front.

#### Reading taps

`LightNfcReader` provides taps as a `Flow<LightNfcTap>`, holding reader mode for as long as it is collected.

```kotlin
nfc.newReader().asFlow().collect { tap ->
    val address = tap.uri ?: tap.text
}
```

For a one-shot read, `awaitTap()` takes the first tap and stops:

```kotlin
val tap = nfc.newReader().awaitTap()
```

- Collection owns reader mode: starting collection arms the reader, or the next time the tool resumes if it is backgrounded; backgrounding disarms it; cancelling releases it.
- Collection is the boundary, not the screen. A reader collected from a scope that outlives the screen stays armed after the user navigates away, so collect from something that ends with the screen, as `LightNfcTapReader` does.
- Concurrent collectors share the one reader mode Android grants the Activity: the newest receives taps, earlier ones resume as later ones stop, and the last to stop releases the radio.
- Release matters: while reader mode is on, no other app sees taps.
- Every tap carries `serialNumber`, the tag's UID as uppercase hex.
- `records` holds the decoded NDEF message as `LightNfcRecord.Uri`, `LightNfcRecord.Text`, or `LightNfcRecord.Binary`. `tap.uri` and `tap.text` are shortcuts for the first record of each kind.
- A tag with no NDEF message — a bare UID badge — reads successfully with an empty `records` list.
- Failures arrive from collection as a `LightNfcException`: `LightNfcUnavailableException` when NFC is off, absent, not granted to the tool, or couldn't start; `LightNfcReadException` when the tag left the field or its contents couldn't be decoded. The exception message is product copy naming the actual cause.
- `LightNfcReaderConfig` narrows the technologies polled, skips the platform's NDEF check, silences the platform tap sound, and sets the presence-check delay.

#### Talking to smart cards (ISO-DEP)

`withIsoDep` waits for a tap from an ISO-DEP card — a payment card, passport, or hardware security key — and hands your block a connected `LightIsoDep` for exchanging raw ISO 7816-4 APDUs. Reader mode stays held until the block returns, then the card is released.

```kotlin
val reader = nfc.newReader(
    LightNfcReaderConfig(
        technologies = setOf(LightNfcTechnology.NfcA, LightNfcTechnology.NfcB),
        skipNdefCheck = true,
    ),
)

val selectAid = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, aid.size.toByte()) + aid

val selected = reader.withIsoDep { card ->
    val response = card.transceive(selectAid)
    response.size >= 2 &&
        response[response.size - 2] == 0x90.toByte() &&
        response[response.size - 1] == 0x00.toByte()
}
```

- Cards answer over NFC-A or NFC-B; skipping the NDEF check keeps the platform from probing the card before your block runs.
- `transceive` runs off the main thread and returns the full response, status word included. Checking it is up to you.
- A tag that isn't ISO-DEP, a card pulled away mid-exchange, or a failed exchange arrives as a `LightNfcReadException` with product copy naming the cause; `LightNfcUnavailableException` covers NFC being off or absent, as with taps.
- `maxTransceiveLength` is the largest command the card accepts; `timeoutMs` raises the per-command timeout for slow operations such as key generation.
- Keep the block short and avoid waiting on the user inside it: the card has to stay on the phone the whole time.

#### Tap prompt

`LightNfcTapReader` is the ready-made counterpart to `LightQrCodeScanner`. It runs the reader while the screen is showing and renders the prompt, so a tool that just needs an address off a tap does not handle availability itself.

```kotlin
LightNfcTapReader(
    onTap = { tap -> tap.uri?.let(::onAddressScanned) },
    onBack = { goBack(Unit) },
)
```

### Camera

`LightCamera` shows a live preview of the back camera. It asks for the camera permission like `LightQrCodeScanner` does, so list `android.permission.CAMERA` in `lighttool.toml`.

Pass a `LightCameraController` to take photos. `takePhoto` returns an upright `ImageBitmap` at the camera's full resolution, or scaled down with `maxSize`, together with the exposure the camera used:

```kotlin
val controller = remember { LightCameraController() }
val scope = rememberCoroutineScope()

LightCamera(
    controller = controller,
    onExposure = { exposure -> /* exposureTimeSeconds, aperture, iso, settled */ },
    modifier = Modifier.fillMaxWidth().weight(1f),
)

LightText(
    text = "TAKE PHOTO",
    modifier = Modifier.lightClickable {
        scope.launch { photo = controller.takePhoto() }
    },
)
```

`previewFrame` returns what the preview shows right now, at its size on screen. It's much quicker than `takePhoto`, for example to freeze the preview.

`onExposure` reports the auto-exposure of preview frames about five times a second. `meteringAreaSize` (0–1) makes auto-exposure measure only that much of the centre of the frame. The camera runs only while `LightCamera` is on screen.

### Connectivity

`LightConnectivity` lets you query or monitor your device's network connection state. Use `currentStatus`
for a single shot query, or `observeNetworkStatus` to get a `Flow` that will update any time the status changes.

```kotlin
lightConnectivity.observeNetworkStatus().collect {
    // it.hasWifi
    // it.isMetered (metered generally means a cellular network that charges for data I/O)
    // it.isConnected
}
```

### Notifications

`lightContext.notifications` posts and cancels a notification for the tool, and schedules alerts that bring the tool forward at a set time.

Declare `POST_NOTIFICATIONS` in `lighttool.toml` and request it at runtime before posting (`checkPermission` / `rememberPermissionRequestLauncher`):

```toml
permissions = ["android.permission.POST_NOTIFICATIONS"]
```

```kotlin
lightContext.notifications.post("Example", "Posted from light-sdk tool")
lightContext.notifications.cancel()
```

Calling `post` again replaces the tool's previous notification, and `cancel` clears it.

`schedule` brings the tool forward when `triggerAtMillis` arrives, even if the tool is not open. This needs a LightOS version that supports tool alerts; on older versions the alert's notification is posted but the tool isn't opened. `cancel(id)` drops the alert, and dismisses it if it's already showing. Scheduling the same id again replaces the previous alert.

Enable alerts in `lighttool.toml`:

```toml
[tool]
capabilities = ["alerts"]
```

The capability generates the `USE_EXACT_ALARM`, `POST_NOTIFICATIONS` and `RECEIVE_BOOT_COMPLETED` permissions and the SDK's alert receiver, so you don't need to list them. `schedule` throws if the capability is missing.

```kotlin
lightContext.notifications.schedule(
    id = "dose-1",
    triggerAtMillis = System.currentTimeMillis() + 60_000,
    title = "Dose 1",
    text = "scheduled dose",
)
lightContext.notifications.cancel("dose-1")
```

`scheduledAlertIds` is a `StateFlow` of the ids that are still scheduled, e.g. to show whether an alert is pending.

When the alert arrives, the SDK posts a notification with the alert's title and text and calls your entry point's `onAlert`. LightOS sees the notification and opens the tool, which turns the screen on if it was off. The screen then times out as usual, but LightOS brings the tool back each time the screen turns off, so the alert is what the user sees when they next turn it on. This continues until you call `alert.dismiss()`. Opening the tool happens separately from `onAlert`, so `onAlert` may run before the tool's screen is showing:

```kotlin
@EntryPoint
object MyToolEntryPoint : LightEntryPoint {
    override suspend fun onAlert(alert: LightAlert): Boolean {
        // show the alert in the tool's UI, and call alert.dismiss() when the user closes it
        return false // keep it until the user dismisses it
    }
}
```

Return `true` to drop the alert once `onAlert` returns, which is what happens if you don't override it. Return `false` to keep it; a reboot then delivers it again until you call `cancel(alert.id)`. Scheduling the same id again from `onAlert` (e.g. a repeating alert) is kept either way.

Request `POST_NOTIFICATIONS` at runtime before you schedule alerts; without it the alert can't bring the tool forward. `USE_EXACT_ALARM` is granted at install. Use `canPostNotifications` and `canScheduleExactAlerts` to check what has been granted.

When the user is done with the alert, call `alert.dismiss()` to clear its notification, so LightOS stops bringing the tool back. If you never call it, the tool keeps coming back every time the screen turns off. If you no longer have the `LightAlert` (e.g. the tool's process was restarted), `cancel(alert.id)` dismisses it too, and also stops it from being delivered again.

### Images and video

`lightContext.media` is a `LightMedia` instance that allows tools to access media.

Declare the permissions you need in `lighttool.toml` and request each one at runtime before loading (`checkPermission` / `rememberPermissionRequestLauncher`):

```toml
permissions = [
  "android.permission.READ_MEDIA_IMAGES",
  "android.permission.READ_MEDIA_VIDEO",
]
```

```kotlin
val images = lightContext.media.loadImages()
val videos = lightContext.media.loadVideos()

val bitmap = lightContext.media.decodeImage(imageItem)
if (bitmap != null) {
    Image(
        bitmap = bitmap,
        contentDescription = imageItem.name,
        modifier = Modifier.fillMaxWidth().height(8f.gridUnitsAsDp()),
        contentScale = ContentScale.Crop,
    )
}

lightContext.media.Video(
    item = videoItem,
    modifier = Modifier.fillMaxWidth().height(8f.gridUnitsAsDp()),
    scale = ContentScale.Crop,
)

val bytes = lightContext.media.readItem(imageItem) { input ->
    input.readBytes()
}
```

`loadImages` returns `Item.Image` values and `loadVideos` returns `Item.Video` values. `decodeImage` accepts an image, `Video` accepts a video, and `readItem` accepts either.
`decodeImage` returns the pixels for an image item, which allows you to render them with `Image` and `ContentScale`.
`Video` plays a video inside the `modifier` frame.
`readItem` opens an image or a video as an `InputStream` so a tool can upload it or process the bytes. The stream is only valid inside the block, and a file that has been removed returns null.

### Contacts

`lightContext.contacts` is a `LightContacts` instance that allows tools to list and read contacts.

Declare `READ_CONTACTS` in `lighttool.toml` and request it at runtime before loading (`checkPermission` / `rememberPermissionRequestLauncher`):

```toml
permissions = ["android.permission.READ_CONTACTS"]
```

Both `load()` and `loadDetails()` are `suspend` functions that run on `Dispatchers.IO`, so call them from a coroutine (e.g. `LaunchedEffect` or a view model scope). `load()` returns at most 100 contacts by default; pass a `limit` to change that (a negative value returns all of them), and check `directory.truncated` to see whether more exist.

```kotlin
// inside a coroutine
val directory = lightContext.contacts.load()
directory.contacts.forEach { contact ->
    // contact.id, contact.name
}

val details = lightContext.contacts.loadDetails(contact.id)
// details?.phones, emails, addresses, websites, events, organization, note
```

### Text entry

Use `editText` for text entry. Call it from any screen, ideally right from the tap that starts the edit:

```kotlin
LightTextField(
    label = "Name:",
    value = name,
    placeholder = "Your name",
    onClick = {
        editText(title = "Name", text = name) { result ->
            if (result is LightTextEditResult.Submitted) viewModel.setName(result.text)
        }
    },
)
```

It opens the keyboard app full screen when there is one, and otherwise shows `LightTextInputEditor` with the embedded keyboard on a screen of its own, so your tool doesn't need to handle either case. `onResult` gets one of:

- `LightTextEditResult.Submitted(text)`: the user hit submit.
- `LightTextEditResult.BottomBarItem(text, item)`: the user hit one of the `leftBottomBarItem` / `rightBottomBarItem` you passed (their `onClick` isn't called).
- `LightTextEditResult.Cancelled`: the user went back.

The options mirror `LightTextInputEditor`'s: `singleLine`, `autoCapitalize` (sentence caps, on by default), `password` (single line, shown as dots, never capitalized), `submitLabel` or `submitIcon`, the two bottom bar items, and `showBackButton`. `onResult` runs on the main thread even if your screen left composition while the editor was open. Coming back from the editor shows your screen again, so `willShow` / `onScreenShow` fire as usual.

`LightTextField` is the read-only field that pairs with it: it shows the current value and opens the editor when tapped.

`LightTextInputEditor` is the composable behind `editText`. Only use it directly if the editor has to live inside your own screen's layout; `editText` keeps you from having to manage its state and keyboard yourself.

#### Lower level: `LightTextEntry`

`editText` is built on `textEntry: LightTextEntry`, which talks to the keyboard app directly (the server decides which app that is). Reach for it only when `editText` can't do what you need, e.g. editing large text as a file. Unlike `editText`, it doesn't fall back to the embedded keyboard: it throws `ActivityNotFoundException` when there's no keyboard app.

Text is shared through files rather than intents, so it works for long text too.

```kotlin
// small text, with the default screen: back (cancel) at the top left, a check at the top right
val name = lightContext.textEntry.enterText(initialText = currentName)?.text ?: return // null if the user cancelled

// your own title, layout and actions
val request = TextEntryRequest(
    title = "Search",
    mode = TextEntryMode.Simple, // one line; Multi scrolls and lets return insert newlines
    actions = listOf(
        TextEntryAction(TextEntryProtocol.ACTION_ID_CANCEL, TextEntryPosition.TopLeft, TextEntryAction.Content.Icon(TextEntryIcon.Back)),
        TextEntryAction("search", TextEntryPosition.BottomCenter, TextEntryAction.Content.Text("SEARCH")),
        TextEntryAction("here", TextEntryPosition.BottomRight, TextEntryAction.Content.CustomIcon(myIconUri)),
    ),
    returnActionId = "search", // what the return key does in Simple mode
)
val result = lightContext.textEntry.enterText(query, request) ?: return
when (result.actionId) {
    "search" -> search(result.text)
    "here" -> searchNearby(result.text)
}

// large text: the keyboard reads `draft` and you get the result back as a file
val edited = lightContext.textEntry.editFile(source = draft) ?: return
edited.file.renameTo(draft) // you own the returned file
```

Each action sits in one of five positions (`TopLeft`, `TopRight`, `BottomLeft`, `BottomCenter`, `BottomRight`) and shows a built-in icon, a custom icon or text. A custom icon is an `android.resource://` URI (e.g. one of your drawables) or a `content://` image URI, which is granted to the keyboard for the length of the entry. An action with the id `TextEntryProtocol.ACTION_ID_CANCEL` cancels instead of returning.

These are suspend functions that return once the user hits an action or cancels. Only one entry is open at a time per tool; starting another cancels the previous one (it returns `null`).

The keyboard only gets access to the two files (and any `content://` icons) of the open entry, and loses it as soon as the entry ends.

### Location

Four `LightServiceMethod`s expose the device's location. Unlike Audio and NFC there's no dedicated wrapper class yet — call them directly with `callRemoteServiceMethod` (see [Talking to LightOS](#talking-to-lightos) below).

Declare a location permission in `lighttool.toml` and request it like any other runtime permission (`checkPermission` / `rememberPermissionRequestLauncher`):

```toml
permissions = ["android.permission.ACCESS_FINE_LOCATION"]
```

`android.permission.ACCESS_COARSE_LOCATION` is also allowlisted if your tool doesn't need precise coordinates.

#### Reading a location

- `GetDefaultLocation` returns the location the user has configured as their default on the Light dashboard.
- `GetCurrentLocation` returns the server's best current fix, plus `accuracyMeters` and `timestampMs`.

Both responses report an unknown location as all-`null` fields rather than an error:

```kotlin
val response = callRemoteServiceMethod(LightServiceMethod.GetCurrentLocation, Unit).getOrNull()
if (response?.latitude != null && response.longitude != null) {
    // use response.latitude, response.longitude, response.accuracyMeters, response.timestampMs
}
```

A call fails with `LightResult.ErrorCode.NoPermission` if the location permission hasn't been granted.

#### Requesting updates

`RequestLocationUpdates` acquires (or renews) a 30-second(ish) lease - LightOS will start listening for location updates internally and caching the latest value.
`ReleaseLocationUpdates` gives up the lease. As long as one tool has an active lease, LightOS will be listening for updates. 
Renew on a timer well before the lease lapses, and always release when your tool no longer needs updates:

```kotlin
LaunchedEffect(Unit) {
    coroutineScope {
        val leaseJob = launch {
            while (isActive) {
                callRemoteServiceMethod(LightServiceMethod.RequestLocationUpdates, Unit)
                delay(20.seconds) // renew before the 30-second lease lapses
            }
        }
        try {
            while (isActive) {
                val location = callRemoteServiceMethod(LightServiceMethod.GetCurrentLocation, Unit).getOrNull()
                // ...
                delay(2.seconds) // poll however often your tool needs
            }
        } finally {
            leaseJob.cancel()
            withContext(NonCancellable) {
                callRemoteServiceMethod(LightServiceMethod.ReleaseLocationUpdates, Unit)
            }
        }
    }
}
```

- Wrap the polling loop in `try`/`finally` (with `NonCancellable` around the release call) so navigating away, backgrounding, or any other cancellation still releases the lease instead of leaking it. (Not that big of a deal since the timeout period is short, but battery life is valuable!!)
- `RequestLocationUpdates` and `ReleaseLocationUpdates` both respond with `Unit` on success.
- See [`:examples:ui-demo`'s `UiDemoLocationScreen`](../../examples/ui-demo/src/main/kotlin/com/thelightphone/uidemo/UiDemoLocationScreen.kt) for a complete example, including permission handling and re-checking permission when the screen resumes.

#### Setting locations in the emulator

[`:sdk:emulator`](../emulator) has no real GPS to fix from, so its HTTP server ([`EmulatorHttpServer`](../emulator/src/main/kotlin/com/thelightphone/sdk/emulator/http/EmulatorHttpServer.kt)) exposes endpoints to set locations from your host machine:

```bash
# set the default location
curl -X POST "http://localhost:8090/location/default?latitude=37.7749&longitude=-122.4194"

# set the current location (accuracyMeters optional, defaults to 0.0)
curl -X POST "http://localhost:8090/location/current?latitude=37.7749&longitude=-122.4194&accuracyMeters=5.0"

# omit latitude/longitude on either endpoint to clear that location
curl -X POST "http://localhost:8090/location/current"
```

If you're running the emulator, don't forget to forward the port first:

```bash
adb forward tcp:8090 tcp:8090
```

`/location/current` responds `409 Conflict` unless some tool currently holds an active `RequestLocationUpdates` lease — this simulates LightOS not polling GPS when nothing has asked for updates recently.

### Opening Bluetooth settings

`openBluetoothSettings` opens LightOS on the Bluetooth settings screen

### Talking to LightOS

`callRemoteServiceMethod(method, payload)` sends a typed request to the LightOS server (or to `:sdk:emulator` in dev) and returns a `LightResult<Response>`. The set of available methods lives in `:sdk:shared`'s `LightServiceMethod`. Example:

```kotlin
val result = callRemoteServiceMethod(
    LightServiceMethod.SetRingtone,
    LightServiceMethod.SetRingtone.Request(type = 1, uri = uri),
)
result.error?.let { Log.e(TAG, "code=${it.code}") }
```

### Tool entry point (optional)

If your tool needs to do work outside the scope of a specific screen, write a Kotlin `object` that implements `LightEntryPoint` and annotate the class with `@EntryPoint`:

```kotlin
@EntryPoint
object ToolEntryPoint : LightEntryPoint {
    override suspend fun onToolCreate(serverData: StateFlow<LightServerData?>) {
        serverData.collect { /* observe push credentials, etc. */ }
    }

    // if your app is registered to handle push notifications, they'll all come in here
    override suspend fun onPushNotification(data: ByteArray) { /* ... */ }
}
```

`onToolCreate` is called once from the SDK `Application`. `onPushNotification` is dispatched when UnifiedPush delivers a message via `LightPushService`.

### Background jobs

`LightWork` lets you run code in the background. These jobs can run even when your tool isn't on screen, and across reboots. The system decides when to run them (it may wait until the device is idle, charging, or on Wi-Fi), so they aren't great for anything time-sensitive.

Declare a job as a top-level `val` annotated with `@LightJob`. The key you pass is the string you'll use to refer to the job elsewhere — it must be unique within your tool:

```kotlin
@LightJob("sync-contacts")
val syncContacts: LightJobHandler = { ctx, input ->
    // ...do the work...
    LightJobResult.Success()
}
```

The handler receives a `SealedLightContext` (use it for DataStore, files, etc.) and an input bundle. Return one of:

- `LightJobResult.Success(outputData)` — finished cleanly. `outputData` is optional and made available to any code watching the job.
- `LightJobResult.Retry` — something transient went wrong (a flaky network, etc.); the system will try again later, waiting longer between each attempt.
- `LightJobResult.Error(outputData)` — failed permanently; don't run again.

Schedule it from any screen:

```kotlin
LightWork.enqueue(lightContext, "sync-contacts", mapOf("force" to "true"))
```

The `inputData` map is forwarded straight to the handler. Values must be strings — encode richer types yourself.

For repeating work, use `enqueuePeriodic` with an interval. The minimum is 15 minutes; shorter intervals are rounded up:

```kotlin
LightWork.enqueuePeriodic(lightContext, "sync-contacts", repeatInterval = 30.minutes)
```

Cancel a scheduled or running job by key:

```kotlin
LightWork.cancel(lightContext, "sync-contacts")
```

Watch state changes (great inside a `LaunchedEffect` or view model):

```kotlin
LightWork.observe(lightContext, "sync-contacts").collect { state ->
    when (state) {
        LightJobState.Running -> // show a spinner
        is LightJobState.Succeeded -> // state.outputData is what the handler returned
        is LightJobState.Failed -> // ditto
        else -> Unit
    }
}
```

For a one-shot read use `LightWork.getState(...)`; to suspend until the job reaches a terminal state use `LightWork.awaitCompletion(...)`.

If you need multiple concurrent runs of the same job, pass a `tag` to `enqueue` / `enqueuePeriodic` and use that same `tag` with `cancel` / `observe`.

### Push notifications

// TODO

## Restricted dependencies

This module is wired up with the [`:plugin`](../../plugin) build plugin, which restricts which third-party libraries can appear on your tool's classpath. If you try to add a dependency that isn't allow-listed, Gradle will fail at configuration time. See [`LightSdkPlugin.kt`](../../plugin/src/main/kotlin/com/thelightphone/plugin/LightSdkPlugin.kt) for the current allow-list, and the [top-level README](../../README.md) for why this exists.

## Related

- [`:tool`](../../tool) — the scaffold module you actually edit when building a tool.
- [`:sdk:ui`](../ui) — Compose components and theme tokens (`LightText`, `LightTheme`, etc.).
- [`:sdk:shared`](../shared) — constants and serializable data models shared with `:sdk:server`.
- [`:sdk:server`](../server) — the LightOS side of the connection that `:sdk:client` talks to.
