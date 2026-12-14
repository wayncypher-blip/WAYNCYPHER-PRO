package com.wayncypher.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {
    @Test
    fun fmtFormatsSecondsMinutesAndHours() {
        assertEquals("0:00", fmt(-500L))
        assertEquals("0:05", fmt(5_000L))
        assertEquals("3:45", fmt(225_000L))
        assertEquals("1:02:09", fmt((3600 + 120 + 9) * 1000L))
    }

    @Test
    fun lyricsParseTimedAndOffsetAndFallback() {
        val lrc = """
            [offset:500]
            [00:10.50]First line
            [01:02.00][01:12.00]Chorus line
        """.trimIndent()
        val parsed = Lyrics.parse(lrc)
        assertEquals(3, parsed.size)
        assertEquals(10_000L, parsed[0].t)
        assertEquals("First line", parsed[0].text)
        assertEquals(61_500L, parsed[1].t)
        assertEquals(71_500L, parsed[2].t)

        val plain = Lyrics.parse("Line A\n\nLine B")
        assertEquals(2, plain.size)
        assertEquals(-1L, plain[0].t)
        assertEquals("Line B", plain[1].text)
    }

    @Test
    fun dspAndPresetsHaveExpectedBounds() {
        assertEquals(10, AudioFx.freqs.size)
        assertEquals(24, Dsp.spectrum.size)
        assertFalse(Dsp.replayGain)
        assertTrue(AudioFx.presets.contains("Earbuds"))
    }

    @Test
    fun animatedThemesAndLrclibDefaultsAreValid() {
        assertEquals(5, AnimThemes.size)
        assertEquals("Cosmic Drift", AnimThemes.first())
        assertEquals("Calm Fade", AnimThemes.last())
        val r = LrcResult(id = 1L, trackName = "Song", artistName = "Artist", syncedLyrics = "[00:01.00]Hello", plainLyrics = "Hello")
        assertTrue(r.syncedLyrics!!.contains("Hello"))
    }

    @Test
    fun aiStemAndSuiteConstantsAreConfigured() {
        assertEquals("Kim_Vocal_2.onnx", AiStemEngine.MODEL_NAME)
        assertEquals("wav2vec2_asr.onnx", AiTranscriber.MODEL_FILE)
        assertTrue(AiTrackAnalyzer.buildAutoDjOrder(emptyList()).isEmpty())
    }
}
