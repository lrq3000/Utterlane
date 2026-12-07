package io.github.lrq3000.utterlane.asr

import android.content.Context
import java.io.File
import java.util.Properties

/**
 * Directory-safe model id for one repository variant.
 *
 * `CustomModelManifest.identity` only accepts `[a-zA-Z0-9-]`, and the id becomes a
 * directory name, so `q4_0` must become `q4-0` here. Collisions are rejected when
 * the catalog is loaded instead of letting two quants share one install path.
 */
private fun derivedId(groupId: String, quant: String): String =
    "$groupId-" + quant.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }
        .joinToString("").trim('-').take(30).ifBlank { "file" }

/**
 * One file of a user-added Hugging Face repository.
 *
 * [url] and [sha256] are recorded from the repository card at import time, so
 * readiness, the dropdown and the download URL keep working with no network.
 */
data class CustomModelQuant(
    val quant: String,
    val fileName: String,
    val bytes: Long,
    val sha256: String,
    val url: String,
) {
    init {
        require(CustomModelGroup.validQuant(quant))
        require(fileName.isNotBlank() && fileName.length <= 200)
        require(bytes > 0)
        require(CustomModelGroup.SHA256.matches(sha256))
        require(url.startsWith("https://"))
    }
}

/**
 * A repository added from Settings, stored as one group with one quant per GGUF
 * file. Group membership is a persisted record, not a property of what happens to
 * be downloaded: a user can remove one variant and still see the rest, offline.
 *
 * Each variant installs into its own `models/<modelId>` directory as
 * `model.gguf` plus a v1 [CustomModelManifest] receipt, which is exactly what the
 * isolated recognition worker already knows how to load.
 */
