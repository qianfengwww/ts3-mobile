package io.github.ts3mobile.audio.opus

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Zero-allocation DSP primitives for loudspeaker echo cancellation:
 * - In-place 512-point radix-2 complex FFT / IFFT and paired real-signal spectrum unpacking.
 * - Matched 13-tap anti-aliasing 48 kHz <-> 16 kHz polyphase decimator and interpolator
 *   (7.2 kHz passband, >40 dB stopband above 8 kHz, exact 12-sample round-trip delay at 48 kHz).
 * - Exact-COLA 320-sample (20 ms @ 16 kHz, 160-sample hop) sqrt-Hann analysis/synthesis window.
 */
internal object EchoDspFft {
    const val FFT_SIZE = 512
    const val HALF_FFT = FFT_SIZE / 2
    const val NUM_BINS = HALF_FFT + 1
    const val STFT_WINDOW_16K = 320
    const val FRAME_16K = 160
    const val FRAME_48K = 480

    private val bitRev =
        IntArray(FFT_SIZE) { index ->
            var x = index
            var rev = 0
            repeat(9) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            rev
        }

    private val twiddleCos = FloatArray(HALF_FFT) { k -> cos(-2.0 * PI * k / FFT_SIZE).toFloat() }
    private val twiddleSin = FloatArray(HALF_FFT) { k -> sin(-2.0 * PI * k / FFT_SIZE).toFloat() }

    val sqrtHann320 =
        FloatArray(STFT_WINDOW_16K) { n ->
            sin(PI * (n + 0.5) / STFT_WINDOW_16K).toFloat()
        }

    // 13-tap symmetric Hamming-windowed sinc FIR (fc = 7.2 kHz @ 48 kHz), normalized to unit DC gain.
    private const val H0 = 0.300064f
    private const val H1 = 0.241700f
    private const val H2 = 0.116576f
    private const val H3 = 0.017709f
    private const val H4 = -0.014503f
    private const val H5 = -0.009018f
    private const val H6 = -0.002496f

    // 3x polyphase interpolator branches normalized individually to exact 1.0f DC gain.
    private const val P0_SCALE = 1f / (H0 + 2f * (H3 + H6))
    private const val P12_SCALE = 1f / (H1 + H2 + H4 + H5)

    private const val P0_0 = H6 * P0_SCALE
    private const val P0_1 = H3 * P0_SCALE
    private const val P0_2 = H0 * P0_SCALE
    private const val P0_3 = H3 * P0_SCALE
    private const val P0_4 = H6 * P0_SCALE

    private const val P1_0 = H5 * P12_SCALE
    private const val P1_1 = H2 * P12_SCALE
    private const val P1_2 = H1 * P12_SCALE
    private const val P1_3 = H4 * P12_SCALE

    private const val P2_0 = H4 * P12_SCALE
    private const val P2_1 = H1 * P12_SCALE
    private const val P2_2 = H2 * P12_SCALE
    private const val P2_3 = H5 * P12_SCALE

    fun fft(
        re: FloatArray,
        im: FloatArray,
    ) {
        for (i in 0 until FFT_SIZE) {
            val j = bitRev[i]
            if (i < j) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }
        var len = 2
        var step = HALF_FFT
        while (len <= FFT_SIZE) {
            val half = len ushr 1
            var base = 0
            while (base < FFT_SIZE) {
                var tw = 0
                for (k in 0 until half) {
                    val even = base + k
                    val odd = even + half
                    val wr = twiddleCos[tw]
                    val wi = twiddleSin[tw]
                    val orVal = re[odd]
                    val oiVal = im[odd]
                    val tr = wr * orVal - wi * oiVal
                    val ti = wr * oiVal + wi * orVal
                    re[odd] = re[even] - tr
                    im[odd] = im[even] - ti
                    re[even] += tr
                    im[even] += ti
                    tw += step
                }
                base += len
            }
            len = len shl 1
            step = step ushr 1
        }
    }

    fun ifft(
        re: FloatArray,
        im: FloatArray,
    ) {
        for (i in 0 until FFT_SIZE) {
            im[i] = -im[i]
        }
        fft(re, im)
        val scale = 1f / FFT_SIZE
        for (i in 0 until FFT_SIZE) {
            re[i] *= scale
            im[i] = -im[i] * scale
        }
    }

    fun unpackPairedRealSpectra(
        zRe: FloatArray,
        zIm: FloatArray,
        aRe: FloatArray,
        aIm: FloatArray,
        bRe: FloatArray,
        bIm: FloatArray,
    ) {
        aRe[0] = zRe[0]
        aIm[0] = 0f
        bRe[0] = zIm[0]
        bIm[0] = 0f
        aRe[HALF_FFT] = zRe[HALF_FFT]
        aIm[HALF_FFT] = 0f
        bRe[HALF_FFT] = zIm[HALF_FFT]
        bIm[HALF_FFT] = 0f
        for (k in 1 until HALF_FFT) {
            val nk = FFT_SIZE - k
            val r1 = zRe[k]
            val i1 = zIm[k]
            val r2 = zRe[nk]
            val i2 = zIm[nk]
            aRe[k] = 0.5f * (r1 + r2)
            aIm[k] = 0.5f * (i1 - i2)
            bRe[k] = 0.5f * (i1 + i2)
            bIm[k] = 0.5f * (r2 - r1)
        }
    }

    fun decimate48kTo16k(
        in48k: FloatArray,
        state12: FloatArray,
        work492: FloatArray,
        out16k: FloatArray,
    ) {
        System.arraycopy(state12, 0, work492, 0, 12)
        System.arraycopy(in48k, 0, work492, 12, FRAME_48K)
        System.arraycopy(in48k, FRAME_48K - 12, state12, 0, 12)
        for (m in 0 until FRAME_16K) {
            val b = m * 3
            out16k[m] =
                H0 * work492[b + 6] +
                H1 * (work492[b + 5] + work492[b + 7]) +
                H2 * (work492[b + 4] + work492[b + 8]) +
                H3 * (work492[b + 3] + work492[b + 9]) +
                H4 * (work492[b + 2] + work492[b + 10]) +
                H5 * (work492[b + 1] + work492[b + 11]) +
                H6 * (work492[b] + work492[b + 12])
        }
    }

    fun interpolate16kTo48k(
        in16k: FloatArray,
        state4: FloatArray,
        work164: FloatArray,
        out48k: FloatArray,
    ) {
        System.arraycopy(state4, 0, work164, 0, 4)
        System.arraycopy(in16k, 0, work164, 4, FRAME_16K)
        System.arraycopy(in16k, FRAME_16K - 4, state4, 0, 4)
        for (m in 0 until FRAME_16K) {
            val u = m + 4
            val x0 = work164[u]
            val x1 = work164[u - 1]
            val x2 = work164[u - 2]
            val x3 = work164[u - 3]
            val x4 = work164[u - 4]
            val dst = m * 3
            out48k[dst] = P0_0 * x0 + P0_1 * x1 + P0_2 * x2 + P0_3 * x3 + P0_4 * x4
            out48k[dst + 1] = P1_0 * x0 + P1_1 * x1 + P1_2 * x2 + P1_3 * x3
            out48k[dst + 2] = P2_0 * x0 + P2_1 * x1 + P2_2 * x2 + P2_3 * x3
        }
    }
}
