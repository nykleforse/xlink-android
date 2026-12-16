package com.example.p2pcodec2

/** An in-band header so the encrypted log and existing snapshot formats carry IDs together. */
internal object StructuredChatEntry {
    private const val PREFIX = "~xlink1~"

    fun authorField(author: String, id: String): String =
        PREFIX + encode(author) + "|" + encode(id)

    fun id(line: String): String? {
        val text = lineText(line).trimStart()
        if (text.startsWith(PREFIX)) return structuredHeader(text)?.second
        val pipe = text.indexOf('|')
        val separator = text.indexOf(": ")
        // Never search the message body for an ID. Legacy names containing the
        // body delimiter are ambiguous; only new escaped headers disambiguate them.
        if (pipe < 0 || separator <= pipe) return null
        return text.substring(pipe + 1, separator).takeIf(String::isNotBlank)
    }

    fun authorAndBody(line: String): Pair<String, String> {
        val text = lineText(line).trimStart()
        val header = structuredHeader(text)
        if (header != null) return header.first to text.substring(text.indexOf(": ") + 2)
        val legacy = id(line)
        if (legacy != null) {
            val pipe = text.indexOf('|')
            val end = text.indexOf(": ", pipe + 1)
            return text.substring(0, pipe) to text.substring(end + 2)
        }
        val end = text.indexOf(": ")
        return if (end < 0) "" to text else text.substring(0, end) to text.substring(end + 2)
    }

    private fun structuredHeader(text: String): Pair<String, String>? {
        if (!text.startsWith(PREFIX)) return null
        val pipe = text.indexOf('|', PREFIX.length)
        val end = text.indexOf(": ")
        if (pipe < 0 || end <= pipe) return null
        val author = decode(text.substring(PREFIX.length, pipe)) ?: return null
        val id = decode(text.substring(pipe + 1, end))?.takeIf(String::isNotBlank) ?: return null
        return author to id
    }

    private fun encode(value: String): String = buildString {
        value.toByteArray(Charsets.UTF_8).forEach { byte ->
            val unsigned = byte.toInt() and 255
            append(Character.forDigit(unsigned shr 4, 16))
            append(Character.forDigit(unsigned and 15, 16))
        }
    }

    private fun decode(value: String): String? {
        if (value.length % 2 != 0) return null
        val bytes = ByteArray(value.length / 2)
        bytes.indices.forEach { index ->
            val high = Character.digit(value[index * 2], 16)
            val low = Character.digit(value[index * 2 + 1], 16)
            if (high < 0 || low < 0) return null
            bytes[index] = ((high shl 4) or low).toByte()
        }
        return bytes.toString(Charsets.UTF_8)
    }
}
