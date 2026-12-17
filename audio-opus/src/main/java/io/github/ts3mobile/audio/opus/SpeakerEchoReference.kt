package io.github.ts3mobile.audio.opus

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe far-end playback reference shared between [OpusAudioPlayer] and [OpusMicrophoneCapture].
 *
 * Accepts post-mix, post-limiter 48 kHz mono PCM from [PlaybackTimeline] without heap allocation on
 * the real-time playback worker, mirrors any in-stream hardware silence padding via `firstFrame`
 * continuity, decimates to 16 kHz with a 13-tap anti-aliasing FIR, and synchronizes capture polling
 * to actual loudspeaker `presentationNanos` across both `USAGE_MEDIA` and `MODE_IN_COMMUNICATION`.
 */
class SpeakerEchoReference {
    internal class Sink(val owner: SpeakerEchoReference) : PlaybackReferenceSink {
        override fun start() = owner.start()

        override fun discard() = owner.discard()

        override fun accepted(
            samples: ShortArray,
            offset: Int,
            count: Int,
            firstFrame: Long,
            acceptedAt: Long,
            timing: RenderTiming,
        ) = owner.accepted(samples, offset, count, firstFrame, acceptedAt, timing)
    }

    internal val sink: PlaybackReferenceSink = Sink(this)

    internal class BlockSlot {
        val decimated16k = FloatArray(FRAME_SAMPLES_16K)
        var highBandPower = 0f
        var sequence = -1L
        var presentationNanos = 0L
        var acceptedAtNanos = 0L
    }

    private val lock = Any()
    private val slots = Array(CAPACITY_BLOCKS) { BlockSlot() }
    private var headIndex = 0
    private var validCount = 0
    private var nextSequence = 1L

    private val partial48k = FloatArray(FRAME_SAMPLES_48K)
    private val decimatorState12 = FloatArray(12)
    private val decimatorWork492 = FloatArray(FRAME_SAMPLES_48K + 12)
    private val interpState4 = FloatArray(4)
    private val interpWork164 = FloatArray(FRAME_SAMPLES_16K + 4)
    private val reconstructedLow48k = FloatArray(FRAME_SAMPLES_48K)
    private val delay12State = FloatArray(12)

    private var partialOffset = 0
    private var expectedFrame = -1L
    private var blockPresentationNanos = 0L
    private var blockAcceptedAtNanos = 0L

    private val captureSubscribed = AtomicBoolean(false)
    private val routeEpochCounter = AtomicLong(1L)

    @Volatile
    private var selectedOutputKind: AudioRouteKind = AudioRouteKind.SYSTEM

    @Volatile
    private var activeOutputKind: AudioRouteKind? = null

    @Volatile
    private var routeSwitching = false

    @Volatile
    private var systemCallActive = false

    internal val isSystemCallActive: Boolean
        get() = systemCallActive

    internal val routeEpoch: Long
        get() = routeEpochCounter.get()

    internal fun setCaptureSubscribed(subscribed: Boolean) {
        captureSubscribed.set(subscribed)
    }

    internal fun updateSelectedOutputRoute(
        kind: AudioRouteKind,
        switching: Boolean,
        systemCall: Boolean = false,
    ) {
        val previousKind = selectedOutputKind
        val previousSystemCall = systemCallActive
        selectedOutputKind = kind
        routeSwitching = switching
        systemCallActive = systemCall
        if (previousKind != kind || switching || previousSystemCall != systemCall) {
            activeOutputKind = if (kind == AudioRouteKind.SYSTEM) null else kind
            onOutputInterrupted()
            routeEpochCounter.incrementAndGet()
        }
    }

    internal fun updateActiveOutputRoute(kind: AudioRouteKind?) {
        if (kind == null) return
        val previous = activeOutputKind
        activeOutputKind = kind
        if (previous != null && previous != kind) {
            routeEpochCounter.incrementAndGet()
        }
    }

    internal fun onPlaybackMuted() {
        onOutputInterrupted()
    }

    internal fun onOutputInterrupted(nowNanos: Long = System.nanoTime()) {
        synchronized(lock) {
            resetStreamFilterStateLocked()
            var kept = 0
            val oldest = (headIndex - validCount + CAPACITY_BLOCKS) % CAPACITY_BLOCKS
            for (i in 0 until validCount) {
                val slot = slots[(oldest + i) % CAPACITY_BLOCKS]
                if (slot.presentationNanos <= nowNanos + FLUSH_PLAYED_SLACK_NANOS) {
                    if (kept != i) {
                        copySlot(slot, slots[(oldest + kept) % CAPACITY_BLOCKS])
                    }
                    kept++
                }
            }
            headIndex = (oldest + kept) % CAPACITY_BLOCKS
            validCount = kept
        }
    }

