package io.github.ts3mobile.audio.opus

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Frequency-domain acoustic echo canceller and per-bin nonlinear residual echo suppressor for
 * phone loudspeaker playback in both media (`USAGE_MEDIA`) and communication (`MODE_IN_COMMUNICATION`,
 * cascaded post-HAL residual suppression) modes.
 *
 * Architecture:
 * 1. Exact algebraic band split of 48 kHz capture into 16 kHz anti-aliased core (`0..7.5 kHz`) and
 *    complementary upper band (`7.5..24 kHz`), guaranteeing transparent full-band reconstruction.
 * 2. Dual-metric 0..400 ms coarse delay tracker combining 4 kHz pre-emphasized waveform correlation
 *    and 5 ms amplitude-envelope correlation so clipped SmartPA speaker output still locks reliably.
 * 3. Dual Foreground/Shadow 12-partition (1,920-tap = 120 ms @ 16 kHz) Partitioned Block Frequency-Domain
 *    Adaptive Filter (PBFDAF) with error-normalized per-bin step sizes, covering table-top room
 *    reflections while preventing double-talk filter divergence.
 * 4. 20 ms sqrt-Hann 50%-overlap STFT per-bin residual echo suppressor modeling linear ERLE, sidelobe-aware
 *    SmartPA harmonics (`2f..5f`) and dominant-peak intermodulation distortion (`|p1 ± p2|`), and per-bin
 *    room reverberation, paired with frequency-selective double-talk suppression so echo-dominated bins stay
 *    attenuated while the user's own voice formants pass cleanly.
 */
