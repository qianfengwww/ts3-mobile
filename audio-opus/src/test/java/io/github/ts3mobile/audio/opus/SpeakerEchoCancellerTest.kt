package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

class SpeakerEchoCancellerTest {
    @Test fun nonlinearSpeakerEchoAcrossShortAndLongDelaysNeverOpensVolumeGateEvenThroughDrainTail() {
        for (delayMs in listOf(45, 165)) {
            val reference = SpeakerEchoReference()
            reference.updateSelectedOutputRoute(AudioRouteKind.SPEAKER, switching = false)
            reference.updateActiveOutputRoute(AudioRouteKind.SPEAKER)
            val canceller = SpeakerEchoCanceller(reference)
            var encodedPackets = 0
            var currentFrame = 0
            var currentNanos = 0L
            var rawSteadyEnergy = 0.0
            var cancelledSteadyEnergy = 0.0
            val pipeline =
                MicrophoneCapturePipeline(
                    denoise = { 0f },
                    encode = {
                        encodedPackets++
                        byteArrayOf(1)
                    },
                    stats = CaptureSessionStats(),
                    onConfiguration = {},
                    cancelEcho = { pcm, _ ->
                        canceller.processInPlace(
                            pcm = pcm,
                            echoCancellationEnabled = true,
                            inputDevice = ActualAudioDevice.BUILTIN_MIC,
                            nowNanos = currentNanos,
                        )
                        if (currentFrame >= 35) {
                            cancelledSteadyEnergy += energy(pcm)
                        }
                    },
                )
            val options =
                MicrophoneProcessingOptions(
                    settings =
                        MicrophoneSettings(
                            volumePercent = 150,
                            gateThresholdDb = -40,
                            noiseSuppression = false,
                            echoCancellation = true,
                        ),
                    volumeGate = true,
                )

            val totalFrames = 140
            val talkspurtFrames = 100
            val farStream = FloatArray(totalFrames * 480)
            for (frameIdx in 0 until talkspurtFrames) {
                val envelope = if (frameIdx % 28 in 0..21) 0.65f else 0.05f
                for (i in 0 until 480) {
                    val sampleIdx = frameIdx * 480 + i
                    val t = sampleIdx / 48_000.0
                    val raw =
                        0.48 * sin(2 * PI * 215.0 * t) +
                            0.32 * sin(2 * PI * 540.0 * t + 0.4) +
                            0.20 * sin(2 * PI * 1420.0 * t + 1.1) +
                            0.14 * sin(2 * PI * 2850.0 * t + 0.7)
                    farStream[sampleIdx] = (envelope * raw).toFloat()
                }
            }

            val delaySamples = delayMs * 48
            val micEchoStream = ShortArray(totalFrames * 480)
            for (n in micEchoStream.indices) {
                var acc = 0.0
                val d0 = n - delaySamples
                if (d0 >= 0) acc += 0.52 * tanh(1.9 * farStream[d0])
                val d1 = n - (delaySamples + 190)
                if (d1 >= 0) acc += 0.21 * tanh(1.6 * farStream[d1])
                val d2 = n - (delaySamples + 620)
                if (d2 >= 0) acc += 0.11 * farStream[d2]
                micEchoStream[n] = (acc * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
            }

            reference.start()
            for (frameIdx in 0 until totalFrames) {
                currentFrame = frameIdx
                currentNanos = frameIdx * 10_000_000L
                if (frameIdx < talkspurtFrames && frameIdx % 2 == 0) {
                    val burst = ShortArray(960)
                    val base = frameIdx * 480
                    for (i in 0 until 960) {
                        burst[i] = (farStream[base + i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                    }
                    reference.accepted(
                        samples = burst,
                        offset = 0,
                        count = 960,
                        firstFrame = base.toLong(),
                        acceptedAt = currentNanos,
                        timing = RenderTiming(currentNanos + (delayMs - 15).coerceAtLeast(0) * 1_000_000L, AudioTimingQuality.MEASURED),
                    )
                } else if (frameIdx == talkspurtFrames) {
                    reference.discard()
                }

                val micFrame = micEchoStream.copyOfRange(frameIdx * 480, (frameIdx + 1) * 480)
                if (frameIdx >= 35) {
                    rawSteadyEnergy += energy(micFrame)
                }
                pipeline.process(micFrame, options, revision = 0L)
                assertFalse("Echo at ${delayMs}ms opened VolumeGate at frame $frameIdx", pipeline.isSpeaking)
            }

            val attenuationDb = 10.0 * log10((rawSteadyEnergy + 1e-9) / (cancelledSteadyEnergy + 1e-9))
            assertTrue("Expected >= 42 dB speaker echo suppression at ${delayMs}ms, got $attenuationDb dB", attenuationDb >= 42.0)
            assertTrue("Expected zero transmitted echo packets at ${delayMs}ms, got $encodedPackets", encodedPackets == 0)
        }
    }

    @Test fun highVolumeLoudspeakerEchoWithPrefillBurstsAndMultiTalkspurtGapsHasNoChoppyResidualBursts() {
        val reference = SpeakerEchoReference()
        reference.updateSelectedOutputRoute(AudioRouteKind.SPEAKER, switching = false)
        reference.updateActiveOutputRoute(AudioRouteKind.SPEAKER)
        val canceller = SpeakerEchoCanceller(reference)

        var encodedPackets = 0
        var currentNanos = 0L
        var maxResidualRmsAfterOnset = 0.0
        var currentFrame = 0

        val pipeline =
            MicrophoneCapturePipeline(
                denoise = { 0f },
                encode = {
                    encodedPackets++
                    byteArrayOf(1)
                },
                stats = CaptureSessionStats(),
                onConfiguration = {},
                cancelEcho = { pcm, _ ->
                    canceller.processInPlace(
                        pcm = pcm,
                        echoCancellationEnabled = true,
                        inputDevice = ActualAudioDevice.BUILTIN_MIC,
                        nowNanos = currentNanos,
                    )
                    if (currentFrame >= 22) {
                        val rms = sqrt(energy(pcm) / pcm.size)
                        if (rms > maxResidualRmsAfterOnset) maxResidualRmsAfterOnset = rms
                    }
                },
            )
        val options =
            MicrophoneProcessingOptions(
                settings =
                    MicrophoneSettings(
                        volumePercent = 160,
                        gateThresholdDb = -42,
                        noiseSuppression = false,
                        echoCancellation = true,
                    ),
                volumeGate = true,
            )

        val totalFrames = 225
        val farStream = FloatArray(totalFrames * 480)
        for (frameIdx in 0 until totalFrames) {
            val active = frameIdx in 0..79 || frameIdx in 110..189
            if (!active) continue
            val mod = if (frameIdx % 18 in 0..13) 0.30f else 0.06f
            for (i in 0 until 480) {
                val n = frameIdx * 480 + i
                val t = n / 48_000.0
                val raw =
                    0.50 * sin(2 * PI * 195.0 * t) +
                        0.30 * sin(2 * PI * 610.0 * t + 0.5) +
                        0.20 * sin(2 * PI * 1680.0 * t + 0.9) +
                        0.12 * sin(2 * PI * 3900.0 * t + 0.3)
                farStream[n] = (mod * raw).toFloat()
            }
        }

        val acousticDelaySamples = 95 * 48
        val micStream = ShortArray(totalFrames * 480)
        for (n in micStream.indices) {
            var acc = 0.0
            val d0 = n - acousticDelaySamples
            if (d0 >= 0) acc += 0.72 * tanh(3.1 * farStream[d0])
            val d1 = n - (acousticDelaySamples + 240)
            if (d1 >= 0) acc += 0.28 * tanh(2.4 * farStream[d1])
            val d2 = n - (acousticDelaySamples + 864)
            if (d2 >= 0) acc += 0.16 * farStream[d2]
            val d3 = n - (acousticDelaySamples + 1920)
            if (d3 >= 0) acc += 0.09 * farStream[d3]
            micStream[n] = (acc * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
        }

        var writeCursor1 = 0
        var writeCursor2 = 110
        reference.start()
        for (frameIdx in 0 until totalFrames) {
            currentFrame = frameIdx
            currentNanos = frameIdx * 10_000_000L

            if (frameIdx == 0) {
                while (writeCursor1 < 10) {
                    submit20ms(reference, farStream, writeCursor1, writeCursor1 * 480L, currentNanos, backlogFrames = writeCursor1 * 480L)
                    writeCursor1 += 2
                }
            } else if (frameIdx in 2..78 step 2 && writeCursor1 < 80) {
                val backlog = (writeCursor1 - frameIdx) * 480L
                submit20ms(reference, farStream, writeCursor1, writeCursor1 * 480L, currentNanos, backlogFrames = backlog)
                writeCursor1 += 2
            } else if (frameIdx == 80) {
                reference.discard()
            } else if (frameIdx == 110) {
                reference.start()
                while (writeCursor2 < 120) {
                    val localSubmitted = (writeCursor2 - 110) * 480L
                    submit20ms(reference, farStream, writeCursor2, localSubmitted, currentNanos, backlogFrames = localSubmitted)
                    writeCursor2 += 2
                }
            } else if (frameIdx in 112..188 step 2 && writeCursor2 < 190) {
                val localSubmitted = (writeCursor2 - 110) * 480L
                val backlog = (writeCursor2 - frameIdx) * 480L
                submit20ms(reference, farStream, writeCursor2, localSubmitted, currentNanos, backlogFrames = backlog)
                writeCursor2 += 2
            } else if (frameIdx == 190) {
                reference.discard()
            }

            val micFrame = micStream.copyOfRange(frameIdx * 480, (frameIdx + 1) * 480)
            pipeline.process(micFrame, options, revision = 0L)
            assertFalse("High-volume echo opened VolumeGate at frame $frameIdx", pipeline.isSpeaking)
        }

        assertTrue(
            "Expected zero choppy residual bursts (max frame RMS < 0.004), got $maxResidualRmsAfterOnset",
            maxResidualRmsAfterOnset < 0.004,
        )
        assertTrue("Expected zero transmitted echo packets, got $encodedPackets", encodedPackets == 0)
    }

    @Test fun nearEndSpeechAndDoubleTalkPreserveSyllableContinuityWithoutDropouts() {
        val reference = SpeakerEchoReference()
        reference.updateSelectedOutputRoute(AudioRouteKind.SPEAKER, switching = false)
        reference.updateActiveOutputRoute(AudioRouteKind.SPEAKER)
        val canceller = SpeakerEchoCanceller(reference)
        reference.start()

        val totalFrames = 120
        val delaySamples = 55 * 48
        val farStream = FloatArray(totalFrames * 480)
        val nearStream = FloatArray(totalFrames * 480)
        for (n in farStream.indices) {
            val t = n / 48_000.0
            val frameIdx = n / 480
            if (frameIdx < 80) {
                farStream[n] = (0.35 * sin(2 * PI * 240.0 * t) + 0.22 * sin(2 * PI * 720.0 * t)).toFloat()
            }
            if (frameIdx in 40..114) {
                val syllableEnv = 0.55 + 0.45 * sin(2 * PI * 4.5 * t)
                val rawNear =
                    0.46 * sin(2 * PI * 355.0 * t + 0.3) +
                        0.28 * sin(2 * PI * 1065.0 * t + 0.9) +
                        0.16 * sin(2 * PI * 2210.0 * t + 0.4)
                nearStream[n] = (syllableEnv * rawNear).toFloat()
            }
        }

        var doubleTalkNearRefEnergy = 0.0
        var doubleTalkOutputEnergy = 0.0
        var postEchoHangoverRefEnergy = 0.0
        var postEchoHangoverOutEnergy = 0.0
        var singleTalkNearRefEnergy = 0.0
        var singleTalkOutputEnergy = 0.0
        var minDoubleTalkFrameRatio = Double.POSITIVE_INFINITY

        val delayedNearFrames = Array(totalFrames) { ShortArray(480) }

        for (frameIdx in 0 until totalFrames) {
            val nowNanos = frameIdx * 10_000_000L
            if (frameIdx < 80 && frameIdx % 2 == 0) {
                submit20ms(reference, farStream, frameIdx, frameIdx * 480L, nowNanos, backlogFrames = 20 * 48L)
            } else if (frameIdx == 80) {
                reference.discard()
            }

            val micFrame = ShortArray(480)
            for (i in 0 until 480) {
                val n = frameIdx * 480 + i
                val echo = if (n >= delaySamples) 0.42f * tanh(1.7 * farStream[n - delaySamples]).toFloat() else 0f
                val near = nearStream[n]
                micFrame[i] = ((echo + near) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                delayedNearFrames[frameIdx][i] = (near * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            }

            canceller.processInPlace(
                pcm = micFrame,
                echoCancellationEnabled = true,
                inputDevice = ActualAudioDevice.BUILTIN_MIC,
                nowNanos = nowNanos,
            )

            val refFrame = if (frameIdx > 0) delayedNearFrames[frameIdx - 1] else delayedNearFrames[0]
            val refE = energy(refFrame)
            val outE = energy(micFrame)

            if (frameIdx in 46..79) {
                doubleTalkNearRefEnergy += refE
                doubleTalkOutputEnergy += outE
                if (refE > 1.0) {
                    val ratio = outE / refE
                    if (ratio < minDoubleTalkFrameRatio) minDoubleTalkFrameRatio = ratio
                }
            } else if (frameIdx in 81..95) {
                postEchoHangoverRefEnergy += refE
                postEchoHangoverOutEnergy += outE
            } else if (frameIdx in 100..114) {
                singleTalkNearRefEnergy += refE
                singleTalkOutputEnergy += outE
            }
        }

        assertTrue(
            "Near-end speech during double-talk was over-suppressed ($doubleTalkOutputEnergy vs $doubleTalkNearRefEnergy)",
            doubleTalkOutputEnergy >= 0.45 * doubleTalkNearRefEnergy,
        )
        assertTrue(
            "Near-end speech suffered a choppy frame dropout during double-talk (min ratio=$minDoubleTalkFrameRatio)",
            minDoubleTalkFrameRatio >= 0.18,
        )
        assertTrue(
            "Near-end speech during post-echo hangover was ducked ($postEchoHangoverOutEnergy vs $postEchoHangoverRefEnergy)",
            postEchoHangoverOutEnergy >= 0.55 * postEchoHangoverRefEnergy,
        )
        assertTrue(
            "Near-end single-talk after silence should pass unattenuated ($singleTalkOutputEnergy vs $singleTalkNearRefEnergy)",
            singleTalkOutputEnergy >= 0.85 * singleTalkNearRefEnergy,
        )
    }

    @Test fun personalHeadsetRoutesAndDisabledSettingBypassCancellerBitExactly() {
        val reference = SpeakerEchoReference()
        val canceller = SpeakerEchoCanceller(reference)
        reference.start()
        val burst = ShortArray(960) { 12_000 }
        reference.accepted(burst, 0, 960, 0L, 0L, RenderTiming(0L, AudioTimingQuality.MEASURED))

        val original = ShortArray(480) { ((it * 97) % 16_000 - 8_000).toShort() }

        reference.updateSelectedOutputRoute(AudioRouteKind.WIRED, switching = false)
        val wiredCopy = original.copyOf()
        canceller.processInPlace(wiredCopy, echoCancellationEnabled = true, inputDevice = ActualAudioDevice.WIRED, nowNanos = 10_000_000L)
        assertArrayEquals(original, wiredCopy)

        reference.updateSelectedOutputRoute(AudioRouteKind.SYSTEM, switching = false)
        reference.updateActiveOutputRoute(AudioRouteKind.SYSTEM)
        val btCopy = original.copyOf()
        canceller.processInPlace(
            btCopy,
            echoCancellationEnabled = true,
            inputDevice = ActualAudioDevice.BLUETOOTH_SCO,
            nowNanos = 20_000_000L,
        )
        assertArrayEquals(original, btCopy)

        reference.updateSelectedOutputRoute(AudioRouteKind.SPEAKER, switching = false)
        reference.updateActiveOutputRoute(AudioRouteKind.SPEAKER)
        val disabledCopy = original.copyOf()
        canceller.processInPlace(
            disabledCopy,
            echoCancellationEnabled = false,
            inputDevice = ActualAudioDevice.BUILTIN_MIC,
            nowNanos = 30_000_000L,
        )
        assertArrayEquals(original, disabledCopy)

        reference.updateSelectedOutputRoute(AudioRouteKind.SPEAKER, switching = false, systemCall = true)
        assertTrue(reference.isSystemCallActive)
        assertFalse(reference.isEchoCoupledRoute(ActualAudioDevice.BUILTIN_MIC))
        val systemCallCopy = original.copyOf()
        canceller.processInPlace(
            systemCallCopy,
            echoCancellationEnabled = true,
            inputDevice = ActualAudioDevice.BUILTIN_MIC,
            nowNanos = 40_000_000L,
        )
        assertArrayEquals(original, systemCallCopy)

        reference.updateSelectedOutputRoute(AudioRouteKind.SPEAKER, switching = false, systemCall = false)
        assertFalse(reference.isSystemCallActive)
        assertTrue(reference.isEchoCoupledRoute(ActualAudioDevice.BUILTIN_MIC))
    }

    private fun submit20ms(
        reference: SpeakerEchoReference,
        farStream: FloatArray,
        startFrame10ms: Int,
        firstFrameSample: Long,
        nowNanos: Long,
        backlogFrames: Long,
    ) {
        val burst = ShortArray(960)
        val base = startFrame10ms * 480
        for (i in 0 until 960) {
            burst[i] = (farStream[base + i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        val presentationNanos = nowNanos + backlogFrames * 1_000_000_000L / 48_000L
        reference.accepted(
            samples = burst,
            offset = 0,
            count = 960,
            firstFrame = firstFrameSample,
            acceptedAt = nowNanos,
            timing = RenderTiming(presentationNanos, AudioTimingQuality.MEASURED),
        )
    }

    private fun energy(samples: ShortArray): Double {
        var sum = 0.0
        for (s in samples) {
            val f = s / 32768.0
            sum += f * f
        }
        return sum
    }
}
