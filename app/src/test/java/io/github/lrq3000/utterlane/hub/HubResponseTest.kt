package io.github.lrq3000.utterlane.hub

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Recorded-response coverage for the one endpoint the app depends on, plus the
 * status mapping of the client. No network is used: an OkHttp interceptor answers
 * every request with a fixture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28])
class HubResponseTest {
    private val card = """
        {
          "id": "cstr/parakeet-ultra-GGUF",
          "sha": "0123456789abcdef",
          "gated": false,
          "cardData": { "license": "cc-by-4.0", "model_name": "Parakeet Ultra GGUF" },
          "siblings": [
            { "rfilename": ".gitattributes", "size": 2351 },
            { "rfilename": "parakeet-ultra-q8_0.gguf", "size": 674342400,
              "lfs": { "sha256": "EBF1186C3DC7E77F71877A5380A73E39D5C0AAF5CB55E65E56B077B1B2AACEF1", "size": 674342400 } },
            { "rfilename": "parakeet-ultra-f16.gguf", "size": 1255338880,
              "lfs": { "sha256": "d717e660ee98189bdb067980ce0a88dc26e8ac9e81388ecf5fac6d4940982395" } }
          ]
        }
    """.trimIndent()

    @Test fun readsIdLicenseRevisionAndGgufSiblings() {
        val repository = HubResponseParser.repository(card)
        assertEquals("cstr/parakeet-ultra-GGUF", repository.id)
        assertEquals("Parakeet Ultra GGUF", repository.title)
        assertEquals("cc-by-4.0", repository.license)
        assertEquals("0123456789abcdef", repository.revision)
        assertEquals(listOf("parakeet-ultra-q8_0.gguf", "parakeet-ultra-f16.gguf"), repository.files.map { it.name })
        // Digests are normalized to lowercase so they compare with computed ones.
        assertEquals("ebf1186c3dc7e77f71877a5380a73e39d5c0aaf5cb55e65e56b077b1b2aacef1",
            repository.files.first().sha256)
        assertEquals(674342400L, repository.files.first().bytes)
    }

    @Test fun aFileWithoutAnLfsDigestKeepsANullHash() {
        val json = """
            { "id": "o/r", "sha": "abc", "siblings": [
              { "rfilename": "small.gguf", "size": 1234 },
              { "rfilename": "other.gguf", "size": 99, "lfs": { "sha256": "not-a-digest" } }
            ] }
        """.trimIndent()
        val repository = HubResponseParser.repository(json)
        assertEquals(2, repository.files.size)
        assertNull(repository.files[0].sha256)
        assertNull(repository.files[1].sha256)
        assertNull(repository.license)
    }

    @Test fun licenseCanComeFromTags() {
        val json = """
            { "id": "o/r", "sha": "abc", "tags": ["license:apache-2.0", "audio"],
              "siblings": [] }
        """.trimIndent()
        assertEquals("apache-2.0", HubResponseParser.repository(json).license)
    }

    @Test fun aGatedRepositoryIsRefusedByName() {
        val json = """{ "id": "o/r", "sha": "abc", "gated": "manual", "siblings": [] }"""
        try {
            HubResponseParser.repository(json)
            fail("a gated repository cannot be added without access")
        } catch (expected: HubFailure.Gated) {
            assertTrue(expected.message!!.contains("o/r"))
        }
    }

    @Test fun malformedAndInvalidIdsAreRejected() {
        for (json in listOf("not json", "{}", """{ "id": "../../etc" }""")) {
            try {
                HubResponseParser.repository(json)
                fail("expected a malformed response to be refused: $json")
            } catch (_: HubFailure.Malformed) {
                // Expected.
            }
        }
    }

    private fun client(status: Int, body: String = "", headers: Map<String, String> = emptyMap(),
        location: String? = null): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
            .body(body.toResponseBody()).apply {
                headers.forEach { (name, value) -> header(name, value) }
                location?.let { header("Location", it) }
            }.build()
    }.build()

    private fun hub(client: OkHttpClient) = HuggingFaceHub(client, retryDelay = { })

    @Test fun aSuccessfulResponseIsParsed() = runBlocking {
        assertEquals("cstr/parakeet-ultra-GGUF", hub(client(200, card)).repository("cstr/parakeet-ultra-GGUF").id)
    }

    @Test fun missingRepositoriesReportNotFound() = runBlocking {
        try {
            hub(client(404)).repository("o/r")
            fail("expected NotFound")
        } catch (_: HubFailure.NotFound) { /* Expected. */ }
    }

    @Test fun forbiddenAccessIsReportedAsGated() = runBlocking {
        for (status in listOf(401, 403)) {
            try {
                hub(client(status)).repository("o/r")
                fail("expected Gated for HTTP $status")
            } catch (_: HubFailure.Gated) { /* Expected. */ }
        }
    }

    @Test fun rateLimitingIsRetriedThenReported() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("slow down")
                .header("Retry-After", "0").body("".toResponseBody()).build()
        }.build()
        try {
            hub(client).repository("o/r")
            fail("expected RateLimited")
        } catch (_: HubFailure.RateLimited) { /* Expected. */ }
        assertEquals(3, calls)
    }

    @Test fun serverErrorsAreRetriedThenReported() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(503).message("unavailable")
                .body("".toResponseBody()).build()
        }.build()
        try {
            hub(client).repository("o/r")
            fail("expected Http")
        } catch (expected: HubFailure.Http) { assertEquals(503, expected.code) }
        assertEquals(3, calls)
    }

    @Test fun aRedirectOutsideHuggingFaceIsRefused() = runBlocking {
        try {
            hub(client(302, location = "https://evil.example/steal")).repository("o/r")
            fail("a redirect must not leave the Hugging Face hosts")
        } catch (_: HubFailure.InvalidUrl) { /* Expected. */ }
    }
}
