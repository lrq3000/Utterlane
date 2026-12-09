package io.github.lrq3000.utterlane.asr

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import io.github.lrq3000.utterlane.settings.RuntimeOptions
import io.github.lrq3000.utterlane.settings.SettingsRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** Catalog-based private storage. Only verified, fully published artifacts are loadable. */
class ModelManager(
    private val context: Context,
    private val client: OkHttpClient? = null,
    private val slot: ModelSlot? = null,
    // Injectable so unit tests never open the process-wide DataStore file.
    private val settings: SettingsRepository = SettingsRepository(context),
) {
    companion object {
        private const val TAG = "ModelManager"

        internal fun clientForDownload(client: OkHttpClient, options: RuntimeOptions): OkHttpClient {
            options.requireValid()
            // Clone configuration, not infrastructure: keep injected interceptors,
            // dispatcher, connection pool and cancellation behavior for all artifacts.
            return client.newBuilder()
                .connectTimeout(options.downloadConnectSeconds, TimeUnit.SECONDS)
                .readTimeout(options.downloadReadSeconds, TimeUnit.SECONDS)
                .build()
        }

        @OptIn(InternalCoroutinesApi::class)
        internal suspend fun openDownload(call: Call, publish: (Call) -> Unit = {}): DownloadBody {
            val owner = currentCoroutineContext()
            // A normal completion callback runs too late: the IO coroutine cannot
            // complete until a body read unblocks. Observe the *cancelling* phase,
            // capturing this call before publication and handling already-cancelled
            // owners immediately. Never resolve activeCall from the callback.
            val cancellation = owner[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
                if (cause != null) call.cancel()
            }
            var response: Response? = null
            try {
                owner.ensureActive()
                publish(call)
                owner.ensureActive()
                val opened = awaitHeaders(call)
                response = opened
                owner.ensureActive()
                val body = opened.body ?: error("Empty model response")
                return DownloadBody(opened, body.byteStream(), cancellation)
            } catch (failure: Throwable) {
                try { response?.close() } finally { cancellation?.dispose() }
                throw failure
            }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun awaitHeaders(call: Call): Response = suspendCancellableCoroutine { continuation ->
            // Call.cancel interrupts sockets, not arbitrary OS DNS resolvers.
            // Suspend the owner while OkHttp resolves; retain openDownload's
            // owner hook after delivery to protect subsequent blocking body reads.
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) = continuation.resumeWithException(error)
                override fun onResponse(call: Call, response: Response) {
                    // A cancelled owner may never receive the successful callback.
                    continuation.resume(response, onCancellation = { response.close() })
                }
            })
        }
    }

    internal class DownloadBody(private val response: Response, input: InputStream, private val cancellation: DisposableHandle?) :
        java.io.FilterInputStream(input) {
        val code: Int get() = response.code
        fun header(name: String): String? = response.header(name)
        override fun close() {
            // Receiving headers only transfers ownership to the body; keep cancellation armed through the final read.
            try { response.close() } finally { cancellation?.dispose() }
        }
    }
    enum class ErrorType { NETWORK, CHECKSUM_MISMATCH, MISSING_FILE, FOLDER_ACCESS, STORAGE, ARCHITECTURE, UNKNOWN }
    sealed class DownloadState {
        data object NotStarted : DownloadState()
        // [targetId] attributes a transfer to one dropdown entry: a variant is
        // downloaded before it becomes the active selection, so the card cannot
        // infer the target from `selected`.
        data class Downloading(val progress: Int, val connecting: Boolean = false, val targetId: String? = null) : DownloadState()
        data class Copying(val progress: Int, val targetId: String? = null) : DownloadState()
        data object Extracting : DownloadState()
        data object Ready : DownloadState()
        data class Error(val type: ErrorType, val details: String? = null, val savedProgress: Int = 0,
            val targetId: String? = null) : DownloadState()
    }
    private val operation = Mutex()
    private val _selected = MutableStateFlow(slot?.automatic ?: ModelCatalog.DEFAULT)
    val selected: StateFlow<ModelDefinition> = _selected.asStateFlow()
    private val _customModels = MutableStateFlow<List<ModelDefinition>>(emptyList())
    val customModels: StateFlow<List<ModelDefinition>> = _customModels.asStateFlow()
    private val _groups = MutableStateFlow<List<CustomModelGroup>>(emptyList())

    /** User-added repository catalogs, persisted so their cards work offline. */
    val groups: StateFlow<List<CustomModelGroup>> = _groups.asStateFlow()
    private val _filesRevision = MutableStateFlow(0)

    /**
     * Monotonic revision of installed files and of the active selection. Selectors
     * key their digest pass on it, so deleting an inactive variant refreshes the
     * dropdown without re-hashing on every download-progress tick.
     */
    val filesRevision: StateFlow<Int> = _filesRevision.asStateFlow()
    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.NotStarted)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()
    @Volatile private var initialized = false
    private class Transfer(val owner: Job) { @Volatile var discard = false }
    @Volatile private var activeTransfer: Transfer? = null
    val isTransferring: Boolean get() = activeTransfer != null
    private val httpClient by lazy { client ?: OkHttpClient() }
    // The selector verifies installed variants off the main thread while a transfer
    // may publish another one, so this cache is shared across IO coroutines.
    private val verified = java.util.concurrent.ConcurrentHashMap<String, List<Pair<Long, Long>>>()

    init { checkModelStatus() }
    suspend fun initializeSelection() {
        if (initialized) return
        operation.withLock {
            if (!initialized) {
                val fixed = slot
                if (fixed != null) {
                    // The explicit choice is a preference, not a downloaded file:
                    // re-resolving it here keeps a reinstall on the last decision.
                    _selected.value = fixed.resolve(settings.speakerModelId.first())
                    initialized = true
                    checkModelStatus()
                    return@withLock
                }
                loadUserModels()
                val id = settings.selectedModelId.first()
                _selected.value = CustomModelManifest.load(context.filesDir, id)
                    ?: findUserModel(id) ?: ModelCatalog.find(id)
                initialized = true
                checkModelStatus()
            }
        }
    }

    /** User-added groups are installable variants; legacy folder imports are single models. */
    private fun loadUserModels() {
        val groups = CustomModelGroup.loadAll(context)
        _groups.value = groups
        val groupModels = groups.flatMap { it.models }
        val groupedIds = groupModels.map { it.id }.toSet()
        _customModels.value = groupModels + File(context.filesDir, "models").listFiles().orEmpty()
            .mapNotNull { CustomModelManifest.load(context.filesDir, it.name) }
            .filterNot { it.id in groupedIds }
    }

    private fun findUserModel(id: String): ModelDefinition? = _customModels.value.firstOrNull { it.id == id }
    suspend fun select(model: ModelDefinition) = withContext(Dispatchers.IO) {
        val fixed = slot
        if (fixed != null) {
            check(fixed.accepts(model)) { "Model is not part of this slot" }
        }
        check(operation.tryLock()) { "A model transfer is already running" }
        try {
            persistSelection(model)
            // Keep the repository record truthful offline: it is the only place the
            // selected quant of a user-added family is stored besides the preference.
            if (model.isCustom) CustomModelGroup.find(context, model.id)?.let { group ->
                CustomModelGroup.markSelected(context, group, model.id)
            }
            _selected.value = model; initialized = true; checkModelStatus()
        }
        finally { operation.unlock() }
    }

    private suspend fun persistSelection(model: ModelDefinition) {
        when (slot?.preference) {
            ModelSlotPreference.SPEAKER -> settings.setSpeakerModelId(model.id)
            else -> settings.setSelectedModelId(model.id)
        }
    }

    /** Return the slot to its automatic (RAM-derived) choice and forget the override. */
    suspend fun useAutomaticSelection() {
        val fixed = requireNotNull(slot) { "Only a model slot has an automatic choice" }
        check(operation.tryLock()) { "A model transfer is already running" }
        try {
            settings.setSpeakerModelId(null)
            _selected.value = fixed.automatic
            checkModelStatus()
        } finally { operation.unlock() }
    }
    fun directory(model: ModelDefinition = selected.value): File = File(context.filesDir, model.relativeDirectory)
    fun getModelPath(): String = directory().absolutePath
    fun isModelReady(model: ModelDefinition = selected.value): Boolean = model.artifacts.all {
        val file = File(directory(model), it.localName); file.isFile && file.length() == it.bytes
    }

    /**
     * Cheap presence probe for a dropdown entry: exact byte sizes of every
     * artifact, with no hashing. Callers upgrade a present entry to "verified"
     * with [verifyInstalled] on a background dispatcher.
     */
    fun isInstalled(model: ModelDefinition): Boolean = model.artifacts.all {
        val file = File(directory(model), it.localName); file.isFile && file.length() == it.bytes
    }

    /** Digest verification for an installed variant, cached by size + mtime. */
    suspend fun verifyInstalled(model: ModelDefinition): Boolean = withContext(Dispatchers.IO) {
        installedVerified(model)
    }

    /** Reflect the *active* selection; a variant download reports through [DownloadState]. */
    fun checkModelStatus() {
        _downloadState.value = if (isModelReady()) DownloadState.Ready else DownloadState.NotStarted
        // Single choke point for "installed state may have changed": selection,
        // publication, deletion and resume all land here, so selectors re-verify
        // exactly once per real change instead of on every progress tick.
        // update() is atomic: status is also recomputed from IO and cancellation paths.
        _filesRevision.update { it + 1 }
    }

    /** An entry-point resume cannot overwrite a transfer or turn rejected weights into Ready using sizes alone. */
    fun refreshModelStatus() {
        if (!operation.tryLock()) return
        try {
            if (_downloadState.value !is DownloadState.Error) checkModelStatus()
        } finally { operation.unlock() }
    }
    suspend fun ensureVerified(): Boolean = withContext(Dispatchers.IO) {
        initializeSelection()
        if (!isModelReady()) return@withContext false
        operation.withLock {
            val model = selected.value
            installedVerified(model).also {
                if (!it) _downloadState.value = DownloadState.Error(ErrorType.CHECKSUM_MISMATCH, targetId = model.id)
            }
        }
    }

    /**
     * Verify the exact content of one variant. Sizes alone cannot distinguish a
     * same-sized corrupt or substituted file, so a digest is required before a
     * downloaded variant may be reported as ready or enabled.
     */
    private fun installedVerified(model: ModelDefinition): Boolean {
        if (!isInstalled(model)) return false
        val signature = model.artifacts.map { File(directory(model), it.localName).let { f -> f.length() to f.lastModified() } }
        if (verified[model.id] != signature) {
            if (!model.artifacts.all { ArtifactVerifier.valid(File(directory(model), it.localName), it) }) return false
            verified[model.id] = signature
        }
        return true
    }

    suspend fun downloadModel(onProgress: (Int) -> Unit = {}) {
        // Read once per download, not once per artifact: a settings edit during a
        // multi-file transfer cannot silently change its timeout policy halfway through.
        val downloadClient = clientForDownload(httpClient, settings.runtimeOptions.first())
        transfer(onProgress = onProgress, downloadClient = downloadClient)
    }

    /**
     * Prepare [model] in its own directory without changing the active selection.
     * The caller decides when to switch; see [RecognizerManager.installAndSelect]
     * for the speech slot, where switching must also unload the running backend.
     *
     * @return true when the installed file is present and digest-verified.
     */
    suspend fun install(model: ModelDefinition): Boolean {
        initializeSelection()
        val fixed = slot
        if (fixed != null) check(fixed.accepts(model)) { "Model is not part of this slot" }
        if (installedVerified(model)) return true
        val downloadClient = clientForDownload(httpClient, settings.runtimeOptions.first())
        transfer(targetModel = model, downloadClient = downloadClient)
        return installedVerified(model)
    }

    /**
     * Download (if needed), verify and only then make [model] the active variant.
     *
     * The previous variant stays installed and active while the new file is in
     * flight, so a failed or cancelled transfer degrades to "the model I had"
     * instead of leaving speaker labels unavailable. The explicit choice is
     * persisted by [select] after verification, never by the transfer.
     *
     * @return true when [model] is verified and active; false when the transfer
     *   failed and the previous variant remains active.
     */
    suspend fun activate(model: ModelDefinition): Boolean {
        if (!install(model)) return false
        select(model)
        return true
    }

    /** Remove one installed variant's files and forget its verification. */
    suspend fun deleteVariant(model: ModelDefinition) = withContext(Dispatchers.IO) {
        check(operation.tryLock()) { "A model transfer is running" }
        try {
            val directory = directory(model)
            val checkpointDirectory = checkpoint(directory)
            // An absent variant is already in the requested state; only a present
            // directory that cannot be removed is an error.
            if (directory.exists()) check(directory.deleteRecursively()) { "Cannot delete model" }
            if (checkpointDirectory.exists()) check(checkpointDirectory.deleteRecursively()) { "Cannot delete model checkpoint" }
            verified.remove(model.id)
            if (selected.value.id == model.id) {
                val fixed = slot
                if (fixed != null) {
                    // Drop the override so a later device keeps its RAM-derived choice.
                    settings.setSpeakerModelId(null)
                    _selected.value = fixed.automatic
                }
            }
            checkModelStatus()
        } finally { operation.unlock() }
    }

    /** Imports accept the catalog's remote or local filename; unknown checkpoints are not silently substituted. */
    suspend fun importFromFolder(uri: Uri) {
        val folder = DocumentFile.fromTreeUri(context, uri) ?: error("Cannot access selected folder")
        transfer(importSource = { artifact ->
            val remote = artifact.url.substringAfterLast('/').substringBefore('?')
            val source = folder.findFile(remote) ?: folder.findFile(artifact.localName) ?: throw java.io.FileNotFoundException(remote)
            context.contentResolver.openInputStream(source.uri) ?: error("Cannot read ${source.name}")
        })
    }

    /** Stage a complete local bundle. The prior model remains usable on failure. */
    suspend fun importCustom(uris: List<Uri>, primaryUri: Uri, codecUri: Uri? = null): ModelDefinition = withContext(Dispatchers.IO) {
        require(uris.size in 1..64 && primaryUri in uris)
        require(codecUri == null || (codecUri in uris && codecUri != primaryUri))
        initializeSelection()
        check(operation.tryLock()) { "A model transfer is already running" }
        val id = "custom-${java.util.UUID.randomUUID()}"
        val parent = File(context.filesDir, "models")
        val staging = File(parent, ".$id")
        try {
            activeTransfer = Transfer(currentCoroutineContext().job)
            _downloadState.value = DownloadState.Copying(0)
            check(parent.mkdirs() || parent.isDirectory)
            check(staging.mkdir())
            val names = HashSet<String>()
            var primary: String? = null
            var codec: String? = null
            uris.forEachIndexed { index, uri ->
                val name = DocumentFile.fromSingleUri(context, uri)?.name ?: error("Cannot read model filename")
                require(CustomModelManifest.validFileName(name) && names.add(name.lowercase(java.util.Locale.ROOT))) { "Invalid or duplicate model filename: $name" }
                if (uri == primaryUri) primary = name
                if (uri == codecUri) codec = name
                val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open $name")
                input.use { source -> File(staging, name).outputStream().use { target ->
                    val bytes = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = source.read(bytes); if (n < 0) break
                        target.write(bytes, 0, n)
                    }
                } }
                _downloadState.value = DownloadState.Copying((index + 1) * 99 / uris.size)
            }
            val model = CustomModelManifest.create(staging, id, requireNotNull(primary), codec)
            CustomModelManifest.save(staging, model)
            currentCoroutineContext().ensureActive()
            Files.move(staging.toPath(), File(parent, id).toPath(), StandardCopyOption.ATOMIC_MOVE)
            _customModels.value = _customModels.value + model
            Log.i(TAG, "Imported custom model: ${model.id}, ${model.artifacts.size} files")
            model
        } finally {
            staging.deleteRecursively(); activeTransfer = null; checkModelStatus(); operation.unlock()
        }
    }
    private fun checkpoint(target: File) = File(target.parentFile, ".download-${target.name}")

    /**
     * Transfer one variant into its own directory.
     *
     * [targetModel] defaults to the active selection (the ordinary Download action).
     * The variant selector passes an explicit target so a new quant can be
     * prepared while the current one stays installed and active; the switch is a
     * separate [select] that happens only after verification.
     */
    private suspend fun transfer(targetModel: ModelDefinition = selected.value,
        onProgress: (Int) -> Unit = {}, downloadClient: OkHttpClient? = null,
        importSource: ((ModelArtifact) -> InputStream)? = null) = withContext(Dispatchers.IO) {
        initializeSelection()
        check(operation.tryLock()) { "A model transfer is already running" }
        val model = targetModel
        val target = directory(model)
        val importing = importSource != null
        val owner = Transfer(currentCoroutineContext().job)
        val checkpoint = checkpoint(target)
        var staging: File? = null
        var published = false
        // Resume counts belong to the target, not to whatever failed last.
        val previousProgress = (_downloadState.value as? DownloadState.Error)
            ?.takeIf { it.targetId == null || it.targetId == model.id }?.savedProgress ?: 0
        var last = if (importing) 0 else previousProgress
        var lastConnecting = !importing
        try {
            // Size alone is insufficient: retry must replace same-sized corrupt files.
            if (installedVerified(model)) { _downloadState.value = DownloadState.Ready; return@withContext }
            activeTransfer = owner
            _downloadState.value = if (importing) DownloadState.Copying(0, model.id)
                else DownloadState.Downloading(last, connecting = true, targetId = model.id)
            check(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory) { "Cannot create model storage" }
            val download = downloadClient?.let { ModelDownloadCheckpoint(checkpoint, model).apply { prepare() } }
            val payload = download?.payload ?: File(target.parentFile, ".${model.id}-${java.util.UUID.randomUUID()}").also {
                staging = it
                check(it.mkdir()) { "Cannot create model staging directory" }
            }
            var completedBytes = 0L
            for (artifact in model.artifacts) {
                currentCoroutineContext().ensureActive()
                Log.i(TAG, "${if (importing) "Importing" else "Downloading"} ${model.id}: ${artifact.localName}")
                val progress: (Long, Boolean) -> Unit = { bytes, connecting ->
                    val percent = ((completedBytes + bytes) * 100 / model.downloadBytes).toInt().coerceIn(0, 99)
                    if (percent != last || connecting != lastConnecting) {
                        _downloadState.value = if (importing) DownloadState.Copying(percent, model.id)
                            else DownloadState.Downloading(percent, connecting, targetId = model.id)
                        lastConnecting = connecting
                    }
                    if (percent != last) {
                        last = percent
                        onProgress(percent)
                    }
                }
                if (download != null) download.fetch(artifact, { openDownload(checkNotNull(downloadClient).newCall(it)) }, progress)
                else checkNotNull(importSource)(artifact).use { input ->
                    writeArtifact(artifact, File(payload, artifact.localName), input, 0L, { progress(it, false) }, retryShortRead = false)
                }
                completedBytes += artifact.bytes
            }
            currentCoroutineContext().ensureActive()
            // A repository file must be readable as a GGUF and be an architecture
            // this app can run before it may be published: an installed-but-
            // unloadable file is worse than a clear refusal, and it must never
            // occupy the active slot. Legacy single-file folder imports are left
            // alone: the user picked that exact file and the loader reports its own
            // error, while a repository catalog is our promise to the user.
            if (model.isCustom && CustomModelGroup.find(context, model.id) != null) {
                val architecture = GgufHeader.architecture(File(payload, model.primaryFile))
                if (architecture == null || !GgufHeader.isSupportedSpeechArchitecture(architecture)) {
                    throw UnsupportedModelArchitecture(architecture ?: "unreadable GGUF")
                }
            }
            if (target.exists()) check(target.deleteRecursively()) { "Cannot replace incomplete model" }
            Files.move(payload.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            published = true
            staging = null
            // A custom model needs its receipt next to the weights so the isolated
            // worker can load it by id in a later process.
            if (model.isCustom) CustomModelManifest.save(target, model)
            verified[model.id] = model.artifacts.map { File(target, it.localName).let { f -> f.length() to f.lastModified() } }
            _downloadState.value = DownloadState.Ready
            onProgress(100)
            Log.i(TAG, "Verified model ready: ${model.id}")
        } catch (e: UnsupportedModelArchitecture) {
            // The bytes are known to be unusable, so do not leave a large checkpoint
            // behind that no Cancel action could reclaim.
            checkpoint.deleteRecursively()
            currentCoroutineContext().ensureActive()
            Log.e(TAG, "Model architecture rejected: ${e.architecture}")
            _downloadState.value = DownloadState.Error(ErrorType.ARCHITECTURE, e.architecture,
                savedProgress = 0, targetId = model.id)
        } catch (e: CancellationException) { checkModelStatus(); throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.e(TAG, "Model transfer failed", e)
            _downloadState.value = DownloadState.Error(when (e) {
                is SecurityException -> ErrorType.CHECKSUM_MISMATCH
                is java.io.FileNotFoundException -> ErrorType.MISSING_FILE
                is java.io.IOException -> if (importing) ErrorType.STORAGE else ErrorType.NETWORK
                else -> ErrorType.UNKNOWN
            }, e.message, savedProgress = if (importing) 0 else last, targetId = model.id)
        } finally {
            // OkHttp cancellation commonly arrives as IOException; ensureActive()
            // can then throw from the generic catch rather than the cancellation catch.
            try {
                try { if (!currentCoroutineContext().isActive) checkModelStatus() }
                finally {
                    staging?.deleteRecursively()
                    if (published || !importing && owner.discard) checkpoint.deleteRecursively()
                }
            } finally {
                // Even a storage/status cleanup exception must release transfer ownership.
                activeTransfer = null; operation.unlock()
            }
        }
    }
    fun cancelTransfer() { activeTransfer?.let { it.discard = true; it.owner.cancel() } }
    suspend fun deleteModel() = withContext(Dispatchers.IO) {
        check(operation.tryLock()) { "A model transfer is running" }
        try {
            val model = selected.value
            check(directory().deleteRecursively()) { "Cannot delete model" }
            check(checkpoint(directory()).deleteRecursively()) { "Cannot delete model checkpoint" }
            verified.remove(model.id)
            if (model.isCustom) {
                // A repository group keeps its catalog after one quant is deleted:
                // the variant becomes downloadable again, the record stays offline.
                _customModels.value = _customModels.value.filterNot { it.id == model.id }
                if (CustomModelGroup.find(context, model.id) == null) {
                    settings.setSelectedModelId(ModelCatalog.DEFAULT.id); _selected.value = ModelCatalog.DEFAULT
                }
            }
            checkModelStatus()
        }
        finally { operation.unlock() }
    }

    /** Remove a user-added repository group, its variants and its catalog record. */
    suspend fun removeGroup(group: CustomModelGroup) = withContext(Dispatchers.IO) {
        initializeSelection()
        check(operation.tryLock()) { "A model transfer is running" }
        try {
            val unsupported = slot
            if (unsupported != null) error("A model slot cannot contain user-added groups")
            val belonged = group.models.any { it.id == selected.value.id }
            CustomModelGroup.remove(context, group)
            _groups.value = _groups.value.filterNot { it.id == group.id }
            _customModels.value = _customModels.value.filterNot { it.id in group.models.map { q -> q.id }.toSet() }
            if (belonged) {
                settings.setSelectedModelId(ModelCatalog.DEFAULT.id); _selected.value = ModelCatalog.DEFAULT
            }
            checkModelStatus()
        } finally { operation.unlock() }
    }

    /** Re-read user-added catalogs after the Settings dialog persists a new one. */
    suspend fun reloadUserModels() = withContext(Dispatchers.IO) {
        operation.withLock { loadUserModels() }
    }

    fun getModelSize(): Long = selected.value.artifacts.sumOf { File(directory(), it.localName).length() }
    fun getFormattedModelSize(): String = "%.0f MB".format(getModelSize() / 1000000.0)
}
