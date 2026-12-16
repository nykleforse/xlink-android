package com.example.p2pcodec2

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

sealed interface SecurePrefsResult {
    data class Open(val prefs: SharedPreferences) : SecurePrefsResult
    data class Unavailable(val cause: Throwable) : SecurePrefsResult
}

internal const val SECURE_PREFS_MIGRATION_MARKER = "_secure_migration_done"

internal interface PreferenceStore {
    val all: Map<String, *>
    fun edit(): PreferenceStoreEditor
}

internal interface PreferenceStoreEditor {
    fun putString(key: String, value: String?): PreferenceStoreEditor
    fun putStringSet(key: String, value: Set<String>?): PreferenceStoreEditor
    fun putInt(key: String, value: Int): PreferenceStoreEditor
    fun putLong(key: String, value: Long): PreferenceStoreEditor
    fun putFloat(key: String, value: Float): PreferenceStoreEditor
    fun putBoolean(key: String, value: Boolean): PreferenceStoreEditor
    fun clear(): PreferenceStoreEditor
    fun commit(): Boolean
}

private class AndroidPreferenceStore(
    val prefs: SharedPreferences
) : PreferenceStore {
    override val all: Map<String, *> get() = prefs.all
    override fun edit(): PreferenceStoreEditor = AndroidPreferenceStoreEditor(prefs.edit())
}

private class AndroidPreferenceStoreEditor(
    private val editor: SharedPreferences.Editor
) : PreferenceStoreEditor {
    override fun putString(key: String, value: String?) = apply { editor.putString(key, value) }
    override fun putStringSet(key: String, value: Set<String>?) =
        apply { editor.putStringSet(key, value) }
    override fun putInt(key: String, value: Int) = apply { editor.putInt(key, value) }
    override fun putLong(key: String, value: Long) = apply { editor.putLong(key, value) }
    override fun putFloat(key: String, value: Float) = apply { editor.putFloat(key, value) }
    override fun putBoolean(key: String, value: Boolean) = apply { editor.putBoolean(key, value) }
    override fun clear() = apply { editor.clear() }
    override fun commit(): Boolean = editor.commit()
}

internal sealed interface PreferenceStoreOpenResult {
    data class Open(val store: PreferenceStore) : PreferenceStoreOpenResult
    data class Unavailable(val cause: Throwable) : PreferenceStoreOpenResult
}

/** Caches only a fully opened, migrated, and verified encrypted store. */
internal class SecurePrefsCoordinator(
    private val encryptedOpener: () -> PreferenceStore?,
    private val legacyOpener: () -> PreferenceStore
) {
    @Volatile private var cached: PreferenceStore? = null

    fun open(): PreferenceStoreOpenResult {
        cached?.let { return PreferenceStoreOpenResult.Open(it) }
        synchronized(this) {
            cached?.let { return PreferenceStoreOpenResult.Open(it) }
            return try {
                val encrypted = encryptedOpener()
                    ?: error("Encrypted preferences unavailable")
                val legacy = legacyOpener()
                migrateAndVerify(encrypted, legacy)
                cached = encrypted
                PreferenceStoreOpenResult.Open(encrypted)
            } catch (cause: Throwable) {
                PreferenceStoreOpenResult.Unavailable(cause)
            }
        }
    }
}

internal fun migrateAndVerify(encrypted: PreferenceStore, legacy: PreferenceStore) {
    val legacyValues = legacy.all.mapValues { (key, value) ->
        require(key != SECURE_PREFS_MIGRATION_MARKER) { "Reserved migration key in legacy store" }
        copySupportedPreference(value)
    }
    val markerVerified = encrypted.all[SECURE_PREFS_MIGRATION_MARKER] == true

    if (legacyValues.isEmpty()) {
        if (!markerVerified) {
            val committed = encrypted.edit()
                .putBoolean(SECURE_PREFS_MIGRATION_MARKER, true)
                .commit()
            check(committed) { "Encrypted migration marker commit failed" }
            check(encrypted.all[SECURE_PREFS_MIGRATION_MARKER] == true) {
                "Encrypted migration marker readback failed"
            }
        }
        return
    }

    if (markerVerified) {
        verifyMigratedValues(encrypted.all, legacyValues)
        clearAndVerifyLegacy(legacy)
        return
    }

    val editor = encrypted.edit()
    legacyValues.forEach { (key, value) -> editor.putSupportedPreference(key, value) }
    editor.putBoolean(SECURE_PREFS_MIGRATION_MARKER, true)
    check(editor.commit()) { "Encrypted preference migration commit failed" }

    verifyMigratedValues(encrypted.all, legacyValues)
    clearAndVerifyLegacy(legacy)
}

private fun verifyMigratedValues(readback: Map<String, *>, expectedValues: Map<String, Any>) {
    expectedValues.forEach { (key, expected) ->
        check(preferencesEqual(expected, readback[key])) {
            "Encrypted preference migration readback failed for key"
        }
    }
    check(readback[SECURE_PREFS_MIGRATION_MARKER] == true) {
        "Encrypted migration marker readback failed"
    }
}

private fun clearAndVerifyLegacy(legacy: PreferenceStore) {
    check(legacy.edit().clear().commit()) { "Legacy preference clear failed" }
    check(legacy.all.isEmpty()) { "Legacy preference clear readback failed" }
}

private fun copySupportedPreference(value: Any?): Any = when (value) {
    is String -> value
    is Int -> value
    is Long -> value
    is Boolean -> value
    is Float -> value
    is Set<*> -> {
        require(value.all { it is String }) { "Unsupported legacy preference set type" }
        value.filterIsInstance<String>().toSet()
    }
    else -> error("Unsupported legacy preference type")
}

private fun PreferenceStoreEditor.putSupportedPreference(
    key: String,
    value: Any
): PreferenceStoreEditor = when (value) {
    is String -> putString(key, value)
    is Int -> putInt(key, value)
    is Long -> putLong(key, value)
    is Boolean -> putBoolean(key, value)
    is Float -> putFloat(key, value)
    is Set<*> -> @Suppress("UNCHECKED_CAST") putStringSet(key, value as Set<String>)
    else -> error("Unsupported legacy preference type")
}

private fun preferencesEqual(expected: Any, actual: Any?): Boolean = when (expected) {
    is Set<*> -> actual is Set<*> && expected == actual
    else -> expected == actual
}

object SecurePrefs {
    private const val ENCRYPTED_NAME = "xxxlink_prefs_secure"
    private const val LEGACY_NAME = "xxxlink_prefs"

    @Volatile private var coordinator: SecurePrefsCoordinator? = null

    fun open(context: Context): SecurePrefsResult {
        val appContext = context.applicationContext
        val activeCoordinator = coordinator ?: synchronized(this) {
            coordinator ?: SecurePrefsCoordinator(
                encryptedOpener = { AndroidPreferenceStore(openEncrypted(appContext)) },
                legacyOpener = {
                    AndroidPreferenceStore(
                        appContext.getSharedPreferences(LEGACY_NAME, Context.MODE_PRIVATE)
                    )
                }
            ).also { coordinator = it }
        }
        return when (val result = activeCoordinator.open()) {
            is PreferenceStoreOpenResult.Open -> {
                val store = result.store as AndroidPreferenceStore
                SecurePrefsResult.Open(store.prefs)
            }
            is PreferenceStoreOpenResult.Unavailable -> SecurePrefsResult.Unavailable(result.cause)
        }
    }

    private fun openEncrypted(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            ENCRYPTED_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
}
