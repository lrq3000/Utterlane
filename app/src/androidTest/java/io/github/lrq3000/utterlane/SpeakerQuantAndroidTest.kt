package io.github.lrq3000.utterlane

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lrq3000.utterlane.asr.DiarizationModel
import io.github.lrq3000.utterlane.asr.SpeakerModelRamp
import io.github.lrq3000.utterlane.util.DeviceMemory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Emulator check of the real speaker-quant path: RAM tier, catalog completeness,
 * a live download of one new quantization through the production URL, digest
 * verification, and the persisted explicit choice.
 *
 * This intentionally uses the network once (about 87 MB for q6_k); the readiness
 * and RAM assertions themselves never do.
 */
@RunWith(AndroidJUnit4::class)
class SpeakerQuantAndroidTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as UtterlaneApp

    private fun evidence(name: String, value: JSONObject) {
        val directory = File(app.getExternalFilesDir(null), "speaker-quant-runs").apply { mkdirs() }
        File(directory, "$name.json").writeText(value.toString(2))
    }

    @Test fun theAutomaticQuantFollowsDeviceRam() = runBlocking {
        val ram = DeviceMemory.totalBytes(app)
        val automatic = SpeakerModelRamp.modelForDevice(ram)
        val manager = app.diarizationModels
        manager.initializeSelection()
        // A choice persisted by an earlier batch must win until it is cleared, which
        // is exactly the override the card exposes.
        manager.useAutomaticSelection()
        assertNull("automatic selection must not persist an override", app.settingsRepository.speakerModelId.first())
        assertEquals("automatic quant for $ram bytes", automatic.id, manager.selected.value.id)
        assertEquals(11, DiarizationModel.quants.size)
        assertNull("q2_k failed the speaker-identity gate", DiarizationModel.find("nemotron-diarization-q2_k"))
        evidence("ram-tier", JSONObject()
            .put("total_mem_bytes", ram).put("nominal_ram", SpeakerModelRamp.describe(ram))
            .put("automatic_model", automatic.id)
            .put("selected_model", manager.selected.value.id)
            .put("explicit_preference", app.settingsRepository.speakerModelId.first() ?: JSONObject.NULL))
    }

    @Test fun theHubClientResolvesARealRepositoryCard() = runBlocking {
        // Live endpoint check for the emulator batch: no interceptor, real redirects.
        val repository = app.hub.repository("cstr/parakeet-ultra-GGUF")
        assertEquals("cstr/parakeet-ultra-GGUF", repository.id)
        assertEquals("cc-by-4.0", repository.license)
        val q8 = repository.files.first { it.name == "parakeet-ultra-q8_0.gguf" }
        assertEquals(674342400L, q8.bytes)
        assertEquals("ebf1186c3dc7e77f71877a5380a73e39d5c0aaf5cb55e65e56b077b1b2aacef1", q8.sha256)
        val selection = io.github.lrq3000.utterlane.hub.HubImportPolicy.select(repository)
        assertTrue(selection.canImport)
        assertTrue(selection.usable.any { it.name == "parakeet-ultra-q4_k.gguf" })
        evidence("hub-card", JSONObject()
            .put("repository", repository.id).put("license", repository.license ?: JSONObject.NULL)
            .put("revision", repository.revision).put("gguf_files", repository.files.size)
            .put("importable", selection.usable.size))
    }

    @Test fun aNewQuantDownloadsVerifiesAndBecomesActive() = runBlocking {
        val manager = app.diarizationModels
        manager.initializeSelection()
        val quant = DiarizationModel.Q6_K
        assertTrue("q6_k must be one of the added quants", quant.id in DiarizationModel.quants.map { it.id })
        if (!manager.isInstalled(quant)) {
            assertTrue("download and verification failed: ${manager.downloadState.value}", manager.activate(quant))
        } else {
            assertTrue(manager.activate(quant))
        }
        assertEquals(quant.id, manager.selected.value.id)
        assertTrue(manager.isInstalled(quant))
        assertTrue(manager.verifyInstalled(quant))
        assertEquals(quant.id, app.settingsRepository.speakerModelId.first())
        val file = File(manager.directory(quant), "model.gguf")
        assertEquals(quant.downloadBytes, file.length())
        evidence("quant-install", JSONObject()
            .put("model", quant.id).put("bytes", file.length())
            .put("sha256", quant.artifacts.single().sha256)
            .put("verified", true)
            .put("active", manager.selected.value.id)
            .put("explicit_preference", app.settingsRepository.speakerModelId.first() ?: JSONObject.NULL))
    }
}
