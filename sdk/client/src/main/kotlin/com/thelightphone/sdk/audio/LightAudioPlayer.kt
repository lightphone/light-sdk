package com.thelightphone.sdk.audio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Whether a [LightAudioPlayer] is initializing, accepts commands, or is terminal. */
enum class LightAudioPlayerAvailability {
    Initializing,
    Ready,
    Refused,
    Released,
}

/**
 * Plays a queue of local, bundled, or remote audio with observable playback
 * state.
 *
 * Transient focus loss pauses and later resumes playback; duckable loss lowers
 * volume. Call [release] when the owning screen is destroyed.
 */
@OptIn(UnstableApi::class)
class LightAudioPlayer internal constructor(
    context: Context,
    spec: LightPlayerSpec = LightPlayerSpec(),
    private val onRelease: () -> Unit = {},
) {
    internal val playback = spec.playback
    private val usage = spec.usage
    private val scopeJob = SupervisorJob()
    private val scope = CoroutineScope(scopeJob + Dispatchers.Main.immediate)
    private val _positionMs = MutableStateFlow(0L)
    private val _durationMs = MutableStateFlow(0L)
    private val _isPlaying = MutableStateFlow(false)
    private val _playWhenReady = MutableStateFlow(false)
    private val _playbackState = MutableStateFlow(LightPlaybackState.Idle)
    private val _currentMediaItemIndex = MutableStateFlow(NO_MEDIA_ITEM)
    private val _queue = MutableStateFlow<List<LightQueueItem>>(emptyList())
    private val _error = MutableStateFlow<LightAudioError?>(null)
    private val _streamMetadata = MutableStateFlow<LightStreamMetadata?>(null)
    private var currentRepeatMode = LightRepeatMode.Off
    private var currentVolume = 1f
    private val mediaVolume = MediaVolume(context.applicationContext)
    private val commands = PendingPlayerCommands()
    private var positionJob: Job? = null
    private var player: Player? = null
    private var cancelPendingConnection: (() -> Unit)? = null
    private var released = false

    /** Current position in milliseconds, updated while playing. */
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()
    /** Resolved duration in milliseconds, or `0` while unknown/unavailable. */
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()
    /** Whether the platform is actively advancing playback. */
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()
    /**
     * Whether playback is wanted. Unlike [isPlaying], stays `true` while
     * buffering and after the queue ends.
     */
    val playWhenReady: StateFlow<Boolean> = _playWhenReady.asStateFlow()
    /** Whether the player is idle, buffering, ready, or past the end of its queue. */
    val playbackState: StateFlow<LightPlaybackState> = _playbackState.asStateFlow()
    /** Current queue index, or `-1` when the queue is empty. */
    val currentMediaItemIndex: StateFlow<Int> = _currentMediaItemIndex.asStateFlow()
    /** Queue entries visible to this player, including edits by another controller. */
    val queue: StateFlow<List<LightQueueItem>> = _queue.asStateFlow()
    /** The phone's media volume, from `0` to `1`, including changes made outside the tool. */
    val deviceVolume: StateFlow<Float> = mediaVolume.level
    /** Current playback failure, or `null` after successful re-preparation. */
    val error: StateFlow<LightAudioError?> = _error.asStateFlow()
    /**
     * Latest raw ICY title and/or URL reported by the current item, or `null` when
     * it has reported neither. An explicitly empty title is preserved.
     * Available for progressive HTTP streams that provide ICY metadata, in both
     * playback modes. This does not control the system's now-playing display.
     */
    val streamMetadata: StateFlow<LightStreamMetadata?> = _streamMetadata.asStateFlow()
    /** Connection and command-acceptance lifecycle of this player. */
    val availability: StateFlow<LightAudioPlayerAvailability> = commands.availability

    /** Holds the volume keys on this player's usage while it plays. */
    private val usageLifetime = audioUsageReporter.open()

    init {
        when (spec.playback) {
            LightAudioPlayback.Attached -> {
                val attached = buildSdkExoPlayer(context, spec.usage, spec.cache)
                attached.addListener(StreamMetadataListener({ attached.currentMediaItem }) {
                    _streamMetadata.value = it
                })
                connectPlayer(attached)
            }
            LightAudioPlayback.Detached -> connectDetachedPlayer(context, spec.usage)
        }
    }

    private fun connectPlayer(connectedPlayer: Player) {
        if (released) {
            connectedPlayer.release()
            return
        }
        player = connectedPlayer
        connectedPlayer.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                _currentMediaItemIndex.value = if (mediaItem == null) {
                    NO_MEDIA_ITEM
                } else {
                    connectedPlayer.currentMediaItemIndex
                }
                if (connectedPlayer.isPlaying) usageLifetime.activate(connectedPlayer.playingUsage())
            }

            // Editing the queue can move the current item without transitioning to
            // it, and in detached mode another controller may edit it at any time.
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                refreshQueueState(connectedPlayer)
                _error.value = _error.value?.relocatedIn(connectedPlayer)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
                if (isPlaying) {
                    usageLifetime.activate(connectedPlayer.playingUsage())
                    startPositionUpdates()
                } else {
                    usageLifetime.deactivate()
                    stopPositionUpdates()
                    updatePosition(connectedPlayer)
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                _playWhenReady.value = playWhenReady
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                _playbackState.value = playbackStateFor(playbackState)
                updateDuration(connectedPlayer)
                updatePosition(connectedPlayer)
                if (playbackState == Player.STATE_ENDED) {
                    stopPositionUpdates()
                }
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                currentRepeatMode = repeatModeFor(repeatMode)
            }

            override fun onVolumeChanged(volume: Float) {
                currentVolume = volume
            }

            override fun onPlayerErrorChanged(error: PlaybackException?) {
                _error.value = error?.toLightAudioError(connectedPlayer)
            }
        })
        val state = connectedPlayer.snapshotState()
        _currentMediaItemIndex.value = state.currentMediaItemIndex
        _queue.value = state.queue
        _positionMs.value = state.positionMs
        _durationMs.value = state.durationMs
        _isPlaying.value = state.isPlaying
        _playWhenReady.value = state.playWhenReady
        _playbackState.value = state.playbackState
        currentRepeatMode = state.repeatMode
        currentVolume = state.volume
        _error.value = connectedPlayer.playerError?.toLightAudioError(connectedPlayer)
        if (connectedPlayer is MediaController) {
            _streamMetadata.value = connectedPlayer.sessionExtras.toLightStreamMetadata()
        }
        if (state.isPlaying) {
            usageLifetime.activate(connectedPlayer.playingUsage())
            startPositionUpdates()
        } else {
            stopPositionUpdates()
        }
        commands.ready(connectedPlayer)
    }

    private fun connectDetachedPlayer(context: Context, usage: LightAudioUsage) {
        // The connection can outlive the activity.
        val appContext = context.applicationContext
        val service = ComponentName(appContext, LightAudioService::class.java)
        val token = SessionToken(appContext, service)
        val future = MediaController.Builder(appContext, token)
            .setConnectionHints(detachedConnectionHints(usage))
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                    if (!released) _streamMetadata.value = extras.toLightStreamMetadata()
                }
            })
            .buildAsync()
        cancelPendingConnection = { future.cancel(false) }
        future.addListener(
            {
                cancelPendingConnection = null
                runCatching(future::get)
                    .onSuccess(::connectPlayer)
                    .onFailure { refuse() }
            },
            appContext.mainExecutor,
        )
    }

    private fun refuse() {
        if (released) return
        commands.refuse()
        release()
    }

    /** Playback rate, clamped to a minimum positive rate. */
    var speed: Float = 1.0f
        set(value) {
            val speed = value.coerceAtLeast(MIN_SPEED)
            commands.dispatch { it.playbackParameters = PlaybackParameters(speed) }
            field = speed
        }

    /** What to repeat. Applies in a detached session after this handle is released too. */
    var repeatMode: LightRepeatMode
        get() = currentRepeatMode
        set(value) {
            commands.dispatch { it.repeatMode = value.toMedia3RepeatMode() }
            currentRepeatMode = value
        }

    /** This player's volume, clamped to `0..1`. Does not change the phone's volume. */
    var volume: Float
        get() = currentVolume
        set(value) {
            val volume = value.coerceIn(0f, 1f)
            commands.dispatch { it.volume = volume }
            currentVolume = volume
        }

    /**
     * Sets the phone's media volume to the step nearest [volume], clamped to
     * `0..1`. Affects everything that plays at media volume.
     */
    fun setDeviceVolume(volume: Float) {
        commands.requireActive()
        mediaVolume.set(volume)
    }

    /** Replaces the queue with [file] and prepares it for playback. */
    fun setSource(file: File) {
        setQueue(listOf(file), metadata = null)
    }

    internal fun setQueue(files: List<File>, metadata: LightMediaMetadata?) {
        setMediaQueue(files.map { file ->
            LightAudioItem(
                source = LightAudioSource.FileSource(file),
                metadata = metadata ?: LightMediaMetadata(file.nameWithoutExtension),
            )
        })
    }

    /**
     * Replaces and prepares the queue, selecting [startIndex] at
     * [startPositionMs]. A position of `0` uses the item's default position. An
     * empty list clears playback and ignores both.
     *
     * @throws IllegalArgumentException when a non-empty queue has an invalid
     *   [startIndex] or a negative [startPositionMs]
     */
    fun setMediaQueue(
        items: List<LightAudioItem>,
        startIndex: Int = 0,
        startPositionMs: Long = 0L,
    ) {
        if (items.isEmpty()) {
            commands.dispatch { player ->
                player.clearMediaItems()
                _currentMediaItemIndex.value = NO_MEDIA_ITEM
                updateDuration(player)
                updatePosition(player)
            }
            return
        }
        require(startIndex in items.indices) { "Start index must reference a queue item" }
        require(startPositionMs >= 0L) { "Start position must not be negative" }
        val startPosition = startPositionFor(startPositionMs)
        val mediaItems = items.map(LightAudioItem::toMediaItem)
        commands.dispatch { player ->
            player.setMediaItems(mediaItems, startIndex, startPosition)
            _currentMediaItemIndex.value = startIndex
            player.prepare()
            updateDuration(player)
            updatePosition(player)
        }
    }

    /**
     * Appends [item] to the queue.
     */
    fun addMediaItem(item: LightAudioItem) {
        val mediaItem = item.toMediaItem()
        commands.dispatch { player ->
            player.addMediaItem(mediaItem)
        }
    }

    /**
     * Inserts [item] at [index], shifting later items back. An [index] past the
     * end appends.
     *
     * @throws IllegalArgumentException when [index] is negative
     */
    fun addMediaItem(index: Int, item: LightAudioItem) {
        require(index >= 0) { "Queue index must not be negative" }
        val mediaItem = item.toMediaItem()
        commands.dispatch { player ->
            player.addMediaItem(index.coerceAtMost(player.mediaItemCount), mediaItem)
        }
    }

    /**
     * Inserts [items] at [index] in one queue update, shifting later items back.
     * An [index] past the end appends.
     *
     * @throws IllegalArgumentException when [index] is negative
     */
    fun addMediaItems(index: Int, items: List<LightAudioItem>) {
        require(index >= 0) { "Queue index must not be negative" }
        val mediaItems = items.map(LightAudioItem::toMediaItem)
        commands.dispatch { player -> addMediaItemsClamped(player, index, mediaItems) }
    }

    /**
     * Removes the item at [index]. Removing the current item advances to the
     * next one. An [index] past the end changes nothing.
     *
     * @throws IllegalArgumentException when [index] is negative
     */
    fun removeMediaItem(index: Int) {
        require(index >= 0) { "Queue index must not be negative" }
        commands.dispatch { player ->
            if (index < player.mediaItemCount) player.removeMediaItem(index)
        }
    }

    /**
     * Moves the item at [fromIndex] to [toIndex] without interrupting playback
     * of the current item. A [toIndex] past the end moves to the end, and a
     * [fromIndex] past the end changes nothing.
     *
     * @throws IllegalArgumentException when either index is negative
     */
    fun moveMediaItem(fromIndex: Int, toIndex: Int) {
        require(fromIndex >= 0 && toIndex >= 0) { "Queue indices must not be negative" }
        commands.dispatch { player ->
            val lastIndex = player.mediaItemCount - 1
            if (fromIndex <= lastIndex) {
                player.moveMediaItem(fromIndex, toIndex.coerceAtMost(lastIndex))
            }
        }
    }

    /**
     * Replaces the item at [index] with [item]. An [index] past the end changes
     * nothing. Replacing the current item restarts it from the beginning; seek
     * afterwards to resume where it was.
     *
     * To swap an expired URL for a fresh one, give [item] the same
     * [LightAudioItem.id] as the item it replaces. Cached bytes are filed under
     * the id, so the new URL reuses what the old one already downloaded.
     *
     * @throws IllegalArgumentException when [index] is negative
     */
    fun replaceMediaItem(index: Int, item: LightAudioItem) {
        require(index >= 0) { "Queue index must not be negative" }
        val mediaItem = item.toMediaItem()
        commands.dispatch { player ->
            if (index < player.mediaItemCount) player.replaceMediaItem(index, mediaItem)
        }
    }

    /**
     * Replaces the items from [fromIndex] up to but not including [toIndex] with
     * [items] in one queue update. The sizes may differ: an empty range inserts,
     * and empty [items] removes. A [toIndex] past the end stops at the end, and a
     * [fromIndex] past the end changes nothing. Playback of the current item is
     * uninterrupted when it is outside the range. When it is inside, playback
     * moves to the first of [items] from its beginning, or with empty [items] to
     * the item after the range, as [removeMediaItem] does.
     *
     * @throws IllegalArgumentException when [fromIndex] is negative or greater
     *   than [toIndex]
     */
    fun replaceMediaItems(fromIndex: Int, toIndex: Int, items: List<LightAudioItem>) {
        require(fromIndex in 0..toIndex) { "Queue range must not be negative or reversed" }
        val mediaItems = items.map(LightAudioItem::toMediaItem)
        commands.dispatch { player ->
            replaceMediaItemsClamped(player, fromIndex, toIndex, mediaItems)
        }
    }

    /**
     * Start or resume playback if audio focus is available. An idle player is
     * prepared first, and an ended one restarts its current item.
     *
     * Observe [isPlaying] for the actual playback state.
     */
    fun play() {
        commands.dispatch(::startPlayback)
    }

    /** Pauses playback. */
    fun pause() {
        commands.dispatch(Player::pause)
    }

    /** Stops playback and returns to position zero. */
    fun stop() {
        commands.dispatch { player ->
            player.playWhenReady = false
            player.stop()
            player.seekTo(0L)
            updatePosition(player)
        }
    }

    /** Seeks to [ms], clamped to the resolved duration. Unknown duration clamps to zero. */
    fun seekTo(ms: Long) {
        commands.dispatch { player ->
            player.seekTo(ms.coerceIn(0L, player.duration.validDuration()))
            updatePosition(player)
        }
    }

    /** Selects the next queue item when one exists. */
    fun skipToNext() {
        commands.dispatch(Player::seekToNextMediaItem)
    }

    /** Selects the previous queue item when one exists. */
    fun skipToPrevious() {
        commands.dispatch(Player::seekToPreviousMediaItem)
    }

    /**
     * Selects the queue item at [index], starting it at the beginning. An index past the end
     * changes nothing.
     */
    fun seekToDefaultPosition(index: Int) {
        require(index >= 0) { "Queue index must not be negative" }
        commands.dispatch { player ->
            if (index < player.mediaItemCount) player.seekToDefaultPosition(index)
        }
    }

    /** Waits for connection, returning `false` if this player is released first. */
    suspend fun awaitReady(): Boolean = awaitPlayerReady(availability)

    /**
     * Releases this handle. Attached playback stops; detached playback continues
     * until [stop] is called or the service's idle rule fires. Idempotent.
     */
    fun release() {
        if (released) return
        released = true
        usageLifetime.close()
        stopPositionUpdates()
        mediaVolume.release()
        commands.release()
        try {
            cancelPendingConnection?.invoke()
            cancelPendingConnection = null
            player?.release()
            player = null
            scope.cancel()
        } finally {
            onRelease()
        }
    }

    private fun Player.playingUsage(): LightAudioUsage = effectiveUsage(currentMediaItem?.itemUsage(), usage)

    private fun startPositionUpdates() {
        if (positionJob?.isActive == true) return
        positionJob = scope.launch {
            while (isActive) {
                player?.let {
                    updatePosition(it)
                    updateDuration(it)
                }
                delay(POSITION_POLL_MS)
            }
        }
    }

    private fun stopPositionUpdates() {
        positionJob?.cancel()
        positionJob = null
    }

    private fun updatePosition(player: Player) {
        _positionMs.value = player.currentPosition.coerceAtLeast(0L)
    }

    private fun updateDuration(player: Player) {
        _durationMs.value = player.duration.validDuration()
    }

    private fun refreshQueueState(player: Player) {
        val state = player.snapshotState()
        _queue.value = state.queue
        _currentMediaItemIndex.value = state.currentMediaItemIndex
        _durationMs.value = state.durationMs
    }

}

