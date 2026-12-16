package com.example.p2pcodec2

import org.json.JSONArray
import org.json.JSONObject

internal data class PendingGroupFanout(
    val sender: String,
    val group: String,
    val messageId: String,
    val text: String,
    val replyTo: String?,
    val recipients: Set<String>
) {
    fun documentId(recipient: String): String = "$messageId-$recipient"
}

/** The caller commits the encoded queue together with the outgoing chat entry. */
internal object GroupFanoutQueue {
    fun decode(encoded: String?): List<PendingGroupFanout> {
        val array = JSONArray(encoded ?: "[]")
        return List(array.length()) { index ->
            val row = array.getJSONObject(index)
            val targets = row.getJSONArray("recipients")
            PendingGroupFanout(
                row.getString("sender"), row.getString("group"), row.getString("messageId"),
                row.getString("text"), row.optString("replyTo").takeIf(String::isNotEmpty),
                (0 until targets.length()).mapTo(linkedSetOf()) { targets.getString(it) }
            )
        }
    }

    fun encode(rows: List<PendingGroupFanout>): String = JSONArray().apply {
        rows.forEach { row ->
            put(JSONObject().apply {
                put("sender", row.sender)
                put("group", row.group)
                put("messageId", row.messageId)
                put("text", row.text)
                row.replyTo?.let { put("replyTo", it) }
                put("recipients", JSONArray(row.recipients.toList()))
            })
        }
    }.toString()

    fun confirm(
        rows: List<PendingGroupFanout>,
        sender: String,
        group: String?,
        canonicalId: String,
        documentId: String,
        recipient: String
    ): List<PendingGroupFanout> = rows.mapNotNull { row ->
        if (row.sender != sender || row.group != group || row.messageId != canonicalId ||
            row.documentId(recipient) != documentId || recipient !in row.recipients
        ) {
            row
        } else {
            val remaining = row.recipients - recipient
            row.copy(recipients = remaining).takeIf { remaining.isNotEmpty() }
        }
    }
}
