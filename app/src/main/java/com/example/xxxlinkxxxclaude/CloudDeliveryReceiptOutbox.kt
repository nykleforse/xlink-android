package com.example.p2pcodec2

internal data class PendingCloudDeliveryReceipt(
    val receiptDocumentId: String,
    val canonicalMessageId: String,
    val from: String,
    val to: String,
    val chatId: String,
    val groupId: String? = null,
    val groupDocId: String? = null,
    val readRequested: Boolean = false,
    val deliveredConfirmed: Boolean = false
)

internal fun interface CloudReceiptStateStore {
    /** Atomically replaces the encoded outbox. */
    fun write(value: String): Boolean
}

internal class CloudDeliveryReceiptOutbox(
    private val read: () -> String?,
    private val store: CloudReceiptStateStore
) {
    @Synchronized
    fun enqueue(receipt: PendingCloudDeliveryReceipt): Boolean {
        val entries = decode(read()).associateByTo(linkedMapOf()) { it.receiptDocumentId }
        val previous = entries[receipt.receiptDocumentId]
        entries[receipt.receiptDocumentId] = receipt.copy(
            readRequested = receipt.readRequested || previous?.readRequested == true,
            deliveredConfirmed = receipt.deliveredConfirmed || previous?.deliveredConfirmed == true
        )
        return store.write(encode(entries.values))
    }

    @Synchronized
    fun markDelivered(receiptDocumentId: String): PendingCloudDeliveryReceipt? =
        update(receiptDocumentId) { it.copy(deliveredConfirmed = true) }

    @Synchronized
    fun requestRead(receiptDocumentId: String): PendingCloudDeliveryReceipt? =
        update(receiptDocumentId) { it.copy(readRequested = true) }

    @Synchronized
    fun removeIfMatches(expected: PendingCloudDeliveryReceipt): Boolean {
        val current = decode(read())
        if (current.firstOrNull { it.receiptDocumentId == expected.receiptDocumentId } != expected) {
            return false
        }
        val entries = current.filterNot { it.receiptDocumentId == expected.receiptDocumentId }
        return store.write(encode(entries))
    }

    @Synchronized
    fun pending(): List<PendingCloudDeliveryReceipt> = decode(read())

    private fun encode(entries: Collection<PendingCloudDeliveryReceipt>): String = entries.joinToString("\n") {
        listOf(
            it.receiptDocumentId,
            it.canonicalMessageId,
            it.from,
            it.to,
            it.chatId,
            it.groupId.orEmpty(),
            it.groupDocId.orEmpty(),
            it.readRequested.toString(),
            it.deliveredConfirmed.toString()
        ).joinToString(".") { value ->
            if (value.isEmpty()) "_" else value.toByteArray(Charsets.UTF_8).toHex()
        }
    }

    private fun decode(value: String?): List<PendingCloudDeliveryReceipt> =
        value.orEmpty().lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
            val fields = line.split('.')
            if (fields.size != 9) return@mapNotNull null
            runCatching {
                fields.map { encoded ->
                    if (encoded == "_") "" else String(encoded.hexToBytes(), Charsets.UTF_8)
                }
            }.getOrNull()?.let { decoded -> runCatching {
                require(decoded.take(5).none { it.isBlank() })
                PendingCloudDeliveryReceipt(
                    receiptDocumentId = decoded[0],
                    canonicalMessageId = decoded[1],
                    from = decoded[2],
                    to = decoded[3],
                    chatId = decoded[4],
                    groupId = decoded[5].ifBlank { null },
                    groupDocId = decoded[6].ifBlank { null },
                    readRequested = decoded[7].toBooleanStrict(),
                    deliveredConfirmed = decoded[8].toBooleanStrict()
                )
            }.getOrNull() }
        }.toList()

    private fun update(
        receiptDocumentId: String,
        transform: (PendingCloudDeliveryReceipt) -> PendingCloudDeliveryReceipt
    ): PendingCloudDeliveryReceipt? {
        val entries = decode(read()).associateByTo(linkedMapOf()) { it.receiptDocumentId }
        val current = entries[receiptDocumentId] ?: return null
        val updated = transform(current)
        entries[receiptDocumentId] = updated
        return if (store.write(encode(entries.values))) updated else null
    }

    private fun ByteArray.toHex(): String = joinToString("") { byte -> "%02x".format(byte) }

    private fun String.hexToBytes(): ByteArray {
        require(length % 2 == 0)
        return ByteArray(length / 2) { index ->
            substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
