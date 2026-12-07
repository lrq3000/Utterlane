package io.github.lrq3000.utterlane.hub

import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Minimal Hub client: one endpoint, bounded redirects, bounded retries.
 *
 * The project already pins OkHttp, so there is no second HTTP stack and no
 * opinionated JVM Hub client to keep current. All endpoints, JSON and retry
 * policy live here; the rest of the app depends on [HubCatalog] only.
 *
 * A token is accepted per instance and never written anywhere. This build has no
 * field for one, so anonymous access is the only reachable mode: a gated
 * repository is reported as such instead of half-working.
 */
class HuggingFaceHub(
    private val client: OkHttpClient = defaultClient(),
    private val token: String? = null,
    private val retryDelay: suspend (Long) -> Unit = { delay(it) },
) : HubCatalog {
    companion object {
        private const val MAX_REDIRECTS = 5
        private const val MAX_ATTEMPTS = 3
        private const val MAX_BODY_CHARS = 8 * 1024 * 1024
        private const val MAX_RETRY_WAIT_MS = 30_000L
        private const val USER_AGENT = "Utterlane-Android"
        private val ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}")

        /** The only hosts a metadata request may touch, including redirect hops. */
        internal fun allowedHost(host: String): Boolean {
            val name = host.lowercase()
            return name == "huggingface.co" || name.endsWith(".huggingface.co") ||
                name == "hf.co" || name.endsWith(".hf.co")
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            // Redirects are followed explicitly so every hop is checked.
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    override suspend fun repository(repositoryId: String): HubRepository {
        if (!ID.matches(repositoryId)) throw HubFailure.InvalidUrl()
        return HubResponseParser.repository(get(HubUrl.apiUrl(repositoryId), repositoryId))
    }

    private suspend fun get(url: String, repositoryId: String): String {
        var attempt = 0
        while (true) {
            attempt++
            val outcome = try {
                execute(url)
            } catch (error: IOException) {
                if (attempt >= MAX_ATTEMPTS) throw HubFailure.Network(error.message ?: "Network unavailable")
                retryDelay(backoffMillis(attempt, null)); continue
            }
            when (outcome) {
                is Outcome.Body -> return outcome.text
                is Outcome.Missing -> throw HubFailure.NotFound(repositoryId)
                is Outcome.Gated -> throw HubFailure.Gated(repositoryId)
                is Outcome.RateLimited -> {
                    if (attempt >= MAX_ATTEMPTS) throw HubFailure.RateLimited(outcome.retryAfterSeconds)
                    retryDelay(backoffMillis(attempt, outcome.retryAfterSeconds)); continue
                }
                is Outcome.ServerError -> {
                    if (attempt >= MAX_ATTEMPTS) throw HubFailure.Http(outcome.code)
                    retryDelay(backoffMillis(attempt, null)); continue
                }
                is Outcome.Unexpected -> throw HubFailure.Http(outcome.code)
            }
        }
    }

    private sealed class Outcome {
        class Body(val text: String) : Outcome()
        data object Missing : Outcome()
        data object Gated : Outcome()
        class RateLimited(val retryAfterSeconds: Long?) : Outcome()
        class ServerError(val code: Int) : Outcome()
        class Unexpected(val code: Int) : Outcome()
    }

    private fun backoffMillis(attempt: Int, retryAfterSeconds: Long?): Long {
        if (retryAfterSeconds != null) return (retryAfterSeconds * 1000).coerceIn(0, MAX_RETRY_WAIT_MS)
        return (1000L shl (attempt - 1)).coerceAtMost(MAX_RETRY_WAIT_MS)
    }

    private fun execute(url: String): Outcome {
        var current = url
        var hops = 0
        var previousHost: String? = null
        while (true) {
            val parsed = current.toHttpUrlOrNull() ?: throw HubFailure.InvalidUrl()
            if (!parsed.isHttps || !allowedHost(parsed.host)) throw HubFailure.InvalidUrl()
            val request = Request.Builder()
                .url(current)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .apply {
                    // Never forward the token to a different host (for example a CDN
                    // after a redirect), and never persist it.
                    if (token != null && (previousHost == null || previousHost == parsed.host)) {
                        header("Authorization", "Bearer $token")
                    }
                }
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (response.isRedirect) {
                    if (++hops > MAX_REDIRECTS) throw HubFailure.Http(response.code)
                    current = response.header("Location")?.let { parsed.resolve(it) }?.toString()
                        ?: throw HubFailure.Http(response.code)
                    previousHost = parsed.host
                    return@use
                }
                return when (response.code) {
                    200 -> {
                        val text = response.body?.string().orEmpty()
                        if (text.length > MAX_BODY_CHARS) throw HubFailure.Malformed("response too large")
                        Outcome.Body(text)
                    }
                    401, 403 -> Outcome.Gated
                    404 -> Outcome.Missing
                    429 -> Outcome.RateLimited(response.header("Retry-After")?.toLongOrNull())
                    in 500..599 -> Outcome.ServerError(response.code)
                    else -> Outcome.Unexpected(response.code)
                }
            }
        }
    }
}
