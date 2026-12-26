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

    @Volatile private var cancelled = false
    /** Counts streams started by an edit; text of an earlier one is dropped. */
    @Volatile private var epoch = 0
    /** The newest provisional decode asked for; older ones still waiting are skipped. */
    @Volatile private var newestPartial = 0

    // Used on the worker only: the last provisional decode, reused if the stream ends there.
    private var decodedKey: Pair<Int, Int>? = null
    private var decodedText = ""
    private var streamId = 0
    // Used on the worker only: texts of the full clips of one stream. Their audio no longer changes.
    private var clipStream = -1
    private val clipTexts = mutableListOf<String>()

    @Synchronized
    override fun accept(pcm: ByteArray, length: Int) {
        if (closed || cancelled) return
        val samples = FloatArray(length / 2) { i ->
            (((pcm[i * 2 + 1].toInt() shl 8) or (pcm[i * 2].toInt() and 0xFF)).toShort()) / 32768f
        }
        append(samples)
        detector.accept(samples)
        var ended = false
        while (detector.hasSegment()) {
            detector.pop()
            ended = true
        }
        val speaking = detector.isSpeechDetected()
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
            longPause -> closeStream()
            ended -> decodePartial()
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
        var tail = false
        while (detector.hasSegment()) {
            detector.pop()
            tail = true
        }
        if (tail || utteranceEnd > 0) closeStream()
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
    }

    private fun decodePartial() {
        val samples = audio.copyOf(size)
        val id = streamId
        val end = utteranceEnd
        val at = epoch
        val number = ++newestPartial
        worker.execute {
            if (cancelled || at != epoch || number != newestPartial) return@execute
            val text = decode(samples, id) ?: return@execute
            decodedKey = id to end
            decodedText = text
            if (!cancelled && at == epoch && text.isNotEmpty()) onText(text, false)
        }
    }

    /** Locks in the stream as one text and starts a new one. */
    private fun closeStream() {
        val samples = audio.copyOf(size)
        val id = streamId++
        // Silence after the last utterance adds nothing: the same key means the same words.
        val end = if (utteranceEnd > 0 && quiet > 0 || size == utteranceEnd) utteranceEnd else -1
        val at = epoch
        newestPartial++
        drop(size)
        utteranceEnd = 0
        quiet = 0
        worker.execute {
            if (cancelled || at != epoch) return@execute
            val text = if (decodedKey == id to end) decodedText else decode(samples, id) ?: return@execute
            if (!cancelled && at == epoch) onText(text, true)
        }
    }

    private fun decode(samples: FloatArray, id: Int): String? = try {
        if (id != clipStream) {
            clipStream = id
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