internal fun startPlayback(player: Player) {
    Util.handlePlayButtonAction(player)
}

/** media3's start position for [startPositionMs], where `0` keeps the item's default. */
internal fun startPositionFor(startPositionMs: Long): Long =
    if (startPositionMs == 0L) C.TIME_UNSET else startPositionMs

internal fun addMediaItemsClamped(player: Player, index: Int, items: List<MediaItem>) {
    player.addMediaItems(index.coerceAtMost(player.mediaItemCount), items)
}

internal fun replaceMediaItemsClamped(
    player: Player,
    fromIndex: Int,
    toIndex: Int,
    items: List<MediaItem>,
) {
    val count = player.mediaItemCount
    if (fromIndex <= count) {
        player.replaceMediaItems(fromIndex, toIndex.coerceAtMost(count), items)
    }
}

internal suspend fun awaitPlayerReady(
    availability: StateFlow<LightAudioPlayerAvailability>,
): Boolean = availability.first { it != LightAudioPlayerAvailability.Initializing } ==
    LightAudioPlayerAvailability.Ready

@OptIn(UnstableApi::class)
internal fun LightAudioItem.toMediaItem(): MediaItem {
    val itemUsage = usage?.takeIf { it.isItemUsage() }
    if (usage != null && itemUsage == null) {
        Log.w(TAG, "Ignoring item usage $usage; queue items may only use Music or Speech")
    }
    return MediaItem.Builder()
        .setUri(Uri.parse(source.uriString()))
        .setMediaId(stableId())
        .setCustomCacheKey(stableId())
        .setMediaMetadata(metadata.toMedia3Metadata(itemUsage))
        .build()
}

