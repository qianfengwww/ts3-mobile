package io.github.ts3mobile.audio.opus

/** In-memory capture controls; changing these never starts capture. */
data class MicrophoneSettings(
    val volumePercent: Int = 100,
    val noiseSuppression: Boolean = true,
    val echoCancellation: Boolean = true,
    val gateThresholdDb: Int = -40,
    val communicationMode: Boolean = false,
) {
    constructor(
        volumePercent: Int,
        noiseSuppression: Boolean,
        echoCancellation: Boolean,
        gateThresholdDb: Int,
    ) : this(
        volumePercent = volumePercent,
        noiseSuppression = noiseSuppression,
        echoCancellation = echoCancellation,
        gateThresholdDb = gateThresholdDb,
        communicationMode = false,
    )

    init {
        require(volumePercent in 0..MAX_VOLUME_PERCENT)
        require(gateThresholdDb in -60..-15)
    }

    companion object {
        const val MAX_VOLUME_PERCENT = 500
    }
}

enum class EchoCancellationState { PENDING, ENABLED, DISABLED, UNAVAILABLE, FAILED }

data class MicrophoneCaptureState(
    val capturing: Boolean = false,
    val transmitting: Boolean = false,
    val echoCancellation: EchoCancellationState = EchoCancellationState.PENDING,
    val recording: Boolean = capturing,
    val actualInputDevice: ActualAudioDevice? = null,
)

internal data class MicrophoneProcessingOptions(
    val settings: MicrophoneSettings = MicrophoneSettings(),
    val volumeGate: Boolean = false,
) {
    fun sameExceptVolume(other: MicrophoneProcessingOptions?): Boolean =
        other != null && volumeGate == other.volumeGate && settings.copy(volumePercent = other.settings.volumePercent) == other.settings
}
