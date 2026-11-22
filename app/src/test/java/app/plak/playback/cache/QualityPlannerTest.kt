package app.plak.playback.cache

import app.plak.innertube.AudioQuality
import app.plak.innertube.AudioQuality.HIGH
import app.plak.innertube.AudioQuality.LOW
import app.plak.playback.cache.QualityPlanner.OnDisk
import app.plak.playback.cache.QualityPlanner.Reason
import app.plak.settings.AudioQualitySettings
import org.junit.Assert.assertEquals
import org.junit.Test

class QualityPlannerTest {
    private val high = AudioFileId(251, 3_000_000)
    private val aac = AudioFileId(140, 2_900_000)
    private val low = AudioFileId(250, 1_500_000)

    /** High on Wi-Fi, low on mobile data: the setting the owner asked for. */
    private val split = AudioQualitySettings(wifi = HIGH, mobile = LOW)

    private fun choose(
        settings: AudioQualitySettings = split,
        metered: Boolean,
        served: AudioQuality? = null,
        vararg onDisk: OnDisk,
    ) = QualityPlanner.choose(settings, metered, served, onDisk.toList())

    @Test
    fun `nothing on disk follows the network`() {
        assertEquals(QualityPlanner.Choice(HIGH, Reason.SETTING), choose(metered = false))
        assertEquals(QualityPlanner.Choice(LOW, Reason.SETTING), choose(metered = true))
        // The other way round works too.
        val reversed = AudioQualitySettings(wifi = LOW, mobile = HIGH)
        assertEquals(LOW, choose(reversed, metered = false).quality)
        assertEquals(HIGH, choose(reversed, metered = true).quality)
    }

    @Test
    fun `the default is high everywhere whatever is on disk`() {
        val default = AudioQualitySettings.DEFAULT
        for (metered in listOf(false, true)) {
            for (disk in listOf(null, OnDisk(high, 10), OnDisk(low, 10), OnDisk(low, low.contentLength))) {
                val choice = choose(default, metered, null, *listOfNotNull(disk).toTypedArray())
                assertEquals(QualityPlanner.Choice(HIGH, Reason.SETTING), choice)
            }
        }
    }

    @Test
    fun `the same quality on both networks is simply that quality`() {
        val lowEverywhere = AudioQualitySettings(LOW, LOW)
        // Even a high file nearly complete on disk is replaced: the setting changed, not the network.
        assertEquals(QualityPlanner.Choice(LOW, Reason.SETTING), choose(lowEverywhere, true, null, OnDisk(high, 2_900_000)))
        assertEquals(QualityPlanner.Choice(LOW, Reason.SETTING), choose(lowEverywhere, false, null, OnDisk(high, 2_900_000)))
    }

    @Test
    fun `a read keeps the quality it started with`() {
        assertEquals(QualityPlanner.Choice(HIGH, Reason.PLAYTHROUGH), choose(metered = true, served = HIGH))
        assertEquals(QualityPlanner.Choice(LOW, Reason.PLAYTHROUGH), choose(metered = false, served = LOW))
        assertEquals(LOW, choose(AudioQualitySettings.DEFAULT, metered = false, served = LOW).quality)
        assertEquals(HIGH, choose(AudioQualitySettings(LOW, LOW), metered = true, served = HIGH).quality)
    }

    @Test
    fun `a file on disk in the wanted quality is just the setting`() {
        assertEquals(QualityPlanner.Choice(HIGH, Reason.SETTING), choose(metered = false, onDisk = arrayOf(OnDisk(high, 10))))
        // An AAC high file is still high: today's rules decide whether it is replaced by Opus.
        assertEquals(QualityPlanner.Choice(HIGH, Reason.SETTING), choose(metered = false, onDisk = arrayOf(OnDisk(aac, 10))))
        assertEquals(QualityPlanner.Choice(LOW, Reason.SETTING), choose(metered = true, onDisk = arrayOf(OnDisk(low, 10))))
    }

    @Test
    fun `a low file on disk continues on wifi`() {
        assertEquals(QualityPlanner.Choice(LOW, Reason.ON_DISK), choose(metered = false, onDisk = arrayOf(OnDisk(low, 1))))
        assertEquals(QualityPlanner.Choice(LOW, Reason.ON_DISK), choose(metered = false, onDisk = arrayOf(OnDisk(low, low.contentLength))))
        // Every low itag is low.
        for (itag in listOf(249, 139)) {
            assertEquals(LOW, choose(metered = false, onDisk = arrayOf(OnDisk(AudioFileId(itag, 1_000_000), 5))).quality)
        }
    }

    @Test
    fun `a high file on mobile data continues once half of it is on disk`() {
        assertEquals(QualityPlanner.Choice(LOW, Reason.SETTING), choose(metered = true, onDisk = arrayOf(OnDisk(high, 1))))
        assertEquals(LOW, choose(metered = true, onDisk = arrayOf(OnDisk(high, 1_499_999))).quality)
        assertEquals(QualityPlanner.Choice(HIGH, Reason.ON_DISK), choose(metered = true, onDisk = arrayOf(OnDisk(high, 1_500_000))))
        assertEquals(HIGH, choose(metered = true, onDisk = arrayOf(OnDisk(high, high.contentLength))).quality)
    }

    @Test
    fun `the file with the most bytes on disk counts`() {
        // A partial download of the high file and a little low in the playback cache.
        assertEquals(HIGH, choose(metered = true, onDisk = arrayOf(OnDisk(high, 2_000_000), OnDisk(low, 100_000))).quality)
        assertEquals(LOW, choose(metered = false, onDisk = arrayOf(OnDisk(high, 100_000), OnDisk(low, 200_000))).quality)
        // Entries without bytes do not count.
        assertEquals(QualityPlanner.Choice(HIGH, Reason.SETTING), choose(metered = false, onDisk = arrayOf(OnDisk(low, 0))))
    }

    @Test
    fun `moving between networks discards for quality at most once`() {
        // Simulate replaying a song that is never played to the end, alternating networks: the
        // cached file only changes when the planner asks for another quality than it holds.
        var cached: OnDisk? = OnDisk(high, 300_000)
        var switches = 0
        repeat(10) { round ->
            val metered = round % 2 == 0
            val quality = choose(metered = metered, onDisk = listOfNotNull(cached).toTypedArray()).quality
            val file = if (quality == HIGH) high else low
            if (cached?.file != file) {
                switches++
                cached = OnDisk(file, 0)
            }
            cached = cached!!.copy(cachedBytes = cached!!.cachedBytes + 100_000)
        }
        assertEquals(1, switches)
        assertEquals(low, cached!!.file)
    }
}
