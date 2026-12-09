package io.github.lrq3000.utterlane.hub

/** Parsing and URL construction for repository links. The only place that knows HF's path shape. */
object HubUrl {
    const val HOST = "huggingface.co"
    private const val API_PREFIX = "/api/models"

    /**
     * Site routes that occupy the first path segment. They are not owners, so
     * `https://huggingface.co/models` must not become a repository id.
     */
    private val RESERVED = setOf(
        "api", "datasets", "spaces", "models", "blog", "docs", "join", "login", "logout",
        "pricing", "tasks", "learn", "papers", "collections", "organizations", "settings",
        "new", "search", "notifications", "following", "privacy", "terms", "brand"
    )
    private val SEGMENT = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")

    /**
     * Resolve `https://huggingface.co/owner/repo` (optionally a `/tree`, `/blob` or
     * `/resolve` link) to `owner/repo`.
     *
     * Returns null for anything else: other hosts, non-HTTPS schemes, user-info,
     * ports, or a missing repository. Accepting a pasted page link is deliberate —
     * users copy whatever address bar the browser gave them — but the destination
     * is always the canonical Hub API, never the pasted path.
     */
    fun repositoryId(input: String): String? {
        val text = input.trim()
        if (!text.startsWith("https://", ignoreCase = true)) return null
        val withoutScheme = text.substring("https://".length)
        val authority = withoutScheme.substringBefore('/')
        // No user-info, no port, no lookalike suffix: the host must be exactly ours.
        if (authority.contains('@') || authority.contains(':')) return null
        if (!authority.equals(HOST, ignoreCase = true)) return null
        val path = withoutScheme.substringAfter('/', "").substringBefore('#').substringBefore('?')
        val segments = path.split('/').filter { it.isNotBlank() }
        if (segments.size < 2) return null
        val owner = segments[0]
        val repo = segments[1]
        if (owner.lowercase() in RESERVED) return null
        if (!SEGMENT.matches(owner) || !SEGMENT.matches(repo)) return null
        if (owner == "." || owner == ".." || repo == "." || repo == "..") return null
        return "$owner/$repo"
    }

    /** Canonical metadata endpoint, including LFS digests. */
    fun apiUrl(repositoryId: String): String = "https://$HOST$API_PREFIX/$repositoryId?blobs=true"

    /** Download URL for one file at one revision. */
    fun resolveUrl(repositoryId: String, revision: String, fileName: String): String =
        "https://$HOST/$repositoryId/resolve/${encodeSegment(revision)}/${encodeSegment(fileName)}"

    /**
     * Percent-encode one path segment. `URLEncoder` targets form bodies, so its
     * `+` for a space is translated back to `%20`; a `/` inside a file name must
     * not become a new path segment.
     */
    private fun encodeSegment(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
