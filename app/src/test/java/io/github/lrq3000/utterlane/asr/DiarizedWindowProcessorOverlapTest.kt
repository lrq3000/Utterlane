package io.github.lrq3000.utterlane.asr

import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Option A: speaker inference overlaps ASR, but optional labels never delay text.
 *
 * Every blocking fixture bounds its own wait so a regression that pushes inline
 * fails an assertion instead of hanging the suite.
 */
class DiarizedWindowProcessorOverlapTest {
    private fun window(index: Int, final: Boolean = false, samples: Int = 16000): AudioWindow {
        val start = index.toLong() * samples
        return AudioWindow(ShortArray(samples) { (100 + index).toShort() }, start, start, start + samples, final)
    }

    private class CountingBackend(private val words: List<String>) : RecognitionBackend {
        val calls = AtomicInteger()
        override fun transcribeWindow(samples: ShortArray): WindowResult {
            val index = calls.getAndIncrement()
            return WindowResult(arrayOf(" ${words.getOrElse(index) { "word$index" }}"), floatArrayOf(0f))
        }
        override fun close() {}
    }

    /** Proves submission happens before recognition: ASR waits for the push to start. */
    private class GatedBackend(private val started: CountDownLatch, private val word: String = "word",
                               private val afterStart: (() -> Unit)? = null) : RecognitionBackend {
        val calls = AtomicInteger()
        override fun transcribeWindow(samples: ShortArray): WindowResult {
            calls.incrementAndGet()
            assertTrue("speaker push did not start before ASR", started.await(2, TimeUnit.SECONDS))
            afterStart?.invoke()
            return WindowResult(arrayOf(" $word"), floatArrayOf(0f))
        }
        override fun close() {}
    }

    private class BlockingStream(private val blockFirst: Int = Int.MAX_VALUE,
                                 private val frames: Boolean = true) : SpeakerProbabilityStream {
        val pushStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        private val firstDone = CountDownLatch(1)
        val pushes = AtomicInteger()
        val fed = AtomicInteger()
        val sizes = Collections.synchronizedList(mutableListOf<Int>())
        private val toBlock = AtomicInteger(blockFirst)
        override fun push(samples: ShortArray, final: Boolean): FloatArray {
            val ordinal = pushes.incrementAndGet()
            sizes += samples.size
            pushStarted.countDown()
            if (toBlock.getAndDecrement() > 0) release.await(2, TimeUnit.SECONDS)
            fed.addAndGet(samples.size)
            if (ordinal == 1) firstDone.countDown()
            return if (frames) FloatArray(samples.size / 160 * 8) { if (it % 8 == 0) .95f else .01f } else floatArrayOf()
        }
        fun awaitFirstPush() = firstDone.await(2, TimeUnit.SECONDS)
        override fun close() { closed.countDown() }
    }

    private class ImmediateStream : SpeakerProbabilityStream {
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        override fun push(samples: ShortArray, final: Boolean): FloatArray {
            started.countDown()
            return try {
                FloatArray(samples.size / 160 * 8) { if (it % 8 == 0) .95f else .01f }
            } finally { finished.countDown() }
        }
        override fun close() {}
    }

    private class BlockingFinalStream : SpeakerProbabilityStream {
        val finalStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        override fun push(samples: ShortArray, final: Boolean): FloatArray {
            if (final) {
                finalStarted.countDown()
                release.await(2, TimeUnit.SECONDS)
                return floatArrayOf()
            }
            // Deliberately short of this window's tail, so only the final native
            // drain could label it.
            return FloatArray(90 * 8) { if (it % 8 == 0) .95f else .01f }
        }
        override fun close() { closed.countDown() }
    }

    private class RecordingStream : SpeakerProbabilityStream {
        val sizes = Collections.synchronizedList(mutableListOf<Int>())
        val firstSamples = Collections.synchronizedList(mutableListOf<Short>())
        override fun push(samples: ShortArray, final: Boolean): FloatArray {
            sizes += samples.size
            if (samples.isNotEmpty()) firstSamples += samples.first()
            return FloatArray(samples.size / 160 * 8) { if (it % 8 == 0) .95f else .01f }
        }
        override fun close() {}
    }

    @Test fun speakerPushStartsBeforeAsrAndAHangingPushDoesNotBlockText() {
        val stream = BlockingStream(blockFirst = 1, frames = false)
        val backend = GatedBackend(stream.pushStarted)
        val processor = DiarizedWindowProcessor(backend, stream, 0)
        try {
            val started = System.nanoTime()
            val spans = processor.process(window(0, final = true))
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(listOf(SpeechSpan("word", -1)), spans)
            assertEquals(1, backend.calls.get())
            assertTrue("text waited too long for optional labels: ${elapsedMs}ms", elapsedMs < 3_000)
        } finally {
            stream.release.countDown()
            processor.close()
        }
    }

    @Test fun pushThatFinishesDuringAsrLabelsTheWindowWithoutASecondDecode() {
        val stream = ImmediateStream()
        val backend = GatedBackend(stream.started, afterStart = {
            assertTrue("label push did not finish during ASR", stream.finished.await(2, TimeUnit.SECONDS))
        })
        val processor = DiarizedWindowProcessor(backend, stream, 0)
        try {
            assertEquals(listOf(SpeechSpan("word", 0)), processor.process(window(0, final = true)))
            assertEquals(1, backend.calls.get())
        } finally { processor.close() }
    }

