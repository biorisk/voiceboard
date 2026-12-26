package me.trion.whispertype.voice

import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService

/**
 * Live text from a model that only transcribes finished audio, with two pause
 * lengths (the pattern of go-transcribe):
 *
 * - after [detector] reports a pause of [shortPauseMs], everything said since
 *   the last long pause is transcribed again as one text and shown as
 *   provisional (final = false), so earlier words and punctuation can change;
 * - after [longPauseMs] without speech that text is locked in (final = true)
 *   and the next words start a new one.
 *
 * [shortPauseMs] is the detector's own minimum silence.
 *
 * A text can be any length. Audio longer than the model takes at once
 * ([maxClipMs]) is split at quiet points and the pieces are joined.
 *
 * A short utterance is also transcribed by itself. If that is a bare command
 * ([VoiceCommands]), the text before it is locked in and [onCommand] is told.
 */
class PauseTranscriber(
    private val detector: SpeechDetector,
    private val shortPauseMs: Long,
    private val longPauseMs: Long,
    private val maxClipMs: Long,
    private val transcribe: (FloatArray) -> String,
    private val worker: Executor,
    private val onText: (text: String, final: Boolean) -> Unit,
    private val onError: (String) -> Unit,
    private val onFinished: () -> Unit,
    private val onCommand: (VoiceCommand) -> Unit = {},
    private val sampleRate: Int = 16_000,
) : DictationStream {
    // Guarded by this: the audio of the current stream and where speech is in it.
    private var audio = FloatArray(sampleRate * 8)
    private var size = 0
    /** Length of the stream up to the last utterance that ended; 0 when none has. */
    private var utteranceEnd = 0
    /** Samples of silence since the last utterance ended. */
    private var quiet = 0L
    private var closed = false
    /** Where the first sample of [audio] is, counted from the start of the session. */
    private var origin = 0L
    /** Speech samples of the utterances that just ended. */
    private var spoken = 0

    @Volatile private var cancelled = false
    /** Counts streams started by an edit; text of an earlier one is dropped. */
    @Volatile private var epoch = 0
    /** The newest provisional decode asked for; older ones still waiting are skipped. */
    @Volatile private var newestPartial = 0

    // Used on the worker only.
    private var streamId = 0
    /** Audio before this position has been taken by a command. */
    private var taken = 0L
    /** Where a trigger word said by itself began, while its command may still follow. */
    private var triggerAt: Long? = null
    /** The last text transcribed, reused when the same words are asked for again. */
    private var decodedKey: Pair<Long, Long>? = null
    private var decodedText = ""
    /** The provisional text on screen and what it covers. */
    private var shownKey: Pair<Long, Long>? = null
    private var shownText = ""
    // The full clips of one text: their audio no longer changes.
    private var clipStart = -1L
    private val clipTexts = mutableListOf<String>()

    @Synchronized
    override fun accept(pcm: ByteArray, length: Int) {
        if (closed || cancelled) return
        val samples = FloatArray(length / 2) { i ->
            (((pcm[i * 2 + 1].toInt() shl 8) or (pcm[i * 2].toInt() and 0xFF)).toShort()) / 32768f
        }
        append(samples)
        detector.accept(samples)
        val ended = takeSegments()
        val speaking = detector.isSpeechDetected()
        val previousEnd = utteranceEnd
        if (ended) {
            utteranceEnd = size
            quiet = 0
        }
        if (speaking) {
            quiet = 0
        } else if (!ended && utteranceEnd > 0) {
            quiet += samples.size
        }
        val longPause = utteranceEnd > 0 && !speaking &&
            quiet >= (longPauseMs - shortPauseMs) * sampleRate / 1000
        when {
            longPause -> {
                if (ended) utteranceEnded(previousEnd, show = false)
                closeStream()
            }
            ended -> utteranceEnded(previousEnd)
            // Nothing said yet: keep only enough lead-in for a soft first syllable.
            utteranceEnd == 0 && !speaking && size > sampleRate -> drop(size - sampleRate)
        }
    }

    @Synchronized
    override fun breakStream() {
        if (closed || cancelled) return
        epoch++
        drop(size)
        utteranceEnd = 0
        quiet = 0
        detector.reset()
    }

    @Synchronized
    override fun finish() {
        if (closed || cancelled) return
        closed = true
        detector.flush()
        if (takeSegments()) {
            val previousEnd = utteranceEnd
            utteranceEnd = size
            utteranceEnded(previousEnd, show = false)
        }
        if (utteranceEnd > 0) closeStream()
        detector.release()
        worker.execute { if (!cancelled) onFinished() }
        (worker as? ExecutorService)?.shutdown()
    }

    @Synchronized
    override fun cancel() {
        cancelled = true
        if (!closed) {
            closed = true
            detector.release()
        }
        (worker as? ExecutorService)?.shutdown()
    }

    private fun append(samples: FloatArray) {
        if (size + samples.size > audio.size) audio = audio.copyOf(maxOf(audio.size * 2, size + samples.size))
        samples.copyInto(audio, size)
        size += samples.size
    }

    private fun drop(count: Int) {
        audio.copyInto(audio, 0, count, size)
        size -= count
        origin += count
    }

    private fun takeSegments(): Boolean {
        var ended = false
        spoken = 0
        while (detector.hasSegment()) {
            spoken += detector.takeSegment().size
            detector.pop()
            ended = true
        }
        return ended
    }

    /** An utterance from [previousEnd] to here has ended: see if it is a command, then show the text so far. */
    private fun utteranceEnded(previousEnd: Int, show: Boolean = true) {
        val samples = audio.copyOf(size)
        val start = origin
        val from = start + previousEnd
        val end = start + size
        val short = spoken <= MAX_COMMAND_MS * sampleRate / 1000
        val at = epoch
        val number = ++newestPartial
        worker.execute {
            if (cancelled || at != epoch) return@execute
            val trigger = triggerAt?.takeIf { it >= maxOf(start, taken) }
            triggerAt = null
            if (short) {
                var begins = from
                var command: VoiceCommand? = null
                if (trigger != null) {
                    // The trigger word, a pause, then the command.
                    val both = transcribed(samples, start, trigger, end) ?: return@execute
                    command = VoiceCommands.match(both)
                    if (command != null) begins = trigger
                }
                if (command == null) {
                    val alone = transcribed(samples, start, maxOf(from, taken), end) ?: return@execute
                    command = VoiceCommands.match(alone)
                    if (command == null && VoiceCommands.isTrigger(alone)) triggerAt = maxOf(from, taken)
                }
                if (command != null) {
                    // What was said before the command is final before the command does anything.
                    val begin = maxOf(start, taken)
                    val before = if (begins > begin) transcribed(samples, start, begin, begins) ?: return@execute else ""
                    taken = end
                    if (cancelled || at != epoch) return@execute
                    onText(before.trimEnd(',', '.', ';', ' '), true)
                    onCommand(command)
                    return@execute
                }
            }
            if (!show || number != newestPartial) return@execute
            val text = transcribed(samples, start, maxOf(start, taken), end) ?: return@execute
            if (!cancelled && at == epoch && text.isNotEmpty()) {
                shownKey = maxOf(start, taken) to end
                shownText = text
                onText(text, false)
            }
        }
    }

    /** Locks in the stream as one text and starts a new one. */
    private fun closeStream() {
        val samples = audio.copyOf(size)
        val start = origin
        // Silence after the last utterance adds nothing to the words.
        val spokenTo = start + utteranceEnd
        val end = if (utteranceEnd > 0 && quiet > 0) spokenTo else start + size
        val at = epoch
        newestPartial++
        drop(size)
        utteranceEnd = 0
        quiet = 0
        worker.execute {
            if (cancelled || at != epoch) return@execute
            val begin = maxOf(start, taken)
            // A command took everything that was said.
            if (begin >= end) return@execute
            val text = transcribed(samples, start, begin, end) ?: return@execute
            if (!cancelled && at == epoch) onText(text, true)
        }
    }

    /** The text of [samples], which start at [start], from position [begin] to [end]. */
    private fun transcribed(samples: FloatArray, start: Long, begin: Long, end: Long): String? {
        val key = begin to end
        if (key == decodedKey) return decodedText
        if (key == shownKey) return shownText
        val part = samples.copyOfRange((begin - start).toInt(), minOf(end - start, samples.size.toLong()).toInt())
        val text = decode(part, begin) ?: return null
        decodedKey = key
        decodedText = text
        return text
    }

    private fun decode(samples: FloatArray, begin: Long): String? = try {
        if (begin != clipStart) {
            clipStart = begin
            clipTexts.clear()
        }
        val limit = (maxClipMs * sampleRate / 1000).toInt()
        var from = 0
        var clip = 0
        while (samples.size - from > limit) {
            val cut = quietCut(samples, from, limit)
            if (clip == clipTexts.size) clipTexts += transcribe(samples.copyOfRange(from, cut)).trim()
            from = cut
            clip++
        }
        val last = transcribe(if (from == 0) samples else samples.copyOfRange(from, samples.size)).trim()
        joinTranscriptSegments(clipTexts.take(clip) + last)
    } catch (e: Exception) {
        if (!cancelled) onError(e.message ?: "Transcription failed")
        null
    }

    private companion object {
        /** Longer speech than this is never a command, so it is not transcribed by itself. */
        const val MAX_COMMAND_MS = 3_000
    }

    /** The middle of the quietest 100 ms in the last seventh of the clip that starts at [from]. */
    private fun quietCut(samples: FloatArray, from: Int, limit: Int): Int {
        val window = maxOf(1, limit / 350)
        var cut = from + limit
        var quietest = Double.MAX_VALUE
        var start = from + limit - limit / 7
        while (start + window <= from + limit) {
            var energy = 0.0
            for (i in start until start + window) energy += samples[i].toDouble() * samples[i]
            if (energy < quietest) {
                quietest = energy
                cut = start + (window + 1) / 2
            }
            start += window
        }
        return cut
    }
}
