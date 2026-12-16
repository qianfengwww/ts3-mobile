package io.github.ts3mobile.app.ui

import io.github.ts3mobile.app.service.MAX_PARTICIPANT_VOLUME_PERCENT
import io.github.ts3mobile.audio.opus.MicrophoneSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeGainScaleTest {
    @Test
    fun keepsUnityVolumeCenteredOnBothParticipantAndMicrophoneTracks() {
        assertEquals(0f, volumePercentToTrackFraction(0, MAX_PARTICIPANT_VOLUME_PERCENT), 0.0001f)
        assertEquals(0.25f, volumePercentToTrackFraction(50, MAX_PARTICIPANT_VOLUME_PERCENT), 0.0001f)
        assertEquals(0.5f, volumePercentToTrackFraction(100, MAX_PARTICIPANT_VOLUME_PERCENT), 0.0001f)
        assertEquals(0.75f, volumePercentToTrackFraction(316, MAX_PARTICIPANT_VOLUME_PERCENT), 0.002f)
        assertEquals(1f, volumePercentToTrackFraction(1000, MAX_PARTICIPANT_VOLUME_PERCENT), 0.0001f)

        assertEquals(0.5f, volumePercentToTrackFraction(100, MicrophoneSettings.MAX_VOLUME_PERCENT), 0.0001f)
        assertEquals(1f, volumePercentToTrackFraction(500, MicrophoneSettings.MAX_VOLUME_PERCENT), 0.0001f)
    }

    @Test
    fun roundTripsTrackFractionsMonotonicallyAcrossFullBoostRange() {
        val checkpoints = listOf(0, 25, 50, 75, 100, 150, 200, 316, 500, 750, 1000)
        var previousFraction = -1f
        for (percent in checkpoints) {
            val fraction = volumePercentToTrackFraction(percent, MAX_PARTICIPANT_VOLUME_PERCENT)
            assertTrue("Expected monotonic fraction for $percent%", fraction > previousFraction)
            previousFraction = fraction
            val restored = trackFractionToVolumePercent(fraction, MAX_PARTICIPANT_VOLUME_PERCENT)
            assertEquals(percent.toDouble(), restored.toDouble(), 1.0)
        }
        assertEquals(0, trackFractionToVolumePercent(-0.5f))
        assertEquals(0, trackFractionToVolumePercent(Float.NaN))
        assertEquals(100, trackFractionToVolumePercent(0.5f))
        assertEquals(1000, trackFractionToVolumePercent(1.5f))
    }

    @Test
    fun formatsDesktopStyleDecibelReadoutsForParticipantAndMicrophoneGain() {
        assertEquals("-∞ dB", formatParticipantGainDb(100, muted = true))
        assertEquals("-∞ dB", formatParticipantGainDb(0))
        assertEquals("-10.0 dB", formatParticipantGainDb(50))
        assertEquals("0.0 dB", formatParticipantGainDb(100))
        assertEquals("+6.0 dB", formatParticipantGainDb(200))
        assertEquals("+10.0 dB", formatParticipantGainDb(316))
        assertEquals("+14.0 dB", formatParticipantGainDb(500))
        assertEquals("+20.0 dB", formatParticipantGainDb(1000))

        assertEquals("-∞ dB", formatLinearGainDb(0))
        assertEquals("-6.0 dB", formatLinearGainDb(50))
        assertEquals("0.0 dB", formatLinearGainDb(100))
        assertEquals("+6.0 dB", formatLinearGainDb(200))
        assertEquals("+14.0 dB", formatLinearGainDb(500))
    }
}
