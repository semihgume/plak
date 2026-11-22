package app.plak.diagnostics

import app.plak.innertube.LogLevel
import app.plak.innertube.SelfTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsReportTest {
    private val info = BuildInfo(
        appVersion = "0.1.0 (1)",
        buildType = "debug",
        androidRelease = "15",
        sdkInt = 35,
        manufacturer = "Google",
        model = "Pixel 8",
        playbackIdentities = listOf("VISIONOS 1.02"),
    )

    // 2026-11-21 10:00:00 UTC
    private val t0 = 1_795_255_200_000L

    @Test
    fun `full report`() {
        val error = LogEntry(3, t0 + 2_000, LogLevel.ERROR, "player", "error ERROR_CODE_IO_BAD_HTTP_STATUS (2004)")
        val entries = listOf(
            LogEntry(1, t0, LogLevel.INFO, "app", "process started"),
            LogEntry(2, t0 + 1_000, LogLevel.WARN, "source", "CDN answered HTTP 403 at https://rr1.googlevideo.com/videoplayback?ip=1.2.3.4"),
            error,
        )
        val selfTest = SelfTestRun(
            t0 + 5_000,
            listOf(
                SelfTest.Result(SelfTest.Step.VISITOR_DATA, SelfTest.Outcome.PASSED, 74, "token received (460 characters)"),
                SelfTest.Result(SelfTest.Step.RESOLVE, SelfTest.Outcome.FAILED, 440, "UnplayableException: Unplayable: LOGIN_REQUIRED"),
                SelfTest.Result(SelfTest.Step.RANGE_START, SelfTest.Outcome.SKIPPED, 0, "no stream to download"),
            ),
        )
        val report = DiagnosticsReport.format(info, error, selfTest, entries, nowMs = t0 + 6_000)
        assertEquals(
            """
            Plak diagnostics report
            Generated: 2026-11-21 10:00:06.000 UTC

            App: 0.1.0 (1), debug build
            Android: 15 (SDK 35)
            Device: Google Pixel 8
            Playback identities: VISIONOS 1.02
            Last error: 2026-11-21 10:00:02.000 player: error ERROR_CODE_IO_BAD_HTTP_STATUS (2004)

            Self-test (2026-11-21 10:00:05.000 UTC):
              PASS  Visitor data      74 ms  token received (460 characters)
              FAIL  Resolve audio    440 ms  UnplayableException: Unplayable: LOGIN_REQUIRED
              SKIP  First range        0 ms  no stream to download

            Event log (UTC, oldest first, 3 entries):
            2026-11-21 10:00:00.000 I app: process started
            2026-11-21 10:00:01.000 W source: CDN answered HTTP 403 at https://*.googlevideo.com/…
            2026-11-21 10:00:02.000 E player: error ERROR_CODE_IO_BAD_HTTP_STATUS (2004)

            """.trimIndent(),
            report,
        )
        assertFalse(report.contains("1.2.3.4"))
    }

    @Test
    fun `audio quality follows the playback identities when given`() {
        val report = DiagnosticsReport.format(
            info, null, null, emptyList(), nowMs = t0,
            audioQuality = "Wi-Fi high, mobile data low; now low (mobile data)",
        )
        assertTrue(
            report,
            report.contains("Playback identities: VISIONOS 1.02\nAudio quality: Wi-Fi high, mobile data low; now low (mobile data)\n"),
        )
        assertFalse(DiagnosticsReport.format(info, null, null, emptyList(), nowMs = t0).contains("Audio quality"))
    }

    @Test
    fun `report without self-test or errors`() {
        val report = DiagnosticsReport.format(info, null, null, emptyList(), nowMs = t0)
        assertTrue(report.contains("Last error: none\n"))
        assertTrue(report.contains("Self-test: not run\n"))
        assertTrue(report.endsWith("Event log (UTC, oldest first, 0 entries):\n"))
    }
}
