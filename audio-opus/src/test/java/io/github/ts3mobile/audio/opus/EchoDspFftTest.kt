package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class EchoDspFftTest {
    @Test fun fftAndIfftRoundTripAndPairedRealUnpackMatchDirectSpectra() {
        val a = FloatArray(EchoDspFft.FFT_SIZE) { n -> (0.6 * sin(2 * PI * 7 * n / 512.0) - 0.3 * sin(2 * PI * 53 * n / 512.0)).toFloat() }
        val b = FloatArray(EchoDspFft.FFT_SIZE) { n -> (0.4 * sin(2 * PI * 19 * n / 512.0 + 0.7)).toFloat() }

        val reA = a.copyOf()
        val imA = FloatArray(EchoDspFft.FFT_SIZE)
        EchoDspFft.fft(reA, imA)

        val reB = b.copyOf()
        val imB = FloatArray(EchoDspFft.FFT_SIZE)
        EchoDspFft.fft(reB, imB)

        val pairedRe = a.copyOf()
        val pairedIm = b.copyOf()
        EchoDspFft.fft(pairedRe, pairedIm)

        val unpackedARe = FloatArray(EchoDspFft.NUM_BINS)
        val unpackedAIm = FloatArray(EchoDspFft.NUM_BINS)
        val unpackedBRe = FloatArray(EchoDspFft.NUM_BINS)
        val unpackedBIm = FloatArray(EchoDspFft.NUM_BINS)
        EchoDspFft.unpackPairedRealSpectra(pairedRe, pairedIm, unpackedARe, unpackedAIm, unpackedBRe, unpackedBIm)

        for (k in 0 until EchoDspFft.NUM_BINS) {
            assertEquals(reA[k], unpackedARe[k], 1e-3f)
            assertEquals(imA[k], unpackedAIm[k], 1e-3f)
            assertEquals(reB[k], unpackedBRe[k], 1e-3f)
            assertEquals(imB[k], unpackedBIm[k], 1e-3f)
        }

        EchoDspFft.ifft(reA, imA)
        for (n in a.indices) {
            assertEquals(a[n], reA[n], 1e-4f)
            assertEquals(0f, imA[n], 1e-4f)
        }
    }

    @Test fun complementaryPolyphaseBandSplitReconstructsFullband48kLosslessly() {
        val decimState = FloatArray(12)
        val decimWork = FloatArray(492)
        val interpState = FloatArray(4)
        val interpWork = FloatArray(164)
        val delay12 = FloatArray(12)
        val frame16 = FloatArray(160)
        val low48 = FloatArray(480)

        val input =
            FloatArray(480 * 4) { n ->
                val t = n / 48_000.0
                (0.45 * sin(2 * PI * 320.0 * t) + 0.25 * sin(2 * PI * 3100.0 * t) + 0.20 * sin(2 * PI * 14_200.0 * t)).toFloat()
            }
        val reconstructed = FloatArray(input.size)

        for (f in 0 until 4) {
            val slice = input.copyOfRange(f * 480, (f + 1) * 480)
            EchoDspFft.decimate48kTo16k(slice, decimState, decimWork, frame16)
            EchoDspFft.interpolate16kTo48k(frame16, interpState, interpWork, low48)
            for (i in 0 until 480) {
                val delayed = if (i < 12) delay12[i] else slice[i - 12]
                val high = delayed - low48[i]
                reconstructed[f * 480 + i] = low48[i] + high
            }
            System.arraycopy(slice, 480 - 12, delay12, 0, 12)
        }

        for (n in 12 until input.size) {
            assertEquals(input[n - 12], reconstructed[n], 1e-6f)
        }
    }
}
