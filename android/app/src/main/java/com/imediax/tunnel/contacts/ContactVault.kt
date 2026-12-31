package com.imediax.tunnel.contacts

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class VaultLoadException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Hardware-Keystore-wrapped encrypted local vault for Paired Contacts (opt-in only).
 * Chat messages, ratchet keys, and active room tokens remain strictly RAM-only.
 */
object ContactVault {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "tunnel_vault_master_v1"
    private const val VAULT_FILENAME = "tunnel_vault.enc"
    private const val PREFS_NAME = "tunnel_settings"
    private const val KEY_VAULT_EPOCH = "vault_epoch"
    private val vaultLock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun vaultFile(context: Context): File = File(context.filesDir, VAULT_FILENAME)

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    fun currentEpoch(context: Context): Long = synchronized(vaultLock) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_VAULT_EPOCH, 0L)
    }

    fun incrementEpoch(context: Context): Long = synchronized(vaultLock) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val next = prefs.getLong(KEY_VAULT_EPOCH, 0L) + 1L
        prefs.edit().putLong(KEY_VAULT_EPOCH, next).apply()
        next
    }

    fun exists(context: Context): Boolean = synchronized(vaultLock) {
        vaultFile(context).exists()
    }

    fun load(context: Context): VaultData? = synchronized(vaultLock) {
        val file = vaultFile(context)
        if (!file.exists()) return null
        try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val key = ks.getKey(KEY_ALIAS, null) as? SecretKey
                ?: throw VaultLoadException("Contact vault master key is unavailable in Android Keystore.")
            val blob = file.readBytes()
            val plain = ContactCrypto.decryptVaultBytes(key, blob)
            try {
                json.decodeFromString<VaultData>(String(plain, Charsets.UTF_8))
            } finally {
                plain.fill(0)
            }
        } catch (e: VaultLoadException) {
            throw e
        } catch (e: Exception) {
            throw VaultLoadException(
                "Could not decrypt your local contact vault. Use Wipe Contacts & Identity to reset.",
                e,
            )
        }
    }

    fun save(context: Context, data: VaultData): Unit = synchronized(vaultLock) {
        val key = getOrCreateMasterKey()
        val plain = json.encodeToString(data).toByteArray(Charsets.UTF_8)
        val blob = try {
            ContactCrypto.encryptVaultBytes(key, plain)
        } finally {
            plain.fill(0)
        }
        val target = vaultFile(context)
        val tmp = File(context.filesDir, "$VAULT_FILENAME.tmp")
        tmp.outputStream().use { out ->
            out.write(blob)
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.writeBytes(blob)
            tmp.delete()
        }
    }

    fun getOrCreate(context: Context): VaultData = synchronized(vaultLock) {
        load(context) ?: VaultData(identity = ContactCrypto.generateDeviceIdentity()).also {
            save(context, it)
        }
    }

    fun addOrUpdateContact(context: Context, contact: PairedContact): VaultData = synchronized(vaultLock) {
        val current = getOrCreate(context)
        val updatedContacts = (current.contacts.filterNot { it.mailboxId == contact.mailboxId } + contact)
            .sortedBy { it.nickname.lowercase() }
        val updated = current.copy(contacts = updatedContacts)
        save(context, updated)
        updated
    }

    fun removeContact(context: Context, mailboxId: String): VaultData? = synchronized(vaultLock) {
        val current = load(context) ?: return null
        val updated = current.copy(contacts = current.contacts.filterNot { it.mailboxId == mailboxId })
        save(context, updated)
        updated
    }

    fun blockSenderSigHash(context: Context, sigPubHash: String): VaultData? = synchronized(vaultLock) {
        val clean = sigPubHash.trim().lowercase()
        if (clean.length != 64 || !clean.all { it in '0'..'9' || it in 'a'..'f' }) return null
        val current = load(context) ?: return null
        if (clean in current.blockedSigPubHashes) return current
        val updated = current.copy(blockedSigPubHashes = (current.blockedSigPubHashes + clean).distinct())
        save(context, updated)
        updated
    }

    fun clearBlockedSenders(context: Context): VaultData? = synchronized(vaultLock) {
        val current = load(context) ?: return null
        if (current.blockedSigPubHashes.isEmpty()) return current
        val updated = current.copy(blockedSigPubHashes = emptyList())
        save(context, updated)
        updated
    }

    fun updateSyncedFcmToken(context: Context, token: String): VaultData? = synchronized(vaultLock) {
        val current = load(context) ?: return null
        val updated = current.copy(identity = current.identity.copy(lastSyncedFcmToken = token))
        save(context, updated)
        updated
    }

    fun updateSyncedState(
        context: Context,
        token: String,
        serverUrl: String,
        syncedAtSec: Long = System.currentTimeMillis() / 1000L,
    ): VaultData? = synchronized(vaultLock) {
        val current = load(context) ?: return null
        val updated = current.copy(
            identity = current.identity.copy(
                lastSyncedFcmToken = token,
                registeredServerUrl = serverUrl,
                lastFcmSyncAtSec = syncedAtSec,
            ),
        )
        save(context, updated)
        updated
    }

    fun updateAuthToken(context: Context, newAuthToken: String): VaultData? = synchronized(vaultLock) {
        val current = load(context) ?: return null
        val updated = current.copy(
            identity = current.identity.copy(authToken = newAuthToken),
        )
        save(context, updated)
        updated
    }

    fun wipeAll(context: Context): Unit = synchronized(vaultLock) {
        incrementEpoch(context)
        try {
            val f = vaultFile(context)
            if (f.exists()) {
                val len = f.length().toInt().coerceIn(0, 65_536)
                if (len > 0) {
                    f.writeBytes(ByteArray(len))
                }
                f.delete()
            }
            val tmp = File(context.filesDir, "$VAULT_FILENAME.tmp")
            if (tmp.exists()) tmp.delete()
        } catch (_: Exception) {
            // Best-effort file wipe
        }
        try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
        } catch (_: Exception) {
            // Best-effort Keystore removal
        }
    }
}
