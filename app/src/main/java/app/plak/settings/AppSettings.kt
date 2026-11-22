package app.plak.settings

import android.content.Context
import androidx.core.content.edit
import app.plak.innertube.AudioQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** User settings, stored in SharedPreferences and exposed as flows so changes apply at once. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val normalizeLoudnessState = MutableStateFlow(prefs.getBoolean(KEY_NORMALIZE_LOUDNESS, true))

    /** Turn loud songs down to a common level. On by default. */
    val normalizeLoudness: StateFlow<Boolean> = normalizeLoudnessState.asStateFlow()

    fun setNormalizeLoudness(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_NORMALIZE_LOUDNESS, enabled) }
        normalizeLoudnessState.value = enabled
    }

    private val autoplayState = MutableStateFlow(prefs.getBoolean(KEY_AUTOPLAY, true))

    /** When the queue runs low, extend it with similar songs. On by default. */
    val autoplay: StateFlow<Boolean> = autoplayState.asStateFlow()

    fun setAutoplay(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTOPLAY, enabled) }
        autoplayState.value = enabled
    }

    private val cacheLimitState = MutableStateFlow(prefs.getLong(KEY_CACHE_LIMIT, DEFAULT_CACHE_LIMIT_BYTES))

    /** Size limit of the automatic cache of played songs, in bytes. Downloads do not count. */
    val cacheLimitBytes: StateFlow<Long> = cacheLimitState.asStateFlow()

    fun setCacheLimitBytes(bytes: Long) {
        val limit = bytes.coerceAtLeast(MIN_CACHE_LIMIT_BYTES)
        prefs.edit { putLong(KEY_CACHE_LIMIT, limit) }
        cacheLimitState.value = limit
    }

    private val downloadOnWifiOnlyState = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_WIFI_ONLY, true))

    /** Download only over unmetered networks. On by default. Playback is not affected. */
    val downloadOnWifiOnly: StateFlow<Boolean> = downloadOnWifiOnlyState.asStateFlow()

    fun setDownloadOnWifiOnly(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_DOWNLOAD_WIFI_ONLY, enabled) }
        downloadOnWifiOnlyState.value = enabled
    }

    private val downloadLikedState = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_LIKED, false))

    /** Keep every liked song downloaded, including songs liked later. Off by default. */
    val downloadLiked: StateFlow<Boolean> = downloadLikedState.asStateFlow()

    fun setDownloadLiked(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_DOWNLOAD_LIKED, enabled) }
        downloadLikedState.value = enabled
    }

    private val keepSearchHistoryState = MutableStateFlow(prefs.getBoolean(KEY_KEEP_SEARCH_HISTORY, true))

    /** Remember submitted searches on the phone. On by default; turning it off clears them (see AppContainer). */
    val keepSearchHistory: StateFlow<Boolean> = keepSearchHistoryState.asStateFlow()

    fun setKeepSearchHistory(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_KEEP_SEARCH_HISTORY, enabled) }
        keepSearchHistoryState.value = enabled
    }

    private val skipSilenceState = MutableStateFlow(prefs.getBoolean(KEY_SKIP_SILENCE, false))

    /** Skip silent stretches in songs (the player's own feature). Off by default. */
    val skipSilence: StateFlow<Boolean> = skipSilenceState.asStateFlow()

    fun setSkipSilence(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SKIP_SILENCE, enabled) }
        skipSilenceState.value = enabled
    }

    private val audioQualityState = MutableStateFlow(
        AudioQualitySettings(wifi = readQuality(KEY_AUDIO_QUALITY_WIFI), mobile = readQuality(KEY_AUDIO_QUALITY_MOBILE)),
    )

    /** Audio quality on Wi-Fi and on mobile data; high on both by default. Applies from the next song. */
    val audioQuality: StateFlow<AudioQualitySettings> = audioQualityState.asStateFlow()

    fun setWifiAudioQuality(quality: AudioQuality) {
        prefs.edit { putString(KEY_AUDIO_QUALITY_WIFI, quality.label) }
        audioQualityState.update { it.copy(wifi = quality) }
    }

    fun setMobileAudioQuality(quality: AudioQuality) {
        prefs.edit { putString(KEY_AUDIO_QUALITY_MOBILE, quality.label) }
        audioQualityState.update { it.copy(mobile = quality) }
    }

    /** Anything but a stored "low" (nothing stored, or a value this version does not know) is high. */
    private fun readQuality(key: String): AudioQuality =
        if (prefs.getString(key, null) == AudioQuality.LOW.label) AudioQuality.LOW else AudioQuality.HIGH

    companion object {
        const val DEFAULT_CACHE_LIMIT_BYTES = 1024L * 1024 * 1024
        const val MIN_CACHE_LIMIT_BYTES = 100L * 1024 * 1024

        /** The choices offered in settings. */
        val CACHE_LIMIT_CHOICES_BYTES = listOf(500L, 1024L, 4096L).map { it * 1024 * 1024 }

        private const val FILE = "settings"
        private const val KEY_NORMALIZE_LOUDNESS = "normalize_loudness"
        private const val KEY_AUTOPLAY = "autoplay"
        private const val KEY_CACHE_LIMIT = "cache_limit_bytes"
        private const val KEY_DOWNLOAD_WIFI_ONLY = "download_wifi_only"
        private const val KEY_DOWNLOAD_LIKED = "download_liked"
        private const val KEY_KEEP_SEARCH_HISTORY = "keep_search_history"
        private const val KEY_SKIP_SILENCE = "skip_silence"
        private const val KEY_AUDIO_QUALITY_WIFI = "audio_quality_wifi"
        private const val KEY_AUDIO_QUALITY_MOBILE = "audio_quality_mobile"
    }
}
