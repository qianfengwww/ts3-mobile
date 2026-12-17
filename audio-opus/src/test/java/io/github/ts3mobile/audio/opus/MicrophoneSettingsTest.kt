package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MicrophoneSettingsTest {
    @Test fun defaultsPreserveExistingProcessingAndUnityGain() {
        assertEquals(MicrophoneSettings(100, true, true, -40), MicrophoneSettings())
    }

    @Test fun invalidGainAndThresholdFailAtBoundary() {
        for (volume in listOf(-1, MicrophoneSettings.MAX_VOLUME_PERCENT + 1)) {
            assertThrows(IllegalArgumentException::class.java) { MicrophoneSettings(volumePercent = volume) }
        }
        for (threshold in listOf(
            -61,
            -14,
        )) assertThrows(IllegalArgumentException::class.java) { MicrophoneSettings(gateThresholdDb = threshold) }
        MicrophoneSettings(0, gateThresholdDb = -60)
        MicrophoneSettings(200, gateThresholdDb = -15)
        MicrophoneSettings(MicrophoneSettings.MAX_VOLUME_PERCENT, gateThresholdDb = -15)
    }

    @Test fun fourParameterJavaConstructorRemainsAvailableForUpgradeReflection() {
        val constructor =
            MicrophoneSettings::class.java.getConstructor(
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        assertEquals(
            MicrophoneSettings(147, false, false, -28, communicationMode = false),
            constructor.newInstance(147, false, false, -28),
        )
    }
}
