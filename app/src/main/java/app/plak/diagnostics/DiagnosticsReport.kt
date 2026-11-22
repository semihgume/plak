package app.plak.diagnostics

import app.plak.innertube.Redaction
import app.plak.innertube.SelfTest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** What the app and the device are; shown on the diagnostics screen and in the report. */
data class BuildInfo(
    val appVersion: String,
    val buildType: String,
    val androidRelease: String,
    val sdkInt: Int,
    val manufacturer: String,
    val model: String,
    /** `clientName clientVersion` of each playback identity, in the order tried. */
    val playbackIdentities: List<String>,
)

/** A finished self-test run. */
data class SelfTestRun(val finishedAtMs: Long, val results: List<SelfTest.Result>)

/**
 * The plain-text report that "copy report" puts on the clipboard. Always English and in UTC,
 * so it reads the same for whoever looks at the bug report. Everything in it has already been
 * through [Redaction]; the log is scrubbed once more here as a last line of defence.
 */
object DiagnosticsReport {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC)

    fun format(
        info: BuildInfo,
        lastError: LogEntry?,
        selfTest: SelfTestRun?,
        entries: List<LogEntry>,
        nowMs: Long,
        /** The audio quality setting and what it means right now; left out when null. */
        audioQuality: String? = null,
    ): String = buildString {
        appendLine("Plak diagnostics report")
        appendLine("Generated: ${time(nowMs)} UTC")
        appendLine()
        appendLine("App: ${info.appVersion}, ${info.buildType} build")
        appendLine("Android: ${info.androidRelease} (SDK ${info.sdkInt})")
        appendLine("Device: ${info.manufacturer} ${info.model}")
        appendLine("Playback identities: ${info.playbackIdentities.joinToString(", ").ifEmpty { "none" }}")
        if (audioQuality != null) appendLine("Audio quality: $audioQuality")
        appendLine("Last error: ${lastError?.let { "${time(it.timeMs)} ${it.tag}: ${Redaction.scrub(it.message)}" } ?: "none"}")
        appendLine()
        if (selfTest == null) {
            appendLine("Self-test: not run")
        } else {
            appendLine("Self-test (${time(selfTest.finishedAtMs)} UTC):")
            selfTest.results.forEach { r ->
                val outcome = when (r.outcome) {
                    SelfTest.Outcome.PASSED -> "PASS"
                    SelfTest.Outcome.FAILED -> "FAIL"
                    SelfTest.Outcome.SKIPPED -> "SKIP"
                }
                appendLine("  $outcome  ${r.step.title.padEnd(14)} ${"${r.durationMs} ms".padStart(8)}  ${Redaction.scrub(r.detail)}")
            }
        }
        appendLine()
        appendLine("Event log (UTC, oldest first, ${entries.size} entries):")
        entries.forEach { appendLine(line(it)) }
    }

    /** One log line as it appears in the report. */
    fun line(entry: LogEntry): String =
        "${time(entry.timeMs)} ${entry.level.letter} ${entry.tag}: ${Redaction.scrub(entry.message)}"

    private fun time(ms: Long): String = TIME.format(Instant.ofEpochMilli(ms))
}
