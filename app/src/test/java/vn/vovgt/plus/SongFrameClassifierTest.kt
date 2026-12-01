package vn.vovgt.plus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongFrameClassifierTest {
    private fun frame(
        song: Float = 0f,
        singing: Float = 0f,
        music: Float = 0f,
        background: Float = 0f,
        theme: Float = 0f,
        jingle: Float = 0f,
        speech: Float = 0f,
        vocalMusic: Float = 0f,
        acapella: Float = 0f
    ) = AudioFrameScores(
        startMs = 0L,
        endMs = 975L,
        song = song,
        singing = singing,
        music = music,
        background = background,
        theme = theme,
        jingle = jingle,
        speech = speech,
        vocalMusic = vocalMusic,
        acapella = acapella
    )

    @Test
    fun directSongLabelIsCandidate() {
        val result = SongFrameClassifier.classify(frame(song = 0.30f, music = 0.80f))
        assertTrue(result.candidate)
        assertTrue(result.highConfidence)
    }

    @Test
    fun singingAndMusicCanIdentifySongEvenWhenSongLabelIsLow() {
        val result = SongFrameClassifier.classify(
            frame(song = 0.01f, singing = 0.26f, music = 0.99f, speech = 0.20f)
        )
        assertTrue(result.candidate)
        assertTrue(result.highConfidence)
    }

    @Test
    fun vocalMusicClassCanSupportSongDetection() {
        val result = SongFrameClassifier.classify(
            frame(song = 0.01f, vocalMusic = 0.28f, music = 0.90f, speech = 0.15f)
        )
        assertTrue(result.candidate)
        assertTrue(result.highConfidence)
    }

    @Test
    fun spokenRadioWithBackgroundMusicIsProtected() {
        val result = SongFrameClassifier.classify(
            frame(
                song = 0.01f,
                singing = 0.03f,
                music = 0.99f,
                background = 0.55f,
                speech = 0.90f
            )
        )
        assertFalse(result.candidate)
        assertTrue(result.isProtected)
    }

    @Test
    fun themeAndJingleAreProtected() {
        val result = SongFrameClassifier.classify(
            frame(music = 0.95f, speech = 0.05f, theme = 0.42f, jingle = 0.65f)
        )
        assertFalse(result.candidate)
        assertTrue(result.isProtected)
    }

    @Test
    fun instrumentalMusicWithoutSpeechIsCandidate() {
        val result = SongFrameClassifier.classify(
            frame(music = 0.96f, speech = 0.04f, background = 0.08f)
        )
        assertTrue(result.candidate)
        assertTrue(result.highConfidence)
    }

    @Test
    fun uncertainMusicWithSpeechIsNotAutoClassifiedAsSong() {
        val result = SongFrameClassifier.classify(
            frame(singing = 0.14f, music = 0.70f, speech = 0.65f, background = 0.10f)
        )
        assertTrue(result.candidate)
        assertFalse(result.highConfidence)
    }


    private fun frameAt(
        startMs: Long,
        song: Float = 0f,
        music: Float = 0f,
        speech: Float = 0f,
        background: Float = 0f
    ) = AudioFrameScores(
        startMs = startMs,
        endMs = startMs + 975L,
        song = song,
        singing = 0f,
        music = music,
        background = background,
        theme = 0f,
        jingle = 0f,
        speech = speech
    )

    @Test
    fun speechWindowsSplitSongCandidatesAndAreNotIncludedInCuts() {
        val frames = listOf(
            frameAt(0L, song = 0.30f, music = 0.80f),
            frameAt(640L, song = 0.30f, music = 0.80f),
            frameAt(1_280L, music = 0.30f, background = 0.55f, speech = 0.90f),
            frameAt(1_920L, music = 0.30f, background = 0.55f, speech = 0.90f),
            frameAt(3_200L, song = 0.30f, music = 0.80f),
            frameAt(3_840L, song = 0.30f, music = 0.80f),
            frameAt(4_480L, song = 0.30f, music = 0.80f)
        )

        val segments = SongSegmentDetector.detect(frames, 6_000L)

        assertEquals(2, segments.size)
        assertTrue("First cut must stop before speech starts", segments[0].endMs <= 1_280L)
        assertTrue("Second cut must start after the speech window", segments[1].startMs >= 2_255L)
    }

    @Test
    fun timestampGapCompactionCountsOnlyOverlapWithKeptIntervals() {
        val kept = listOf(0L to 12_000L, 18_000L to 30_000L)

        val compacted = AudioTimelineCompactor.overlapDurationUs(
            gapStartUs = 10_000_000L,
            gapEndUs = 20_000_000L,
            keepIntervalsMs = kept
        )

        assertEquals(4_000_000L, compacted)
    }

    @Test
    fun mp3OutputUsesReferenceRateFor48KhzSource() {
        assertEquals(44_100, Mp3OutputConfig.sampleRateFor(48_000))
        assertEquals(44_100, Mp3OutputConfig.sampleRateFor(44_100))
        assertEquals(32_000, Mp3OutputConfig.sampleRateFor(32_000))
        assertEquals(22_050, Mp3OutputConfig.sampleRateFor(22_050))
    }

    @Test
    fun mp3BufferUsesDocumentedWorstCaseSize() {
        assertEquals(27_680, Mp3OutputConfig.outputBufferSize(16_384))
        assertEquals(7_202, Mp3OutputConfig.outputBufferSize(1))
    }

    @Test
    fun mp3BitrateFitsMpegVersionForLowSampleRates() {
        assertEquals(192, Mp3OutputConfig.bitrateFor(44_100))
        assertEquals(192, Mp3OutputConfig.bitrateFor(32_000))
        assertEquals(160, Mp3OutputConfig.bitrateFor(24_000))
        assertEquals(160, Mp3OutputConfig.bitrateFor(16_000))
        assertEquals(64, Mp3OutputConfig.bitrateFor(12_000))
        assertEquals(64, Mp3OutputConfig.bitrateFor(8_000))
    }

}