    internal fun isEchoCoupledRoute(inputDevice: ActualAudioDevice?): Boolean {
        if (routeSwitching) return false
        if (selectedOutputKind.isPersonalOutput()) return false
        if (activeOutputKind?.isPersonalOutput() == true) return false
        if (inputDevice != null && inputDevice.isExternalIsolatedMic() && selectedOutputKind != AudioRouteKind.SPEAKER) {
            return false
        }
        return true
    }

    internal fun start() {
        synchronized(lock) {
            resetStreamFilterStateLocked()
        }
    }

    internal fun discard() {
        synchronized(lock) {
            if (partialOffset > 0) {
                partial48k.fill(0f, partialOffset, FRAME_SAMPLES_48K)
                commitBlockLocked()
            }
            resetStreamFilterStateLocked()
        }
    }

    internal fun accepted(
        samples: ShortArray,
        offset: Int,
        count: Int,
        firstFrame: Long,
        acceptedAt: Long,
        timing: RenderTiming,
    ) {
        require(offset >= 0 && count >= 0 && offset + count <= samples.size)
        if (count == 0) return
        synchronized(lock) {
            if (expectedFrame != -1L && firstFrame != expectedFrame) {
                val gap = firstFrame - expectedFrame
                if (gap in 1..MAX_IN_STREAM_SILENCE_GAP_SAMPLES) {
                    val gapStartPresentation = timing.presentationNanos - gap * NANOS_PER_SECOND / SAMPLE_RATE_48K
                    appendZeroSamplesLocked(gap.toInt(), acceptedAt, gapStartPresentation)
                } else {
                    resetStreamFilterStateLocked()
                }
            }
            expectedFrame = firstFrame + count
            for (i in 0 until count) {
                if (partialOffset == 0) {
                    blockAcceptedAtNanos = acceptedAt
                    blockPresentationNanos = timing.presentationNanos + i * NANOS_PER_SECOND / SAMPLE_RATE_48K
                }
                partial48k[partialOffset++] = samples[offset + i] * PCM16_TO_FLOAT
                if (partialOffset == FRAME_SAMPLES_48K) {
                    commitBlockLocked()
                    partialOffset = 0
                }
            }
        }
    }

    internal fun pollForCapture(
        nowNanos: Long,
        lastConsumedSequence: Long,
        out16k: FloatArray,
        skipSink: ((FloatArray, Float) -> Unit)? = null,
    ): PollResult {
        synchronized(lock) {
            if (validCount == 0) return PollResult.Empty

            while (validCount > 0) {
                val idx = (headIndex - validCount + CAPACITY_BLOCKS) % CAPACITY_BLOCKS
                val slot = slots[idx]
                val ageFromPresentation = nowNanos - slot.presentationNanos
                val ageFromAccepted = nowNanos - slot.acceptedAtNanos
                if (ageFromPresentation > MAX_BLOCK_AGE_NANOS && ageFromAccepted > MAX_BLOCK_AGE_NANOS) {
                    validCount--
                } else {
                    break
                }
            }
            if (validCount == 0) return PollResult.Empty

            val base = (headIndex - validCount + CAPACITY_BLOCKS) % CAPACITY_BLOCKS
            var firstDueOffset = -1
            var dueCount = 0
            for (i in 0 until validCount) {
                val slot = slots[(base + i) % CAPACITY_BLOCKS]
                if (slot.sequence <= lastConsumedSequence) continue
                if (slot.presentationNanos <= nowNanos + FUTURE_PRESENTATION_SLACK_NANOS) {
                    if (firstDueOffset < 0) firstDueOffset = i
                    dueCount++
                }
            }
            if (dueCount == 0 || firstDueOffset < 0) {
                return PollResult.Empty
            }

            var cursor = firstDueOffset
            val needsImmediateAlignment = lastConsumedSequence <= 0L || dueCount > MAX_JITTER_CUSHION_BLOCKS
            if (needsImmediateAlignment) {
                while (dueCount > 1) {
                    val candidate = slots[(base + cursor) % CAPACITY_BLOCKS]
                    if (candidate.sequence > lastConsumedSequence &&
                        candidate.presentationNanos <= nowNanos + FUTURE_PRESENTATION_SLACK_NANOS
                    ) {
                        skipSink?.invoke(candidate.decimated16k, candidate.highBandPower)
                        dueCount--
                    }
                    cursor++
                }
                while (cursor < validCount) {
                    val candidate = slots[(base + cursor) % CAPACITY_BLOCKS]
                    if (candidate.sequence > lastConsumedSequence &&
                        candidate.presentationNanos <= nowNanos + FUTURE_PRESENTATION_SLACK_NANOS
                    ) {
                        break
                    }
                    cursor++
                }
            }

            val chosen = slots[(base + cursor) % CAPACITY_BLOCKS]
            chosen.decimated16k.copyInto(out16k)
            val elapsedSincePresentationMs = ((nowNanos - chosen.presentationNanos).coerceAtLeast(0L) / 1_000_000L).toInt()
            val delayHintMs = (elapsedSincePresentationMs + DEFAULT_AIR_AND_ADC_DELAY_MS).coerceIn(0, MAX_DELAY_HINT_MS)
            return PollResult.Available(
                highBandPower = chosen.highBandPower,
                sequence = chosen.sequence,
                delayHintMs = delayHintMs,
            )
        }
    }

