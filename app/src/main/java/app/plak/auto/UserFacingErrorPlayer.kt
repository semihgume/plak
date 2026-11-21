package app.plak.auto

import androidx.media3.common.AudioAttributes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import app.plak.playback.RecoveryPolicy
import java.util.IdentityHashMap

/**
 * The player as the media session shows it: identical to [player], except that a playback error
 * carries a short message for people ([message]) instead of the exception text. Android Auto
 * shows that message on the car screen.
 *
 * Only the session sees this wrapper. Recovery, autoplay and the event log listen to [player]
 * directly and keep the original exception (and its cause chain). The replacement keeps the
 * original error code and cause, so the phone UI, which shows the cause's text, is unchanged.
 */
@UnstableApi
class UserFacingErrorPlayer(
    player: Player,
    private val message: (PlaybackException) -> String,
) : ForwardingPlayer(player) {
    private var lastOriginal: PlaybackException? = null
    private var lastShown: PlaybackException? = null

    override fun getPlayerError(): PlaybackException? = super.getPlayerError()?.let(::userFacing)

    /** ForwardingPlayer finds listeners by identity, so removal must pass the same wrapper. */
    private val wrappers = IdentityHashMap<Player.Listener, ErrorMappingListener>()

    override fun addListener(listener: Player.Listener) {
        val wrapper = synchronized(wrappers) { wrappers.getOrPut(listener) { ErrorMappingListener(listener) } }
        super.addListener(wrapper)
    }

    override fun removeListener(listener: Player.Listener) {
        val wrapper = synchronized(wrappers) { wrappers.remove(listener) } ?: return
        super.removeListener(wrapper)
    }

    /** The same replacement for the same original, so repeated reads compare equal. */
    fun userFacing(original: PlaybackException): PlaybackException {
        if (original === lastOriginal) lastShown?.let { return it }
        val shown = PlaybackException(message(original), original.cause, original.errorCode)
        lastOriginal = original
        lastShown = shown
        return shown
    }

    /**
     * Forwards every [Player.Listener] callback, replacing only the errors. Each method is
     * written out: Kotlin's `by` delegation does not forward Java default methods, which all
     * of these are. A unit test checks that none is missing after a Media3 update.
     */
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    private inner class ErrorMappingListener(private val delegate: Player.Listener) : Player.Listener {
        override fun onPlayerError(error: PlaybackException) = delegate.onPlayerError(userFacing(error))
        override fun onPlayerErrorChanged(error: PlaybackException?) = delegate.onPlayerErrorChanged(error?.let(::userFacing))

        override fun onEvents(player: Player, events: Player.Events) = delegate.onEvents(player, events)
        override fun onTimelineChanged(timeline: Timeline, reason: Int) = delegate.onTimelineChanged(timeline, reason)
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = delegate.onMediaItemTransition(mediaItem, reason)
        override fun onTracksChanged(tracks: Tracks) = delegate.onTracksChanged(tracks)
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = delegate.onMediaMetadataChanged(mediaMetadata)
        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) = delegate.onPlaylistMetadataChanged(mediaMetadata)
        override fun onIsLoadingChanged(isLoading: Boolean) = delegate.onIsLoadingChanged(isLoading)
        override fun onLoadingChanged(isLoading: Boolean) = delegate.onLoadingChanged(isLoading)
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) = delegate.onAvailableCommandsChanged(availableCommands)
        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) =
            delegate.onTrackSelectionParametersChanged(parameters)
        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) =
            delegate.onPlayerStateChanged(playWhenReady, playbackState)
        override fun onPlaybackStateChanged(playbackState: Int) = delegate.onPlaybackStateChanged(playbackState)
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = delegate.onPlayWhenReadyChanged(playWhenReady, reason)
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
            delegate.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)
        override fun onIsPlayingChanged(isPlaying: Boolean) = delegate.onIsPlayingChanged(isPlaying)
        override fun onRepeatModeChanged(repeatMode: Int) = delegate.onRepeatModeChanged(repeatMode)
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = delegate.onShuffleModeEnabledChanged(shuffleModeEnabled)
        override fun onPositionDiscontinuity(reason: Int) = delegate.onPositionDiscontinuity(reason)
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) =
            delegate.onPositionDiscontinuity(oldPosition, newPosition, reason)
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
            delegate.onPlaybackParametersChanged(playbackParameters)
        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) = delegate.onSeekBackIncrementChanged(seekBackIncrementMs)
        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
            delegate.onSeekForwardIncrementChanged(seekForwardIncrementMs)
        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) =
            delegate.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)
        override fun onAudioSessionIdChanged(audioSessionId: Int) = delegate.onAudioSessionIdChanged(audioSessionId)
        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) = delegate.onAudioAttributesChanged(audioAttributes)
        override fun onVolumeChanged(volume: Float) = delegate.onVolumeChanged(volume)
        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = delegate.onSkipSilenceEnabledChanged(skipSilenceEnabled)
        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) = delegate.onDeviceInfoChanged(deviceInfo)
        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) = delegate.onDeviceVolumeChanged(volume, muted)
        override fun onVideoSizeChanged(videoSize: VideoSize) = delegate.onVideoSizeChanged(videoSize)
        override fun onSurfaceSizeChanged(width: Int, height: Int) = delegate.onSurfaceSizeChanged(width, height)
        override fun onRenderedFirstFrame() = delegate.onRenderedFirstFrame()
        override fun onCues(cues: List<Cue>) = delegate.onCues(cues)
        override fun onCues(cueGroup: CueGroup) = delegate.onCues(cueGroup)
        override fun onMetadata(metadata: Metadata) = delegate.onMetadata(metadata)
    }

    /** Which short message a playback error gets. */
    enum class Kind { NO_CONNECTION, SONG_UNPLAYABLE }

    companion object {
        fun kindOf(error: PlaybackException): Kind =
            when (RecoveryPolicy.classify(error.errorCode, error).kind) {
                RecoveryPolicy.Kind.NETWORK -> Kind.NO_CONNECTION
                RecoveryPolicy.Kind.SONG -> Kind.SONG_UNPLAYABLE
            }
    }
}
