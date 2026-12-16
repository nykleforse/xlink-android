package com.example.p2pcodec2

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupSnapshotCodecTest {
    @Test
    fun currentEncryptedPrefsCollectAndV3JsonRoundTripAreDeterministic() {
        val prefs = prefs(
            mapOf(
                BACKUP_KEY_LOCAL_ID to "LOCAL001",
                BACKUP_KEY_CONTACT_IDS to setOf("BOB", "ALICE"),
                "${BACKUP_KEY_CONTACT_PREFIX}ALICE" to "Alice",
                "${BACKUP_KEY_CONTACT_PREFIX}BOB" to "Bob",
                "${BACKUP_KEY_CHAT_LOG_PREFIX}ALICE" to "Alice|m1: hi\t1",
                "${BACKUP_KEY_CHAT_LOG_PREFIX}BOB" to "",
                BACKUP_KEY_GROUP_IDS to setOf("g:TEAM"),
                "${BACKUP_KEY_GROUP_NAME_PREFIX}g:TEAM" to "Team",
                "${BACKUP_KEY_GROUP_MEMBERS_PREFIX}g:TEAM" to "BOB,LOCAL001,ALICE",
                "${BACKUP_KEY_GROUP_ADMIN_PREFIX}g:TEAM" to "LOCAL001",
                "${BACKUP_KEY_CHAT_LOG_PREFIX}g:TEAM" to "Bob|g1: hello\t2"
            )
        )

        val snapshot = BackupSnapshotCodec.collect(prefs, 1234L)
        val decoded = BackupSnapshotCodec.decode(BackupSnapshotCodec.encode(snapshot))

        assertEquals(BACKUP_SNAPSHOT_VERSION, decoded.version)
        assertEquals("LOCAL001", decoded.localId)
        assertEquals(listOf("ALICE", "BOB"), decoded.contacts.map { it.id })
        assertEquals(listOf(BackupChat("ALICE", "Alice|m1: hi\t1")), decoded.chats)
        assertEquals(
            listOf(
                BackupGroup(
                    "g:TEAM",
                    "Team",
                    listOf("ALICE", "BOB", "LOCAL001"),
                    "LOCAL001",
                    "Bob|g1: hello\t2"
                )
            ),
            decoded.groups
        )
        assertEquals(snapshot, decoded)
    }

    @Test
    fun oldV2AndV3SnapshotsWithoutGroupsRemainReadable() {
        listOf(2, 3).forEach { version ->
            val decoded = BackupSnapshotCodec.decode(
                """{"v":$version,"ts":1,"localId":"LOCAL","contacts":[],"chats":[]}"""
            )

            assertEquals(BACKUP_SNAPSHOT_VERSION, decoded.version)
            assertEquals(emptyList<BackupGroup>(), decoded.groups)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun prefs(values: Map<String, Any>): SharedPreferences = Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java)
    ) { _, method, args ->
        val key = args?.getOrNull(0) as? String
        when (method.name) {
            "getString" -> values[key] as? String ?: args?.getOrNull(1)
            "getStringSet" -> values[key] as? Set<String> ?: args?.getOrNull(1)
            "getAll" -> values
            "contains" -> values.containsKey(key)
            else -> error("Unexpected prefs call ${method.name}")
        }
    } as SharedPreferences
}
