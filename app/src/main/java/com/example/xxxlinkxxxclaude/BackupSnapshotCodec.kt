package com.example.p2pcodec2

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

internal const val BACKUP_SNAPSHOT_VERSION = 3
internal const val BACKUP_KEY_LOCAL_ID = "local_id"
internal const val BACKUP_KEY_PHOTO_SECRET = "photo_account_secret"
internal const val BACKUP_KEY_CONTACT_IDS = "contact_ids"
internal const val BACKUP_KEY_CONTACT_PREFIX = "contact_name_"
internal const val BACKUP_KEY_CHAT_LOG_PREFIX = "chat_log_"
internal const val BACKUP_KEY_GROUP_IDS = "group_ids"
internal const val BACKUP_KEY_GROUP_NAME_PREFIX = "group_name_"
internal const val BACKUP_KEY_GROUP_MEMBERS_PREFIX = "group_members_"
internal const val BACKUP_KEY_GROUP_ADMIN_PREFIX = "group_admin_"
internal const val BACKUP_KEY_LAST_PATH = "backup_last_path"

internal data class BackupContact(val id: String, val name: String)
internal data class BackupChat(val id: String, val log: String)
internal data class BackupGroup(
    val id: String,
    val name: String,
    val members: List<String>,
    val adminId: String,
    val log: String?
)
internal data class BackupSnapshot(
    val version: Int,
    val timestamp: Long,
    val localId: String,
    val contacts: List<BackupContact>,
    val chats: List<BackupChat>,
    val groups: List<BackupGroup> = emptyList()
)

internal object BackupSnapshotCodec {
    fun collect(prefs: SharedPreferences, timestamp: Long): BackupSnapshot {
        val ids = prefs.getStringSet(BACKUP_KEY_CONTACT_IDS, emptySet()).orEmpty().sorted()
        val groupIds = prefs.getStringSet(BACKUP_KEY_GROUP_IDS, emptySet()).orEmpty().sorted()
        return BackupSnapshot(
            version = BACKUP_SNAPSHOT_VERSION,
            timestamp = timestamp,
            localId = prefs.getString(BACKUP_KEY_LOCAL_ID, "").orEmpty(),
            contacts = ids.map { id ->
                BackupContact(id, prefs.getString("$BACKUP_KEY_CONTACT_PREFIX$id", id) ?: id)
            },
            chats = ids.mapNotNull { id ->
                prefs.getString("$BACKUP_KEY_CHAT_LOG_PREFIX$id", "").orEmpty()
                    .takeIf { it.isNotEmpty() }
                    ?.let { BackupChat(id, it) }
            },
            groups = groupIds.map { id ->
                BackupGroup(
                    id = id,
                    name = prefs.getString("$BACKUP_KEY_GROUP_NAME_PREFIX$id", id) ?: id,
                    members = prefs.getString("$BACKUP_KEY_GROUP_MEMBERS_PREFIX$id", "")
                        .orEmpty().split(',').filter { it.isNotBlank() }.distinct().sorted(),
                    adminId = prefs.getString("$BACKUP_KEY_GROUP_ADMIN_PREFIX$id", "").orEmpty(),
                    log = prefs.getString("$BACKUP_KEY_CHAT_LOG_PREFIX$id", "").orEmpty()
                        .takeIf { it.isNotEmpty() }
                )
            }
        )
    }

    fun encode(snapshot: BackupSnapshot): String {
        val contacts = JSONArray().also { array ->
            snapshot.contacts.forEach { array.put(JSONObject().put("id", it.id).put("name", it.name)) }
        }
        val chats = JSONArray().also { array ->
            snapshot.chats.forEach { array.put(JSONObject().put("id", it.id).put("log", it.log)) }
        }
        val groups = JSONArray().also { array ->
            snapshot.groups.forEach { group ->
                array.put(
                    JSONObject()
                        .put("id", group.id)
                        .put("name", group.name)
                        .put("members", JSONArray(group.members))
                        .put("adminId", group.adminId)
                        .apply { group.log?.let { put("log", it) } }
                )
            }
        }
        return JSONObject()
            .put("v", snapshot.version)
            .put("ts", snapshot.timestamp)
            .put("localId", snapshot.localId)
            .put("contacts", contacts)
            .put("chats", chats)
            .put("groups", groups)
            .toString()
    }

    fun decode(json: String): BackupSnapshot {
        val root = JSONObject(json)
        val sourceVersion = root.getInt("v")
        check(sourceVersion == 2 || sourceVersion == BACKUP_SNAPSHOT_VERSION) {
            "Unsupported snapshot version $sourceVersion"
        }
        val contactsJson = root.getJSONArray("contacts")
        val chatsJson = root.getJSONArray("chats")
        val groupsJson = root.optJSONArray("groups") ?: JSONArray()
        return BackupSnapshot(
            // Legacy Worker JSON v2 used the same fields. Normalize read-only input
            // to the current in-memory model; all production encoders still emit v3.
            version = BACKUP_SNAPSHOT_VERSION,
            timestamp = root.getLong("ts"),
            localId = root.getString("localId"),
            contacts = (0 until contactsJson.length()).map { index ->
                contactsJson.getJSONObject(index).let { BackupContact(it.getString("id"), it.getString("name")) }
            },
            chats = (0 until chatsJson.length()).map { index ->
                chatsJson.getJSONObject(index).let { BackupChat(it.getString("id"), it.getString("log")) }
            },
            groups = (0 until groupsJson.length()).map { index ->
                groupsJson.getJSONObject(index).let { group ->
                    val members = group.getJSONArray("members")
                    BackupGroup(
                        id = group.getString("id"),
                        name = group.getString("name"),
                        members = (0 until members.length()).map { members.getString(it) },
                        adminId = group.getString("adminId"),
                        log = if (group.has("log")) group.getString("log") else null
                    )
                }
            }
        )
    }
}