    private fun appendZeroSamplesLocked(
        zeroCount: Int,
        acceptedAt: Long,
        startPresentationNanos: Long,
    ) {
        for (i in 0 until zeroCount) {
            if (partialOffset == 0) {
                blockAcceptedAtNanos = acceptedAt
                blockPresentationNanos = startPresentationNanos + i * NANOS_PER_SECOND / SAMPLE_RATE_48K
            }
            partial48k[partialOffset++] = 0f
            if (partialOffset == FRAME_SAMPLES_48K) {
                commitBlockLocked()
                partialOffset = 0
            }
        }
    }

    private fun commitBlockLocked() {
        val slot = slots[headIndex]
        headIndex = (headIndex + 1) % CAPACITY_BLOCKS
        if (validCount < CAPACITY_BLOCKS) validCount++

        EchoDspFft.decimate48kTo16k(partial48k, decimatorState12, decimatorWork492, slot.decimated16k)
        EchoDspFft.interpolate16kTo48k(slot.decimated16k, interpState4, interpWork164, reconstructedLow48k)
        var highSumSq = 0f
        for (i in 0 until 12) {
            val h = delay12State[i] - reconstructedLow48k[i]
            highSumSq += h * h
        }
        for (i in 12 until FRAME_SAMPLES_48K) {
            val h = partial48k[i - 12] - reconstructedLow48k[i]
            highSumSq += h * h
        }
        System.arraycopy(partial48k, FRAME_SAMPLES_48K - 12, delay12State, 0, 12)

        slot.highBandPower = highSumSq / FRAME_SAMPLES_48K
        slot.sequence = nextSequence++
        slot.presentationNanos = blockPresentationNanos
        slot.acceptedAtNanos = blockAcceptedAtNanos
    }

    private fun resetStreamFilterStateLocked() {
        partialOffset = 0
        expectedFrame = -1L
        decimatorState12.fill(0f)
        interpState4.fill(0f)
        delay12State.fill(0f)
    }

    private fun copySlot(
        src: BlockSlot,
        dst: BlockSlot,
    ) {
        src.decimated16k.copyInto(dst.decimated16k)
        dst.highBandPower = src.highBandPower
        dst.sequence = src.sequence
        dst.presentationNanos = src.presentationNanos
        dst.acceptedAtNanos = src.acceptedAtNanos
    }

    internal sealed interface PollResult {
        data object Empty : PollResult

        data class Available(
            val highBandPower: Float,
            val sequence: Long,
            val delayHintMs: Int?,
        ) : PollResult
    }

    private companion object {
        const val CAPACITY_BLOCKS = 64
        const val FRAME_SAMPLES_48K = 480
        const val FRAME_SAMPLES_16K = 160
        const val SAMPLE_RATE_48K = 48_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val PCM16_TO_FLOAT = 1f / 32768f
        const val MAX_BLOCK_AGE_NANOS = 750_000_000L
        const val FUTURE_PRESENTATION_SLACK_NANOS = 4_000_000L
        const val FLUSH_PLAYED_SLACK_NANOS = 15_000_000L
        const val MAX_IN_STREAM_SILENCE_GAP_SAMPLES = 16 * FRAME_SAMPLES_48K
        const val MAX_JITTER_CUSHION_BLOCKS = 5
        const val DEFAULT_AIR_AND_ADC_DELAY_MS = 20
        const val MAX_DELAY_HINT_MS = 400
    }
}

private fun AudioRouteKind.isPersonalOutput(): Boolean =
    when (this) {
        AudioRouteKind.EARPIECE,
        AudioRouteKind.WIRED,
        AudioRouteKind.BLUETOOTH,
        AudioRouteKind.USB,
        -> true
        AudioRouteKind.SYSTEM,
        AudioRouteKind.SPEAKER,
        AudioRouteKind.OTHER,
        -> false
    }

private fun ActualAudioDevice.isExternalIsolatedMic(): Boolean =
    when (this) {
        ActualAudioDevice.WIRED,
        ActualAudioDevice.USB,
        ActualAudioDevice.BLUETOOTH_SCO,
        ActualAudioDevice.BLUETOOTH_LE,
        ActualAudioDevice.BLUETOOTH_OTHER,
        ActualAudioDevice.BLUETOOTH_A2DP,
        -> true
        ActualAudioDevice.BUILTIN_MIC,
        ActualAudioDevice.EARPIECE,
        ActualAudioDevice.SPEAKER,
        ActualAudioDevice.OTHER,
        -> false
    }
