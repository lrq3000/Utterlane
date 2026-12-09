package io.github.lrq3000.utterlane.onboarding

import android.app.ActivityManager
import androidx.lifecycle.ViewModelStore
import io.github.lrq3000.utterlane.UtterlaneApp
import io.github.lrq3000.utterlane.asr.ModelCatalog
import io.github.lrq3000.utterlane.settings.MemoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = UtterlaneApp::class, sdk = [36])
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
class OnboardingModelSelectionTest {
    private val app get() = RuntimeEnvironment.getApplication() as UtterlaneApp
    private val repository = OnboardingRepository(MemoryStore())
    private val gib = 1L shl 30

    @After fun stopAppWork() {
        app.applicationScope.cancel()
    }

    @Test fun freshSetupPreselectsTheModelForReportedRam() = runBlocking {
        val cases = listOf(
            gib to "parakeet-redux-q2_0",
            gib + 1 to "parakeet-ultra-q4_k",
            2 * gib to "parakeet-ultra-q4_k",
            2 * gib + 1 to "parakeet-ultra-q8_0",
            0L to "parakeet-ultra-q8_0"
        )
        for ((ram, expectedId) in cases) {
            repository.update { OnboardingProgress() }
            assertTrue(repository.prepareAutomaticLaunch(existingConfiguration = false))
            val state = initialize(ram)
            assertEquals("First model at $ram bytes", expectedId, state.device.models.first().id)
            assertEquals("Recommended model at $ram bytes", expectedId.takeIf { ram > 0 }, state.recommendedId)
            assertEquals("Selected model at $ram bytes", expectedId, state.choice?.id)
            assertEquals("Saved model at $ram bytes", expectedId, repository.progress.first().modelId)
        }
    }

    @Test fun savedAndCurrentSelectionsTakePrecedenceOverRam() = runBlocking {
        repository.update { OnboardingProgress(initialized = true, modelId = "parakeet-ultra-q4_k") }
        val resumed = initialize(2 * gib + 1)
        assertEquals("parakeet-ultra-q8_0", resumed.recommendedId)
        assertEquals("parakeet-ultra-q8_0", resumed.device.models.first().id)
        assertEquals("parakeet-ultra-q4_k", resumed.choice?.id)

        val selected = ModelCatalog.find("parakeet-redux-q8_0")
        app.modelManager.select(selected)
        repository.update { OnboardingProgress(initialized = true, completed = true, modelId = "parakeet-ultra-q8_0") }
        val replay = initialize(gib, replay = true)
        assertEquals("parakeet-redux-q2_0", replay.recommendedId)
        assertEquals(selected.id, replay.choice?.id)

        repository.update { OnboardingProgress(initialized = true, completed = true) }
        val completed = initialize(gib)
        assertEquals("parakeet-redux-q2_0", completed.recommendedId)
        assertEquals(selected.id, completed.choice?.id)

        val unknownRam = initialize(0, replay = true)
        assertNull(unknownRam.recommendedId)
        assertEquals(selected.id, unknownRam.device.selectedModelId)
        assertEquals(selected.id, unknownRam.choice?.id)
        assertEquals(listOf(
            "parakeet-redux-q8_0", "parakeet-redux-q2_0", "parakeet-redux-tq1-q8-native",
            "parakeet-ultra-q8_0", "parakeet-ultra-q4_k", "parakeet-v3"
        ), unknownRam.device.models.map { it.id })
    }

    private suspend fun initialize(ram: Long, replay: Boolean = false): OnboardingUiState = withContext(Dispatchers.Main) {
        shadowOf(app.getSystemService(ActivityManager::class.java))
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = ram })
        // One process reads RAM once, so a test that simulates several devices must
        // clear that single read between iterations.
        io.github.lrq3000.utterlane.util.DeviceMemory.resetForTest()
        val store = ViewModelStore()
        val model = OnboardingViewModel(AppOnboardingServices(app), repository, app::getString)
        store.put("model-selection-test", model)
        try {
            model.initialize(replay)
            withTimeout(5_000) { model.state.first { it.ready && !it.busy } }
        } finally {
            store.clear()
        }
    }
}
