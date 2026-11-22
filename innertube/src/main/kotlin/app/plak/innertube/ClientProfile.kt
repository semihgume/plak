package app.plak.innertube

/**
 * One InnerTube client identity: what goes into `context.client` and the request headers.
 *
 * Values were measured against YouTube on 2026-11-20 and 2026-11-22; they can stop working at any time,
 * which is what the live tests are there to detect.
 */
data class ClientProfile(
    val clientName: String,
    val clientVersion: String,
    /** Numeric id sent as `X-YouTube-Client-Name`. */
    val clientId: String,
    val userAgent: String,
    /** Host that serves the InnerTube endpoints for this client. */
    val host: String = "www.youtube.com",
    val osName: String? = null,
    val osVersion: String? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val androidSdkVersion: String? = null,
    /**
     * Largest byte range one media request may ask for. Only meaningful for playback
     * profiles; 0 for catalog-only profiles.
     */
    val maxRangeBytes: Long = 0,
) {
    companion object {
        private const val UA_FIREFOX =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

        /** Catalog (search) client of the YouTube Music web app. */
        val WEB_REMIX = ClientProfile(
            clientName = "WEB_REMIX",
            clientVersion = "1.20260707.12.00",
            clientId = "67",
            userAgent = UA_FIREFOX,
            host = "music.youtube.com",
        )

        /** First playback client: direct URLs, large ranges accepted (1 MiB is our choice). */
        val VISIONOS = ClientProfile(
            clientName = "VISIONOS",
            clientVersion = "1.02",
            clientId = "101",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            osName = "visionOS",
            osVersion = "26.5.23O471",
            deviceMake = "Apple",
            deviceModel = "RealityDevice17,1",
            maxRangeBytes = 1024L * 1024,
        )

        /**
         * Second playback client, tried when [VISIONOS] gives no stream. Direct URLs for AAC
         * only (itag 140, about 130 kbps, and HE-AAC 139; no Opus), whole files in 1 MiB ranges,
         * measured 2026-11-22 on five tracks including one of 23 minutes. Its formats carry no
         * `loudnessDb`; the response's `playerConfig.audioConfig` does. Versions 0.120 to 0.150
         * answered with audio formats, 0.99 and below only with a muxed file, 0.200 with 404.
         * Its media URLs are tied to this identity (`c=IOS_PRODUCER`), not to [VISIONOS].
         */
        val IOS_PRODUCER = ClientProfile(
            clientName = "IOS_PRODUCER",
            clientVersion = "0.147.945",
            clientId = "92",
            userAgent = "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            osName = "iPhone",
            osVersion = "18.3.2.22D82",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
            maxRangeBytes = 1024L * 1024,
        )

        /**
         * NOT used for playback. It returns direct URLs, but the CDN only serves roughly the
         * first minute of audio from them: ranges above 512 KiB and any range ending past
         * about 60 s of media get HTTP 403 (measured 2026-11-20). Kept as a documented
         * second identity for resolver tests and future probing.
         */
        val ANDROID_VR = ClientProfile(
            clientName = "ANDROID_VR",
            clientVersion = "1.65.10",
            clientId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 " +
                "(Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            osName = "Android",
            osVersion = "12L",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            androidSdkVersion = "32",
            maxRangeBytes = 512L * 1024,
        )

        /**
         * Playback profiles in the order they are tried. Only profiles that serve whole
         * files belong here; the live tests download a full track with each of them.
         */
        val PLAYBACK: List<ClientProfile> = listOf(VISIONOS, IOS_PRODUCER)

        /** User-Agent used for requests that are not tied to a client (visitor data). */
        internal const val WEB_USER_AGENT = UA_FIREFOX
    }
}
