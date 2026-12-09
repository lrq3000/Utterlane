package io.github.lrq3000.utterlane.asr

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A GGUF whose `general.architecture` this app cannot run as speech recognition. */
class UnsupportedModelArchitecture(val architecture: String) :
    Exception("GGUF architecture '$architecture' is not supported by this app")

private class GgufFormatException(message: String) : Exception(message)

/**
 * Minimal, bounded GGUF metadata reader: only `general.architecture`.
 *
 * The app must not enable a downloaded file it cannot load. The GGUF header is
 * enough to tell a Parakeet/Nemotron speech checkpoint from, say, a TTS or music
 * model, and it costs a few dozen bytes of reads. Everything here is bounded:
 * a metadata count ceiling, a key length ceiling and a file-length check on every
 * skip, so a malformed or hostile file can only be rejected, never make us
 * allocate unbounded memory or loop forever.
 *
 * The value-type table follows ggml's `gguf_metadata_value_type` (0..12). Arrays
 * are skipped arithmetically when their element size is fixed; only arrays of
 * strings/arrays are walked, and only until the declared count.
 */
object GgufHeader {
    private const val MAGIC = 0x46554747 // "GGUF" read little-endian
    private const val MAX_PAIRS = 200_000
    private const val MAX_KEY_BYTES = 256
    private const val MAX_STRING_BYTES = 1 shl 20

    /**
     * Speech architectures the app exposes a working backend for.
     *
     * CrispASR's runtime table knows many more names (whisper, canary, TTS and
     * music models). Offering them here would advertise capability the app does
     * not ship: the speech pipeline is Parakeet/Nemotron-only, and everything
     * else would load text the UI cannot label or reason about. Unknown
     * architectures are rejected by name instead of silently accepted.
     */
    val supportedSpeechArchitectures: Set<String> = setOf(
        "parakeet", "parakeet-tdt", "parakeet-ja", "parakeet_ja",
        "haas", "haas-asr", "haas_asr", "haas-ja", "haas_ja",
        "nemotron", "nemotron-asr", "nemotron-streaming"
    )

    fun isSupportedSpeechArchitecture(architecture: String): Boolean =
        architecture in supportedSpeechArchitectures

    /** The declared architecture, or null when the file is not a readable GGUF. */
    fun architecture(file: File): String? = try {
        RandomAccessFile(file, "r").use(::readArchitecture)
    } catch (_: Exception) {
        null
    }

    private fun readArchitecture(raf: RandomAccessFile): String? {
        // magic + version + two counters
        if (raf.length() < 24) return null
        if (raf.readIntLE() != MAGIC) return null
        val version = raf.readIntLE()
        if (version !in 1..3) return null
        // GGUF v1 stored both counters as uint32; v2 and v3 use uint64.
        val wide = version >= 2
        if (wide) raf.readLongLE() else raf.readIntLE()
        val pairs = if (wide) raf.readLongLE() else raf.readIntLE().toLong()
        if (pairs < 0 || pairs > MAX_PAIRS) return null
        repeat(pairs.toInt()) {
            val key = raf.readString(MAX_KEY_BYTES) ?: return null
            val type = raf.readIntLE()
            if (key == "general.architecture" && type == 8) return raf.readString(MAX_STRING_BYTES)
            raf.skipValue(type)
        }
        return null
    }

    private fun RandomAccessFile.readIntLE(): Int {
        val bytes = ByteArray(4)
        readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).int
    }

    private fun RandomAccessFile.readLongLE(): Long {
        val bytes = ByteArray(8)
        readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun RandomAccessFile.readString(maxBytes: Int): String? {
        val length = readLongLE()
        if (length < 0 || length > maxBytes) return null
        val bytes = ByteArray(length.toInt())
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    /** Advance without materializing the value; every hop is checked against EOF. */
    private fun RandomAccessFile.advance(count: Long) {
        if (count < 0 || filePointer + count > length()) throw GgufFormatException("Truncated GGUF metadata")
        seek(filePointer + count)
    }

    private fun RandomAccessFile.skipValue(type: Int) {
        when (type) {
            0, 1, 7 -> advance(1)          // uint8, int8, bool
            2, 3 -> advance(2)             // uint16, int16
            4, 5, 6 -> advance(4)          // uint32, int32, float32
            10, 11, 12 -> advance(8)       // uint64, int64, float64
            8 -> {
                val length = readLongLE()
                advance(length)
            }
            9 -> {
                val element = readIntLE()
                val count = readLongLE()
                if (count < 0) throw GgufFormatException("Negative GGUF array length")
                skipArray(element, count)
            }
            else -> throw GgufFormatException("Unknown GGUF value type $type")
        }
    }

    private fun RandomAccessFile.skipArray(element: Int, count: Long) {
        val fixed = when (element) {
            0, 1, 7 -> 1L
            2, 3 -> 2L
            4, 5, 6 -> 4L
            10, 11, 12 -> 8L
            else -> 0L
        }
        if (fixed > 0L) {
            if (count > Long.MAX_VALUE / fixed) throw GgufFormatException("Oversized GGUF array")
            advance(count * fixed)
            return
        }
        // String/array elements are variable-length, so walk them with the same
        // bounds checks. This only happens before `general.architecture`, which
        // ggml writers place among the first keys.
        var remaining = count
        while (remaining-- > 0) skipValue(element)
    }
}
