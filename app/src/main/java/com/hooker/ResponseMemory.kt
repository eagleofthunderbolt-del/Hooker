package com.hooker

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

data class StoredResponse(
    val responseId: String,
    val sourcePackage: String,
    val capturedAtEpochMillis: Long,
    val exactText: String,
    val sha256: String
)

/** Durable, app-private exact-text storage. Writes are atomic and integrity checked. */
class ResponseMemory(context: Context) {
    private val directory = File(context.filesDir, "response-memory")

    fun save(slot: String, sourcePackage: String, exactText: String): StoredResponse {
        require(slot == "source" || slot == "destination")
        require(sourcePackage.isNotBlank())
        require(exactText.isNotEmpty())
        val digest = sha256(exactText)
        val id = "$slot-$digest"
        val response = StoredResponse(id, sourcePackage, System.currentTimeMillis(), exactText, digest)
        if (!directory.exists() && !directory.mkdirs()) error("Cannot create Response Memory")
        val destination = File(directory, "$slot.hkr")
        val temporary = File(directory, "$slot.tmp")
        try {
            temporary.outputStream().use { raw ->
                DataOutputStream(raw).use { out ->
                    out.writeInt(MAGIC)
                    out.writeUTF(response.responseId)
                    out.writeUTF(response.sourcePackage)
                    out.writeLong(response.capturedAtEpochMillis)
                    out.writeUTF(response.sha256)
                    val content = response.exactText.toByteArray(Charsets.UTF_8)
                    out.writeInt(content.size)
                    out.write(content)
                    out.flush()
                    raw.fd.sync()
                }
            }
            if (!temporary.renameTo(destination)) {
                if (destination.exists() && !destination.delete()) error("Cannot replace Response Memory record")
                if (!temporary.renameTo(destination)) error("Cannot commit Response Memory record")
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
        return response
    }

    fun load(slot: String): StoredResponse? {
        require(slot == "source" || slot == "destination")
        val file = File(directory, "$slot.hkr")
        if (!file.exists()) return null
        DataInputStream(file.inputStream()).use { input ->
            require(input.readInt() == MAGIC) { "Invalid Response Memory record" }
            val id = input.readUTF()
            val source = input.readUTF()
            val captured = input.readLong()
            val expectedHash = input.readUTF()
            val length = input.readInt()
            require(length in 1..MAX_RESPONSE_BYTES) { "Invalid response size" }
            val bytes = ByteArray(length).also(input::readFully)
            require(input.available() == 0) { "Trailing Response Memory data" }
            val text = bytes.toString(Charsets.UTF_8)
            require(sha256(text) == expectedHash) { "Response Memory checksum mismatch" }
            return StoredResponse(id, source, captured, text, expectedHash)
        }
    }

    companion object {
        private const val MAGIC = 0x48524D31
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
