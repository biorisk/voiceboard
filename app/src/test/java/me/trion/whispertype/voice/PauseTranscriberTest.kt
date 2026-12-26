package me.trion.whispertype.voice

import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Test

class PauseTranscriberTest {
    /** Speech and pause ends are set by the test; each accept() is 100 ms of audio. */
    private class Detector : SpeechDetector {
        var speech = false
        var segments = 0
        override fun accept(samples: FloatArray) = Unit
        override fun hasSegment() = segments > 0
        override fun takeSegment() = FloatArray(0)
        override fun pop() { segments-- }
        override fun flush() { if (speech) { segments++; speech = false } }
        override fun reset() { speech = false; segments = 0 }
        override fun release() = Unit
        override fun isSpeechDetected() = speech
    }

    private val detector = Detector()
    private val texts = mutableListOf<Pair<String, Boolean>>()
    private var decodes = 0
    /** What the next transcriptions say; "text N" once these run out. */
    private val replies = ArrayDeque<String>()
    private val commands = mutableListOf<VoiceCommand>()
    private val transcriber = PauseTranscriber(
        detector, shortPauseMs = 300, longPauseMs = 900, maxClipMs = 3_000,
        transcribe = { decodes++; replies.removeFirstOrNull() ?: "text $decodes" }, worker = Executor { it.run() },
        onText = { text, final -> texts += text to final }, onError = {}, onFinished = {},
        onCommand = { commands += it },
    )

    private fun feed(times: Int) = repeat(times) { transcriber.accept(ByteArray(3_200), 3_200) }

    private fun say() {
        detector.speech = true
        feed(5)
        detector.speech = false
        detector.segments = 1
        feed(1)
    }

    @Test
    fun `short pause shows provisional text and long pause locks in the same words`() {
        say()
        assertEquals(listOf("text 1" to false), texts)
        feed(5)
        assertEquals(1, texts.size)
        feed(1)
        assertEquals(listOf("text 1" to false, "text 1" to true), texts)
        assertEquals(1, decodes)
    }

    @Test
    fun `speaking again before the long pause revises the whole text`() {
        say()
        say()
        // "text 2" is the second utterance alone, checked for a command.
        assertEquals(listOf("text 1" to false, "text 3" to false), texts)
    }

    @Test
    fun `stopping mid-sentence transcribes it`() {
        detector.speech = true
        feed(5)
        transcriber.finish()
        assertEquals(listOf("text 1" to true), texts)
    }

    @Test
    fun `speech longer than one clip stays one text and is not locked in early`() {
        detector.speech = true
        feed(70)
        assertEquals(emptyList<Pair<String, Boolean>>(), texts)
        transcriber.finish()
        assertEquals(listOf("text 1 text 2 text 3" to true), texts)
    }

    @Test
    fun `a command said alone runs and is not typed`() {
        replies.add("New line.")
        say()
        feed(20)
        assertEquals(listOf<VoiceCommand>(VoiceCommand.NewLine), commands)
        assertEquals(listOf("" to true), texts)
    }

    @Test
    fun `a command after words locks them in without their period, and later words start fresh`() {
        replies.addAll(listOf("Hello there.", "Question mark."))
        say()
        say()
        assertEquals(listOf("Hello there." to false, "Hello there" to true), texts)
        assertEquals(1, commands.size)
        say()
        assertEquals("text 3" to false, texts.last())
    }

    @Test
    fun `a command spoken just before stopping still runs`() {
        replies.add("undo")
        detector.speech = true
        feed(5)
        transcriber.finish()
        assertEquals(listOf<VoiceCommand>(VoiceCommand.Undo), commands)
    }

    @Test
    fun `the trigger word, a short pause, then its command`() {
        replies.addAll(listOf("Gemini.", "Gemini, pause."))
        say()
        say()
        assertEquals(listOf<VoiceCommand>(VoiceCommand.Pause), commands)
        assertEquals("" to true, texts.last())
    }

    @Test
    fun `silence alone is never transcribed`() {
        feed(50)
        transcriber.finish()
        assertEquals(0, decodes)
    }

    @Test
    fun `an edit drops what was being revised`() {
        say()
        transcriber.breakStream()
        feed(20)
        transcriber.finish()
        assertEquals(listOf("text 1" to false), texts)
    }
}
