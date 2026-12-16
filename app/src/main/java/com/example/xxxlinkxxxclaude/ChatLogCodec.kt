package com.example.p2pcodec2

/**
 * Split a raw log string into individual message entries.
 * Uses the structural boundary "\t{digits}\n" instead of bare "\n" so that
 * multi-line message texts (containing real newlines) are never split into
 * separate entries — which would cause the continuation parts to render on
 * the wrong (incoming) side.
 * Falls back to bare-newline split for legacy entries that lack a timestamp.
 */
internal fun splitLogLines(log: String): List<String> {
    if (log.isEmpty()) return emptyList()
    val result = mutableListOf<String>()
    val re = Regex("""\t\d{10,}\n""")
    var pos = 0
    for (m in re.findAll(log)) {
        val end = m.range.last + 1        // include the trailing \n
        val entry = log.substring(pos, end).trimEnd('\n')
        if (entry.isNotEmpty() && !isBlankEntry(entry)) result.add(entry)
        pos = end
    }
    // Legacy entries without timestamp that might remain after pos
    if (pos < log.length) {
        log.substring(pos).split('\n')
            .filter { it.isNotEmpty() && !isBlankEntry(it) }
            .forEach { result.add(it) }
    }
    return result
}

/**
 * True if a raw log entry has no displayable message body (whitespace only
 * after the author marker). Filters out junk that historically polluted the
 * unread-count badge and rendered as empty bubbles below the "New messages"
 * divider.
 */
internal fun isBlankEntry(entry: String): Boolean {
    val (_, text) = parseLineAuthorText(entry)
    return text.isBlank()
}

internal fun lineText(line: String): String {
    val tab = line.lastIndexOf('\t')
    return if (tab >= 0) line.substring(0, tab) else line
}

internal fun lineTimestamp(line: String): Long {
    val tab = line.lastIndexOf('\t')
    if (tab < 0) return 0L
    return line.substring(tab + 1).toLongOrNull() ?: 0L
}

/**
 * Extract msgId embedded in log lines.
 *
 * New format (v1.14.20+): `"{author}|{msgId}: text"` — works for any author.
 * Legacy outgoing-only format: `"Me|{msgId}: text"` (still covered by the
 * same logic since "Me" has no embedded "|").
 *
 * Returns null for entries that pre-date the embedded-msgId format.
 */
internal fun lineMsgId(line: String): String? {
    return embeddedMessageId(line)?.takeIf { it.isNotBlank() }
}

internal fun lineHasMessageId(line: String, messageId: String): Boolean =
    embeddedMessageId(line) == messageId

private fun embeddedMessageId(line: String): String? {
    // trimStart() — same Codex v1.13.x leading-whitespace corruption fix
    // as in parseLineAuthorText().
    val text = lineText(line).trimStart()
    val pipe = text.indexOf('|')
    if (pipe < 0) return null
    // The display name may itself contain ": ". Once the embedded-id pipe
    // exists, the separator belonging to the log format is the first one
    // after that pipe, not the first one in the whole line.
    val sep = text.indexOf(": ", pipe + 1)
    if (sep <= pipe) return null
    return text.substring(pipe + 1, sep).takeIf { it.isNotBlank() }
}

internal fun parseLineAuthorText(line: String): Pair<String, String> {
    val text = lineText(line).trimStart()
    // Generic "{author}|{msgId}: body" — author = part before "|".
    // Covers v1.14.20+ embedded-msgId-for-all-authors format.
    val pipe = text.indexOf('|')
    val ci = if (pipe >= 0) text.indexOf(": ", pipe + 1) else text.indexOf(": ")
    if (ci < 0) return "" to text
    val authorField = text.substring(0, ci)
    val body = text.substring(ci + 2)
    val authorPipe = authorField.indexOf('|')
    val author = if (authorPipe >= 0) authorField.substring(0, authorPipe) else authorField
    return author to body
}
