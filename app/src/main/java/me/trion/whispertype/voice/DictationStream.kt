package me.trion.whispertype.voice

/** A dictation session that takes microphone PCM and reports text while it is still listening. */
interface DictationStream {
    /** Called on the recorder thread; [pcm] is reused by the caller. */
    fun accept(pcm: ByteArray, length: Int)

    /** Stop listening: decode what is left and lock it in. */
    fun finish()

    /** Abandon the session; nothing more is reported. */
    fun cancel()

    /** The user edited the text: keep what is shown and start over with what is said next. */
    fun breakStream() = Unit
}
