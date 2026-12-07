package io.github.lrq3000.utterlane.asr

import android.app.Application
import io.github.lrq3000.utterlane.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class ReduxSelectionTest {
    @Test fun anImplicitUltraInstallationKeepsItsOfflineModelOnUpgrade() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val ultra = ModelCatalog.find("parakeet-ultra-q8_0")
        val directory = ModelManager(context).directory(ultra).apply { assertTrue(mkdirs()) }
        RandomAccessFile(directory.resolve("model.gguf"), "rw").use { it.setLength(674342400L) }

        val reopened = ModelManager(context)
        reopened.initializeSelection()
        assertEquals(ultra, reopened.selected.value)
        assertEquals(ModelManager.DownloadState.Ready, reopened.downloadState.value)
    }

    @Test fun anExplicitTq1ChoiceSurvivesReopening() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val modelManager = ModelManager(context)
        val tq1 = ModelCatalog.find("parakeet-redux-tq1-q8-native")
        modelManager.initializeSelection()
        assertEquals("parakeet-ultra-q8_0", modelManager.selected.value.id)
        assertEquals("parakeet-ultra-q8_0", SettingsRepository(context).selectedModelId.first())
        modelManager.select(tq1)
        val reopened = ModelManager(context)
        reopened.initializeSelection()
        assertEquals(tq1, reopened.selected.value)
    }

    @Test fun deletingOnlyQ2LeavesTq1AndUserWorkUntouched() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val manager = ModelManager(context, slot = ModelSlot(
            listOf(ModelCatalog.REDUX_Q2), ModelCatalog.REDUX_Q2, ModelSlotPreference.SPEECH))
        val tq1File = manager.directory(ModelCatalog.REDUX_TERNARY).resolve("model.gguf")
        assertTrue(tq1File.parentFile!!.mkdirs())
        tq1File.writeText("pre-existing TQ1 model")
        val recording = File(context.filesDir, "recording.json").apply { writeText("saved audio reference") }
        val transcript = File(context.filesDir, "transcript.txt").apply { writeText("saved words") }

        assertNotEquals(tq1File.parentFile, manager.directory())
        manager.directory().apply { assertTrue(mkdirs()) }.resolve("model.gguf").writeText("Q2 model")
        manager.deleteModel()
        assertFalse(manager.directory().exists())
        assertEquals("pre-existing TQ1 model", tq1File.readText())
        assertEquals("saved audio reference", recording.readText())
        assertEquals("saved words", transcript.readText())
    }
}
