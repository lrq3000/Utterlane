package io.github.lrq3000.utterlane.asr

import org.junit.Assert.*
import org.junit.Test

/**
 * The speaker ladder is a published, measured artifact set. These assertions pin
 * the app catalog to the published manifest so a copy/paste mistake cannot ship a
 * URL, size or digest that downloads the wrong quantization.
 */
class SpeakerModelCatalogTest {
    private val published = mapOf(
        "q3_k" to (48549184L to "668bca03d6ca351948bf426e593d3ec0384b2cd17a6851ce03f4a1b783c3cee1"),
        "iq4_xs" to (58463296L to "efb58508be03113116b956c4f4a2a70a82476fff7f6d206b90348f2e9b75f08c"),
        "iq4_nl" to (61513792L to "e443404b42e574a1bc29e3d7157d45bc14e3a98600da02b525cc14501d78757a"),
        "q4_0" to (61513792L to "4007fc7c15777f11fb923231e0b0c99bc799cc417412d8783e07e3af6ac06f41"),
        "q4_k" to (61513792L to "898e4ef00883b70a32bb2450a2ce984fef83868d27d101b977ae90dc6f56bc93"),
        "q4_1" to (67614784L to "058fa522ec34d8b52f55cdeeceac0dd4cd2f89bda1760193b47b9ff6760c9f10"),
        "q5_0" to (73715776L to "c44d0e941038049b39ffcb10181fcb759f8c22ae91d763efbc48176e2863d481"),
        "q5_k" to (73715776L to "28ab2ef94b80c694099952a7eed70a21682f5362c4399d97886b2d8d5e4235aa"),
        "q5_1" to (79816768L to "2dd98668708ab359673deb5d8e68e7ccdaad969429703f05be7cdcd38983e37e"),
        "q6_k" to (86680384L to "f0916ea289ce675de28ba95863ddbcb13c60d378a421528c820ed69ac27c904a")
    )

    @Test fun everyPassingQuantIsOffered() {
        assertEquals(11, DiarizationModel.quants.size)
        for (quant in published.keys) {
            assertNotNull("missing quant $quant", DiarizationModel.find("nemotron-diarization-$quant"))
        }
        // q2_k confused speakers on 36 of 132 words and must never be offered.
        assertNull(DiarizationModel.find("nemotron-diarization-q2_k"))
    }

    @Test fun idsAreUniqueAndEveryEntryPinsOneVerifiedFile() {
        val ids = DiarizationModel.quants.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (model in DiarizationModel.quants) {
            assertEquals(ModelBackend.CRISP, model.backend)
            assertEquals("model.gguf", model.primaryFile)
            assertEquals(1, model.artifacts.size)
            val artifact = model.artifacts.single()
            assertEquals("model.gguf", artifact.localName)
            assertTrue("${model.id} needs a digest", artifact.sha256!!.matches(Regex("[a-f0-9]{64}")))
            assertEquals(DiarizationModel.LICENSE, model.license)
            assertTrue(artifact.url.startsWith("https://huggingface.co/lrq3000/Nemotron-3-Diarization-GGUF/resolve/") ||
                artifact.url.startsWith("https://huggingface.co/nvidia/Nemotron-3-Diarization/resolve/"))
        }
    }

    @Test fun publishedSizesAndDigestsArePinnedExactly() {
        for ((quant, expected) in published) {
            val artifact = DiarizationModel.find("nemotron-diarization-$quant")!!.artifacts.single()
            assertEquals("$quant size", expected.first, artifact.bytes)
            assertEquals("$quant digest", expected.second, artifact.sha256)
            assertTrue(artifact.url.endsWith("/Nemotron-3-Diarization.$quant.gguf"))
        }
    }

    @Test fun theQ8SlotIsTheUpstreamNvidiaFileAndKeepsItsOldIdentity() {
        // The published ladder also contains a re-quantized q8_0. The slot keeps the
        // official NVIDIA artifact and the original id so an installed model is not
        // orphaned or re-downloaded by an upgrade.
        val q8 = DiarizationModel.definition
        assertEquals("nemotron-diarization", q8.id)
        assertEquals("models/nemotron-diarization", q8.relativeDirectory)
        val artifact = q8.artifacts.single()
        assertEquals(107012128L, artifact.bytes)
        assertEquals("08456d9e22cd9a323c0364d98375f3746d6e68507ebb705cd46438c534c7a3a1", artifact.sha256)
        assertTrue(artifact.url.startsWith("https://huggingface.co/nvidia/Nemotron-3-Diarization/resolve/"))
        assertSame(q8, DiarizationModel.quants.last())
        assertSame(q8, DiarizationModel.find("nemotron-diarization"))
    }

    @Test fun ladderIsOrderedByAscendingSize() {
        val sizes = DiarizationModel.quants.map { it.downloadBytes }
        assertEquals(sizes.sorted(), sizes)
        // Each quant installs into its own directory, so switching variants never
        // overwrites the file in use.
        assertEquals(DiarizationModel.quants.size, DiarizationModel.quants.map { it.relativeDirectory }.toSet().size)
    }

    @Test fun unknownIdsDoNotResolveToAnotherModel() {
        assertNull(DiarizationModel.find(null))
        assertNull(DiarizationModel.find("nemotron-diarization-q2_k"))
        assertNull(DiarizationModel.find("parakeet-ultra-q8_0"))
        try {
            DiarizationModel.findOrThrow("nope")
            fail("an unknown speaker model must not resolve")
        } catch (_: IllegalArgumentException) {
            // Expected: the caller asked for a model this build does not publish.
        }
    }
}
