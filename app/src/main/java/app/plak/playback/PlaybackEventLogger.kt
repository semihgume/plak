package app.plak.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import app.plak.diagnostics.AppLog
import app.plak.diagnostics.EventLog

/**
 * Writes what the player does to [AppLog]. Attached inside [PlaybackService], so it records
 * playback even when no UI is connected (e.g. a car or a notification is in control).
 * Logs media ids only, never titles.
 */
class PlaybackEventLogger : Player.Listener {

    override fun onPlaybackStateChanged(playbackState: Int) {
        AppLog.i(TAG, "state ${stateName(playbackState)}")
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        AppLog.d(TAG, "playWhenReady=$playWhenReady (${playWhenReadyReason(reason)})")
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        AppLog.d(TAG, if (isPlaying) "playing" else "not playing")
    }

    // Says why the music stops while it is meant to play (a call, a navigation prompt); comes
    // just before the matching "not playing" / "playing".
    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        AppLog.d(
            TAG,
            if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) "no longer suppressed"
            else "suppressed (${suppressionReason(playbackSuppressionReason)})",
        )
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        AppLog.i(TAG, "media item ${mediaItem?.mediaId ?: "none"} (${transitionReason(reason)})")
    }

    override fun onPlayerError(error: PlaybackException) {
        AppLog.e(TAG, "error ${error.errorCodeName} (${error.errorCode}): ${EventLog.causeChain(error)}")
    }

    internal companion object {
        const val TAG = "player"

        fun stateName(state: Int) = when (state) {
            Player.STATE_IDLE -> "IDLE"
            Player.STATE_BUFFERING -> "BUFFERING"
            Player.STATE_READY -> "READY"
            Player.STATE_ENDED -> "ENDED"
            else -> "UNKNOWN($state)"
        }

        fun transitionReason(reason: Int) = when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeat"
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "auto"
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "seek"
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "playlist changed"
            else -> "reason $reason"
        }

        fun suppressionReason(reason: Int) = when (reason) {
            Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS -> "transient audio focus loss"
            Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT -> "unsuitable audio output"
            Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING -> "scrubbing"
            else -> "reason $reason"
        }

        fun playWhenReadyReason(reason: Int) = when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "user request"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "audio focus loss"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "audio becoming noisy"
            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "remote"
            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "end of media item"
            Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "suppressed too long"
            else -> "reason $reason"
        }
    }
}
