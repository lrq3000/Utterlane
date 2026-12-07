package io.github.lrq3000.utterlane.asr

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** A downloaded file may only be enabled when its architecture can actually run. */
class GgufHeaderTest {
    private val directory: File = Files.createTempDirectory("gguf-header").toFile()

    @After fun cleanup() { directory.deleteRecursively() }

    @Test fun readsTheArchitectureOfTheShippedSpeechFamilies() {
        assertEquals("parakeet", GgufHeader.architecture(GgufFixture.file(directory, "a.gguf", "parakeet")))
        assertEquals("nemotron-asr", GgufHeader.architecture(GgufFixture.file(directory, "b.gguf", "nemotron-asr")))
        assertEquals("haas", GgufHeader.architecture(GgufFixture.file(directory, "c.gguf", "haas")))
    }

    @Test fun acceptsTheArchitecturesThisAppShipsBackendsFor() {
        for (arch in listOf("parakeet", "parakeet-tdt", "parakeet-ja", "haas", "nemotron",
            "nemotron-asr", "nemotron-streaming")) {
            assertTrue(arch, GgufHeader.isSupportedSpeechArchitecture(arch))
        }
        for (arch in listOf("sortformer", "whisper", "llama", "kokoro", "vits", "unknown")) {
            assertFalse(arch, GgufHeader.isSupportedSpeechArchitecture(arch))
        }
    }

    @Test fun theSpeakerDiarizerIsNotASpeechArchitecture() {
        // The app opens this file through the Nemotron diarization API, not as ASR.
        val file = GgufFixture.file(directory, "diar.gguf", "sortformer")
        assertEquals("sortformer", GgufHeader.architecture(file))
        assertFalse(GgufHeader.isSupportedSpeechArchitecture("sortformer"))
    }

    @Test fun aVersionOneHeaderIsUnderstood() {
        assertEquals("parakeet", GgufHeader.architecture(GgufFixture.file(directory, "v1.gguf", "parakeet", version = 1)))
    }

    @Test fun metadataArraysBeforeTheArchitectureAreSkipped() {
        assertEquals("nemotron", GgufHeader.architecture(
            GgufFixture.file(directory, "array.gguf", "nemotron", leadingArray = true)))
    }

    @Test fun aMissingArchitectureIsNotGuessed() {
        assertNull(GgufHeader.architecture(GgufFixture.file(directory, "none.gguf", null)))
    }

    @Test fun nonGgufAndTruncatedFilesAreRejected() {
        assertNull(GgufHeader.architecture(GgufFixture.garbage(directory, "garbage.gguf")))

        val good = GgufFixture.write("parakeet")
        val truncated = File(directory, "truncated.gguf").apply { writeBytes(good.copyOf(good.size / 2)) }
        assertNull(GgufHeader.architecture(truncated))

        val headerOnly = File(directory, "short.gguf").apply { writeBytes(good.copyOf(8)) }
        assertNull(GgufHeader.architecture(headerOnly))
    }

    @Test fun aMissingFileIsRejectedWithoutThrowing() {
        assertNull(GgufHeader.architecture(File(directory, "absent.gguf")))
    }

    @Test fun aCorruptCountCannotCauseUnboundedWork() {
        val bytes = GgufFixture.write("parakeet").copyOf()
        // Overwrite the metadata count with an absurd value; the reader must refuse
        // instead of walking it.
        val huge = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(500_000_000L).array()
        bytes.copyInto(huge, 0, 16, 24)
        val file = File(directory, "huge.gguf").apply { writeBytes(bytes.copyOf(0) + huge + bytes.copyOfRange(24, bytes.size)) }
        assertNull(GgufHeader.architecture(file))
    }
}