data class CustomModelGroup(
    val id: String,
    val repository: String,
    val title: String,
    val license: String?,
    val revision: String,
    val selectedQuant: String?,
    val quants: List<CustomModelQuant>,
) {
    /**
     * Stable list identity: the selector keys its remembered state and its
     * verification effect on this value, so a computed getter would restart both
     * on every recomposition.
     */
    val models: List<ModelDefinition> = quants.map { model(it) }

    fun model(quant: CustomModelQuant): ModelDefinition = ModelDefinition(
        modelId(quant.quant),
        "$title · ${quant.quant.uppercase()}",
        ModelBackend.CRISP,
        listOf(ModelArtifact(quant.url, "model.gguf", quant.bytes, quant.sha256)),
        license = license.orEmpty()
    )

    fun modelId(quantSlug: String): String = derivedId(id, quantSlug)

    fun quantOf(model: ModelDefinition): CustomModelQuant? =
        quants.firstOrNull { modelId(it.quant) == model.id }

    companion object {
        internal val SHA256 = Regex("[a-f0-9]{64}")
        private val ID = Regex("custom-[a-z0-9-]{1,60}")
        private val QUANT = Regex("[a-z0-9][a-z0-9._-]{0,30}")
        private const val VERSION = "2"
        private const val DIRECTORY = "groups"
        private const val MANIFEST = ".properties"

        /** Upper bounds also enforced by the Hub preview; kept here as a save-time guard. */
        const val MAX_FILES = 16
        const val MAX_TOTAL_BYTES = 8L * 1024 * 1024 * 1024
        const val MAX_FILE_BYTES = 3L * 1024 * 1024 * 1024

        internal fun validQuant(value: String): Boolean = QUANT.matches(value)

        /**
         * Display/quant key derived from the published file name: the stem without
         * its `.gguf` suffix. Kept exactly as published (lowercase) so the label
         * matches what the repository lists.
         */
        fun slug(fileName: String): String = fileName.substringBeforeLast('.', fileName).lowercase()
            .replace(Regex("[^a-z0-9._-]"), "-").trim('-', '.').take(30).ifBlank { "file" }

        fun newId(): String = "custom-" + java.util.UUID.randomUUID().toString()
            .lowercase().replace("-", "").take(24)

        private fun directory(context: Context) = File(File(context.filesDir, "models"), DIRECTORY)

        fun loadAll(context: Context): List<CustomModelGroup> {
            val files = directory(context).listFiles { file -> file.isFile && file.name.endsWith(MANIFEST) }.orEmpty()
            return files.mapNotNull { load(it) }.sortedBy { it.title.lowercase() }
        }

        fun find(context: Context, modelId: String): CustomModelGroup? =
            loadAll(context).firstOrNull { group -> group.quants.any { group.modelId(it.quant) == modelId } }

        private fun load(file: File): CustomModelGroup? = try {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            require(props.getProperty("version") == VERSION)
            val id = props.getProperty("id").orEmpty().also { require(ID.matches(it)) }
            val repository = props.getProperty("repository").orEmpty()
            require(repository.isNotBlank() && repository.length <= 200)
            val title = props.getProperty("title").orEmpty().ifBlank { repository }
            val revision = props.getProperty("revision").orEmpty().ifBlank { "main" }
            val count = props.getProperty("count").orEmpty().toInt().also { require(it in 1..MAX_FILES) }
            val quants = (0 until count).map { index ->
                CustomModelQuant(
                    quant = props.getProperty("$index.quant").orEmpty(),
                    fileName = props.getProperty("$index.file").orEmpty(),
                    bytes = props.getProperty("$index.size").orEmpty().toLong(),
                    sha256 = props.getProperty("$index.sha256").orEmpty(),
                    url = props.getProperty("$index.url").orEmpty()
                )
            }
            require(quants.map { it.quant }.toSet().size == count)
            // Derived directory names must also be unique, or two quants would
            // share one install location.
            require(quants.map { derivedId(id, it.quant) }.toSet().size == count)
            require(quants.sumOf { it.bytes } <= MAX_TOTAL_BYTES)
            require(quants.all { it.bytes <= MAX_FILE_BYTES })
            CustomModelGroup(id, repository, title, props.getProperty("license")?.takeIf { it.isNotBlank() },
                revision, props.getProperty("selected")?.takeIf { value -> quants.any { it.quant == value } }, quants)
        } catch (_: Exception) {
            // A partially written or hand-edited record fails closed: the group
            // simply does not exist rather than offering an unverifiable file.
            null
        }

        fun save(context: Context, group: CustomModelGroup) {
            require(ID.matches(group.id) && group.quants.size in 1..MAX_FILES)
            val properties = Properties().apply {
                setProperty("version", VERSION)
                setProperty("id", group.id)
                setProperty("repository", group.repository)
                setProperty("title", group.title)
                group.license?.let { setProperty("license", it) }
                setProperty("revision", group.revision)
                setProperty("count", group.quants.size.toString())
                group.selectedQuant?.let { setProperty("selected", it) }
                group.quants.forEachIndexed { index, quant ->
                    setProperty("$index.quant", quant.quant)
                    setProperty("$index.file", quant.fileName)
                    setProperty("$index.size", quant.bytes.toString())
                    setProperty("$index.sha256", quant.sha256)
                    setProperty("$index.url", quant.url)
                }
            }
            val directory = directory(context)
            check(directory.mkdirs() || directory.isDirectory) { "Cannot create model catalog directory" }
            val staging = File(directory, ".${group.id}.tmp")
            staging.outputStream().use { properties.store(it, "Utterlane user-added model catalog") }
            java.nio.file.Files.move(staging.toPath(), File(directory, group.id + MANIFEST).toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }

        /** Record which variant the user last enabled, without touching any file. */
        fun markSelected(context: Context, group: CustomModelGroup, modelId: String) {
            val quant = group.quants.firstOrNull { group.modelId(it.quant) == modelId } ?: return
            if (group.selectedQuant == quant.quant) return
            save(context, group.copy(selectedQuant = quant.quant))
        }

        /**
         * Turn a resolved repository card into the catalog we persist.
         *
         * Only files that passed [io.github.lrq3000.utterlane.hub.HubImportPolicy]
         * are stored, each with the digest and the revision-pinned URL it was
         * advertised with, so the card keeps working offline and keeps verifying.
         */
        fun create(
            repository: io.github.lrq3000.utterlane.hub.HubRepository,
            selection: io.github.lrq3000.utterlane.hub.HubSelection,
            id: String = newId(),
        ): CustomModelGroup {
            require(selection.usable.isNotEmpty())
            val quants = selection.usable.map { file ->
                CustomModelQuant(
                    quant = slug(file.name),
                    fileName = file.name,
                    bytes = file.bytes,
                    sha256 = requireNotNull(file.sha256) { "Unverified file cannot be imported" },
                    url = io.github.lrq3000.utterlane.hub.HubUrl.resolveUrl(repository.id, repository.revision, file.name)
                )
            }
            return CustomModelGroup(
                id = id,
                repository = repository.id,
                title = repository.title,
                license = repository.license,
                revision = repository.revision,
                selectedQuant = quants.firstOrNull()?.quant,
                quants = quants
            )
        }

        /**
         * Remove a group's variants and its record. Only directories derived from
         * this group's id are touched; native catalog directories have stable ids
         * that never start with a `custom-` group id.
         */
        fun remove(context: Context, group: CustomModelGroup) {
            val models = File(context.filesDir, "models")
            group.quants.forEach { quant ->
                val id = group.modelId(quant.quant)
                require(id.startsWith("${group.id}-"))
                File(models, id).deleteRecursively()
                File(models, ".download-$id").deleteRecursively()
            }
            File(directory(context), group.id + MANIFEST).delete()
        }
    }
}
