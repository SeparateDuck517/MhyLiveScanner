package com.separ.mhyscanner.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.separ.mhyscanner.model.Account
import com.separ.mhyscanner.model.AppSettings
import com.separ.mhyscanner.model.FavoriteRoom
import com.separ.mhyscanner.model.LivePlatform
import com.separ.mhyscanner.model.PersistedConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AccountStore(context: Context) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val configFile = File(context.filesDir, "config.json")
    private val lock = Any()
    private val ioLock = Any()
    private val saveExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AccountStore-IO").apply { isDaemon = true }
    }

    private val _accounts = MutableStateFlow<List<Account>>(emptyList())
    val accounts: StateFlow<List<Account>> = _accounts.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _favoriteRooms = MutableStateFlow<List<FavoriteRoom>>(emptyList())
    val favoriteRooms: StateFlow<List<FavoriteRoom>> = _favoriteRooms.asStateFlow()

    init {
        load()
    }

    private fun getOrCreateSecretKey(): SecretKey? {
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
                val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                keyGen.init(spec)
                keyGen.generateKey()
            }
        }.getOrNull()
    }

    private fun encryptConfigText(plainText: String): String {
        val key = getOrCreateSecretKey() ?: return plainText
        return runCatching {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + cipherBytes.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
            ENC_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrDefault(plainText)
    }

    private fun decryptConfigText(rawText: String): String {
        if (!rawText.startsWith(ENC_PREFIX)) return rawText
        val key = getOrCreateSecretKey()
            ?: throw IllegalStateException("Keystore key unavailable")
        val combined = Base64.decode(rawText.removePrefix(ENC_PREFIX), Base64.DEFAULT)
        if (combined.size <= GCM_IV_LEN) {
            throw IllegalStateException("Corrupted encrypted config")
        }
        val iv = combined.copyOfRange(0, GCM_IV_LEN)
        val cipherBytes = combined.copyOfRange(GCM_IV_LEN, combined.size)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }

    private fun load() {
        synchronized(lock) {
            var migratedFromPlaintext = false
            val loaded = try {
                if (configFile.exists()) {
                    val raw = configFile.readText()
                    if (!raw.startsWith(ENC_PREFIX)) {
                        migratedFromPlaintext = true
                    }
                    json.decodeFromString<PersistedConfig>(decryptConfigText(raw))
                } else {
                    PersistedConfig()
                }
            } catch (_: Exception) {
                PersistedConfig()
            }

            val ensuredSettings = if (loaded.settings.deviceId.isBlank()) {
                loaded.settings.copy(deviceId = UUID.randomUUID().toString())
            } else {
                loaded.settings
            }

            val validSelected = if (ensuredSettings.selectedAccountUid != null &&
                loaded.accounts.any { it.uid == ensuredSettings.selectedAccountUid }
            ) {
                ensuredSettings.selectedAccountUid
            } else {
                loaded.accounts.firstOrNull()?.uid
            }

            val finalSettings = ensuredSettings.copy(selectedAccountUid = validSelected)
            _accounts.value = loaded.accounts
            _settings.value = finalSettings
            _favoriteRooms.value = loaded.favoriteRooms

            if (!configFile.exists() || finalSettings != loaded.settings || migratedFromPlaintext) {
                saveLocked(loaded.accounts, finalSettings, loaded.favoriteRooms)
            }
        }
    }

    private fun saveLocked(
        accounts: List<Account>,
        settings: AppSettings,
        favoriteRooms: List<FavoriteRoom> = _favoriteRooms.value
    ) {
        val snapshot = PersistedConfig(accounts, settings, favoriteRooms)
        saveExecutor.execute {
            synchronized(ioLock) {
                try {
                    val encoded = encryptConfigText(json.encodeToString(snapshot))
                    val tmp = File(configFile.parentFile, "config.json.tmp")
                    tmp.writeText(encoded)
                    if (!tmp.renameTo(configFile)) {
                        configFile.writeText(encoded)
                        tmp.delete()
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun upsertAccount(account: Account, selectNow: Boolean = true) {
        synchronized(lock) {
            val existing = _accounts.value
            val idx = existing.indexOfFirst { it.uid == account.uid }
            val updated = if (idx >= 0) {
                existing.toMutableList().apply {
                    val prevNote = this[idx].note
                    this[idx] = account.copy(note = account.note.ifBlank { prevNote })
                }
            } else {
                existing + account
            }
            val newSettings = if (selectNow || _settings.value.selectedAccountUid == null) {
                _settings.value.copy(selectedAccountUid = account.uid)
            } else {
                _settings.value
            }
            _accounts.value = updated
            _settings.value = newSettings
            saveLocked(updated, newSettings)
        }
    }

    fun updateNote(uid: String, note: String) {
        synchronized(lock) {
            val updated = _accounts.value.map {
                if (it.uid == uid) it.copy(note = note.trim()) else it
            }
            _accounts.value = updated
            saveLocked(updated, _settings.value)
        }
    }

    fun deleteAccount(uid: String) {
        synchronized(lock) {
            val updated = _accounts.value.filterNot { it.uid == uid }
            val newSelected = if (_settings.value.selectedAccountUid == uid) {
                updated.firstOrNull()?.uid
            } else {
                _settings.value.selectedAccountUid
            }
            val newSettings = _settings.value.copy(selectedAccountUid = newSelected)
            _accounts.value = updated
            _settings.value = newSettings
            saveLocked(updated, newSettings)
        }
    }

    fun selectAccount(uid: String) {
        updateSettings { it.copy(selectedAccountUid = uid) }
    }

    fun getSelectedAccount(): Account? {
        val uid = _settings.value.selectedAccountUid ?: return _accounts.value.firstOrNull()
        return _accounts.value.firstOrNull { it.uid == uid } ?: _accounts.value.firstOrNull()
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        synchronized(lock) {
            val updated = transform(_settings.value)
            _settings.value = updated
            saveLocked(_accounts.value, updated, _favoriteRooms.value)
        }
    }

    fun upsertFavoriteRoom(platform: LivePlatform, roomId: String, name: String) {
        val cleanRoom = roomId.trim()
        if (cleanRoom.isBlank()) return
        val cleanName = name.trim()
        val id = "${platform.name}:$cleanRoom"
        synchronized(lock) {
            val existing = _favoriteRooms.value
            val idx = existing.indexOfFirst { it.id == id }
            val updated = if (idx >= 0) {
                existing.toMutableList().apply {
                    this[idx] = FavoriteRoom(id = id, platform = platform, roomId = cleanRoom, name = cleanName)
                }
            } else {
                existing + FavoriteRoom(id = id, platform = platform, roomId = cleanRoom, name = cleanName)
            }
            _favoriteRooms.value = updated
            saveLocked(_accounts.value, _settings.value, updated)
        }
    }

    fun deleteFavoriteRoom(id: String) {
        synchronized(lock) {
            val updated = _favoriteRooms.value.filterNot { it.id == id }
            _favoriteRooms.value = updated
            saveLocked(_accounts.value, _settings.value, updated)
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "mhy_scanner_config_v1"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val ENC_PREFIX = "ENC1:"
        private const val GCM_IV_LEN = 12
        private const val GCM_TAG_BITS = 128

        data class ParsedCookie(val uid: String, val mid: String, val stoken: String)

        fun parseMhyCookie(raw: String): ParsedCookie? {
            val map = mutableMapOf<String, String>()
            raw.split(";").forEach { part ->
                val idx = part.indexOf('=')
                if (idx > 0) {
                    val key = part.substring(0, idx).trim()
                    val value = part.substring(idx + 1).trim()
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        map[key] = value
                    }
                }
            }
            val uid = map["stuid"] ?: map["ltuid"] ?: map["account_id"] ?: map["stuid_v2"] ?: map["ltuid_v2"]
            val stoken = map["stoken"] ?: map["stoken_v2"]
            val mid = map["mid"]
            if (uid.isNullOrBlank() || stoken.isNullOrBlank() || mid.isNullOrBlank()) {
                return null
            }
            return ParsedCookie(uid = uid, mid = mid, stoken = stoken)
        }
    }
}
