package io.github.lrq3000.utterlane.hub

import org.json.JSONArray
import org.json.JSONObject

/** One `.gguf` file advertised by a repository card. */
data class HubFile(val name: String, val bytes: Long, val sha256: String?)

/** A repository card reduced to what the importer needs. */
data class HubRepository(
    val id: String,
    val title: String,
    /** The license the card states, or null when it states none. */
    val license: String?,
    /** Commit the file URLs are pinned to, so recorded digests keep matching. */
    val revision: String,
    val files: List<HubFile>,
)

/** Import refusals worth naming, so the UI can explain the exact cause. */
sealed class HubFailure(message: String) : Exception(message) {
    class InvalidUrl : HubFailure("Only https://huggingface.co/owner/repository links are accepted")
    class NotFound(val repository: String) : HubFailure("Repository not found: $repository")
    class Gated(val repository: String) : HubFailure("Repository requires accepted access: $repository")
    class RateLimited(val retryAfterSeconds: Long?) : HubFailure("Rate limited by the Hugging Face API")
    class Http(val code: Int) : HubFailure("Unexpected Hugging Face response: HTTP $code")
    class Malformed(message: String) : HubFailure("Unreadable Hugging Face response: $message")
    class Network(message: String) : HubFailure(message)
    class Duplicate(val repository: String) : HubFailure("Repository already added: $repository")
    class Empty(val repository: String) : HubFailure("No verifiable GGUF variant: $repository")
}

/** The single dependency the app has on the Hub. Everything else stays in this package. */
interface HubCatalog {
    suspend fun repository(repositoryId: String): HubRepository
}

/**
 * Defensive parser for the `?blobs=true` model endpoint.
 *
 * Kept separate from the HTTP client so recorded responses can be exercised
 * without a network. Unknown fields are ignored; a missing LFS digest is
 * represented as null instead of being invented, because an unverifiable
 * download must never become an installable variant.
 */
object HubResponseParser {
    private val SHA256 = Regex("[a-f0-9]{64}")
    private val ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}")
    private const val MAX_SIBLINGS = 10_000

    fun repository(json: String): HubRepository {
        val root = try { JSONObject(json) } catch (error: Exception) {
            throw HubFailure.Malformed(error.message ?: "invalid JSON")
        }
        val id = root.optStringOrNull("id") ?: throw HubFailure.Malformed("missing repository id")
        if (!ID.matches(id)) throw HubFailure.Malformed("invalid repository id")
        val card = root.optJSONObject("cardData")
        val license = card?.optStringOrNull("license") ?: licenseTag(root.optJSONArray("tags"))
        val title = card?.optStringOrNull("model_name") ?: id.substringAfter('/')
        // `gated` is false or a string ("auto"/"manual") on gated repositories.
        val gated = when (val raw = root.opt("gated")) {
            is Boolean -> raw
            is String -> raw.isNotBlank() && !raw.equals("false", ignoreCase = true)
            else -> false
        }
        if (gated) throw HubFailure.Gated(id)
        val revision = root.optStringOrNull("sha") ?: "main"
        val siblings = root.optJSONArray("siblings") ?: JSONArray()
        if (siblings.length() > MAX_SIBLINGS) throw HubFailure.Malformed("too many repository files")
        val files = ArrayList<HubFile>()
        for (index in 0 until siblings.length()) {
            val sibling = siblings.optJSONObject(index) ?: continue
            val name = sibling.optStringOrNull("rfilename") ?: continue
            if (!name.endsWith(".gguf", ignoreCase = true)) continue
            val size = sibling.optLong("size", 0L).coerceAtLeast(0L)
            val lfs: JSONObject? = sibling.optJSONObject("lfs")
            val digest = lfs?.optStringOrNull("sha256")?.lowercase()?.takeIf { SHA256.matches(it) }
            files += HubFile(name, size, digest)
        }
        return HubRepository(id, title, license, revision, files)
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() && it != "null" }

    /** Older cards only carry `license:<spdx>` in tags. */
    private fun licenseTag(tags: JSONArray?): String? {
        if (tags == null) return null
        for (index in 0 until tags.length()) {
            val tag = tags.optString(index)
            if (tag.startsWith("license:")) return tag.removePrefix("license:").takeIf { it.isNotBlank() }
        }
        return null
    }
}

enum class HubRejectReason { NO_HASH, UNKNOWN_SIZE, TOO_LARGE, TOO_MANY_FILES, OVER_TOTAL_BUDGET }

data class RejectedHubFile(val file: HubFile, val reason: HubRejectReason)

/** Files that may be imported, plus the ones the UI must explain. */
data class HubSelection(val usable: List<HubFile>, val rejected: List<RejectedHubFile>) {
    val totalBytes: Long get() = usable.sumOf { it.bytes }
    val canImport: Boolean get() = usable.isNotEmpty()
}

/**
 * Repository-wide safety caps.
 *
 * Speech GGUFs are 100 MB–1.3 GB, so these bounds admit a real quantization
 * ladder while refusing a repository that would fill the phone: at most 16
 * variants, 3 GB per file and 8 GB in total. A file without a declared digest is
 * rejected rather than downloaded unverified.
 */
object HubImportPolicy {
    const val MAX_FILES = 16
    const val MAX_FILE_BYTES = 3L * 1024 * 1024 * 1024
    const val MAX_TOTAL_BYTES = 8L * 1024 * 1024 * 1024

    fun select(repository: HubRepository): HubSelection {
        val rejected = ArrayList<RejectedHubFile>()
        val usable = ArrayList<HubFile>()
        var total = 0L
        // Stable order: smallest first, then by name, so a preview reads predictably.
        for (file in repository.files.sortedWith(compareBy({ it.bytes }, { it.name }))) {
            val reason = when {
                file.sha256 == null -> HubRejectReason.NO_HASH
                file.bytes <= 0L -> HubRejectReason.UNKNOWN_SIZE
                file.bytes > MAX_FILE_BYTES -> HubRejectReason.TOO_LARGE
                usable.size >= MAX_FILES -> HubRejectReason.TOO_MANY_FILES
                total + file.bytes > MAX_TOTAL_BYTES -> HubRejectReason.OVER_TOTAL_BUDGET
                else -> null
            }
            if (reason == null) { usable += file; total += file.bytes } else rejected += RejectedHubFile(file, reason)
        }
        return HubSelection(usable, rejected)
    }
}
