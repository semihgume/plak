package app.plak.auto

/**
 * Decides which controllers may connect to the playback service. The service is exported (the
 * car, the system and the assistant must reach it), so without a check any installed app could
 * read the likes, playlists and play history through the browse tree.
 *
 * Accepted:
 * - our own app (the phone UI and Media3's notification controller);
 * - controllers Media3 reports as trusted: the system (system uid), holders of
 *   `MEDIA_CONTENT_CONTROL` or `STATUS_BAR_SERVICE`, and apps with an enabled notification
 *   listener (the user granted them access to media sessions anyway);
 * - [KNOWN_CONTROLLERS], system and Google apps that drive media for the car, the assistant,
 *   Bluetooth and watches, in case they are not trusted on a given phone, but only when the
 *   package is part of the system image. A package name alone proves nothing: if, say, the
 *   watch companion is not installed, any sideloaded app could carry its name. (Where these
 *   apps come from the Play Store instead, they hold notification access when in use and are
 *   therefore trusted by the rule above; Android Auto requires it during setup.)
 * - before Android 9 (API 28) platform controllers are reported without a package name
 *   ([LEGACY_UNKNOWN_PACKAGE]); refusing them would break Bluetooth and system controls there.
 *
 * Everything else is rejected. Pure logic; the caller logs the decision.
 */
object ControllerPolicy {
    /** Media3's `ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME`, used when the package is unknown. */
    const val LEGACY_UNKNOWN_PACKAGE = "android.media.session.MediaController"

    /** Package name to why it is allowed. Also declared in the manifest's `<queries>`. */
    val KNOWN_CONTROLLERS: Map<String, String> = linkedMapOf(
        "com.google.android.projection.gearhead" to "Android Auto",
        "com.google.android.googlequicksearchbox" to "Google app (Assistant and Gemini voice requests)",
        "com.google.android.apps.bard" to "Gemini app",
        "com.google.android.wearable.app" to "Wear OS companion (watch media controls)",
        "com.google.android.apps.wear.companion" to "Wear OS companion, newer package",
        "com.android.systemui" to "System UI (media controls, playback resumption)",
        "com.android.bluetooth" to "Bluetooth (AVRCP: car and headset controls)",
        "com.google.android.bluetooth" to "Bluetooth, Google-built module package",
    )

    data class Decision(val accepted: Boolean, val reason: String)

    /** [isSystemApp] tells whether the installed package of that name is part of the system image. */
    fun decide(
        packageName: String,
        ownPackage: String,
        isTrusted: Boolean,
        isSystemApp: (String) -> Boolean,
    ): Decision = when {
        packageName == ownPackage -> Decision(true, "own app")
        isTrusted -> Decision(true, "trusted by the system")
        packageName in KNOWN_CONTROLLERS ->
            if (isSystemApp(packageName)) {
                Decision(true, "known controller: ${KNOWN_CONTROLLERS.getValue(packageName)}")
            } else {
                Decision(false, "carries the name of a known controller but is not a system app and not trusted")
            }
        packageName == LEGACY_UNKNOWN_PACKAGE -> Decision(true, "platform controller without package name (API < 28)")
        else -> Decision(false, "not trusted and not a known media controller")
    }
}
