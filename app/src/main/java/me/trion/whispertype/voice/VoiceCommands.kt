package me.trion.whispertype.voice

/** What a bare command does. */
sealed class VoiceCommand {
    /** Typed as it is, joined to the words on both sides. */
    data class Symbol(val text: String) : VoiceCommand()

    /** Attached to the word before. [ends] marks take the place of a period or comma already there. */
    data class Punctuation(val text: String, val ends: Boolean = false) : VoiceCommand()

    object NewLine : VoiceCommand()

    /** The keyboard's Enter key, which may send or search. */
    object Enter : VoiceCommand()

    object Space : VoiceCommand()

    object Undo : VoiceCommand()

    /** Asked of the text field itself, as its own menu would. */
    data class Edit(val action: Action) : VoiceCommand()

    enum class Action { SELECT_ALL, COPY, CUT, PASTE }

    data class Press(val key: Key, val count: Int = 1) : VoiceCommand()

    enum class Key { BACKSPACE, LEFT, RIGHT, UP, DOWN, HOME, END }
}

/**
 * Bare commands, as in go-transcribe: they count only when the phrase is all of
 * what was said between two pauses.
 */
object VoiceCommands {
    private val symbols = mapOf(
        "ampersand" to "&", "arrow" to "->", "asterisk" to "*", "at" to "@",
        "back slash" to "\\", "backslash" to "\\", "back tick" to "`", "backtick" to "`",
        "caret" to "^", "close brace" to "}", "close bracket" to "]", "dollar" to "$",
        "double quote" to "\"", "equals" to " = ", "greater than" to ">", "hash" to "#",
        "less than" to "<", "minus" to "-", "open brace" to "{", "open bracket" to "[",
        "percent" to "%", "pipe" to "|", "plus" to "+", "single quote" to "'",
        "slash" to "/", "tilde" to "~", "underscore" to "_",
    )

    private val phrases: Map<String, VoiceCommand> = symbols.mapValues { VoiceCommand.Symbol(it.value) } + mapOf(
        "period" to VoiceCommand.Punctuation(".", ends = true),
        "comma" to VoiceCommand.Punctuation(",", ends = true),
        "question mark" to VoiceCommand.Punctuation("?", ends = true),
        "exclamation mark" to VoiceCommand.Punctuation("!", ends = true),
        "exclamation point" to VoiceCommand.Punctuation("!", ends = true),
        "colon" to VoiceCommand.Punctuation(":", ends = true),
        "semicolon" to VoiceCommand.Punctuation(";", ends = true),
        "semi colon" to VoiceCommand.Punctuation(";", ends = true),
        "dash" to VoiceCommand.Punctuation("-"),
        "hyphen" to VoiceCommand.Punctuation("-"),
        "quote" to VoiceCommand.Punctuation("\""),
        "open paren" to VoiceCommand.Punctuation("("),
        "open parenthesis" to VoiceCommand.Punctuation("("),
        "close paren" to VoiceCommand.Punctuation(")"),
        "close parenthesis" to VoiceCommand.Punctuation(")"),
        "new line" to VoiceCommand.NewLine,
        "newline" to VoiceCommand.NewLine,
        "enter" to VoiceCommand.Enter,
        "press enter" to VoiceCommand.Enter,
        "hit enter" to VoiceCommand.Enter,
        "space" to VoiceCommand.Space,
        "undo" to VoiceCommand.Undo,
        "select all" to VoiceCommand.Edit(VoiceCommand.Action.SELECT_ALL),
        "copy" to VoiceCommand.Edit(VoiceCommand.Action.COPY),
        "cut" to VoiceCommand.Edit(VoiceCommand.Action.CUT),
        "paste" to VoiceCommand.Edit(VoiceCommand.Action.PASTE),
        "home" to VoiceCommand.Press(VoiceCommand.Key.HOME),
        "end" to VoiceCommand.Press(VoiceCommand.Key.END),
    )

    /** These may be followed by a number below 100: how many times. */
    private val counted = mapOf(
        "backspace" to VoiceCommand.Key.BACKSPACE,
        "back space" to VoiceCommand.Key.BACKSPACE,
        "left" to VoiceCommand.Key.LEFT,
        "right" to VoiceCommand.Key.RIGHT,
        "up" to VoiceCommand.Key.UP,
        "down" to VoiceCommand.Key.DOWN,
    )

    private val units = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    /** The command that [text], a whole utterance, is; null for dictation. */
    fun match(text: String): VoiceCommand? {
        val words = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return written(text.trim())
        val said = words.joinToString(" ")
        phrases[said]?.let { return it }
        counted[said]?.let { return VoiceCommand.Press(it) }
        for ((phrase, key) in counted) {
            if (!said.startsWith("$phrase ")) continue
            val count = number(said.removePrefix("$phrase ").split(" ")) ?: continue
            if (count in 1..99) return VoiceCommand.Press(key, count)
        }
        return null
    }

    /** The recognizer sometimes writes the mark instead of its name. */
    private fun written(mark: String): VoiceCommand? = if (mark.isEmpty()) null else phrases.values.firstOrNull {
        (it is VoiceCommand.Symbol && it.text.trim() == mark) || (it is VoiceCommand.Punctuation && it.text == mark)
    }

    private fun number(words: List<String>): Int? {
        if (words.size == 1) {
            words[0].toIntOrNull()?.let { return it }
            units.indexOf(words[0]).takeIf { it >= 0 }?.let { return it }
        }
        val ten = tens.indexOf(words[0]).takeIf { it >= 0 } ?: return null
        val value = 10 * (ten + 2)
        return when (words.size) {
            1 -> value
            2 -> units.indexOf(words[1]).takeIf { it in 1..9 }?.let { value + it }
            else -> null
        }
    }
}
