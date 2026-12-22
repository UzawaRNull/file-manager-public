package dev.filemanager.downloadprobe

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** Preserve both the original byte order and the presence or absence of a BOM. */
internal data class EditableText(val text: String, val encoding: String, val bom: Boolean) {
    fun bytes(): ByteArray {
        val prefix = if (bom) markers[encoding] ?: byteArrayOf() else byteArrayOf()
        val encoded = try {
            Charset.forName(encoding).newEncoder().encode(CharBuffer.wrap(text))
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("当前编码无法保存部分字符，请选择 UTF-8")
        }
        return prefix + ByteArray(encoded.remaining()).also { encoded.get(it) }
    }

    companion object {
        private val markers = mapOf(
            "UTF-8" to byteArrayOf(-17, -69, -65),
            "UTF-16LE" to byteArrayOf(-1, -2),
            "UTF-16BE" to byteArrayOf(-2, -1)
        )

        fun decode(bytes: ByteArray): EditableText {
            val marker = markers.entries.firstOrNull { (_, prefix) ->
                prefix.size <= bytes.size && prefix.indices.all { prefix[it] == bytes[it] }
            }
            val start = marker?.value?.size ?: 0
            // A replacement character silently introduced on read would corrupt subsequent saves.
            val candidates = marker?.let { listOf(it.key) } ?: listOf("UTF-8", "GB18030")
            for (name in candidates) {
                val value = try {
                    Charset.forName(name).newDecoder().decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
                } catch (_: CharacterCodingException) { continue }
                if ('\u0000' in value) break
                val document = EditableText(value, name, marker != null)
                if (document.bytes().contentEquals(bytes)) return document
            }
            throw IllegalArgumentException("无法无损识别文本编码，原文件已保留")
        }

        fun copyName(name: String, taken: Set<String>): String {
            val end = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            val stem = name.take(end)
            val extension = name.drop(end)
            var i = 1
            while (true) {
                val candidate = "$stem (${i++})$extension"
                if (candidate !in taken) return candidate
            }
        }
    }
}
