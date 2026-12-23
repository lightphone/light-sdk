package com.thelightphone.sdk.audio

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Hosts detached playback: one [ExoPlayer] and one [MediaSession], shared by
 * every controller that connects.
 *
 * Declared without `android:process`, so it runs in the tool's own process and
 * shares [detachedSessionState] with the tool that created the handle. That is
 * load-bearing, not incidental — see [DetachedSessionState].
 *
 * Started by the system when a tool builds a `MediaController` against it, and
 * stopped by itself once playback is paused and no tool holds a handle — see
 * [shouldStartIdleStop].
 */
@OptIn(UnstableApi::class)
internal class LightAudioService : MediaSessionService() {

    private lateinit var player: Player
    private lateinit var session: MediaSession
    private lateinit var usage: LightAudioUsage
    private var streamMetadata: LightStreamMetadata? = null
    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleStop = Runnable { stopSelf() }

    override fun onCreate() {
        super.onCreate()

        assertSharedProcess()

        // Whatever the starting handle staged. Empty if the system revived the service.
        val spec = detachedSessionState.stagedSpec()
        usage = spec.usage
        player = buildSdkExoPlayer(
            context = this,
            usage = spec.usage,
            cache = spec.cache,
            streamDisplay = spec.streamDisplay,
            onUsageChanged = ::applyUsage,
            onStreamMetadata = {
                streamMetadata = it
                publishSessionExtras()
            },
        ).apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    refreshIdleStop()
                }
            })
        }
        detachedSessionState.adoptSpec(spec)
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val sessionBuilder = MediaSession.Builder(this, KnownPositionPlayer(player))
            .setId(packageName)
            .setCallback(SessionCallback())
        if (launchIntent != null) {
            sessionBuilder.setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
        }
        session = sessionBuilder.build()
        // Set after build(): builder extras never reach the platform session LightOS reads.
        publishSessionExtras()
        detachedSessionState.setHandleChangedListener {
            idleHandler.post(::refreshIdleStop)
        }
        refreshIdleStop()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    /**
     * Not sticky: a service the system recreates after killing the process has
     * no handle, no queue, and only the default spec, which would then refuse
     * the tool's own reconnect.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        idleHandler.removeCallbacks(idleStop)
        detachedSessionState.setHandleChangedListener(null)
        detachedSessionState.clearSession()
        session.release()
        player.release()
        super.onDestroy()
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // Notification, Bluetooth, and system media controllers also connect
            // here, but only our LightAudioPlayer controller requests a usage.
            if (controller.connectionHints.isToolController()) {
                val requestedUsage = controller.connectionHints.requestedUsage()
                // newPlayer checks this synchronously. Repeat it here because the
                // service state may change before the async controller connects.
                val requestedSpec = detachedSessionState.stagedSpec().copy(usage = requestedUsage)
                if (!isDetachedSpecCompatible(detachedSessionState.activeSpec(), requestedSpec)) {
                    return MediaSession.ConnectionResult.reject()
                }
                return super.onConnect(session, controller)
            }
            // The media notification controller's commands become the platform
            // session's actions, which is what LightOS's lock screen renders.
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailablePlayerCommands(externalPlayerCommands(usage))
                .build()
        }

        // Connections are only a prompt to re-evaluate; the answer comes from
        // the handle, not from who is attached.
        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            refreshIdleStop()
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            refreshIdleStop()
        }
    }

    /**
     * Follows the current item's usage: republishes the usage LightOS reads and
     * the external controllers' commands, which become the platform session's
     * actions. The tool's own controller keeps every command.
     */
    private fun applyUsage(next: LightAudioUsage) {
        usage = next
        if (!::session.isInitialized) return
        publishSessionExtras()
        for (controller in session.connectedControllers) {
            if (controller.connectionHints.isToolController()) continue
            session.setAvailableCommands(
                controller,
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
                externalPlayerCommands(next),
            )
        }
    }

    private fun publishSessionExtras() {
        // Media3 replaces the whole bundle. Always publish both current fields.
        if (::session.isInitialized) session.setSessionExtras(audioSessionExtras(usage, streamMetadata))
    }

    private fun refreshIdleStop() {
        idleHandler.removeCallbacks(idleStop)
        if (shouldStartIdleStop(player.isPlaying, detachedSessionState.isHandleOpen())) {
            idleHandler.postDelayed(idleStop, IDLE_STOP_MS)
        }
    }

    /**
     * Fails loudly if someone gives this service its own process, which would
     * silently give it a second [detachedSessionState] that no tool ever opens
     * a handle on. Nothing else can catch that: it is a manifest attribute, so
     * there is no compile error, and the symptom is playback stopping a minute
     * into a pause.
     */
    private fun assertSharedProcess() {
        val process = Application.getProcessName()
        // Compared against the application's own process rather than the package
        // name: a tool may legitimately rename its default process, and that is
        // not a split.
        val appProcess = applicationInfo.processName
        check(process == appProcess) {
            "LightAudioService must run in the tool's default process ('$appProcess') " +
                "but is in '$process'. Remove android:process from its manifest entry — " +
                "detached playback state is shared with the tool as process-local state."
        }
    }
}

/**
 * `MediaSessionService` manages *foreground* state, not *service* state: a
 * paused session without a holder would keep an [ExoPlayer] and the tool's
 * process alive indefinitely.
 *
 * A handle exists before its controller connects and after it disconnects,
 * so counting controllers would let the service stop when a recconnect arrives,
 * and it would also count media3's notification controller, the platform's
 * media-button controllers, and the LightOS now-playing surface,
 * none of which own the session.
 */
internal fun shouldStartIdleStop(isPlaying: Boolean, handleOpen: Boolean): Boolean =
    !isPlaying && !handleOpen

internal const val IDLE_STOP_MS = 15 * 60_000L

/**
 * media3 marks a progressive stream of unknown length as live, and the platform
 * session then reports an unknown position and speed 0 while it plays. Such a
 * stream has a real position, so the session treats it as on-demand. A stream
 * with a moving window stays live.
 */
@OptIn(UnstableApi::class)
private class KnownPositionPlayer(player: Player) : ForwardingPlayer(player) {
    override fun isCurrentMediaItemLive(): Boolean =
        sessionTreatsAsLive(super.isCurrentMediaItemLive(), isCurrentMediaItemDynamic)
}

internal fun sessionTreatsAsLive(isLive: Boolean, isDynamic: Boolean): Boolean = isLive && isDynamic

@OptIn(UnstableApi::class)
private fun externalPlayerCommands(usage: LightAudioUsage): Player.Commands =
    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
        .removeAll(*usage.hiddenExternalPlayerCommands())
        .build()
