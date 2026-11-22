@file:OptIn(UnstableApi::class)

package app.plak.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.scheduler.Requirements
import app.plak.diagnostics.AppLog

/**
 * Whether the phone is on mobile data right now, for the audio quality setting. Judged exactly
 * like the "download only on Wi-Fi" setting, which hands [Requirements.NETWORK_UNMETERED] to
 * the download manager: the requirement is met only on a connected, validated network that
 * `ConnectivityManager.isActiveNetworkMetered` calls unmetered. Everything else (mobile data,
 * a metered Wi-Fi hotspot, no usable network) counts as metered.
 */
class MeteredNetwork(context: Context) {
    private val context = context.applicationContext
    private val unmetered = Requirements(Requirements.NETWORK_UNMETERED)

    @Volatile private var warned = false

    /** Asked at the moment a song is resolved; cheap enough to call on every open. Any thread. */
    fun isMetered(): Boolean = try {
        !unmetered.checkRequirements(context)
    } catch (e: RuntimeException) {
        // A SecurityException if the network state cannot be read; saving data is the safe side.
        if (!warned) AppLog.e(TAG, "cannot tell whether the network is metered; treating it as metered", e)
        warned = true
        true
    }

    private companion object {
        const val TAG = "network"
    }
}
