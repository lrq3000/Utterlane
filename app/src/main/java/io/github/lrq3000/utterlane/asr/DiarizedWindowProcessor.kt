package io.github.lrq3000.utterlane.asr

import io.github.lrq3000.utterlane.settings.RuntimeOptions
import java.io.Closeable
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

interface SpeakerProbabilityStream : Closeable {
    fun push(samples: ShortArray, final: Boolean): FloatArray
}

/** Per-recording state. ASR may re-read overlap; the speaker cache must never do so. */
class DiarizedWindowProcessor(
    private val backend: RecognitionBackend,
    private val stream: SpeakerProbabilityStream,
    private val count: Int,
    private val textOnly: Boolean = false,
    private val options: RuntimeOptions = RuntimeOptions(),
    private val onSpeakerFailure: (Throwable) -> Unit = {}
) : Closeable {
    init { require(count in 0..8); options.requireValid() }

    private companion object {
        /** Text waits at most this long for optional labels before unresolved words become Unknown. */
        const val LABEL_WAIT_MS = 250L
        /** One running push plus one buffered window; more would grow memory with the recording. */
        const val PUSH_BACKLOG = 1
    }

    // Catch-up merges ALREADY complete steps; drain continues until less than
    // ONE base step remains. Increasing its cap must not add artificial latency
    // or enlarge the pending-word lifetime in proportion to the batch factor.
    private val nativeLagMs = when (options.diarizationMode) {
        "low_latency" -> (9 + 4) * 80
        "ultra_low_latency" -> (3 + 1) * 80
        else -> (6 + 2) * 80
    }
    private val paddingMs = maxOf(options.alignmentToleranceMs, options.unknownBridgeMs, options.speakerConfirmationMs)
    private val historyMs = maxOf(paddingMs, 2 * options.unknownBridgeMs)
    private val waitSamples = (nativeLagMs + options.labelLookaheadMs + paddingMs + 20) * 16L
    // Retain the pending word's entire (possibly untimed) window, its wait budget,
    // and one incoming IPC window. This is independent of recording duration.
    private val timeline = SpeakerTimeline(count, ((2 * 192000 + waitSamples + historyMs * 16L + 319) / 160).toInt(), options)
    private val pending = ArrayDeque<WindowText.Word>()
    private var pendingCharacters = 0
    private var origin: Long? = null
    private var fed = 0L
    private var finished = false
    @Volatile private var closed = false
    private var previous = -1
    private var speakerBypassed = false

    // Optional labels run on their own thread so a slow or hung native push
    // cannot hold the text path. The caller applies outcomes in submission
    // order; no other field below is touched by the push thread.
    private val pushes = ArrayDeque<PendingPush>()
    private val activePushes = AtomicInteger()
    private val pushExecutor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(PUSH_BACKLOG),
        ThreadFactory { runnable -> Thread(runnable, "utterlane-speaker-labels").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )

    /** Returns only when the window's text is safe to publish, with or without its labels. */
    fun process(absolute: AudioWindow): List<SpeechSpan> {
        check(!finished && !closed)
        // The first window can follow an unlabeled interval. Native frames are relative to this run's first sample, not to the start of the recording.
        val base = origin ?: absolute.startSample.also { origin = it }
        val window = if (base == 0L) absolute else absolute.copy(startSample = absolute.startSample - base,
            ownedStart = absolute.ownedStart - base, ownedEnd = absolute.ownedEnd - base)
        val end = window.startSample + window.samples.size
        require(window.samples.size <= 192000 && window.startSample <= fed && fed <= end &&
            window.ownedStart >= window.startSample && window.ownedEnd <= end)
        // Match Off's ASR input: built-in models use overlap; custom models
        // decode disjoint ownership once. Their times are relative to this
        // sliced PCM, so its absolute origin must move with the slice too.
        val recognitionWindow = if (textOnly) window.copy(
            samples = window.samples.copyOfRange((window.ownedStart - window.startSample).toInt(),
                (window.ownedEnd - window.startSample).toInt()),
            startSample = window.ownedStart
        ) else window
        // Start the optional label model before ASR. Both natives are independent
        // handles, and text must not inherit the speaker model's queueing delay.
        var labelPush: Future<PushOutcome>? = null
        if (count != 1 && !speakerBypassed) {
            applyCompletedPushes()
            val keepFrom = minOf(pending.peekFirst()?.start ?: window.startSample, window.startSample) - historyMs * 16L
            timeline.discardBefore(keepFrom.coerceAtLeast(0))
            val fresh = window.samples.copyOfRange((fed - window.startSample).toInt(), window.samples.size)
            labelPush = submitPush(fresh, window.isFinal, window.ownedEnd)
        }
        val result = backend.transcribeWindow(recognitionWindow.samples)
        val words = when {
            textOnly && result.text != null -> WindowText.alignRawText(result, recognitionWindow, options) ?: rawText(result, recognitionWindow)
            WindowText.hasTimings(result) -> WindowText.ownedWords(result.tokens, result.timestamps, recognitionWindow, result.ends, options = options)
            else -> rawText(result, recognitionWindow)
        }
        val output = SpanCollector()
        fed = end
        finished = window.isFinal
        applyCompletedPushes()
        val labelsOnTime = awaitPush(labelPush)
        applyCompletedPushes()
        drain(output)
        val lastText = words.indexOfLast { it.text.isNotBlank() }
        val separator = StringBuilder()
        var firstText = true
        for ((index, original) in words.withIndex()) {
            if (index > lastText) break
            // Ownership has already been selected. Retain whitespace-only
            // groups as separators on the following owned text, so they cannot
            // disappear as blank spans or change a lexical group's ownership.
            if (original.text.isBlank()) { separator.append(original.text); continue }
            var text = separator.append(original.text).toString()
            separator.setLength(0)
            if (firstText) { text = text.trimStart(); firstText = false }
            if (index == lastText) text = text.trimEnd()
            val word = original.copy(text = text)
            // Bound pathological metadata density too, independently of duration.
            while (pending.isNotEmpty() && (pending.size >= 8192 || pendingCharacters + word.text.length > 262144)) {
                emit(pending.removeFirst(), output, forceUnknown = true)
            }
            pending.addLast(word)
            pendingCharacters += word.text.length
            if (pendingCharacters > 262144) emit(pending.removeFirst(), output, forceUnknown = true)
        }
        drain(output)
        // A missed label deadline may not retain already-recognized words. The
        // speaker stream keeps its exact-once audio; later windows can still be
        // labelled once it catches up.
        if (!labelsOnTime) forceUnresolved(output)
        return speakerResult(output)
    }

    /** Drain native lookahead and pending text without ever invoking ASR again. */
    fun finish(): List<SpeechSpan> {
        if (finished || closed) return emptyList()
        applyCompletedPushes()
        // An exact zero-right-context boundary was already recognized by accept().
        // No audio is retained or replayed: the native cache owns its bounded tail.
        var labelPush: Future<PushOutcome>? = null
        if (count != 1 && !speakerBypassed) labelPush = submitPush(ShortArray(0), final = true, endSample = fed)
        finished = true
        val labelsOnTime = awaitPush(labelPush)
        applyCompletedPushes()
        val output = SpanCollector()
        drain(output)
        if (!labelsOnTime) forceUnresolved(output)
        return speakerResult(output)
    }

    /**
     * Submit one exact-once PCM slice to the label thread. The executor queue is
     * bounded; a full or rejected queue sheds labels, never the text path.
     */
    private fun submitPush(samples: ShortArray, final: Boolean, endSample: Long): Future<PushOutcome>? {
        if (closed || speakerBypassed) return null
        if (pushes.size > PUSH_BACKLOG) {
            bypass(IllegalStateException("Speaker label backlog exceeded"))
            return null
        }
        activePushes.incrementAndGet()
        val future = try {
            pushExecutor.submit(Callable<PushOutcome> {
                try {
                    if (closed) PushOutcome.Cancelled
                    else PushOutcome.Probabilities(stream.push(samples, final))
                } catch (failure: Throwable) {
                    if (failure is CancellationException || closed) PushOutcome.Cancelled
                    else if (failure !is Exception && failure !is LinkageError) throw failure
                    else PushOutcome.Failure(failure)
                } finally {
                    activePushes.decrementAndGet()
                }
            })
        } catch (_: RejectedExecutionException) {
            activePushes.decrementAndGet()
            bypass(IllegalStateException("Speaker label backlog exceeded"))
            return null
        }
        pushes.addLast(PendingPush(endSample, final, future))
        return future
    }

    /** Apply only completed pushes, in submission order, on the text thread. */
    private fun applyCompletedPushes() {
        while (true) {
            val head = pushes.peekFirst() ?: return
            if (!head.future.isDone) return
            pushes.removeFirst()
            if (speakerBypassed) continue
            val outcome = try {
                head.future.get()
            } catch (_: CancellationException) {
                continue
            } catch (failure: ExecutionException) {
                bypass(failure.cause ?: failure)
                continue
            }
            when (outcome) {
                is PushOutcome.Probabilities -> try {
                    timeline.append(outcome.values)
                    // Only the documented centered-FFT tail may inherit the last frame.
                    // Larger final shortfalls remain Unknown, while all text still flushes.
                    if (head.final && head.endSample - timeline.endSample in 0..256) timeline.finishAt(head.endSample)
                } catch (failure: Throwable) {
                    if (failure is CancellationException || (failure !is Exception && failure !is LinkageError)) throw failure
                    bypass(failure)
                }
                is PushOutcome.Failure -> bypass(outcome.error)
                PushOutcome.Cancelled -> Unit
            }
        }
    }

    /** Wait only for this window's optional labels, and only for a bounded time. */
    private fun awaitPush(push: Future<PushOutcome>?): Boolean {
        if (push == null || push.isDone) return true
        return try {
            push.get(LABEL_WAIT_MS, TimeUnit.MILLISECONDS)
            true
        } catch (_: TimeoutException) {
            false
        } catch (_: CancellationException) {
            true
        } catch (_: ExecutionException) {
            true // The outcome is handled by applyCompletedPushes.
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun bypass(error: Throwable) {
        if (speakerBypassed) return
        speakerBypassed = true
        while (pushes.isNotEmpty()) pushes.removeFirst().future.cancel(false)
        onSpeakerFailure(error)
    }

    /** Force only the words whose label deadline was missed; text order is unchanged. */
    private fun forceUnresolved(output: SpanCollector) {
        while (pending.isNotEmpty()) emit(pending.removeFirst(), output, forceUnknown = true)
    }

    private fun speakerResult(output: SpanCollector): List<SpeechSpan> = output.finish().let {
        if (speakerBypassed && it.isEmpty()) listOf(SpeechSpan("", SpeechSpan.UNLABELED)) else it
    }

    private fun rawText(result: WindowResult, window: AudioWindow): List<WindowText.Word> =
        result.text?.takeIf { it.isNotBlank() }?.let {
            listOf(WindowText.Word(it, window.startSample, window.startSample + window.samples.size, coarse = true))
        }.orEmpty()

    private fun drain(output: SpanCollector) {
        while (pending.isNotEmpty()) {
            if (speakerBypassed) {
                emit(pending.removeFirst(), output)
                continue
            }
            val word = checkNotNull(pending.peekFirst())
            val horizonReady = count == 1 || timeline.endSample >= word.end +
                maxOf(options.labelLookaheadMs, paddingMs) * 16L
            val labelReady = timeline.endSample >= word.end + options.labelLookaheadMs * 16L
            // Committed probabilities inside the word cannot be changed by
            // later input. Only undecided intervals need the longer horizon
            // for alignment, gap bridging, or initial-speech backfill.
            val directSpeaker = if (!finished && !horizonReady && labelReady) {
                if (word.text.none { it.isLetterOrDigit() }) previous
                else timeline.speakerDuring(word.start, word.end, previous, word.coarse, allowFallback = false)
            } else -1
            val ready = horizonReady || directSpeaker >= 0
            val expired = fed - word.end >= waitSamples
            if (!finished && !ready && !expired) break // Never wait for future input inside this call.
            emit(pending.removeFirst(), output, forceUnknown = !ready && !finished, directSpeaker = directSpeaker)
        }
    }

    private fun emit(word: WindowText.Word, output: SpanCollector, forceUnknown: Boolean = false, directSpeaker: Int = -1) {
        pendingCharacters -= word.text.length
        val speaker = when {
            speakerBypassed -> SpeechSpan.UNLABELED
            count == 1 -> 0
            // Punctuation follows the last owned lexical speaker. Its ASR
            // timestamp still controls text ownership, not a new voice label.
            word.text.none { it.isLetterOrDigit() } -> previous
            forceUnknown || word.end > timeline.endSample -> -1
            directSpeaker >= 0 -> directSpeaker
            else -> timeline.speakerDuring(word.start, word.end, previous, word.coarse)
        }
        previous = speaker
        // Preserve internal ASR whitespace (dictionary rules can depend on it).
        // Only an original audio-window boundary is normalized above. A delayed
        // tail can start a callback mid-window: its leading separator still
        // belongs to the recognizer and may be part of a multi-word correction.
        output.append(word.text, speaker)
    }

    /** Linear accumulation even for dense timestamp arrays in a single callback. */
    private class SpanCollector {
        private val spans = mutableListOf<SpeechSpan>()
        private val text = StringBuilder()
        private var speaker = -1

        fun append(value: String, next: Int) {
            if (value.isBlank()) return
            if (next != speaker) flush()
            speaker = next
            if (text.isNotEmpty() && !text.last().isWhitespace() && !value.first().isWhitespace()) text.append(' ')
            text.append(value)
        }

        private fun flush() {
            if (text.isNotEmpty()) spans += SpeechSpan(text.toString(), speaker)
            text.setLength(0)
        }

        fun finish(): List<SpeechSpan> { flush(); return spans }
    }

    private class PendingPush(val endSample: Long, val final: Boolean, val future: Future<PushOutcome>)

    private sealed class PushOutcome {
        class Probabilities(val values: FloatArray) : PushOutcome()
        class Failure(val error: Throwable) : PushOutcome()
        object Cancelled : PushOutcome()
    }

    override fun close() {
        if (closed) return
        closed = true
        pending.clear()
        pendingCharacters = 0
        while (pushes.isNotEmpty()) pushes.removeFirst().future.cancel(false)
        if (activePushes.get() > 0) {
            // The native stream is owned by its push thread. Queue the close so
            // a hung JNI call is never closed concurrently; process teardown
            // reclaims a truly stuck worker.
            try { pushExecutor.execute { stream.close() } } catch (_: RejectedExecutionException) { }
            pushExecutor.shutdown()
        } else {
            try { stream.close() } finally { pushExecutor.shutdownNow() }
        }
    }
}
