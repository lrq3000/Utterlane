package io.github.lrq3000.utterlane.asr

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

/**
 * Ready-state detection: presence is a size question, readiness is a digest
 * question. A same-sized corrupt file must never be reported as ready.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class ModelReadinessTest {
    private val context = RuntimeEnvironment.getApplication()
    private val manager = ModelManager(context, slot = ModelSlot(
        DiarizationModel.quants, DiarizationModel.Q4_K, ModelSlotPreference.SPEAKER))

    private fun bytes(count: Int) = ByteArray(count) { index -> (index * 31 + 7).toByte() }

    private fun model(content: ByteArray, declared: Long = content.size.toLong(),
        digest: String? = sha256(content)) = ModelDefinition(
        "readiness-${System.nanoTime()}", "Readiness fixture", ModelBackend.CRISP,
        listOf(ModelArtifact("https://example.invalid/model.gguf", "model.gguf", declared, digest)))

    private fun sha256(content: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }

    private fun write(model: ModelDefinition, content: ByteArray) {
        val directory = manager.directory(model)
        directory.mkdirs()
        File(directory, "model.gguf").writeBytes(content)
    }

    @Test fun missingFilesAreNotInstalled() = runBlocking {
        val model = model(bytes(64))
        assertFalse(manager.isInstalled(model))
        assertFalse(manager.verifyInstalled(model))
    }

    @Test fun aMatchingSizeIsDownloadedButNotYetVerified() = runBlocking {
        // What the cheap probe can say: the exact bytes are on disk.
        val content = bytes(64)
        val model = model(content, digest = "0".repeat(64))
        write(model, content)
        assertTrue(manager.isInstalled(model))
        // What only the digest can say: these bytes are not the published artifact.
        assertFalse(manager.verifyInstalled(model))
    }

    @Test fun aVerifiedFileBecomesReady() = runBlocking {
        val content = bytes(128)
        val model = model(content)
        write(model, content)
        assertTrue(manager.isInstalled(model))
        assertTrue(manager.verifyInstalled(model))
        // The digest cache is keyed by size and mtime, so a second check is cheap.
        assertTrue(manager.verifyInstalled(model))
    }

    @Test fun aTruncatedFileIsNotInstalled() = runBlocking {
        val content = bytes(128)
        val model = model(content)
        write(model, content.copyOf(64))
        assertFalse(manager.isInstalled(model))
        assertFalse(manager.verifyInstalled(model))
    }

    @Test fun aSameSizedSubstitutionIsRejected() = runBlocking {
        val original = bytes(128)
        val model = model(original)
        val tampered = original.copyOf().also { it[0] = (it[0] + 1).toByte() }
        write(model, tampered)
        assertTrue(manager.isInstalled(model))
        assertFalse(manager.verifyInstalled(model))
    }

    @Test fun replacingAFileInvalidatesCachedVerification() = runBlocking {
        val content = bytes(128)
        val model = model(content)
        write(model, content)
        assertTrue(manager.verifyInstalled(model))
        // Same length, different bytes and a newer mtime: the cache must not hide it.
        val tampered = content.copyOf().also { it[7] = (it[7] + 3).toByte() }
        val file = File(manager.directory(model), "model.gguf")
        file.writeBytes(tampered)
        file.setLastModified(file.lastModified() + 2_000)
        assertFalse(manager.verifyInstalled(model))
    }

    @Test fun theActiveVariantIsWhatTheSlotReports() {
        // Before initialization the slot's automatic member is the active one.
        assertEquals(DiarizationModel.Q4_K.id, manager.selected.value.id)
        assertFalse(manager.isModelReady())
    }
}
