package io.github.lrq3000.utterlane

import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lrq3000.utterlane.asr.ArtifactVerifier
import io.github.lrq3000.utterlane.asr.AudioWindow
import io.github.lrq3000.utterlane.asr.CrispParakeetBackend
import io.github.lrq3000.utterlane.asr.ModelCatalog
import io.github.lrq3000.utterlane.asr.ModelManager
import io.github.lrq3000.utterlane.asr.WindowText
import io.github.lrq3000.utterlane.settings.RuntimeOptions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Reuses the isolated JFK window and token oracle from redux-q2-bench at 38deb6ca. Use an isolated QA package for all methods. */
@RunWith(AndroidJUnit4::class)
class ReduxCoexistenceAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as UtterlaneApp
    private val fixtures get() = File(app.getExternalFilesDir(null), "redux-q2-qa")
    private val q2 get() = ModelCatalog.REDUX_Q2

    @Test fun explicitlySelectedQ2DownloadsAndVerifies(): Unit = runBlocking {
        app.modelManager.initializeSelection()
        app.modelManager.select(q2)
        assertEquals(q2, app.modelManager.selected.value)
        assertFalse("Use a fresh isolated QA install; a seeded model does not exercise the downloader", app.modelManager.directory(q2).exists())
        val started = SystemClock.elapsedRealtime()
        app.modelManager.downloadModel()
        assertEquals(ModelManager.DownloadState.Ready, app.modelManager.downloadState.value)
        val artifact = q2.artifacts.single()
        val file = app.modelManager.directory(q2).resolve(artifact.localName)
        assertTrue(ArtifactVerifier.valid(file, artifact))
        Log.i(TAG, "downloaded ${file.length()} bytes and independently verified SHA-256, elapsedMs=${SystemClock.elapsedRealtime() - started}")
    }

    @Test fun q2ReturnsExpected38TokenWindow(): Unit = runBlocking {
        val pcm = jfk()
        val artifact = q2.artifacts.single()
        val file = app.modelManager.directory(q2).resolve(artifact.localName)
        assertTrue("Install the verified Q2_0 fixture before testing", ArtifactVerifier.valid(file, artifact))
        CrispParakeetBackend(file.absolutePath, 4).use { backend ->
            val result = backend.transcribeWindow(pcm)
            assertEquals(38, result.tokens.size)
            assertEquals(result.tokens.size, result.timestamps.size)
            assertTrue(result.timestamps.all { it.isFinite() && it >= 0f })
            assertJfk(WindowText.select(result.tokens, result.timestamps, AudioWindow(pcm, 0, 0, pcm.size.toLong())))
        }
    }

    @Test fun switchModelsThroughTheAppWorker(): Unit = runBlocking {
        switchModels(RuntimeOptions(asrThreads = 4))
    }

    @Test fun switchModelsWithoutACutInTheJfkClip(): Unit = runBlocking {
        // Keep the entire fixture in one window to distinguish native decoding from word ownership at a window boundary.
        switchModels(RuntimeOptions(asrThreads = 4, asrWindowSeconds = 12.0, asrMinSeconds = 12.0,
            asrLeftContextSeconds = 0.0, asrRightContextSeconds = 0.0))
    }

    private suspend fun switchModels(options: RuntimeOptions) {
        val pcm = jfk()
        val manager = app.modelManager
        manager.initializeSelection()
        val previous = manager.selected.value
        val ids = InstrumentationRegistry.getArguments().getString("reduxModels")?.split(',')
            ?: listOf(q2.id, ModelCatalog.REDUX_TERNARY.id, q2.id, ModelCatalog.ULTRA_Q8.id, q2.id)
        try {
            for (id in ids) {
                val model = ModelCatalog.find(id)
                assertEquals(id, model.id)
                assertTrue("Install ${model.id} before running its switch check", manager.isModelReady(model))
                val started = SystemClock.elapsedRealtime()
                app.recognizerManager.selectModel(model)
                assertEquals(id, manager.selected.value.id)
                val session = app.recognizerManager.createSession(options)
                try {
                    session.accept(pcm)
                    session.finish()
                    assertJfk(checkNotNull(session.store.readForTransfer()))
                    Log.i(TAG, "first transcript after selection: model=$id appPid=${Process.myPid()} elapsedMs=${SystemClock.elapsedRealtime() - started}")
                } finally {
                    session.close()
                    session.store.dispose()
                }
                assertTrue("Switch must not remove model files", manager.isModelReady(model))
            }
        } finally {
            app.recognizerManager.selectModel(previous)
        }
    }

    private fun jfk(): ShortArray {
        val fixture = File(fixtures, "jfk.wav")
        val artifact = io.github.lrq3000.utterlane.asr.ModelArtifact(
            "", fixture.name, 352078, "59dfb9a4acb36fe2a2affc14bacbee2920ff435cb13cc314a08c13f66ba7860e"
        )
        assertTrue("Push the pinned 11-second JFK WAV to $fixture", ArtifactVerifier.valid(fixture, artifact))
        val wav = ByteBuffer.wrap(fixture.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        // Walk RIFF chunks: this pinned 16 kHz, mono, signed-16-bit fixture has metadata before its data.
        wav.position(12)
        while (wav.remaining() >= 8) {
            val id = ByteArray(4).also { wav.get(it) }.toString(Charsets.US_ASCII)
            val size = wav.int
            if (id == "data") {
                assertEquals(352000, size)
                return ShortArray(size / 2).also { wav.asShortBuffer().get(it) }
            }
            wav.position(wav.position() + size + (size and 1))
        }
        error("JFK fixture has no PCM data chunk")
    }

    private fun assertJfk(text: String) {
        val words = text.lowercase(Locale.ROOT).replace(Regex("[^a-z]+"), " ").trim()
        assertEquals(JFK_WORDS, words)
        Log.i(TAG, "JFK transcript: $text")
    }

    private companion object {
        const val TAG = "ReduxCoexistence"
        const val JFK_WORDS = "and so my fellow americans ask not what your country can do for you ask what you can do for your country"
    }
}
