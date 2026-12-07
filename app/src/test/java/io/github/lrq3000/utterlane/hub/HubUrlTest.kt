package io.github.lrq3000.utterlane.hub

import org.junit.Assert.*
import org.junit.Test

/** Only a Hugging Face repository link is accepted; everything else is refused. */
class HubUrlTest {
    @Test fun acceptsAPlainRepositoryLink() {
        assertEquals("owner/repo", HubUrl.repositoryId("https://huggingface.co/owner/repo"))
        assertEquals("owner/repo", HubUrl.repositoryId("  https://huggingface.co/owner/repo  "))
        assertEquals("owner/repo", HubUrl.repositoryId("https://huggingface.co/owner/repo/"))
        assertEquals("owner/repo", HubUrl.repositoryId("https://HUGGINGFACE.CO/owner/repo"))
        assertEquals("owner/repo", HubUrl.repositoryId("https://huggingface.co/owner/repo?foo=bar"))
        assertEquals("owner/repo", HubUrl.repositoryId("https://huggingface.co/owner/repo#readme"))
    }

    @Test fun acceptsLinksCopiedFromTheFileBrowser() {
        assertEquals("owner/repo", HubUrl.repositoryId("https://huggingface.co/owner/repo/tree/main"))
        assertEquals("owner/repo", HubUrl.repositoryId("https://huggingface.co/owner/repo/blob/main/README.md"))
        assertEquals("owner/repo", HubUrl.repositoryId("https://huggingface.co/owner/repo/resolve/main/model.q6_k.gguf"))
    }

    @Test fun keepsDotsUnderscoresAndDashesInIds() {
        assertEquals("my-org/parakeet_ultra.GGUF", HubUrl.repositoryId("https://huggingface.co/my-org/parakeet_ultra.GGUF"))
    }

    @Test fun rejectsOtherHostsAndSchemes() {
        assertNull(HubUrl.repositoryId("http://huggingface.co/owner/repo"))
        assertNull(HubUrl.repositoryId("https://hf.co/owner/repo"))
        assertNull(HubUrl.repositoryId("https://huggingface.co.evil.example/owner/repo"))
        assertNull(HubUrl.repositoryId("https://evil.example/owner/repo"))
        assertNull(HubUrl.repositoryId("ftp://huggingface.co/owner/repo"))
        assertNull(HubUrl.repositoryId("huggingface.co/owner/repo"))
        assertNull(HubUrl.repositoryId("owner/repo"))
    }

    @Test fun rejectsCredentialsPortsAndMissingRepositories() {
        assertNull(HubUrl.repositoryId("https://user@huggingface.co/owner/repo"))
        assertNull(HubUrl.repositoryId("https://huggingface.co:8443/owner/repo"))
        assertNull(HubUrl.repositoryId("https://huggingface.co/owner"))
        assertNull(HubUrl.repositoryId("https://huggingface.co/"))
        assertNull(HubUrl.repositoryId(""))
    }

    @Test fun rejectsSiteRoutesThatAreNotOwners() {
        assertNull(HubUrl.repositoryId("https://huggingface.co/models"))
        assertNull(HubUrl.repositoryId("https://huggingface.co/datasets"))
        assertNull(HubUrl.repositoryId("https://huggingface.co/spaces"))
        assertNull(HubUrl.repositoryId("https://huggingface.co/api/models/owner/repo"))
        assertNull(HubUrl.repositoryId("https://huggingface.co/datasets/owner/repo"))
    }

    @Test fun rejectsUnsafePathSegments() {
        assertNull(HubUrl.repositoryId("https://huggingface.co/../repo"))
        assertNull(HubUrl.repositoryId("https://huggingface.co/./repo"))
        assertNull(HubUrl.repositoryId("https://huggingface.co/own er/repo"))
        assertNull(HubUrl.repositoryId("https://huggingface.co/owner/re po"))
    }

    @Test fun buildsTheCanonicalApiAndResolveUrls() {
        assertEquals("https://huggingface.co/api/models/owner/repo?blobs=true", HubUrl.apiUrl("owner/repo"))
        assertEquals("https://huggingface.co/owner/repo/resolve/abc123/model.q4_k.gguf",
            HubUrl.resolveUrl("owner/repo", "abc123", "model.q4_k.gguf"))
        // A space or a fragment in a file name must not change the requested path.
        assertEquals("https://huggingface.co/o/r/resolve/main/a%20b%23c.gguf",
            HubUrl.resolveUrl("o/r", "main", "a b#c.gguf"))
    }
}
