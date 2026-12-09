package io.github.lrq3000.utterlane.asr

/**
 * The speaker-labeling (diarization) model family.
 *
 * Every entry below is one published quantization of the same Nemotron-3-Diarization
 * checkpoint. The ladder was measured end to end on a 70.8 s two-speaker fixture:
 * every quant except `q2_k` reached 100 % speaker-identity agreement, while `q2_k`
 * confused speakers on 36 of 132 words. Only passing quants are offered, so a user
 * can trade memory for size without silently losing speaker identity.
 *
 * The whole ladder lives in the APK (name, byte size, SHA-256, URL and license), so
 * readiness, the RAM recommendation and the dropdown work with no network. There is
 * no runtime "list the repository" step for native models.
 *
 * Source of truth for sizes and digests: the published `manifest.json` and
 * `metrics.json` of https://huggingface.co/lrq3000/Nemotron-3-Diarization-GGUF.
 */
object DiarizationModel {
    /** NVIDIA ships the diarization checkpoint under OpenMDW-1.1 on the Hub. */
    const val LICENSE = "OpenMDW-1.1"

    private const val LADDER = "https://huggingface.co/lrq3000/Nemotron-3-Diarization-GGUF/resolve/main"

    /**
     * The Q8_0 slot uses NVIDIA's official upstream artifact rather than the
     * re-quantized Q8_0 published in the ladder repository. Its id is unchanged,
     * so an existing installation keeps working at `models/nemotron-diarization`
     * without a re-download. Digest verified against the Hub LFS object.
     */
    val definition = ModelDefinition(
        "nemotron-diarization",
        "NVIDIA Nemotron-3-Diarization · Q8_0",
        ModelBackend.CRISP,
        listOf(ModelArtifact(
            "https://huggingface.co/nvidia/Nemotron-3-Diarization/resolve/main/Nemotron-3-Diarization.q8_0.gguf",
            "model.gguf", 107012128,
            "08456d9e22cd9a323c0364d98375f3746d6e68507ebb705cd46438c534c7a3a1"
        )),
        license = LICENSE
    )

    /** One ladder artifact. The file name is the only place the quant is encoded. */
    private fun ladder(quant: String, bytes: Long, sha256: String) = ModelDefinition(
        // Directory names are stable identities: underscores are legal in them and
        // keep the id readable next to the published file name.
        "nemotron-diarization-$quant",
        "NVIDIA Nemotron-3-Diarization · ${quant.uppercase()}",
        ModelBackend.CRISP,
        listOf(ModelArtifact("$LADDER/Nemotron-3-Diarization.$quant.gguf", "model.gguf", bytes, sha256)),
        license = LICENSE
    )

    val Q3_K = ladder("q3_k", 48549184, "668bca03d6ca351948bf426e593d3ec0384b2cd17a6851ce03f4a1b783c3cee1")
    val IQ4_XS = ladder("iq4_xs", 58463296, "efb58508be03113116b956c4f4a2a70a82476fff7f6d206b90348f2e9b75f08c")
    val IQ4_NL = ladder("iq4_nl", 61513792, "e443404b42e574a1bc29e3d7157d45bc14e3a98600da02b525cc14501d78757a")
    val Q4_0 = ladder("q4_0", 61513792, "4007fc7c15777f11fb923231e0b0c99bc799cc417412d8783e07e3af6ac06f41")
    val Q4_K = ladder("q4_k", 61513792, "898e4ef00883b70a32bb2450a2ce984fef83868d27d101b977ae90dc6f56bc93")
    val Q4_1 = ladder("q4_1", 67614784, "058fa522ec34d8b52f55cdeeceac0dd4cd2f89bda1760193b47b9ff6760c9f10")
    val Q5_0 = ladder("q5_0", 73715776, "c44d0e941038049b39ffcb10181fcb759f8c22ae91d763efbc48176e2863d481")
    val Q5_K = ladder("q5_k", 73715776, "28ab2ef94b80c694099952a7eed70a21682f5362c4399d97886b2d8d5e4235aa")
    val Q5_1 = ladder("q5_1", 79816768, "2dd98668708ab359673deb5d8e68e7ccdaad969429703f05be7cdcd38983e37e")
    val Q6_K = ladder("q6_k", 86680384, "f0916ea289ce675de28ba95863ddbcb13c60d378a421528c820ed69ac27c904a")

    /**
     * Offered quants in ascending size, which is also the order a user should read:
     * the smallest credible model first, the reference Q8_0 last. `q2_k` is
     * deliberately absent because it fails the speaker-identity gate.
     */
    val quants: List<ModelDefinition> = listOf(
        Q3_K, IQ4_XS, IQ4_NL, Q4_0, Q4_K, Q4_1, Q5_0, Q5_K, Q5_1, Q6_K, definition
    )

    private val byId = quants.associateBy { it.id }

    /** Only catalog entries resolve; an unknown id is never silently substituted. */
    fun find(id: String?): ModelDefinition? = byId[id]

    fun findOrThrow(id: String): ModelDefinition =
        requireNotNull(find(id)) { "Unknown speaker model: $id" }
}
