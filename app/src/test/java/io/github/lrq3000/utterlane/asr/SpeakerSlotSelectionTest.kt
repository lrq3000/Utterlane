package io.github.lrq3000.utterlane.asr

import android.app.Application
import io.github.lrq3000.utterlane.settings.MemoryStore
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

/**
 * The speaker slot: the automatic (RAM) variant applies until the user picks one,
 * an explicit choice survives a process restart and overrides RAM afterwards, and
 * a variant that is no longer offered degrades to the automatic choice.
 *
 * Settings live in an in-memory store: each test needs a fresh preference file, and
 * DataStore's file replacement is not portable to the Windows JVM test host.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class SpeakerSlotSelectionTest {
    private val context = RuntimeEnvironment.getApplication()
    private val settings = SettingsRepository(MemoryStore())
    private val q3 = DiarizationModel.Q3_K
    private val q6 = DiarizationModel.Q6_K

    private fun slot(automatic: ModelDefinition = q3) =
        ModelSlot(DiarizationModel.quants, automatic, ModelSlotPreference.SPEAKER)

    private fun manager(automatic: ModelDefinition = q3) =
        ModelManager(context, slot = slot(automatic), settings = settings)

    private fun install(model: ModelDefinition) {
        val directory = manager().directory(model)
        directory.mkdirs()
        assertTrue(directory.isDirectory)
        RandomAccessFile(File(directory, "model.gguf"), "rw").use { it.setLength(model.downloadBytes) }
    }

    @Test fun nothingStoredMeansTheAutomaticVariantApplies() = runBlocking {
        val manager = manager()
        manager.initializeSelection()
        assertEquals(q3.id, manager.selected.value.id)
        assertNull(settings.speakerModelId.first())
    }

    @Test fun anExplicitChoiceOverridesTheAutomaticVariant() = runBlocking {
        val manager = manager()
        manager.initializeSelection()
        manager.select(q6)
        assertEquals(q6.id, manager.selected.value.id)
        assertEquals(q6.id, settings.speakerModelId.first())

        // A different device capacity keeps the user's decision.
        val reopened = manager(automatic = DiarizationModel.Q5_K)
        reopened.initializeSelection()
        assertEquals(q6.id, reopened.selected.value.id)
    }

    @Test fun theAutomaticChoiceIsRestoredOnRequest() = runBlocking {
        val manager = manager()
        manager.initializeSelection()
        manager.select(q6)
        manager.useAutomaticSelection()
        assertEquals(q3.id, manager.selected.value.id)
        assertNull(settings.speakerModelId.first())
    }

    @Test fun aStoredIdThatIsNoLongerOfferedDegradesToAutomatic() = runBlocking {
        settings.setSpeakerModelId("nemotron-diarization-q2_k")
        val manager = manager()
        manager.initializeSelection()
        assertEquals(q3.id, manager.selected.value.id)
    }

    @Test fun aVariantOutsideTheSlotIsRejected() = runBlocking {
        val manager = manager()
        manager.initializeSelection()
        try {
            manager.select(ModelCatalog.ULTRA_Q8)
            fail("the speaker slot must not accept a speech model")
        } catch (_: IllegalStateException) {
            // Expected: ids outside the slot are not installable there.
        }
        assertEquals(q3.id, manager.selected.value.id)
    }

    @Test fun deletingTheActiveVariantReturnsToTheAutomaticChoice() = runBlocking {
        install(q6)
        val manager = manager()
        manager.initializeSelection()
        manager.select(q6)
        assertTrue(manager.isModelReady(q6))
        manager.deleteVariant(q6)
        assertFalse(manager.isModelReady(q6))
        assertEquals(q3.id, manager.selected.value.id)
        assertNull(settings.speakerModelId.first())
    }

    @Test fun selectingAnotherVariantKeepsTheInstalledFile() = runBlocking {
        install(q3)
        install(q6)
        val manager = manager()
        manager.initializeSelection()
        manager.select(q6)
        assertEquals(q6.id, manager.selected.value.id)
        // The previous variant stays downloaded: switching back costs no transfer.
        assertTrue(manager.isInstalled(q3))
        assertTrue(manager.isInstalled(q6))
    }

    @Test fun deletingOneVariantDoesNotTouchAnother() = runBlocking {
        install(q6)
        val manager = manager()
        manager.initializeSelection()
        manager.deleteVariant(q6)
        assertFalse(manager.isInstalled(q6))
        // Only that directory goes away; the shared models root remains valid.
        assertTrue(File(context.filesDir, "models").isDirectory)
    }
}
