package vn.vovgt.plus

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
}
