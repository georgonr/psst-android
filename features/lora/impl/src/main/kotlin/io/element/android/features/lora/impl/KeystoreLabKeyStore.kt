/*
 * PSST (D99): this phone's psst LoRa X25519 private key.
 *
 * The raw 32-byte X25519 key is needed for the X25519 → HKDF derivation that must match iOS byte for byte, and the
 * Android Keystore cannot hold X25519 keys on our minSdk (XDH in the Keystore only from Android 12/13, and it never
 * exports the raw agreement input to a third-party HKDF anyway). So the key is generated in the app and stored
 * encrypted with an AES-GCM key (128 bit, the app's Keystore helper that the PIN lock uses too) that lives in the
 * Android Keystore (non-exportable, hardware-backed where the phone has a TEE; alias below; no user authentication,
 * so incoming LoRa messages decrypt while the phone is locked).
 * The encrypted blob is in noBackupFilesDir: it is not part of Android backups (a restored backup would otherwise
 * carry a key whose Keystore wrapping key does not exist on the new phone), like the iOS Keychain item
 * ("this device only"). Losing it only means re-linking contacts.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl

import io.element.android.libraries.cryptography.api.EncryptionDecryptionService
import io.element.android.libraries.cryptography.api.EncryptionResult
import io.element.android.libraries.cryptography.api.SecretKeyRepository
import io.element.android.libraries.psstmesh.LabIdentity
import timber.log.Timber
import java.io.File
import java.security.SecureRandom

class KeystoreLabKeyStore(
    private val file: File,
    private val secretKeyRepository: SecretKeyRepository,
    private val encryptionDecryptionService: EncryptionDecryptionService,
) {
    suspend fun loadOrCreateIdentity(): LabIdentity {
        val key = secretKeyRepository.getOrCreateKey(KEY_ALIAS, requiresUserAuthentication = false)
        if (file.exists()) {
            try {
                val raw = encryptionDecryptionService.decrypt(key, EncryptionResult.fromBase64(file.readText()))
                return LabIdentity(raw).also { raw.fill(0) }
            } catch (e: Exception) {
                // Keystore key gone (e.g. lock screen removed on some devices) or file damaged: a new identity, the
                // contacts have to link again (their old card no longer matches).
                Timber.w(e, "PSST LoRa: stored key unreadable, creating a new one")
            }
        }
        val identity = LabIdentity.generate(SecureRandom())
        val raw = identity.rawPrivateKey
        val encrypted = encryptionDecryptionService.encrypt(key, raw).toBase64()
        raw.fill(0)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(encrypted)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        return identity
    }

    companion object {
        const val KEY_ALIAS = "psst_lora_x25519_wrap"
    }
}
