package me.trion.whispertype.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandsTest {
    @Test
    fun `matches whole utterances however the recognizer writes them`() {
        assertEquals(VoiceCommand.NewLine, VoiceCommands.match("New line."))
        assertEquals(VoiceCommand.Symbol("@"), VoiceCommands.match("At."))
        assertEquals(VoiceCommand.Punctuation("?", ends = true), VoiceCommands.match("?"))
        assertEquals(VoiceCommand.Press(VoiceCommand.Key.UP, 3), VoiceCommands.match("Up three."))
        assertEquals(VoiceCommand.Press(VoiceCommand.Key.BACKSPACE, 25), VoiceCommands.match("Backspace twenty-five"))
        assertEquals(VoiceCommand.Press(VoiceCommand.Key.LEFT, 4), VoiceCommands.match("left 4"))
    }

    @Test
    fun `editing words are commands only on their own`() {
        assertEquals(VoiceCommand.Edit(VoiceCommand.Action.SELECT_ALL), VoiceCommands.match("Select all."))
        assertEquals(VoiceCommand.Edit(VoiceCommand.Action.COPY), VoiceCommands.match("Copy."))
        assertEquals(VoiceCommand.Edit(VoiceCommand.Action.CUT), VoiceCommands.match("Cut"))
        assertEquals(VoiceCommand.Edit(VoiceCommand.Action.PASTE), VoiceCommands.match("Paste!"))
        assertNull(VoiceCommands.match("Copy that."))
    }

    @Test
    fun `some commands need the trigger word, however it is heard`() {
        assertEquals(VoiceCommand.Pause, VoiceCommands.match("Gemini, pause."))
        assertEquals(VoiceCommand.Resume, VoiceCommands.match("Jim and I resume"))
        assertEquals(VoiceCommand.Quit, VoiceCommands.match("Gemini quit transcription."))
        assertEquals(VoiceCommand.Help, VoiceCommands.match("Gemini help"))
        assertEquals(VoiceCommand.Clear, VoiceCommands.match("Gemini, clear."))
        assertNull(VoiceCommands.match("Clear."))
        assertNull(VoiceCommands.match("Pause"))
        assertNull(VoiceCommands.match("Gemini is a constellation"))
    }

    @Test
    fun `leaves dictation alone`() {
        assertNull(VoiceCommands.match("At the store."))
        assertNull(VoiceCommands.match("Up to you"))
        assertNull(VoiceCommands.match("Add a new line"))
        assertNull(VoiceCommands.match(""))
    }
}
