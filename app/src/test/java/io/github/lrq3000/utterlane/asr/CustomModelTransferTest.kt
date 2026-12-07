package io.github.lrq3000.utterlane.asr

import android.app.Application
import io.github.lrq3000.utterlane.hub.HubFile
import io.github.lrq3000.utterlane.hub.HubImportPolicy
import io.github.lrq3000.utterlane.hub.HubRepository
import io.github.lrq3000.utterlane.settings.MemoryStore
import io.github.lrq3000.utterlane.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

/**
 * Import gates on the download path itself: a repository file whose architecture
 * is unsupported, or whose bytes do not match the published digest, must leave no
 * installed file and must never become active.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class CustomModelTransferTest {
    private val context = RuntimeEnvironment.getApplication()
    private val settings = SettingsRepository(MemoryStore())

    private fun digestOf(content: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }

    /** Save a one-file repository catalog exactly as the Settings import would. */
    private fun group(content: ByteArray, declaredSha: String = digestOf(content)): CustomModelGroup {
        val repository = HubRepository("owner/repo", "Owner Repo", "cc-by-4.0", "abc",
            listOf(HubFile("Model.q6_k.gguf", content.size.toLong(), declaredSha)))
        val group = CustomModelGroup.create(repository, HubImportPolicy.select(repository))
        CustomModelGroup.save(context, group)
        return group
    }

    private fun manager(content: ByteArray): ModelManager {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(content.toResponseBody()).build()
        }.build()
        return ModelManager(context, client, settings = settings)
    }

    @Test fun aSupportedArchitectureIsInstalledAndRecorded() = runBlocking {
        val content = GgufFixture.write("parakeet")
        val model = group(content).models.single()
        val manager = manager(content)
        assertTrue(manager.install(model))
        assertTrue(manager.isInstalled(model))
        assertTrue(manager.verifyInstalled(model))
        // The isolated worker loads custom models by id, so the receipt must exist.
        val receipt = CustomModelManifest.load(context.filesDir, model.id)
        assertNotNull(receipt)
        assertEquals(model.id, receipt!!.id)
        assertEquals("model.gguf", receipt.primaryFile)
    }

    @Test fun anUnsupportedArchitectureIsRefusedAndLeavesNothingBehind() = runBlocking {
        val content = GgufFixture.write("llama")
        val model = group(content).models.single()
        val manager = manager(content)
        assertFalse(manager.install(model))
        val failure = manager.downloadState.value as ModelManager.DownloadState.Error
        assertEquals(ModelManager.ErrorType.ARCHITECTURE, failure.type)
        assertEquals("llama", failure.details)
        assertEquals(model.id, failure.targetId)
        assertFalse(manager.isInstalled(model))
        assertFalse(File(context.filesDir, model.relativeDirectory).exists())
        // The unusable checkpoint is reclaimed instead of occupying disk forever.
        assertFalse(File(context.filesDir, "models/.download-${model.id}").exists())
    }

    @Test fun aDigestMismatchIsRefusedBeforeEnabling() = runBlocking {
        val content = GgufFixture.write("parakeet")
        val model = group(content, declaredSha = "0".repeat(64)).models.single()
        val manager = manager(content)
        assertFalse(manager.install(model))
        val failure = manager.downloadState.value as ModelManager.DownloadState.Error
        assertEquals(ModelManager.ErrorType.CHECKSUM_MISMATCH, failure.type)
        assertFalse(manager.isInstalled(model))
        assertFalse(manager.isModelReady(model))
    }

    @Test fun aFileThatIsNotAGgufIsRefused() = runBlocking {
        val directory = File(context.cacheDir, "fixture").apply { mkdirs() }
        val content = GgufFixture.garbage(directory, "not-a-model.bin").readBytes()
        val model = group(content).models.single()
        val manager = manager(content)
        assertFalse(manager.install(model))
        val failure = manager.downloadState.value as ModelManager.DownloadState.Error
        assertEquals(ModelManager.ErrorType.ARCHITECTURE, failure.type)
        assertEquals("unreadable GGUF", failure.details)
        assertFalse(manager.isInstalled(model))
    }

    @Test fun installingDoesNotChangeTheSelectionUntilItIsVerified() = runBlocking {
        val content = GgufFixture.write("parakeet")
        val model = group(content).models.single()
        val manager = manager(content)
        val before = settings.selectedModelId.first()
        manager.install(model)
        // install() prepares bytes only; activate() is what persists a choice.
        assertEquals(before, settings.selectedModelId.first())
    }
}
