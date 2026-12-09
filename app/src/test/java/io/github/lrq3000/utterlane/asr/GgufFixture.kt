package io.github.lrq3000.utterlane.asr

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal GGUF v3 metadata writer for header tests.
 *
 * Only the metadata block is produced (zero tensors): [GgufHeader] reads nothing
 * else, and a real checkpoint would be hundreds of megabytes. Values are written
 * with ggml's type codes so the reader is exercised against the real layout.
 */
object GgufFixture {
    fun write(architecture: String?, version: Int = 3, leadingArray: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        out.u32(version)
        if (version == 1) { out.u32(0); out.u32(kvCount(architecture, leadingArray)) }
        else { out.u64(0); out.u64(kvCount(architecture, leadingArray).toLong()) }
        if (leadingArray) {
            string(out, "tokenizer.ggml.tokens")
            out.u32(9)                       // array
            out.u32(8)                       // of string
            out.u64(3)
            string(out, "a"); string(out, "b"); string(out, "c")
        }
        architecture?.let {
            string(out, "general.architecture")
            out.u32(8)
            string(out, it)
        }
        string(out, "general.name")
        out.u32(8)
        string(out, "fixture")
        return out.toByteArray()
    }

    private fun kvCount(architecture: String?, leadingArray: Boolean) =
        1 + (if (architecture != null) 1 else 0) + (if (leadingArray) 1 else 0)

    fun file(directory: File, name: String, architecture: String?, version: Int = 3,
        leadingArray: Boolean = false): File =
        File(directory, name).apply { writeBytes(write(architecture, version, leadingArray)) }

    /** A file that is not a GGUF at all. */
    fun garbage(directory: File, name: String, size: Int = 64): File =
        File(directory, name).apply { writeBytes(ByteArray(size) { 0x41 }) }

    private fun ByteArrayOutputStream.u32(value: Int) = write(
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())

    private fun ByteArrayOutputStream.u64(value: Long) = write(
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array())

    private fun string(out: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        out.u64(bytes.size.toLong())
        out.write(bytes)
    }
}