/** The usage this item set for itself, carried in its metadata extras. */
internal fun MediaItem.itemUsage(): LightAudioUsage? =
    itemUsageFromExtra(mediaMetadata.extras?.getString(ITEM_USAGE_EXTRA))

/** This item's [LightAudioItem.id], or its location when identity is location. */
internal fun LightAudioItem.stableId(): String = id ?: source.uriString()

internal fun LightAudioSource.uriString(): String = when (this) {
    is LightAudioSource.FileSource -> Uri.fromFile(file).toString()
    is LightAudioSource.AssetSource -> "asset:///${assetPath.trimStart('/')}"
    is LightAudioSource.UrlSource -> url
}

private fun LightMediaMetadata.toMedia3Metadata(usage: LightAudioUsage?): MediaMetadata {
    return MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .setDurationMs(durationMs)
        .setExtras(usage?.let { Bundle().apply { putString(ITEM_USAGE_EXTRA, it.name) } })
        .build()
}

internal data class ConnectedPlayerState(
    val currentMediaItemIndex: Int,
    val queue: List<LightQueueItem>,
    val positionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
    val playWhenReady: Boolean,
    val playbackState: LightPlaybackState,
    val repeatMode: LightRepeatMode,
    val volume: Float,
)

internal fun Player.snapshotState(): ConnectedPlayerState = ConnectedPlayerState(
    currentMediaItemIndex = if (mediaItemCount == 0) NO_MEDIA_ITEM else currentMediaItemIndex,
    queue = (0 until mediaItemCount).map { index -> getMediaItemAt(index).toLightQueueItem() },
    positionMs = currentPosition.coerceAtLeast(0L),
    durationMs = duration.validDuration(),
    isPlaying = isPlaying,
    playWhenReady = playWhenReady,
    playbackState = playbackStateFor(playbackState),
    repeatMode = repeatModeFor(repeatMode),
    volume = volume,
)

/**
 * A queue entry as the player holds it.
 *
 * @property usage the item's own [LightAudioItem.usage], or null when it follows the player
 */
data class LightQueueItem(
    val id: String,
    val metadata: LightMediaMetadata,
    val usage: LightAudioUsage? = null,
)

internal fun MediaItem.toLightQueueItem(): LightQueueItem = LightQueueItem(
    id = mediaId,
    metadata = LightMediaMetadata(
        title = mediaMetadata.title?.toString().orEmpty(),
        artist = mediaMetadata.artist?.toString(),
        album = mediaMetadata.albumTitle?.toString(),
        durationMs = mediaMetadata.durationMs,
    ),
    usage = itemUsage(),
)

private fun Long.validDuration(): Long = takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L

private const val TAG = "LightAudioPlayer"
private const val POSITION_POLL_MS = 250L
private const val MIN_SPEED = 0.1f
/** Queue index reported when a player has no media item. */
const val NO_MEDIA_ITEM = -1