    @Test fun timedOutWindowStaysUnknownAndTheNextWindowUsesTheRecoveredStream() {
        val stream = BlockingStream(blockFirst = 1)
        val backend = CountingBackend(listOf("one", "two"))
        val processor = DiarizedWindowProcessor(backend, stream, 0)
        try {
            assertEquals(listOf(SpeechSpan("one", -1)), processor.process(window(0)))
            stream.release.countDown()
            assertTrue("first label push never completed", stream.awaitFirstPush())
            assertEquals(listOf(SpeechSpan("two", 0)), processor.process(window(1, final = true)))
            assertEquals(2, backend.calls.get())
            assertEquals(listOf(16000, 16000), stream.sizes)
        } finally {
            stream.release.countDown()
            processor.close()
        }
    }

    @Test fun speakerFailureKeepsEveryWordAndStopsFurtherPushes() {
        val stream = object : SpeakerProbabilityStream {
            val pushes = AtomicInteger()
            override fun push(samples: ShortArray, final: Boolean): FloatArray {
                pushes.incrementAndGet()
                throw IllegalStateException("native speaker failed")
            }
            override fun close() {}
        }
        var failures = 0
        val backend = CountingBackend(listOf("first", "second"))
        val processor = DiarizedWindowProcessor(backend, stream, 0, onSpeakerFailure = { failures++ })
        try {
            assertEquals(listOf(SpeechSpan("first", SpeechSpan.UNLABELED)), processor.process(window(0)))
            assertEquals(1, failures)
            assertEquals(listOf(SpeechSpan("second", SpeechSpan.UNLABELED)), processor.process(window(1, final = true)))
            assertEquals("A failed label model must not be retried", 1, failures)
            assertEquals(1, stream.pushes.get())
            assertEquals(2, backend.calls.get())
        } finally { processor.close() }
    }

    @Test fun backlogIsBoundedAndShedsLabelsWithoutSheddingWords() {
        val stream = BlockingStream(blockFirst = Int.MAX_VALUE, frames = false)
        var failures = 0
        val backend = CountingBackend(listOf("one", "two", "three"))
        val processor = DiarizedWindowProcessor(backend, stream, 0, onSpeakerFailure = { failures++ })
        try {
            assertEquals(listOf(SpeechSpan("one", -1)), processor.process(window(0)))
            assertEquals(listOf(SpeechSpan("two", -1)), processor.process(window(1)))
            assertEquals(listOf(SpeechSpan("three", SpeechSpan.UNLABELED)), processor.process(window(2, final = true)))
            assertTrue("one running plus one buffered push at most", stream.pushes.get() <= 2)
            assertEquals(3, backend.calls.get())
            assertTrue("backlog shedding must be reported as a label failure", failures >= 1)
        } finally {
            stream.release.countDown()
            processor.close()
        }
    }

    @Test fun finishIsBoundedWhenTheFinalNativeDrainHangs() {
        val stream = BlockingFinalStream()
        val backend = object : RecognitionBackend {
            val calls = AtomicInteger()
            override fun transcribeWindow(samples: ShortArray): WindowResult {
                calls.incrementAndGet()
                return WindowResult(arrayOf(" tail"), floatArrayOf(0.95f))
            }
            override fun close() {}
        }
        val processor = DiarizedWindowProcessor(backend, stream, 0)
        try {
            assertTrue(processor.process(window(0)).isEmpty())
            val started = System.nanoTime()
            val spans = processor.finish()
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(listOf(SpeechSpan("tail", -1)), spans)
            assertTrue("finish waited too long for the final drain: ${elapsedMs}ms", elapsedMs < 1_500)
            assertTrue(stream.finalStarted.await(2, TimeUnit.SECONDS))
        } finally {
            stream.release.countDown()
            processor.close()
        }
    }

    @Test fun closeReturnsPromptlyWhileThePushHangsAndClosesAfterRelease() {
        val stream = BlockingStream(blockFirst = 1, frames = false)
        val processor = DiarizedWindowProcessor(CountingBackend(listOf("word")), stream, 0)
        try {
            assertEquals(listOf(SpeechSpan("word", -1)), processor.process(window(0, final = true)))
            val started = System.nanoTime()
            processor.close()
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("close joined a hanging native push: ${elapsedMs}ms", elapsedMs < 1_000)
            assertEquals("native stream closed while its push still owns it", 1L, stream.closed.count)
            stream.release.countDown()
            assertTrue("close never ran after the push returned", stream.closed.await(2, TimeUnit.SECONDS))
        } finally {
            stream.release.countDown()
            processor.close()
        }
    }

    @Test fun pcmIsFedExactlyOnceInOrderWithAsyncPushes() {
        val stream = RecordingStream()
        val processor = DiarizedWindowProcessor(CountingBackend(listOf("w0", "w1", "w2")), stream, 0)
        try {
            processor.process(window(0))
            processor.process(window(1))
            processor.process(window(2, final = true))
            assertEquals(listOf(16000, 16000, 16000), stream.sizes)
            assertEquals(listOf(100.toShort(), 101.toShort(), 102.toShort()), stream.firstSamples)
        } finally { processor.close() }
    }
}
