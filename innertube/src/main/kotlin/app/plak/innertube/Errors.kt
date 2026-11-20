package app.plak.innertube

import java.io.IOException

/** Base of every failure this library reports. All of them are [IOException]s. */
sealed class InnerTubeException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Transport failure or an unexpected HTTP status. [httpCode] is null for transport errors. */
class NetworkException(
    message: String,
    cause: Throwable? = null,
    val httpCode: Int? = null,
) : InnerTubeException(message, cause)

/** The player endpoint answered, but refused to play the video. */
class UnplayableException(
    val status: String,
    val reason: String?,
) : InnerTubeException("Unplayable: $status${reason?.let { " — $it" } ?: ""}")

/** Every playback profile was tried and none yielded a usable stream. */
class NoStreamException(
    val attempts: List<Attempt>,
) : InnerTubeException(
    if (attempts.isEmpty()) "No playback profile left to try"
    else "No playable stream: " + attempts.joinToString("; ") { "${it.clientName}: ${it.reason}" },
) {
    data class Attempt(val clientName: String, val reason: String)
}

/** A response could not be understood. */
class ParseException(message: String, cause: Throwable? = null) : InnerTubeException(message, cause)
