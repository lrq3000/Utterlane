package io.github.lrq3000.utterlane.asr

import android.app.Application
import io.github.lrq3000.utterlane.hub.HubFile
import io.github.lrq3000.utterlane.hub.HubImportPolicy
import io.github.lrq3000.utterlane.hub.HubRepository
import io.github.lrq3000.utterlane.settings.MemoryStore
import io.github.lrq3000.utterlane.settings.SettingsRepository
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
 * A repository catalog is persisted with its names, sizes, digests and URLs, so
 * the card keeps answering "what can I install?" and "is it ready?" with no
 * network, in a later process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class CustomModelGroupTest {
    private val context = RuntimeEnvironment.getApplication()
    private val content = ByteArray(96) { (it * 13 + 5).toByte() }
    private val digest = MessageDigest.getInstance("SHA-256").digest(content)
        .joinToString("") { "%02x".format(it) }

    private fun repository(vararg names: String) = HubRepository(
        "owner/parakeet-gguf", "Owner Parakeet GGUF", "cc-by-4.0", "c0ffee",
        names.map { HubFile(it, content.size.toLong(), digest) }
    )

    private fun group() = CustomModelGroup.create(
        repository("Model.q4_k.gguf", "Model.q8_0.gguf"),
        HubImportPolicy.select(repository("Model.q4_k.gguf", "Model.q8_0.gguf"))
    )

    private fun install(group: CustomModelGroup, index: Int) {
        val model = group.models[index]
        val directory = File(context.filesDir, model.relativeDirectory)
        directory.mkdirs()
        File(directory, "model.gguf").writeBytes(content)
    }

    @Test fun theCatalogSurvivesARestartWithEverythingNeededOffline() {
        val saved = group()
        CustomModelGroup.save(context, saved)

        val loaded = CustomModelGroup.loadAll(context).single()
        assertEquals(saved.id, loaded.id)
        assertEquals("owner/parakeet-gguf", loaded.repository)
        assertEquals("Owner Parakeet GGUF", loaded.title)
        assertEquals("cc-by-4.0", loaded.license)
        assertEquals("c0ffee", loaded.revision)
        assertEquals(listOf("model.q4_k", "model.q8_0"), loaded.quants.map { it.quant })
        assertEquals(listOf("Model.q4_k.gguf", "Model.q8_0.gguf"), loaded.quants.map { it.fileName })

        val model = loaded.models.first()
        assertEquals("custom-", model.id.take(7))
        assertEquals("model.gguf", model.artifacts.single().localName)
        assertEquals(content.size.toLong(), model.downloadBytes)
        assertEquals(digest, model.artifacts.single().sha256)
        assertEquals("https://huggingface.co/owner/parakeet-gguf/resolve/c0ffee/Model.q4_k.gguf",
            model.artifacts.single().url)
        assertTrue(model.isCustom)
    }

    @Test fun readinessIsComputedFromThePersistedSizesAndDigests() = runBlocking {
        val group = group()
        CustomModelGroup.save(context, group)
        install(group, 0)
        val manager = ModelManager(context, settings = SettingsRepository(MemoryStore()))
        manager.initializeSelection()

        val installed = group.models[0]
        val missing = group.models[1]
        assertTrue(manager.customModels.value.any { it.id == installed.id })
        assertTrue(manager.isInstalled(installed))
        assertTrue(manager.verifyInstalled(installed))
        assertFalse(manager.isInstalled(missing))

        // A same-sized substitute is present but not verified: it must not read as ready.
        File(context.filesDir, missing.relativeDirectory).mkdirs()
        File(context.filesDir, missing.relativeDirectory + "/model.gguf").writeBytes(ByteArray(content.size) { 9 })
        assertTrue(manager.isInstalled(missing))
        assertFalse(manager.verifyInstalled(missing))
    }

    @Test fun removingAGroupLeavesNativeAndOtherUserModelsUntouched() = runBlocking {
        val group = group()
        CustomModelGroup.save(context, group)
        install(group, 0)
        val nativeDirectory = File(context.filesDir, ModelCatalog.ULTRA_Q8.relativeDirectory).apply { mkdirs() }
        File(nativeDirectory, "model.gguf").writeBytes(byteArrayOf(1, 2, 3))

        val manager = ModelManager(context, settings = SettingsRepository(MemoryStore()))
        manager.initializeSelection()
        manager.removeGroup(group)

        assertTrue(CustomModelGroup.loadAll(context).isEmpty())
        assertFalse(File(context.filesDir, group.models[0].relativeDirectory).exists())
        assertFalse(File(context.filesDir, group.models[1].relativeDirectory).exists())
        assertTrue(nativeDirectory.resolve("model.gguf").isFile)
        assertTrue(manager.groups.value.isEmpty())
        assertTrue(manager.customModels.value.none { it.id in group.models.map { model -> model.id } })
    }

    @Test fun anUnknownModelIdDoesNotBelongToAGroup() {
        val saved = group()
        CustomModelGroup.save(context, saved)
        assertNull(CustomModelGroup.find(context, "custom-unknown-q4-k"))
        assertNull(CustomModelGroup.find(context, ModelCatalog.ULTRA_Q8.id))
        assertNotNull(CustomModelGroup.find(context, saved.models.first().id))
    }

    @Test fun aDamagedRecordFailsClosed() {
        val saved = group()
        CustomModelGroup.save(context, saved)
        val record = File(context.filesDir, "models/groups/${saved.id}.properties")
        record.writeText(record.readText().replace("version=2", "version=99"))
        assertTrue(CustomModelGroup.loadAll(context).isEmpty())
    }

    @Test fun aQuantWithoutADigestCannotBePersisted() {
        val repository = HubRepository("o/r", "R", null, "abc",
            listOf(HubFile("m.gguf", 10, null)))
        val selection = HubImportPolicy.select(repository)
        // The policy refuses the file, so nothing remains to import.
        assertFalse(selection.canImport)
        try {
            CustomModelGroup.create(repository, selection)
            fail("an unverifiable file must not be persisted")
        } catch (_: IllegalArgumentException) {
            // Expected: create() requires a non-empty verified selection.
        }
    }

    @Test fun selectingAVariantUpdatesTheRecordedChoice() = runBlocking {
        val group = group()
        CustomModelGroup.save(context, group)
        val manager = ModelManager(context, settings = SettingsRepository(MemoryStore()))
        manager.initializeSelection()
        manager.select(group.models[1])
        val reloaded = CustomModelGroup.loadAll(context).single()
        assertEquals("model.q8_0", reloaded.selectedQuant)
    }
}