internal class SpeakerEchoCanceller(
    private val reference: SpeakerEchoReference,
) {
    private val farFrame16k = FloatArray(FRAME_16K)
    private val mic48k = FloatArray(FRAME_48K)
    private val mic16k = FloatArray(FRAME_16K)
    private val mic4k = FloatArray(FRAME_4K)

    private val micDecimState12 = FloatArray(12)
    private val micDecimWork492 = FloatArray(FRAME_48K + 12)
    private val micLowInterpState4 = FloatArray(4)
    private val micLowInterpWork164 = FloatArray(FRAME_16K + 4)
    private val outLowInterpState4 = FloatArray(4)
    private val outLowInterpWork164 = FloatArray(FRAME_16K + 4)
    private val micDelay12State = FloatArray(12)
    private val lowMic48k = FloatArray(FRAME_48K)
    private val currHighMic48k = FloatArray(FRAME_48K)
    private val prevHighMic48k = FloatArray(FRAME_48K)
    private val cleanLow48k = FloatArray(FRAME_48K)

    private val farHistory16k = FloatArray(HISTORY_16K_LEN)
    private val farHistory4k = FloatArray(HISTORY_4K_LEN)
    private val farEnvHistory = FloatArray(ENV_HISTORY_LEN)
    private val micEnvHistory = FloatArray(ENV_WINDOW_BINS)
    private val farHighBandHistory = FloatArray(NUM_LAG_BINS + 8)

    private val corrMicFar = FloatArray(NUM_LAG_BINS)
    private val corrFarEnergy = FloatArray(NUM_LAG_BINS)
    private var corrMicEnergy = 1e-6f

    private val xSpecRe = Array(NUM_PARTITIONS) { FloatArray(NUM_BINS) }
    private val xSpecIm = Array(NUM_PARTITIONS) { FloatArray(NUM_BINS) }
    private val fgWRe = Array(NUM_PARTITIONS) { FloatArray(NUM_BINS) }
    private val fgWIm = Array(NUM_PARTITIONS) { FloatArray(NUM_BINS) }
    private val shWRe = Array(NUM_PARTITIONS) { FloatArray(NUM_BINS) }
    private val shWIm = Array(NUM_PARTITIONS) { FloatArray(NUM_BINS) }
    private val smoothFarBinPower = FloatArray(NUM_BINS)
    private var partHead = 0
    private var constrainCursor = 1

    private val fftRe = FloatArray(FFT_SIZE)
    private val fftIm = FloatArray(FFT_SIZE)
    private val fgSumRe = FloatArray(FFT_SIZE)
    private val fgSumIm = FloatArray(FFT_SIZE)
    private val shSumRe = FloatArray(FFT_SIZE)
    private val shSumIm = FloatArray(FFT_SIZE)

    private val fgEcho16k = FloatArray(FRAME_16K)
    private val shEcho16k = FloatArray(FRAME_16K)
    private val linearEcho16k = FloatArray(FRAME_16K)
    private val err16k = FloatArray(FRAME_16K)
    private val shErr16k = FloatArray(FRAME_16K)

    private val stftErrBuf = FloatArray(STFT_WIN)
    private val stftFarBuf = FloatArray(STFT_WIN)
    private val stftEchoBuf = FloatArray(STFT_WIN)
    private val stftMicBuf = FloatArray(STFT_WIN)
    private val stftOlaBuf = FloatArray(FRAME_16K)
    private val clean16k = FloatArray(FRAME_16K)

    private val errSpecRe = FloatArray(NUM_BINS)
    private val errSpecIm = FloatArray(NUM_BINS)
    private val farSpecRe = FloatArray(NUM_BINS)
    private val farSpecIm = FloatArray(NUM_BINS)
    private val echoSpecRe = FloatArray(NUM_BINS)
    private val echoSpecIm = FloatArray(NUM_BINS)
    private val micSpecRe = FloatArray(NUM_BINS)
    private val micSpecIm = FloatArray(NUM_BINS)

    private val errBinPower = FloatArray(NUM_BINS)
    private val farBinPower = FloatArray(NUM_BINS)
    private val spreadFarBinPower = FloatArray(NUM_BINS)
    private val echoBinPower = FloatArray(NUM_BINS)
    private val micBinPower = FloatArray(NUM_BINS)
    private val reverbBinPower = FloatArray(NUM_BINS)
    private val rawFundamentalBin = FloatArray(NUM_BINS)
    private val rawEchoBin = FloatArray(NUM_BINS)
    private val imdBinEcho = FloatArray(NUM_BINS)
    private val expectedEchoBin = FloatArray(NUM_BINS)
    private val targetBinGain = FloatArray(NUM_BINS)
    private val freqSmoothedGain = FloatArray(NUM_BINS)
    private val smoothBinGain = FloatArray(NUM_BINS) { 1f }
    private val shiftTapsScratch = FloatArray(TOTAL_FILTER_TAPS_16K)
    private val shiftedTapsScratch = FloatArray(TOTAL_FILTER_TAPS_16K)

    private var lockedLagBin = DEFAULT_LAG_BIN
    private var delayLocked = false
    private var framesSinceLagLock = 0
    private var farPreEmphPrev = 0f
    private var micPreEmphPrev = 0f

    private var couplingRatio = initialCouplingForMode()
    private var initialLockSettledFrames = 0
    private var consecutiveAlignedFarFrames = 0
    private var reverbHighPower = 0f
    private var recentFarPeakPower = 0f
    private var activeHangoverFrames = 0
    private var nearSpeechHold = 0f
    private var currentGainHigh = 1f
    private var lastRouteEpoch = -1L
    private var lastReferenceSequence = 0L
    private var wasActive = false

    fun isActiveForRoute(
        echoCancellationEnabled: Boolean,
        inputDevice: ActualAudioDevice?,
    ): Boolean = echoCancellationEnabled && reference.isEchoCoupledRoute(inputDevice)

    fun processInPlace(
        pcm: ShortArray,
        echoCancellationEnabled: Boolean,
        inputDevice: ActualAudioDevice?,
        nowNanos: Long = System.nanoTime(),
    ) {
        require(pcm.size == FRAME_48K)
        val active = isActiveForRoute(echoCancellationEnabled, inputDevice)
        reference.setCaptureSubscribed(active)
        if (!active) {
            if (wasActive) reset()
            wasActive = false
            return
        }
        wasActive = true
        val epoch = reference.routeEpoch
        if (epoch != lastRouteEpoch) {
            reset()
            lastRouteEpoch = epoch
        }

        val poll =
            reference.pollForCapture(nowNanos, lastReferenceSequence, farFrame16k) { skipped16k, skippedHigh ->
                pushFarFrame(skipped16k, skippedHigh)
            }
        when (poll) {
            is SpeakerEchoReference.PollResult.Available -> {
                lastReferenceSequence = poll.sequence
                pushFarFrame(farFrame16k, poll.highBandPower)
                if (!delayLocked && poll.delayHintMs != null) {
                    val hintedBin = (poll.delayHintMs / LAG_STEP_MS).coerceIn(0, MAX_LAG_BINS)
                    if (hintedBin != lockedLagBin) {
                        lockedLagBin = hintedBin
                        rebuildFarPartitionSpectra()
                    }
                }
            }
            SpeakerEchoReference.PollResult.Empty -> {
                farFrame16k.fill(0f)
                pushFarFrame(farFrame16k, 0f)
            }
        }

        for (i in 0 until FRAME_48K) {
            mic48k[i] = pcm[i] * PCM16_TO_FLOAT
        }

        EchoDspFft.decimate48kTo16k(mic48k, micDecimState12, micDecimWork492, mic16k)
        EchoDspFft.interpolate16kTo48k(mic16k, micLowInterpState4, micLowInterpWork164, lowMic48k)
        var highMicPower = 0f
        for (i in 0 until 12) {
            val h = micDelay12State[i] - lowMic48k[i]
            currHighMic48k[i] = h
            highMicPower += h * h
        }
        for (i in 12 until FRAME_48K) {
            val h = mic48k[i - 12] - lowMic48k[i]
            currHighMic48k[i] = h
            highMicPower += h * h
        }
        highMicPower /= FRAME_48K
        System.arraycopy(mic48k, FRAME_48K - 12, micDelay12State, 0, 12)

        var micPower16k = 0f
        for (m in 0 until FRAME_16K) {
            val s = mic16k[m]
            micPower16k += s * s
        }
        micPower16k /= FRAME_16K

        var mic4kEnergy = 0f
        var env0 = 0f
        var env1 = 0f
        for (k in 0 until FRAME_4K) {
            val b = k * 4
            val avg = 0.25f * (mic16k[b] + mic16k[b + 1] + mic16k[b + 2] + mic16k[b + 3])
            val sq = avg * avg
            if (k < HALF_FRAME_4K) env0 += sq else env1 += sq
            val pre = avg - PRE_EMPHASIS * micPreEmphPrev
            micPreEmphPrev = avg
            mic4k[k] = pre
            mic4kEnergy += pre * pre
        }
        System.arraycopy(micEnvHistory, 2, micEnvHistory, 0, ENV_WINDOW_BINS - 2)
        micEnvHistory[ENV_WINDOW_BINS - 2] = sqrt(env0 / HALF_FRAME_4K)
        micEnvHistory[ENV_WINDOW_BINS - 1] = sqrt(env1 / HALF_FRAME_4K)

        val previousLagBin = lockedLagBin
        if (nearSpeechHold < 0.25f) {
            updateDelayEstimate(mic4kEnergy)
        }
        if (lockedLagBin != previousLagBin) {
            rebuildFarPartitionSpectra()
        } else {
            pushAlignedFarPartitionSpectrum()
        }
        if (delayLocked) {
            framesSinceLagLock++
            if (initialLockSettledFrames < INITIAL_LOCK_SETTLE_FRAMES) {
                initialLockSettledFrames++
            }
        }

        val alignedEnd16k = alignedHistoryEnd16k()
        var alignedFarPower = 0f
        val activeWindowStart = alignedEnd16k - ACTIVE_WINDOW_16K
        for (i in activeWindowStart until alignedEnd16k) {
            val x = farHistory16k[i]
            alignedFarPower += x * x
        }
        alignedFarPower /= ACTIVE_WINDOW_16K

        var maxPlausibleFarPower = alignedFarPower
        for (bin in 2..64 step 2) {
            val envIdx = ENV_HISTORY_LEN - ENV_WINDOW_BINS - bin
            if (envIdx >= 0) {
                val eA = farEnvHistory[envIdx + ENV_WINDOW_BINS - 1]
                val eB = farEnvHistory[envIdx + ENV_WINDOW_BINS - 2]
                val p = 0.5f * (eA * eA + eB * eB)
                if (p > maxPlausibleFarPower) maxPlausibleFarPower = p
            }
        }
        val incomingPower = framePower(farHistory16k, HISTORY_16K_LEN - FRAME_16K, FRAME_16K)
        recentFarPeakPower = max(incomingPower, recentFarPeakPower * 0.88f)
        val farSignalPresent =
            if (delayLocked) {
                incomingPower > ACTIVE_FAR_THRESHOLD || alignedFarPower > ACTIVE_FAR_THRESHOLD
            } else {
                incomingPower > ACTIVE_FAR_THRESHOLD ||
                    alignedFarPower > ACTIVE_FAR_THRESHOLD ||
                    maxPlausibleFarPower > ACTIVE_FAR_THRESHOLD
            }
        if (farSignalPresent) {
            activeHangoverFrames = HANGOVER_FRAMES
        } else if (activeHangoverFrames > 0) {
            activeHangoverFrames--
        }

        val farActive =
            activeHangoverFrames > 0 ||
                alignedFarPower > 1e-9f ||
                (!delayLocked && maxPlausibleFarPower > 1e-9f)
        var linearImproved = false
        var errPower16k = micPower16k
        var estEchoPower16k = 0f
        var linearCoherence = 0f

        if (farActive) {
            val result = runDualPbfdaf(micPower16k)
            linearImproved = result.improved
            errPower16k = result.errPower
            estEchoPower16k = result.echoPower
            linearCoherence = result.coherence
        } else {
            linearEcho16k.fill(0f)
            mic16k.copyInto(err16k)
        }

        val trueLagSamples16k = (lockedLagBin * LAG_STEP_SAMPLES_16K).coerceIn(0, MAX_OFFSET_16K)
        val stftAlignedFarStart = HISTORY_16K_LEN - trueLagSamples16k - FRAME_16K
        val targetGainHigh =
            runSpectralSuppressor(
                alignedFarStart = stftAlignedFarStart,
                farActive = farActive,
                linearImproved = linearImproved,
                micPower16k = micPower16k,
                errPower16k = errPower16k,
                estEchoPower16k = estEchoPower16k,
                linearCoherence = linearCoherence,
                alignedFarPower = alignedFarPower,
                maxPlausibleFarPower = maxPlausibleFarPower,
                highMicPower = highMicPower,
            )

        EchoDspFft.interpolate16kTo48k(clean16k, outLowInterpState4, outLowInterpWork164, cleanLow48k)
        val startGainHigh = currentGainHigh
        val deltaGainHigh = (targetGainHigh - startGainHigh) / FRAME_48K
        var gHigh = startGainHigh
        for (i in 0 until FRAME_48K) {
            gHigh += deltaGainHigh
            val outSample = cleanLow48k[i] + gHigh * prevHighMic48k[i]
            val pcmVal = (outSample * FLOAT_TO_PCM16).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            pcm[i] = pcmVal.toShort()
        }
        currHighMic48k.copyInto(prevHighMic48k)
        currentGainHigh = targetGainHigh
    }

    fun reset() {
        micDecimState12.fill(0f)
        micLowInterpState4.fill(0f)
        outLowInterpState4.fill(0f)
        micDelay12State.fill(0f)
        prevHighMic48k.fill(0f)
        farHistory16k.fill(0f)
        farHistory4k.fill(0f)
        farEnvHistory.fill(0f)
        micEnvHistory.fill(0f)
        farHighBandHistory.fill(0f)
        corrMicFar.fill(0f)
        corrFarEnergy.fill(0f)
        corrMicEnergy = 1e-6f
        for (p in 0 until NUM_PARTITIONS) {
            xSpecRe[p].fill(0f)
            xSpecIm[p].fill(0f)
            fgWRe[p].fill(0f)
            fgWIm[p].fill(0f)
            shWRe[p].fill(0f)
            shWIm[p].fill(0f)
        }
        smoothFarBinPower.fill(0f)
        partHead = 0
        constrainCursor = 1
        stftErrBuf.fill(0f)
        stftFarBuf.fill(0f)
        stftEchoBuf.fill(0f)
        stftMicBuf.fill(0f)
        stftOlaBuf.fill(0f)
        reverbBinPower.fill(0f)
        smoothBinGain.fill(1f)
        lockedLagBin = DEFAULT_LAG_BIN
        delayLocked = false
        framesSinceLagLock = 0
        farPreEmphPrev = 0f
        micPreEmphPrev = 0f
        couplingRatio = initialCouplingForMode()
        initialLockSettledFrames = 0
        consecutiveAlignedFarFrames = 0
        reverbHighPower = 0f
        recentFarPeakPower = 0f
        activeHangoverFrames = 0
        nearSpeechHold = 0f
        currentGainHigh = 1f
        lastReferenceSequence = 0L
    }

    private fun initialCouplingForMode(): Float =
        if (reference.isSystemCallActive) INITIAL_SYSTEM_CALL_COUPLING_RATIO else INITIAL_COUPLING_RATIO

    private data class LinearResult(
        val improved: Boolean,
        val errPower: Float,
        val echoPower: Float,
        val coherence: Float,
    )

    private fun runDualPbfdaf(micPower16k: Float): LinearResult {
        fgSumRe.fill(0f)
        fgSumIm.fill(0f)
        shSumRe.fill(0f)
        shSumIm.fill(0f)

        for (p in 0 until NUM_PARTITIONS) {
            val slot = (partHead + p) % NUM_PARTITIONS
            val xr = xSpecRe[slot]
            val xi = xSpecIm[slot]
            val fwr = fgWRe[p]
            val fwi = fgWIm[p]
            val swr = shWRe[p]
            val swi = shWIm[p]
            for (k in 0 until NUM_BINS) {
                val xrk = xr[k]
                val xik = xi[k]
                fgSumRe[k] += xrk * fwr[k] - xik * fwi[k]
                fgSumIm[k] += xrk * fwi[k] + xik * fwr[k]
                shSumRe[k] += xrk * swr[k] - xik * swi[k]
                shSumIm[k] += xrk * swi[k] + xik * swr[k]
            }
        }
        mirrorConjugateSymmetric(fgSumRe, fgSumIm)
        mirrorConjugateSymmetric(shSumRe, shSumIm)
        EchoDspFft.ifft(fgSumRe, fgSumIm)
        EchoDspFft.ifft(shSumRe, shSumIm)

        var fgErrPower = 0f
        var shErrPower = 0f
        var fgEchoPower = 0f
        var shEchoPower = 0f
        var fgCross = 0f
        var shCross = 0f
        val tailOffset = FFT_SIZE - FRAME_16K

        for (m in 0 until FRAME_16K) {
            val mic = mic16k[m]
            val fHat = fgSumRe[tailOffset + m]
            val sHat = shSumRe[tailOffset + m]
            fgEcho16k[m] = fHat
            shEcho16k[m] = sHat
            val fErr = mic - fHat
            val sErr = mic - sHat
            shErr16k[m] = sErr
            fgErrPower += fErr * fErr
            shErrPower += sErr * sErr
            fgEchoPower += fHat * fHat
            shEchoPower += sHat * sHat
            fgCross += mic * fHat
            shCross += mic * sHat
        }
        fgErrPower /= FRAME_16K
        shErrPower /= FRAME_16K
        fgEchoPower /= FRAME_16K
        shEchoPower /= FRAME_16K

        if (shErrPower < fgErrPower * 0.92f && shErrPower < micPower16k * 0.94f && shCross > 0f) {
            copyWeights(shWRe, shWIm, fgWRe, fgWIm)
            shEcho16k.copyInto(fgEcho16k)
            fgErrPower = shErrPower
            fgEchoPower = shEchoPower
            fgCross = shCross
        } else if (shErrPower > max(micPower16k, fgErrPower) * 1.75f && micPower16k > 1e-6f) {
            copyWeights(fgWRe, fgWIm, shWRe, shWIm)
            for (m in 0 until FRAME_16K) {
                shErr16k[m] = mic16k[m] - fgEcho16k[m]
            }
            shErrPower = fgErrPower
        }

        val useForeground = fgErrPower <= shErrPower && fgErrPower < micPower16k * 0.985f && fgCross > 0f
        val useShadow = !useForeground && shErrPower < micPower16k * 0.985f && shCross > 0f
        val chosenEchoPower: Float
        val chosenErrPower: Float
        val chosenCross: Float
        val improved: Boolean

        if (useForeground) {
            fgEcho16k.copyInto(linearEcho16k)
            for (m in 0 until FRAME_16K) err16k[m] = mic16k[m] - fgEcho16k[m]
            chosenEchoPower = fgEchoPower
            chosenErrPower = fgErrPower
            chosenCross = fgCross
            improved = true
        } else if (useShadow) {
            shEcho16k.copyInto(linearEcho16k)
            shErr16k.copyInto(err16k)
            chosenEchoPower = shEchoPower
            chosenErrPower = shErrPower
            chosenCross = shCross
            improved = true
        } else {
            linearEcho16k.fill(0f)
            mic16k.copyInto(err16k)
            chosenEchoPower = 0f
            chosenErrPower = micPower16k
            chosenCross = 0f
            improved = false
        }

        fftRe.fill(0f, 0, tailOffset)
        System.arraycopy(shErr16k, 0, fftRe, tailOffset, FRAME_16K)
        fftIm.fill(0f)
        EchoDspFft.fft(fftRe, fftIm)

        for (k in 0 until NUM_BINS) {
            var totalXPower = 0f
            for (p in 0 until NUM_PARTITIONS) {
                val xr = xSpecRe[p][k]
                val xi = xSpecIm[p][k]
                totalXPower += xr * xr + xi * xi
            }
            val smoothed = 0.82f * smoothFarBinPower[k] + 0.18f * totalXPower
            smoothFarBinPower[k] = smoothed
            val er = fftRe[k]
            val ei = fftIm[k]
            val errSpecPow = er * er + ei * ei
            val normX = max(smoothed, totalXPower) * HOP_TO_FFT_RATIO
            if (normX > MIN_ADAPT_BIN_POWER) {
                val baseStep = SH_NLMS_MU / (normX + 1.5f * errSpecPow + NLMS_BIN_REG)
                for (p in 0 until NUM_PARTITIONS) {
                    val slot = (partHead + p) % NUM_PARTITIONS
                    val xrk = xSpecRe[slot][k]
                    val xik = xSpecIm[slot][k]
                    val step = baseStep * PARTITION_MU_SCALE[p]
                    shWRe[p][k] = shWRe[p][k] * WEIGHT_LEAKAGE + step * (xrk * er + xik * ei)
                    shWIm[p][k] = shWIm[p][k] * WEIGHT_LEAKAGE + step * (xrk * ei - xik * er)
                }
            }
        }

        constrainPartition(0)
        constrainPartition(constrainCursor)
        constrainCursor = if (constrainCursor + 1 >= NUM_PARTITIONS) 1 else constrainCursor + 1

        val coherence =
            if (improved && micPower16k > 1e-9f && chosenEchoPower > 1e-9f) {
                val c = chosenCross / (FRAME_16K * sqrt(micPower16k * chosenEchoPower) + 1e-9f)
                (c * c).coerceIn(0f, 1f)
            } else {
                0f
            }
        return LinearResult(improved, chosenErrPower, chosenEchoPower, coherence)
    }

    private fun constrainPartition(partition: Int) {
        val wr = shWRe[partition]
        val wi = shWIm[partition]
        System.arraycopy(wr, 0, fftRe, 0, NUM_BINS)
        System.arraycopy(wi, 0, fftIm, 0, NUM_BINS)
        fftIm[0] = 0f
        fftIm[HALF_FFT] = 0f
        mirrorConjugateSymmetric(fftRe, fftIm)
        EchoDspFft.ifft(fftRe, fftIm)
        fftRe.fill(0f, FRAME_16K, FFT_SIZE)
        fftIm.fill(0f)
        EchoDspFft.fft(fftRe, fftIm)
        System.arraycopy(fftRe, 0, wr, 0, NUM_BINS)
        System.arraycopy(fftIm, 0, wi, 0, NUM_BINS)
        wi[0] = 0f
        wi[HALF_FFT] = 0f
    }

    private fun runSpectralSuppressor(
        alignedFarStart: Int,
        farActive: Boolean,
        linearImproved: Boolean,
        micPower16k: Float,
        errPower16k: Float,
        estEchoPower16k: Float,
        linearCoherence: Float,
        alignedFarPower: Float,
        maxPlausibleFarPower: Float,
        highMicPower: Float,
    ): Float {
        shiftAndAppendStft(stftErrBuf, err16k, 0)
        shiftAndAppendStft(stftFarBuf, farHistory16k, alignedFarStart)
        shiftAndAppendStft(stftEchoBuf, linearEcho16k, 0)
        shiftAndAppendStft(stftMicBuf, mic16k, 0)

        var totalReverbBin = 0f
        for (k in 0 until NUM_BINS) totalReverbBin += reverbBinPower[k]
        val tailInaudible = totalReverbBin < 1e-7f && reverbHighPower < 1e-9f
        val postHangoverSpeech = nearSpeechHold > 0.5f && totalReverbBin < 5e-4f
        if (!farActive && (tailInaudible || postHangoverSpeech)) {
            if (!tailInaudible) {
                for (k in 0 until NUM_BINS) reverbBinPower[k] *= REVERB_DECAY
                reverbHighPower *= REVERB_DECAY
            }
            if (micPower16k > NEAR_SPEECH_TOTAL_FLOOR) {
                nearSpeechHold = 1f
            } else {
                nearSpeechHold = max(0f, nearSpeechHold - NEAR_SPEECH_HOLD_DECAY)
            }
            smoothBinGain.fill(1f)
            val win = EchoDspFft.sqrtHann320
            for (m in 0 until FRAME_16K) {
                val w0 = win[m]
                val w1 = win[m + FRAME_16K]
                clean16k[m] = stftOlaBuf[m] + stftErrBuf[m] * (w0 * w0)
                stftOlaBuf[m] = stftErrBuf[m + FRAME_16K] * (w1 * w1)
            }
            return 1f
        }

        val win = EchoDspFft.sqrtHann320
        for (n in 0 until STFT_WIN) {
            val w = win[n]
            fftRe[n] = stftErrBuf[n] * w
            fftIm[n] = stftFarBuf[n] * w
        }
        fftRe.fill(0f, STFT_WIN, FFT_SIZE)
        fftIm.fill(0f, STFT_WIN, FFT_SIZE)
        EchoDspFft.fft(fftRe, fftIm)
        EchoDspFft.unpackPairedRealSpectra(fftRe, fftIm, errSpecRe, errSpecIm, farSpecRe, farSpecIm)

        for (n in 0 until STFT_WIN) {
            val w = win[n]
            fftRe[n] = stftEchoBuf[n] * w
            fftIm[n] = stftMicBuf[n] * w
        }
        fftRe.fill(0f, STFT_WIN, FFT_SIZE)
        fftIm.fill(0f, STFT_WIN, FFT_SIZE)
        EchoDspFft.fft(fftRe, fftIm)
        EchoDspFft.unpackPairedRealSpectra(fftRe, fftIm, echoSpecRe, echoSpecIm, micSpecRe, micSpecIm)

        for (k in 0 until NUM_BINS) {
            errBinPower[k] = (errSpecRe[k] * errSpecRe[k] + errSpecIm[k] * errSpecIm[k]) * INV_STFT_NORM
            farBinPower[k] = (farSpecRe[k] * farSpecRe[k] + farSpecIm[k] * farSpecIm[k]) * INV_STFT_NORM
            echoBinPower[k] = (echoSpecRe[k] * echoSpecRe[k] + echoSpecIm[k] * echoSpecIm[k]) * INV_STFT_NORM
            micBinPower[k] = (micSpecRe[k] * micSpecRe[k] + micSpecIm[k] * micSpecIm[k]) * INV_STFT_NORM
        }

        // 3-bin mainlobe spread envelope accounts for STFT window sidelobes and subtle hand/phone motion.
        spreadFarBinPower[0] = max(farBinPower[0], 0.62f * farBinPower[1])
        for (k in 1 until NUM_BINS - 1) {
            spreadFarBinPower[k] = max(farBinPower[k], 0.62f * max(farBinPower[k - 1], farBinPower[k + 1]))
        }
        spreadFarBinPower[NUM_BINS - 1] = max(farBinPower[NUM_BINS - 1], 0.62f * farBinPower[NUM_BINS - 2])

        val refFarPower =
            if (delayLocked && framesSinceLagLock >= 4) {
                max(alignedFarPower, 0.25f * recentFarPeakPower)
            } else {
                max(alignedFarPower, maxPlausibleFarPower)
            }

        if (alignedFarPower > 2e-5f) {
            consecutiveAlignedFarFrames++
        } else if (alignedFarPower <= ACTIVE_FAR_THRESHOLD) {
            consecutiveAlignedFarFrames = 0
        }

        // Physical energy conservation upper bound during steady-state echo (after propagation delay has elapsed):
        // total mic power >= echo power even during double-talk, adapting couplingRatio downward when HAL AEC attenuates echo.
        if (delayLocked && consecutiveAlignedFarFrames >= 18 && alignedFarPower > 5e-5f && micPower16k > ACTIVE_FAR_THRESHOLD) {
            val totalUpperBound = (micPower16k / (alignedFarPower + 1e-8f)).coerceIn(MIN_COUPLING_RATIO, MAX_COUPLING_RATIO)
            if (totalUpperBound < couplingRatio * 0.78f) {
                couplingRatio = 0.82f * couplingRatio + 0.18f * totalUpperBound
            }
        }

        val inInitialEchoOnset = (!delayLocked || initialLockSettledFrames < INITIAL_LOCK_SETTLE_FRAMES) && nearSpeechHold < 0.20f
        if (inInitialEchoOnset && refFarPower > 2e-5f && micPower16k > couplingRatio * refFarPower) {
            val onsetObserved = (micPower16k / (refFarPower + 1e-8f)).coerceIn(MIN_COUPLING_RATIO, MAX_COUPLING_RATIO)
            couplingRatio = max(couplingRatio, 0.92f * onsetObserved)
        }

        val erleRatio =
            if (linearImproved) {
                (errPower16k / (micPower16k + 1e-9f)).coerceIn(0.02f, 1f)
            } else {
                1f
            }
        val preLockBroadbandFar =
            if (!delayLocked || initialLockSettledFrames < INITIAL_LOCK_SETTLE_FRAMES) {
                couplingRatio * max(maxPlausibleFarPower, 0.82f * recentFarPeakPower) * INV_SPEECH_BINS
            } else {
                0f
            }

        var totalRawEchoBin = 0f
        var peak1Bin = -1
        var peak1Pow = 0f
        var peak2Bin = -1
        var peak2Pow = 0f
        for (k in 0 until NUM_BINS) {
            val unspread = couplingRatio * farBinPower[k]
            rawFundamentalBin[k] = unspread
            val raw = couplingRatio * spreadFarBinPower[k] + preLockBroadbandFar
            rawEchoBin[k] = raw
            totalRawEchoBin += unspread
            if (k in 4..120 && unspread > peak2Pow) {
                if (unspread > peak1Pow) {
                    if (peak1Bin >= 0 && abs(k - peak1Bin) > 3) {
                        peak2Pow = peak1Pow
                        peak2Bin = peak1Bin
                    }
                    peak1Pow = unspread
                    peak1Bin = k
                } else if (abs(k - peak1Bin) > 3) {
                    peak2Pow = unspread
                    peak2Bin = k
                }
            }
        }

        val smartPaImdPerBin = NONLINEAR_IMD_RATIO * totalRawEchoBin / NUM_BINS
        imdBinEcho.fill(smartPaImdPerBin)
        if (peak1Bin > 0 && peak2Bin > 0 && peak2Pow > 0.05f * peak1Pow) {
            val imdQuad = 0.20f * sqrt(peak1Pow * peak2Pow)
            val imdCubic = 0.08f * sqrt(peak1Pow * peak2Pow)
            depositImdPeak(abs(peak1Bin - peak2Bin), imdQuad)
            depositImdPeak(peak1Bin + peak2Bin, imdQuad)
            depositImdPeak(abs(2 * peak1Bin - peak2Bin), imdCubic)
            depositImdPeak(2 * peak1Bin + peak2Bin, imdCubic)
            depositImdPeak(abs(2 * peak2Bin - peak1Bin), imdCubic)
            depositImdPeak(2 * peak2Bin + peak1Bin, imdCubic)
        }

        var totalErrBinPower = 0f
        var totalExpectedEcho = 0f
        var unexplainedSpeechPower = 0f
        var unexplainedSpeechBins = 0
        var distinctSpeechClusters = 0
        var lastTriggeredBin = -10

        for (k in 0 until NUM_BINS) {
            val resP = errBinPower[k]
            totalErrBinPower += resP
            val drive = max(echoBinPower[k], rawEchoBin[k])
            val rev = REVERB_DECAY * reverbBinPower[k] + (1f - REVERB_DECAY) * drive
            reverbBinPower[k] = rev

            var harmonicEcho = imdBinEcho[k]
            if (k >= 6) {
                harmonicEcho += HARMONIC_2F_RATIO * fractionalSourcePower(k * 0.5f)
                harmonicEcho += HARMONIC_3F_RATIO * fractionalSourcePower(k / 3f)
                harmonicEcho += HARMONIC_4F_RATIO * fractionalSourcePower(k * 0.25f)
                harmonicEcho += HARMONIC_5F_RATIO * fractionalSourcePower(k * 0.20f)
            }

            val linearRes = max(erleRatio * max(echoBinPower[k], 0.72f * rawEchoBin[k]), NONLINEAR_BASE_THD * rawEchoBin[k])
            val expected = linearRes + harmonicEcho + REVERB_TAIL_WEIGHT * rev
            expectedEchoBin[k] = expected
            totalExpectedEcho += expected

            if (k in SPEECH_BIN_MIN..SPEECH_BIN_MAX) {
                if (resP > NEAR_BIN_RATIO * (expected + NEAR_BIN_ABS_FLOOR) && resP > DIRECT_RESONANCE_GUARD * rawEchoBin[k]) {
                    unexplainedSpeechBins++
                    unexplainedSpeechPower += (resP - expected)
                    if (k - lastTriggeredBin >= 3) {
                        distinctSpeechClusters++
                    }
                    lastTriggeredBin = k
                }
            }
        }

        val envelopeCorrAtLock = computeEnvelopeCorrelation(lockedLagBin)
        val pureEchoLikely =
            inInitialEchoOnset ||
                (linearImproved && erleRatio < 0.28f && linearCoherence > 0.74f && unexplainedSpeechBins <= 1) ||
                (envelopeCorrAtLock > 0.80f && unexplainedSpeechBins <= 1)

        val nearSpeechTriggered =
            !pureEchoLikely &&
                (
                    (
                        unexplainedSpeechBins >= 2 &&
                            distinctSpeechClusters >= 2 &&
                            unexplainedSpeechPower > max(0.20f * totalExpectedEcho, NEAR_SPEECH_TOTAL_FLOOR)
                    ) ||
                        (
                            totalErrBinPower > DOUBLE_TALK_BROADBAND_RATIO * (totalExpectedEcho + NEAR_SPEECH_TOTAL_FLOOR) &&
                                distinctSpeechClusters >= 1 &&
                                linearCoherence < 0.70f &&
                                envelopeCorrAtLock < 0.72f
                        )
                )

        nearSpeechHold =
            if (nearSpeechTriggered) {
                1f
            } else {
                max(0f, nearSpeechHold - NEAR_SPEECH_HOLD_DECAY)
            }

        if (refFarPower > 2e-5f && !nearSpeechTriggered && nearSpeechHold < 0.20f) {
            val echoRefPower =
                if (linearImproved && estEchoPower16k > 1e-7f && !pureEchoLikely) {
                    estEchoPower16k
                } else {
                    micPower16k
                }
            val observed = (echoRefPower / (refFarPower + 1e-8f)).coerceIn(MIN_COUPLING_RATIO, MAX_COUPLING_RATIO)
            val rate =
                if (observed > couplingRatio && (inInitialEchoOnset || envelopeCorrAtLock > 0.45f || pureEchoLikely)) {
                    0.32f
                } else if (pureEchoLikely || linearCoherence > 0.45f) {
                    0.09f
                } else {
                    0f
                }
            if (rate > 0f) {
                couplingRatio = (1f - rate) * couplingRatio + rate * observed
            }
        }

        val speechHoldEnvelope = (nearSpeechHold / DOUBLE_TALK_SYLLABLE_PLATEAU).coerceIn(0f, 1f)
        val overSub = OVER_SUB_SINGLE_TALK - speechHoldEnvelope * (OVER_SUB_SINGLE_TALK - OVER_SUB_DOUBLE_TALK)
        val speechBinFloor =
            if (speechHoldEnvelope > 0.05f) {
                MIN_GAIN_SINGLE_TALK + speechHoldEnvelope * (MIN_SPEECH_BIN_GAIN_DOUBLE_TALK - MIN_GAIN_SINGLE_TALK)
            } else {
                MIN_GAIN_SINGLE_TALK
            }
        val echoBinFloor =
            if (speechHoldEnvelope > 0.05f) {
                MIN_GAIN_SINGLE_TALK + speechHoldEnvelope * (MIN_ECHO_BIN_GAIN_DOUBLE_TALK - MIN_GAIN_SINGLE_TALK)
            } else {
                MIN_GAIN_SINGLE_TALK
            }
        val dominantEchoThreshold = max(0.08f * peak1Pow, 6.0f * (totalExpectedEcho / NUM_BINS))

        for (k in 0 until NUM_BINS) {
            val expected = expectedEchoBin[k]
            val resP = errBinPower[k]
            val overExpected = overSub * expected
            val rawGain =
                if (overExpected < BIN_ECHO_ABS_MIN) {
                    1f
                } else if (resP <= overExpected + BIN_ECHO_GATE_FLOOR && nearSpeechHold < 0.20f) {
                    MIN_GAIN_SINGLE_TALK
                } else {
                    val postSnr = max(0f, resP / (overExpected + 1e-10f) - 1f)
                    val isDominantEchoBin = rawFundamentalBin[k] > dominantEchoThreshold && resP <= 1.8f * expected
                    val binFloor = if (isDominantEchoBin) echoBinFloor else speechBinFloor
                    (postSnr / (0.62f + postSnr)).coerceIn(binFloor, 1f)
                }
            targetBinGain[k] = rawGain
        }

        val sideW = if (nearSpeechHold > 0.3f) 0.14f else 0.25f
        val centerW = 1f - 2f * sideW
        freqSmoothedGain[0] = (centerW + sideW) * targetBinGain[0] + sideW * targetBinGain[1]
        for (k in 1 until NUM_BINS - 1) {
            freqSmoothedGain[k] = sideW * targetBinGain[k - 1] + centerW * targetBinGain[k] + sideW * targetBinGain[k + 1]
        }
        freqSmoothedGain[NUM_BINS - 1] =
            (centerW + sideW) * targetBinGain[NUM_BINS - 1] + sideW * targetBinGain[NUM_BINS - 2]

        val attackAlpha = if (nearSpeechHold > 0.3f) 0.88f else 0.28f
        val releaseAlpha = if (nearSpeechHold > 0.3f) 0.26f else 0.82f
        for (k in 0 until NUM_BINS) {
            val target = freqSmoothedGain[k]
            val prev = smoothBinGain[k]
            val alpha = if (target > prev) attackAlpha else releaseAlpha
            val g = prev + alpha * (target - prev)
            smoothBinGain[k] = g
            fftRe[k] = errSpecRe[k] * g
            fftIm[k] = errSpecIm[k] * g
        }
        fftIm[0] = 0f
        fftIm[HALF_FFT] = 0f
        mirrorConjugateSymmetric(fftRe, fftIm)
        EchoDspFft.ifft(fftRe, fftIm)

        for (m in 0 until FRAME_16K) {
            clean16k[m] = stftOlaBuf[m] + fftRe[m] * win[m]
            stftOlaBuf[m] = fftRe[m + FRAME_16K] * win[m + FRAME_16K]
        }

        val alignedHighFar = farHighBandHistory[lockedLagBin.coerceIn(0, farHighBandHistory.lastIndex)]
        val highEchoDrive = couplingRatio * (alignedHighFar + HIGH_HARMONIC_SPILL * refFarPower)
        reverbHighPower = REVERB_DECAY * reverbHighPower + (1f - REVERB_DECAY) * highEchoDrive
        val expectedHighEcho = highEchoDrive + REVERB_TAIL_WEIGHT * reverbHighPower

        var upperSpeechGainAvg = 0f
        for (k in 160 until 240) upperSpeechGainAvg += smoothBinGain[k]
        upperSpeechGainAvg /= 80f

        return if (nearSpeechHold > 0.35f) {
            val snrHigh = max(0f, highMicPower / (OVER_SUB_DOUBLE_TALK * expectedHighEcho + 1e-10f) - 1f)
            max(upperSpeechGainAvg, (snrHigh / (1.2f + snrHigh))).coerceIn(echoBinFloor, 1f)
        } else if (expectedHighEcho > 1e-9f || activeHangoverFrames > 0) {
            min(upperSpeechGainAvg, echoBinFloor).coerceIn(MIN_GAIN_SINGLE_TALK, 1f)
        } else {
            1f
        }
    }

    private fun fractionalSourcePower(srcBin: Float): Float {
        val lo = srcBin.toInt()
        if (lo !in 1 until NUM_BINS - 1) return 0f
        val frac = srcBin - lo
        val interp = (1f - frac) * rawFundamentalBin[lo] + frac * rawFundamentalBin[lo + 1]
        val neighbor =
            if (frac < 0.5f) {
                0.35f * rawFundamentalBin[lo - 1]
            } else if (lo + 2 < NUM_BINS) {
                0.35f * rawFundamentalBin[lo + 2]
            } else {
                0f
            }
        return max(interp, neighbor)
    }

    private fun depositImdPeak(
        centerBin: Int,
        power: Float,
    ) {
        if (centerBin !in 2 until NUM_BINS) return
        imdBinEcho[centerBin] += power
        if (centerBin > 0) imdBinEcho[centerBin - 1] += 0.45f * power
        if (centerBin + 1 < NUM_BINS) imdBinEcho[centerBin + 1] += 0.45f * power
    }

    private fun pushFarFrame(
        frame16k: FloatArray,
        highBandPower: Float,
    ) {
        System.arraycopy(farHistory16k, FRAME_16K, farHistory16k, 0, HISTORY_16K_LEN - FRAME_16K)
        System.arraycopy(frame16k, 0, farHistory16k, HISTORY_16K_LEN - FRAME_16K, FRAME_16K)

        System.arraycopy(farHistory4k, FRAME_4K, farHistory4k, 0, HISTORY_4K_LEN - FRAME_4K)
        val dstOffset = HISTORY_4K_LEN - FRAME_4K
        var env0 = 0f
        var env1 = 0f
        for (k in 0 until FRAME_4K) {
            val base = k * 4
            val avg = 0.25f * (frame16k[base] + frame16k[base + 1] + frame16k[base + 2] + frame16k[base + 3])
            val sq = avg * avg
            if (k < HALF_FRAME_4K) env0 += sq else env1 += sq
            val pre = avg - PRE_EMPHASIS * farPreEmphPrev
            farPreEmphPrev = avg
            farHistory4k[dstOffset + k] = pre
        }

        System.arraycopy(farEnvHistory, 2, farEnvHistory, 0, ENV_HISTORY_LEN - 2)
        farEnvHistory[ENV_HISTORY_LEN - 2] = sqrt(env0 / HALF_FRAME_4K)
        farEnvHistory[ENV_HISTORY_LEN - 1] = sqrt(env1 / HALF_FRAME_4K)

        for (i in farHighBandHistory.lastIndex downTo 2) {
            farHighBandHistory[i] = farHighBandHistory[i - 2]
        }
        farHighBandHistory[1] = highBandPower
        farHighBandHistory[0] = highBandPower
    }

    private fun alignedHistoryEnd16k(): Int {
        val lagSamples16k = (lockedLagBin * LAG_STEP_SAMPLES_16K - FILTER_LEAD_SAMPLES_16K).coerceIn(0, MAX_OFFSET_16K)
        return HISTORY_16K_LEN - lagSamples16k
    }

    private fun pushAlignedFarPartitionSpectrum() {
        partHead = (partHead + NUM_PARTITIONS - 1) % NUM_PARTITIONS
        computeFarSpectrumAtEnd(alignedHistoryEnd16k(), partHead)
    }

    private fun rebuildFarPartitionSpectra() {
        val alignedEnd = alignedHistoryEnd16k()
        partHead = 0
        for (p in 0 until NUM_PARTITIONS) {
            computeFarSpectrumAtEnd(alignedEnd - p * FRAME_16K, p)
        }
    }

    private fun computeFarSpectrumAtEnd(
        endIndex16k: Int,
        slot: Int,
    ) {
        System.arraycopy(farHistory16k, endIndex16k - FFT_SIZE, fftRe, 0, FFT_SIZE)
        fftIm.fill(0f)
        EchoDspFft.fft(fftRe, fftIm)
        System.arraycopy(fftRe, 0, xSpecRe[slot], 0, NUM_BINS)
        System.arraycopy(fftIm, 0, xSpecIm[slot], 0, NUM_BINS)
    }

    private fun updateDelayEstimate(mic4kEnergy: Float) {
        corrMicEnergy = CORR_SMOOTH * corrMicEnergy + (1f - CORR_SMOOTH) * max(mic4kEnergy, 1e-8f)
        if (mic4kEnergy < 1e-7f) return

        val newestStart4k = HISTORY_4K_LEN - FRAME_4K
        var bestBin = lockedLagBin
        var bestScore = -1f
        var currentBinScore = 0f

        for (bin in 0 until NUM_LAG_BINS) {
            val offset4k = newestStart4k - bin * LAG_STEP_SAMPLES_4K
            var cross = 0f
            var farE = 0f
            for (k in 0 until FRAME_4K) {
                val f = farHistory4k[offset4k + k]
                cross += mic4k[k] * f
                farE += f * f
            }
            val smoothedCross = CORR_SMOOTH * corrMicFar[bin] + (1f - CORR_SMOOTH) * cross
            val smoothedFarE = CORR_SMOOTH * corrFarEnergy[bin] + (1f - CORR_SMOOTH) * farE
            corrMicFar[bin] = smoothedCross
            corrFarEnergy[bin] = smoothedFarE

            val denom = sqrt(corrMicEnergy * max(smoothedFarE, 1e-8f)) + 1e-7f
            val waveCorr = if (smoothedFarE > 1e-6f) abs(smoothedCross) / denom else 0f
            val envCorr = if (smoothedFarE > 1e-6f) max(0f, computeEnvelopeCorrelation(bin)) else 0f
            val score = (0.68f * waveCorr + 0.32f * envCorr) * (1f - CAUSAL_LAG_PENALTY * bin)

            if (bin == lockedLagBin) currentBinScore = score
            if (score > bestScore) {
                bestScore = score
                bestBin = bin
            }
        }

        if (bestScore >= MIN_LOCK_SCORE) {
            val outsideSweetSpot = bestBin < lockedLagBin - 1 || bestBin > lockedLagBin + 14
            val decisiveImprovement = bestScore > currentBinScore * LAG_SWITCH_HYSTERESIS + 0.05f
            val shouldSwitch =
                !delayLocked ||
                    (bestBin != lockedLagBin && (outsideSweetSpot || decisiveImprovement) && bestScore > currentBinScore + 0.04f)
            if (shouldSwitch) {
                if (delayLocked) {
                    val deltaSamples16k = (bestBin - lockedLagBin) * LAG_STEP_SAMPLES_16K
                    shiftPartitionWeights(deltaSamples16k)
                }
                lockedLagBin = bestBin
                delayLocked = true
                framesSinceLagLock = 0
            }
        }
    }

    private fun computeEnvelopeCorrelation(lagBin: Int): Float {
        val start = ENV_HISTORY_LEN - ENV_WINDOW_BINS - lagBin.coerceIn(0, MAX_LAG_BINS)
        if (start < 0) return 0f
        var meanM = 0f
        var meanF = 0f
        for (i in 0 until ENV_WINDOW_BINS) {
            meanM += micEnvHistory[i]
            meanF += farEnvHistory[start + i]
        }
        meanM /= ENV_WINDOW_BINS
        meanF /= ENV_WINDOW_BINS
        if (meanF < 1e-4f || meanM < 1e-4f) return 0f

        var cov = 0f
        var varM = 0f
        var varF = 0f
        for (i in 0 until ENV_WINDOW_BINS) {
            val dm = micEnvHistory[i] - meanM
            val df = farEnvHistory[start + i] - meanF
            cov += dm * df
            varM += dm * dm
            varF += df * df
        }
        if (varF < 1e-8f || varM < 1e-8f) return 0f
        return (cov / (sqrt(varM * varF) + 1e-8f)).coerceIn(-1f, 1f)
    }

    private fun shiftPartitionWeights(deltaSamples16k: Int) {
        if (abs(deltaSamples16k) >= TOTAL_FILTER_TAPS_16K) {
            for (p in 0 until NUM_PARTITIONS) {
                fgWRe[p].fill(0f)
                fgWIm[p].fill(0f)
                shWRe[p].fill(0f)
                shWIm[p].fill(0f)
            }
            return
        }
        shiftWeightBank(fgWRe, fgWIm, deltaSamples16k)
        shiftWeightBank(shWRe, shWIm, deltaSamples16k)
    }

    private fun shiftWeightBank(
        wRe: Array<FloatArray>,
        wIm: Array<FloatArray>,
        deltaSamples16k: Int,
    ) {
        for (p in 0 until NUM_PARTITIONS) {
            System.arraycopy(wRe[p], 0, fftRe, 0, NUM_BINS)
            System.arraycopy(wIm[p], 0, fftIm, 0, NUM_BINS)
            fftIm[0] = 0f
            fftIm[HALF_FFT] = 0f
            mirrorConjugateSymmetric(fftRe, fftIm)
            EchoDspFft.ifft(fftRe, fftIm)
            System.arraycopy(fftRe, 0, shiftTapsScratch, p * FRAME_16K, FRAME_16K)
        }
        shiftedTapsScratch.fill(0f)
        if (deltaSamples16k > 0) {
            val keep = TOTAL_FILTER_TAPS_16K - deltaSamples16k
            System.arraycopy(shiftTapsScratch, deltaSamples16k, shiftedTapsScratch, 0, keep)
        } else if (deltaSamples16k < 0) {
            val shift = -deltaSamples16k
            val keep = TOTAL_FILTER_TAPS_16K - shift
            System.arraycopy(shiftTapsScratch, 0, shiftedTapsScratch, shift, keep)
        } else {
            return
        }
        for (p in 0 until NUM_PARTITIONS) {
            System.arraycopy(shiftedTapsScratch, p * FRAME_16K, fftRe, 0, FRAME_16K)
            fftRe.fill(0f, FRAME_16K, FFT_SIZE)
            fftIm.fill(0f)
            EchoDspFft.fft(fftRe, fftIm)
            System.arraycopy(fftRe, 0, wRe[p], 0, NUM_BINS)
            System.arraycopy(fftIm, 0, wIm[p], 0, NUM_BINS)
            wIm[p][0] = 0f
            wIm[p][HALF_FFT] = 0f
        }
    }

    private fun copyWeights(
        srcRe: Array<FloatArray>,
        srcIm: Array<FloatArray>,
        dstRe: Array<FloatArray>,
        dstIm: Array<FloatArray>,
    ) {
        for (p in 0 until NUM_PARTITIONS) {
            System.arraycopy(srcRe[p], 0, dstRe[p], 0, NUM_BINS)
            System.arraycopy(srcIm[p], 0, dstIm[p], 0, NUM_BINS)
        }
    }

    private fun mirrorConjugateSymmetric(
        re: FloatArray,
        im: FloatArray,
    ) {
        im[0] = 0f
        im[HALF_FFT] = 0f
        for (k in 1 until HALF_FFT) {
            val nk = FFT_SIZE - k
            re[nk] = re[k]
            im[nk] = -im[k]
        }
    }

    private fun shiftAndAppendStft(
        stftBuf: FloatArray,
        src: FloatArray,
        srcOffset: Int,
    ) {
        System.arraycopy(stftBuf, FRAME_16K, stftBuf, 0, FRAME_16K)
        System.arraycopy(src, srcOffset, stftBuf, FRAME_16K, FRAME_16K)
    }

    private fun framePower(
        buffer: FloatArray,
        offset: Int,
        count: Int,
    ): Float {
        var sum = 0f
        for (i in 0 until count) {
            val v = buffer[offset + i]
            sum += v * v
        }
        return sum / count
    }

    private companion object {
        const val FRAME_48K = EchoDspFft.FRAME_48K
        const val FRAME_16K = EchoDspFft.FRAME_16K
        const val FRAME_4K = 40
        const val HALF_FRAME_4K = 20

        const val FFT_SIZE = EchoDspFft.FFT_SIZE
        const val HALF_FFT = EchoDspFft.HALF_FFT
        const val NUM_BINS = EchoDspFft.NUM_BINS
        const val STFT_WIN = EchoDspFft.STFT_WINDOW_16K
        const val HOP_TO_FFT_RATIO = FRAME_16K.toFloat() / FFT_SIZE

        const val NUM_PARTITIONS = 12
        const val TOTAL_FILTER_TAPS_16K = NUM_PARTITIONS * FRAME_16K
        const val ACTIVE_WINDOW_16K = 4 * FRAME_16K

        const val LAG_STEP_MS = 5
        const val LAG_STEP_SAMPLES_16K = 80
        const val LAG_STEP_SAMPLES_4K = 20
        const val MAX_LAG_BINS = 80
        const val NUM_LAG_BINS = MAX_LAG_BINS + 1
        const val DEFAULT_LAG_BIN = 6
        const val FILTER_LEAD_SAMPLES_16K = 160

        const val MAX_OFFSET_16K = MAX_LAG_BINS * LAG_STEP_SAMPLES_16K
        const val HISTORY_16K_LEN = MAX_OFFSET_16K + (NUM_PARTITIONS - 1) * FRAME_16K + FFT_SIZE
        const val HISTORY_4K_LEN = MAX_LAG_BINS * LAG_STEP_SAMPLES_4K + FRAME_4K

        const val ENV_WINDOW_BINS = 36
        const val ENV_HISTORY_LEN = MAX_LAG_BINS + ENV_WINDOW_BINS + 4

        const val PCM16_TO_FLOAT = 1f / 32768f
        const val FLOAT_TO_PCM16 = 32768f
        const val INV_STFT_NORM = 1f / (FFT_SIZE * FRAME_16K)

        const val PRE_EMPHASIS = 0.88f
        const val CORR_SMOOTH = 0.86f
        const val MIN_LOCK_SCORE = 0.28f
        const val LAG_SWITCH_HYSTERESIS = 1.18f
        const val CAUSAL_LAG_PENALTY = 0.0018f

        const val SH_NLMS_MU = 0.55f
        const val NLMS_BIN_REG = 2e-4f
        const val MIN_ADAPT_BIN_POWER = 1e-7f
        const val WEIGHT_LEAKAGE = 0.99985f

        val PARTITION_MU_SCALE =
            floatArrayOf(
                1.35f,
                1.18f,
                1.04f,
                0.92f,
                0.82f,
                0.73f,
                0.65f,
                0.58f,
                0.51f,
                0.45f,
                0.39f,
                0.34f,
            )

        const val INITIAL_COUPLING_RATIO = 0.65f
        const val INITIAL_SYSTEM_CALL_COUPLING_RATIO = 0.22f
        const val MIN_COUPLING_RATIO = 0.015f
        const val MAX_COUPLING_RATIO = 36.0f

        const val REVERB_DECAY = 0.85f
        const val REVERB_TAIL_WEIGHT = 0.50f
        const val ACTIVE_FAR_THRESHOLD = 1e-6f
        const val HANGOVER_FRAMES = 10
        const val INITIAL_LOCK_SETTLE_FRAMES = 6

        const val NONLINEAR_BASE_THD = 0.22f
        const val NONLINEAR_IMD_RATIO = 0.09f
        const val HARMONIC_2F_RATIO = 0.26f
        const val HARMONIC_3F_RATIO = 0.20f
        const val HARMONIC_4F_RATIO = 0.11f
        const val HARMONIC_5F_RATIO = 0.08f
        const val HIGH_HARMONIC_SPILL = 0.24f

        const val SPEECH_BIN_MIN = 5
        const val SPEECH_BIN_MAX = 148
        const val INV_SPEECH_BINS = 1f / (SPEECH_BIN_MAX - SPEECH_BIN_MIN + 1)

        const val NEAR_BIN_RATIO = 2.65f
        const val DIRECT_RESONANCE_GUARD = 4.2f
        const val NEAR_BIN_ABS_FLOOR = 1.0e-7f
        const val NEAR_SPEECH_TOTAL_FLOOR = 2.0e-5f
        const val DOUBLE_TALK_BROADBAND_RATIO = 2.5f
        const val NEAR_SPEECH_HOLD_DECAY = 0.035f
        const val DOUBLE_TALK_SYLLABLE_PLATEAU = 0.35f

        const val OVER_SUB_SINGLE_TALK = 3.8f
        const val OVER_SUB_DOUBLE_TALK = 1.05f
        const val BIN_ECHO_GATE_FLOOR = 1.2e-7f
        const val BIN_ECHO_ABS_MIN = 1.0e-9f

        const val MIN_GAIN_SINGLE_TALK = 0.0002f
        const val MIN_ECHO_BIN_GAIN_DOUBLE_TALK = 0.04f
        const val MIN_SPEECH_BIN_GAIN_DOUBLE_TALK = 0.50f
    }
}
