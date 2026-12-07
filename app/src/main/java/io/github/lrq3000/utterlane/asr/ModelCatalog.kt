package io.github.lrq3000.utterlane.asr

enum class ModelBackend { SHERPA, CRISP, TRANSCRIBE_CPP }
data class ModelArtifact(val url: String, val localName: String, val bytes: Long, val sha256: String?)
/**
 * One installable model variant. [license] is stored with the entry rather than
 * fetched from the Hub: the native catalog must answer readiness, RAM
 * recommendation and licensing questions with no network at all.
 */
data class ModelDefinition(val id: String, val name: String, val backend: ModelBackend, val artifacts: List<ModelArtifact>, val primaryFile: String = "model.gguf", val codecFile: String? = null, val license: String = "") {
    val isCustom: Boolean get() = id.startsWith("custom-")
    val downloadBytes: Long get() = artifacts.sumOf { it.bytes }
    /** Upstream file name, used by folder imports and to show provenance. */
    val remoteFileName: String get() = artifacts.firstOrNull()?.url?.substringAfterLast('/')?.substringBefore('?').orEmpty()
    // Storage belongs to model identity, not the first-launch default. Preserve
    // the original ONNX location and share this rule with the isolated worker.
    val relativeDirectory: String get() = if (id == "parakeet-v3") id else "models/$id"
}

/** Immutable, verified upstream artifacts. Names and sizes refer to this runtime's files. */
object ModelCatalog {
    /** Upstream NVIDIA Parakeet checkpoints and the converted GGUF families are CC-BY-4.0. */
    const val PARAKEET_LICENSE = "CC-BY-4.0"
    private const val BASE = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main"
    val PARAKEET_V3 = ModelDefinition("parakeet-v3", "NVIDIA Parakeet v3 · ONNX INT8", ModelBackend.SHERPA, listOf(
        ModelArtifact("$BASE/encoder.int8.onnx", "encoder.onnx", 652184281, "acfc2b4456377e15d04f0243af540b7fe7c992f8d898d751cf134c3a55fd2247"),
        ModelArtifact("$BASE/decoder.int8.onnx", "decoder.onnx", 11845275, "179e50c43d1a9de79c8a24149a2f9bac6eb5981823f2a2ed88d655b24248db4e"),
        ModelArtifact("$BASE/joiner.int8.onnx", "joiner.onnx", 6355277, "3164c13fc2821009440d20fcb5fdc78bff28b4db2f8d0f0b329101719c0948b3"),
        ModelArtifact("$BASE/tokens.txt", "tokens.txt", 93939, null)), license = PARAKEET_LICENSE)
    private fun gguf(family: String, quant: String, size: Long, hash: String) = ModelDefinition(
        "parakeet-$family-$quant", "Moondream Parakeet ${family.replaceFirstChar { it.uppercase() }} · ${quant.uppercase()}", ModelBackend.CRISP,
        listOf(ModelArtifact("https://huggingface.co/cstr/parakeet-$family-GGUF/resolve/main/parakeet-$family-$quant.gguf", "model.gguf", size, hash)),
        license = PARAKEET_LICENSE)
    val ULTRA_Q8 = gguf("ultra", "q8_0", 674342400, "ebf1186c3dc7e77f71877a5380a73e39d5c0aaf5cb55e65e56b077b1b2aacef1")
    val REDUX_Q2 = ModelDefinition(
        "parakeet-redux-q2_0", "Moondream Parakeet Redux · Q2_0", ModelBackend.CRISP,
        listOf(ModelArtifact(
            "https://huggingface.co/cstr/parakeet-redux-GGUF/resolve/da543757/parakeet-redux-q2_0.gguf",
            "model.gguf", 217248256,
            "227c2a59d5bb7f543edfe40fda44b380c8e7100f2409468029be99fc9b0caaf9"
        )), license = PARAKEET_LICENSE
    )
    val DEFAULT = ULTRA_Q8

    // Keep TQ1 supported while its custom ggml patch and second engine are sustainable. If either becomes disproportionately costly, replace this option with Q2_0 on CrispASR and plan a data-safe migration.
    val REDUX_TERNARY = ModelDefinition(
        "parakeet-redux-tq1-q8-native",
        "Moondream Parakeet Redux · TQ1_Q8_0 · transcribe.cpp",
        ModelBackend.TRANSCRIBE_CPP,
        listOf(ModelArtifact(
            "https://huggingface.co/Nairod785/parakeet-redux-gguf/resolve/87cbc354ce32bc9fe144b5b7bcdd9c68538907a9/parakeet-redux-0.6b-TQ1_Q8_0.gguf",
            "model.gguf", 159121504,
            "74f43ba852479e86e29df92cdbc89aa8215c7e8070f711be424ff466415b6184"
        )), license = PARAKEET_LICENSE
    )
    val models = listOf(PARAKEET_V3, DEFAULT, REDUX_Q2,
        gguf("redux", "q8_0", 674342400, "606135796d55fd64b5baeb21966b3fcb469b61e6950ba2e0f9269c49cc734ff2"),
        gguf("ultra", "q4_k", 402226496, "09bb4a91da4c14f158ad01829b9bb3d81eedc85156d884e9a9c483dfe09238c6"),
        gguf("redux", "q4_k", 402226496, "c07c7a0c76aa573334df88afc3a0c3bed45f90a35f09c22979e811078be30e6d"),
        REDUX_TERNARY)
    private val byId = models.associateBy { it.id }
    fun find(id: String?): ModelDefinition = byId[id] ?: DEFAULT

    /** Strict lookup: null for an id that is not a native catalog entry. */
    fun findOrNull(id: String): ModelDefinition? = byId[id]
}

/**
 * Groups the native speech entries into the families a user thinks in.
 *
 * The repository publishes one GGUF per quantization, but the choice is "which
 * Ultra / which Redux", so each family is one card listing its variants. Single
 * models (Parakeet v3, Redux TQ1) stay individual rows in the general list.
 */
data class ModelFamily(
    val id: String,
    val title: String,
    val license: String,
    /** Ascending download size, so the first entry is the cheapest choice. */
    val models: List<ModelDefinition>
)

object ModelFamilies {
    private fun model(id: String) = requireNotNull(ModelCatalog.findOrNull(id)) { "Unknown native model: $id" }

    val ULTRA = ModelFamily("parakeet-ultra", "Moondream Parakeet Ultra", ModelCatalog.PARAKEET_LICENSE,
        listOf(model("parakeet-ultra-q4_k"), ModelCatalog.ULTRA_Q8))
    val REDUX = ModelFamily("parakeet-redux", "Moondream Parakeet Redux", ModelCatalog.PARAKEET_LICENSE,
        listOf(ModelCatalog.REDUX_Q2, model("parakeet-redux-q4_k"), model("parakeet-redux-q8_0")))

    val native: List<ModelFamily> = listOf(ULTRA, REDUX)

    /** Ids already presented by a family card; the general list must not repeat them. */
    val cardIds: Set<String> = native.flatMap { family -> family.models.map { it.id } }.toSet()
}
