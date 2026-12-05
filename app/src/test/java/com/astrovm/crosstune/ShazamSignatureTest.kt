package com.astrovm.crosstune

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The fingerprint Shazam reads: its peaks, and the bytes they're sent in. */
class ShazamSignatureTest {

    /** A thousand times less power, on the magnitude's log scale. */
    private val quieter = (1477.3 * kotlin.math.ln(1000.0)).toInt()

    private fun ByteArray.int(offset: Int) = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).getInt(offset)

    private fun tone(hz: Double, seconds: Double, amplitude: Double = 10_000.0) =
        ShortArray((ShazamSignature.SAMPLE_RATE * seconds).toInt()) { (amplitude * sin(2 * PI * hz * it / ShazamSignature.SAMPLE_RATE)).toInt().toShort() }

    /** A tenth of a second of a tone every half second, the way notes come and go, fading in and out without a click. */
    private fun beeps(hz: Double, seconds: Double, amplitude: Double = 10_000.0) = ShortArray((ShazamSignature.SAMPLE_RATE * seconds).toInt()) {
        val inBeep = it % 8000
        val fade = if (inBeep < 1600) sin(PI * inBeep / 1600).let { s -> s * s } else 0.0
        (amplitude * fade * sin(2 * PI * hz * it / ShazamSignature.SAMPLE_RATE)).toInt().toShort()
    }

    private fun hz(peak: SignaturePeak) = peak.bin * 16_000.0 / 2 / 1024 / 64

    @Test
    fun theHeaderSaysWhatFollowsAndItsChecksumCoversIt() {
        val bytes = ShazamSignature.write(mapOf(1 to listOf(SignaturePeak(0, 0x1234, 0x5678))), sampleCount = 16_000)
        // 48 for the header, 8 for the peaks' start, 8 for the band's, and 5 bytes padded to 8.
        assertEquals(72, bytes.size)
        assertEquals(0xCAFE2580.toInt(), bytes.int(0))
        assertEquals(CRC32().apply { update(bytes, 8, bytes.size - 8) }.value.toInt(), bytes.int(4))
        assertEquals(72 - 48, bytes.int(8))
        assertEquals(0x94119C00.toInt(), bytes.int(12))
        (16 until 28 step 4).forEach { assertEquals(0, bytes.int(it)) }
        // 16 kHz.
        assertEquals(0x18000000, bytes.int(28))
        assertEquals(0, bytes.int(32))
        assertEquals(0, bytes.int(36))
        // The samples, and a quarter of a second more.
        assertEquals(16_000 + 3840, bytes.int(40))
        assertEquals(0x007C0000, bytes.int(44))
        assertEquals(0x40000000, bytes.int(48))
        assertEquals(72 - 48, bytes.int(52))
        assertEquals(0x60030041, bytes.int(56))
        assertEquals(5, bytes.int(60))
        assertArrayEquals(byteArrayOf(0, 0x34, 0x12, 0x78, 0x56, 0, 0, 0), bytes.copyOfRange(64, 72))
    }

    @Test
    fun aChangedByteNoLongerMatchesTheChecksum() {
        val bytes = ShazamSignature.write(mapOf(0 to listOf(SignaturePeak(3, 1, 2))), 100)
        val checksum = bytes.int(4)
        bytes[bytes.size - 4] = 9
        assertTrue(CRC32().apply { update(bytes, 8, bytes.size - 8) }.value.toInt() != checksum)
    }

    @Test
    fun bandsGoInOrderEachCountingTimeFromZero() {
        val bytes = ShazamSignature.write(
            mapOf(3 to listOf(SignaturePeak(7, 1, 2)), 0 to listOf(SignaturePeak(2, 3, 4), SignaturePeak(5, 6, 8))),
            sampleCount = 0
        )
        // Band 0: two peaks, 10 bytes padded to 12; band 3: one, 5 padded to 8.
        assertEquals(0x60030040, bytes.int(56))
        assertEquals(10, bytes.int(60))
        assertArrayEquals(byteArrayOf(2, 3, 0, 4, 0, 3, 6, 0, 8, 0, 0, 0), bytes.copyOfRange(64, 76))
        assertEquals(0x60030043, bytes.int(76))
        assertEquals(5, bytes.int(80))
        assertArrayEquals(byteArrayOf(7, 1, 0, 2, 0, 0, 0, 0), bytes.copyOfRange(84, 92))
        assertEquals(92, bytes.size)
    }

    @Test
    fun aLongGapIsMarkedWithTheFullTime() {
        val bytes = ShazamSignature.write(
            mapOf(2 to listOf(SignaturePeak(10, 1, 1), SignaturePeak(265, 2, 2), SignaturePeak(266, 3, 3), SignaturePeak(600, 4, 4))),
            sampleCount = 0
        )
        val data = bytes.copyOfRange(64, 64 + bytes.int(60))
        assertArrayEquals(
            byteArrayOf(
                10, 1, 0, 1, 0,
                // 255 after the last: 0xFF, then the time itself.
                -1, 9, 1, 0, 0, 0, 2, 0, 2, 0,
                1, 3, 0, 3, 0,
                -1, 88, 2, 0, 0, 0, 4, 0, 4, 0
            ),
            data
        )
        // 30 bytes, padded to 32.
        assertEquals(64 + 32, bytes.size)
    }

    /** The loudest peak, and its band. */
    private fun loudest(bands: Map<Int, List<SignaturePeak>>) =
        bands.flatMap { (band, peaks) -> peaks.map { band to it } }.maxBy { it.second.magnitude }

    @Test
    fun aToneMakesPeaksInItsBandAtItsPitch() {
        val bands = ShazamSignature.peaks(beeps(1000.0, 3.0))
        val peaks = bands.getValue(1)
        val (band, peak) = loudest(bands)
        assertEquals(1, band)
        assertTrue("${hz(peak)} Hz", abs(hz(peak) - 1000) < 10)
        // One for each beep, and anything else is far quieter, such as rounding to whole samples.
        val beeps = peaks.filter { it.magnitude > peak.magnitude - quieter }
        assertEquals(6, beeps.size)
        beeps.forEach { assertTrue("${hz(it)} Hz", abs(hz(it) - 1000) < 10) }
        // In time order, from the first block checked, half a second apart.
        bands.values.forEach { assertEquals(it.sortedBy(SignaturePeak::pass), it) }
        assertTrue(peaks.first().pass >= 0)
        assertEquals(listOf(62, 63), beeps.zipWithNext { a, b -> b.pass - a.pass }.distinct().sorted())
        // Louder sound, larger magnitude.
        assertTrue(loudest(ShazamSignature.peaks(beeps(1000.0, 3.0, amplitude = 30_000.0))).second.magnitude > peak.magnitude)
        // A peak has to stand out in time too, so a tone that never changes has none.
        assertEquals(null, ShazamSignature.peaks(tone(1000.0, 3.0))[1])
    }

    @Test
    fun eachToneLandsInItsOwnBand() {
        assertEquals(0, loudest(ShazamSignature.peaks(beeps(440.0, 3.0))).first)
        assertEquals(2, loudest(ShazamSignature.peaks(beeps(2000.0, 3.0))).first)
        assertEquals(3, loudest(ShazamSignature.peaks(beeps(4000.0, 3.0))).first)
        // Too low, or too high, for any band: only the faint rest is left.
        val reference = loudest(ShazamSignature.peaks(beeps(1000.0, 3.0))).second.magnitude
        listOf(100.0, 7000.0).forEach { hz ->
            ShazamSignature.peaks(beeps(hz, 3.0)).values.flatten().forEach { assertTrue("$hz Hz", it.magnitude < reference - quieter) }
        }
    }

    @Test
    fun eachBandIncludesBothOfItsLimits() {
        val limits = listOf(250..519, 520..1449, 1450..3499, 3500..5500)
        limits.forEachIndexed { band, range ->
            for (limit in listOf(range.first, range.last)) {
                // The fractional part keeps interpolation from rounding into the band next door.
                val (found, peak) = loudest(ShazamSignature.peaks(beeps(limit + 0.25, 1.5)))
                assertEquals("$limit Hz", band, found)
                assertEquals(limit, hz(peak).toInt())
            }
        }
    }

    @Test
    fun theQuietestUsablePeakPassesUnlessTheSpreadHasAStrongerOneAtItsPitch() {
        val pass = FirstPeakPass()
        val minimumPower = 1.0 / 64
        pass.spectrum[ONE_KHZ_BIN] = Math.nextDown(minimumPower)
        pass.earliestSpread[ONE_KHZ_BIN - 1] = pass.spectrum[ONE_KHZ_BIN]
        assertTrue(pass.peaks().isEmpty())

        pass.spectrum[ONE_KHZ_BIN] = minimumPower
        pass.earliestSpread[ONE_KHZ_BIN - 1] = minimumPower
        val peak = pass.peaks().getValue(1).single()
        assertEquals(0, peak.pass)
        assertEquals(1000.0, hz(peak), 0.0)

        pass.earliestSpread[ONE_KHZ_BIN - 1] = 2 * minimumPower
        assertTrue(pass.peaks().isEmpty())

        pass.earliestSpread[ONE_KHZ_BIN - 1] = minimumPower
        pass.earliestSpread[ONE_KHZ_BIN + 1] = minimumPower
        assertTrue(pass.peaks().isEmpty())
    }

    @Test
    fun aRoundedFlatPeakStaysInItsFrequencyBin() {
        val pass = FirstPeakPass()
        // The center and upper power have the same magnitude. The lower magnitude is one step smaller.
        // Their curvature rounds to zero, even though the difference between the neighbors does not.
        val center = Double.fromBits(4_616_189_701_403_423_858L)
        val upper = Double.fromBits(4_616_189_701_403_423_854L)
        val lower = Double.fromBits(4_616_189_701_403_423_853L)
        pass.spectrum[ONE_KHZ_BIN - 1] = lower
        pass.spectrum[ONE_KHZ_BIN] = center
        pass.spectrum[ONE_KHZ_BIN + 1] = upper
        pass.earliestSpread[ONE_KHZ_BIN - 3] = lower
        for (index in ONE_KHZ_BIN - 2..ONE_KHZ_BIN) pass.earliestSpread[index] = center
        pass.earliestSpread[ONE_KHZ_BIN + 1] = upper

        assertEquals(1000.0, hz(pass.peaks().getValue(1).single()), 0.0)
    }

    private class FirstPeakPass {
        private val spectra = Array(256) { DoubleArray(1025) }
        private val spread = Array(256) { DoubleArray(1025) }
        val spectrum get() = spectra[0]
        val earliestSpread get() = spread[253]

        fun peaks() = sortedMapOf<Int, MutableList<SignaturePeak>>().apply {
            ShazamSignature.pickPeaks(spectra, spread, position = 46, pass = 0, bands = this)
        }
    }


    @Test
    fun silenceHasNoPeaks() {
        assertEquals(emptyMap<Int, List<SignaturePeak>>(), ShazamSignature.peaks(ShortArray(48_000)))
        // Nor does anything shorter than the delay before the first check.
        assertEquals(emptyMap<Int, List<SignaturePeak>>(), ShazamSignature.peaks(beeps(1000.0, 0.3)))
        // Just the header and the peaks' start.
        assertEquals(56, ShazamSignature.create(ShortArray(0)).size)
    }

    @Test
    fun shortRecordingsArePaddedWithSilenceToTwelveSeconds() {
        val three = beeps(1000.0, 3.0)
        val signature = ShazamSignature.create(three)
        assertEquals(ShazamSignature.SAMPLES + 3840, signature.int(40))
        assertArrayEquals(signature, ShazamSignature.create(three.copyOf(ShazamSignature.SAMPLES)))
        // Only the first [count] samples count, whatever comes after them.
        val withNoise = three.copyOf(ShazamSignature.SAMPLES).also { beeps(3000.0, 9.0).copyInto(it, three.size) }
        assertArrayEquals(signature, ShazamSignature.create(withNoise, three.size))
        // Longer ones are cut.
        assertArrayEquals(ShazamSignature.create(beeps(1000.0, 12.0)), ShazamSignature.create(beeps(1000.0, 15.0)))
    }

    @Test
    fun theRecordingCutoffKeepsTheSameBytesAtAndPastTwelveSeconds() {
        val recording = beeps(440.0, 12.0)
        val full = ShazamSignature.create(recording)

        assertArrayEquals(full, ShazamSignature.create(recording, recording.size))
        assertArrayEquals(full, ShazamSignature.create(recording, recording.size + 1))
        assertArrayEquals(ShazamSignature.create(ShortArray(0)), ShazamSignature.create(recording, 0))
        assertThrows(IndexOutOfBoundsException::class.java) { ShazamSignature.create(recording, -1) }
    }

    @Test
    fun unevenNotesKeepTheirWireFingerprintAcrossSpectrumWraps() {
        // These notes fall between FFT bins and span each band. They start off a sample-block boundary.
        val notes = doubleArrayOf(443.5, 515.25, 1423.75, 2011.25, 3480.75, 4510.5, 1001.25, 5499.25)
        val samples = ShortArray(60_513) { i ->
            val at = i % 8_000
            if (at !in 101..2_802) 0 else {
                val fade = StrictMath.sin(PI * (at - 101) / 2701)
                val note = StrictMath.sin(2 * PI * notes[i / 8_000] * i / 16_000)
                (23_000 * fade * fade * note).toInt().toShort()
            }
        }
        val signature = ShazamSignature.create(samples)
        assertEquals(196, signature.size)
        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(signature))
        assertEquals("83cc55d769b51ee562a0c22d6f6dc77c373bb349741a21ec5e9c35cc71f2371a", digest)
    }

    @Test(timeout = 3_000)
    fun aDelayedImpulseGivesEveryFrequencyItsCorrectPhase() {
        val size = 2_048
        val signal = DoubleArray(size).apply { this[1] = 1.0 }
        val re = DoubleArray(size) { 4.0 }
        val im = DoubleArray(size) { 4.0 }
        Fft(size).transform(signal, re, im)
        // One sample later, every bin keeps unit amplitude but its phase turns by one cycle across the spectrum.
        for (bin in signal.indices) {
            val phase = -2 * PI * bin / size
            assertEquals("real bin $bin", cos(phase), re[bin], 1e-10)
            assertEquals("imaginary bin $bin", sin(phase), im[bin], 1e-10)
        }
    }

    @Test(timeout = 3_000)
    fun eachShortTransformMatchesTheDirectSpectrumAndDoesNotKeepOldSamples() {
        for (size in listOf(1, 2, 4, 8, 16, 64)) {
            val fft = Fft(size)
            val real = DoubleArray(size) { 1.0 }
            val imaginary = DoubleArray(size) { -1.0 }
            val input = DoubleArray(size) { if (it % 3 == 0) -(it + 1) / 3.0 else it * 0.25 }
            fft.transform(input, real, imaginary)
            for (bin in input.indices) {
                fun phase(i: Int) = -2 * PI * bin * i / size
                assertEquals("$size samples, bin $bin real", input.indices.sumOf { input[it] * cos(phase(it)) }, real[bin], 1e-8)
                assertEquals("$size samples, bin $bin imaginary", input.indices.sumOf { input[it] * sin(phase(it)) }, imaginary[bin], 1e-8)
            }
            fft.transform(DoubleArray(size), real, imaginary)
            assertTrue(real.all { it == 0.0 } && imaginary.all { it == 0.0 })
        }
    }

    @Test
    fun anEmptyTransformLeavesItsOutputAlone() {
        val real = doubleArrayOf(2.0)
        val imaginary = doubleArrayOf(-3.0)

        Fft(0).transform(DoubleArray(0), real, imaginary)

        assertArrayEquals(doubleArrayOf(2.0), real, 0.0)
        assertArrayEquals(doubleArrayOf(-3.0), imaginary, 0.0)
        assertThrows(NegativeArraySizeException::class.java) { Fft(-1) }
    }

    @Test
    fun theUriCarriesTheBytesInBase64() {
        val samples = beeps(1000.0, 3.0)
        val uri = ShazamSignature.uri(samples)
        assertTrue(uri.startsWith("data:audio/vnd.shazam.sig;base64,"))
        assertArrayEquals(ShazamSignature.create(samples), Base64.getDecoder().decode(uri.substringAfter(",")))
    }

    private companion object {
        const val ONE_KHZ_BIN = 128
    }
}
