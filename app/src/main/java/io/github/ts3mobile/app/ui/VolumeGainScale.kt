package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import io.github.ts3mobile.app.service.MAX_PARTICIPANT_VOLUME_PERCENT
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.audio.opus.MicrophoneSettings
import java.util.Locale
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

private const val UNITY_PERCENT = 100
private const val UNITY_FRACTION = 0.5f

/**
 * Maps a percentage volume (`0..maxPercent`) onto a `[0f, 1f]` slider track where
 * `100%` (`0.0 dB`) always sits at exact center (`0.5f`):
 * - Left half (`0f..0.5f`): linear `0%..100%` attenuation.
 * - Right half (`0.5f..1.0f`): logarithmic dB boost from `100%` (`0 dB`) up to `maxPercent`
 *   (`1000%` = `+20.0 dB` for participants, matching Desktop TeamSpeak 3).
 */
internal fun volumePercentToTrackFraction(
    volumePercent: Int,
    maxPercent: Int = MAX_PARTICIPANT_VOLUME_PERCENT,
): Float {
    require(maxPercent > UNITY_PERCENT) { "maxPercent must exceed $UNITY_PERCENT%" }
    val clamped = volumePercent.coerceIn(0, maxPercent)
    if (clamped <= 0) return 0f
    if (clamped <= UNITY_PERCENT) return (clamped / 200f).coerceIn(0f, UNITY_FRACTION)
    val boostRatio = ln(clamped / 100.0) / ln(maxPercent / 100.0)
    return (UNITY_FRACTION + UNITY_FRACTION * boostRatio).toFloat().coerceIn(UNITY_FRACTION, 1f)
}

/** Inverse of [volumePercentToTrackFraction], returning an integer percentage in `0..maxPercent`. */
internal fun trackFractionToVolumePercent(
    fraction: Float,
    maxPercent: Int = MAX_PARTICIPANT_VOLUME_PERCENT,
): Int {
    require(maxPercent > UNITY_PERCENT) { "maxPercent must exceed $UNITY_PERCENT%" }
    if (!fraction.isFinite() || fraction <= 0f) return 0
    val clamped = fraction.coerceIn(0f, 1f)
    if (clamped <= UNITY_FRACTION) return (clamped * 200f).roundToInt().coerceIn(0, UNITY_PERCENT)
    val exponent = ((clamped - UNITY_FRACTION) * 2f).toDouble()
    return (100.0 * (maxPercent / 100.0).pow(exponent)).roundToInt().coerceIn(UNITY_PERCENT, maxPercent)
}

/** Formats effective per-participant playback gain in dB (matching Desktop TeamSpeak 3's dB readout). */
internal fun formatParticipantGainDb(
    volumePercent: Int,
    muted: Boolean = false,
): String {
    if (muted || volumePercent <= 0) return "-∞ dB"
    val clamped = volumePercent.coerceIn(1, MAX_PARTICIPANT_VOLUME_PERCENT)
    if (clamped == UNITY_PERCENT) return "0.0 dB"
    val gain = ParticipantAudioSettings(volumePercent = clamped).gain.toDouble()
    if (gain <= 0.0) return "-∞ dB"
    return String.format(Locale.US, "%+.1f dB", 20.0 * log10(gain))
}

/** Formats linear microphone input gain in dB (`100%` = `0.0 dB`, `500%` = `+14.0 dB`). */
internal fun formatLinearGainDb(
    volumePercent: Int,
    maxPercent: Int = MicrophoneSettings.MAX_VOLUME_PERCENT,
): String {
    if (volumePercent <= 0) return "-∞ dB"
    val clamped = volumePercent.coerceIn(1, maxPercent)
    if (clamped == UNITY_PERCENT) return "0.0 dB"
    return String.format(Locale.US, "%+.1f dB", 20.0 * log10(clamped / 100.0))
}

/**
 * Capsule slider using the unity-centered dB-linear track curve while exposing direct
 * percentage progress semantics (`0f..maxPercent.toFloat()`) for accessibility and UI tests.
 */
@Composable
internal fun VolumeGainSlider(
    volumePercent: Int,
    maxPercent: Int,
    onVolumeChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
    stateKey: Any = Unit,
    contentDescriptionText: String? = null,
    onPreviewPercentChanged: ((Int?) -> Unit)? = null,
    onCommit: (() -> Unit)? = null,
) {
    val currentOnVolumeChanged by rememberUpdatedState(onVolumeChanged)
    val currentOnPreviewChanged by rememberUpdatedState(onPreviewPercentChanged)
    val currentOnCommit by rememberUpdatedState(onCommit)
    var dragFraction by remember(stateKey) { mutableStateOf<Float?>(null) }
    val clampedPercent = volumePercent.coerceIn(0, maxPercent)
    val activeFraction = dragFraction ?: volumePercentToTrackFraction(clampedPercent, maxPercent)
    val displayPercent = dragFraction?.let { trackFractionToVolumePercent(it, maxPercent) } ?: clampedPercent

    Box(
        modifier =
            modifier.clearAndSetSemantics {
                if (contentDescriptionText != null) {
                    contentDescription = contentDescriptionText
                }
                progressBarRangeInfo = ProgressBarRangeInfo(displayPercent.toFloat(), 0f..maxPercent.toFloat())
                setProgress { target ->
                    val next = target.roundToInt().coerceIn(0, maxPercent)
                    dragFraction = null
                    currentOnPreviewChanged?.invoke(null)
                    if (next != volumePercent) {
                        currentOnVolumeChanged(next)
                    }
                    currentOnCommit?.invoke()
                    true
                }
            },
    ) {
        CapsuleSlider(
            value = activeFraction,
            onValueChange = { rawFraction ->
                val clampedFraction = rawFraction.coerceIn(0f, 1f)
                dragFraction = clampedFraction
                val next = trackFractionToVolumePercent(clampedFraction, maxPercent)
                currentOnPreviewChanged?.invoke(next)
                if (next != volumePercent) {
                    currentOnVolumeChanged(next)
                }
            },
            onValueChangeFinished = {
                dragFraction = null
                currentOnPreviewChanged?.invoke(null)
                currentOnCommit?.invoke()
            },
            valueRange = 0f..1f,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
