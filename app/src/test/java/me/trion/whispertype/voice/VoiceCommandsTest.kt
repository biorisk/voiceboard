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
    fun `leaves dictation alone`() {
        assertNull(VoiceCommands.match("At the store."))
        assertNull(VoiceCommands.match("Up to you"))
        assertNull(VoiceCommands.match("Add a new line"))
        assertNull(VoiceCommands.match(""))
    }
}
