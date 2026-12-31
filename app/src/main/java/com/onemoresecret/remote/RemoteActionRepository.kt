package com.onemoresecret.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import com.onemoresecret.OmsJson
import com.onemoresecret.OmsPreferences
import com.onemoresecret.PinSetupViewModel
import kotlinx.serialization.Serializable
import org.onemoresecret.protocol.OmsProtocol
import org.onemoresecret.protocol.RemoteExecution
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.spec.MGF1ParameterSpec
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.*

@Serializable
data class RemoteCredential(
    val id: String, val name: String, val machine: String, val topic: String,
    val receiver: String, val relays: List<String>, val psk: String,
    val senderKey: String, val digest: String, val capsule: String
) {
    companion object {
        fun enroll(bytes: ByteArray): RemoteCredential {
            val e = RemoteExecution.decode(bytes)
            try {
                return RemoteCredential(e.id, e.name, e.machine, e.topic, e.receiver, e.relays,
                    encode(e.psk), encode(e.senderKey), encode(e.digest), encode(RemoteExecution.capsule(e)))
            } finally { e.wipe(); bytes.fill(0) }
        }
    }
}

@Serializable
enum class BindingKind { ACTION_PIN, NORMAL_UNLOCK, PANIC }

@Serializable
data class ActionLabel(val id: String, val name: String, val machine: String)

@Serializable
data class RemoteBinding(
    val id: String = UUID.randomUUID().toString(), val name: String, val kind: BindingKind,
    val fingerprint: Boolean, val pinSalt: String = "", val pinHash: String = "",
    val actions: List<ActionLabel>, val wrappedKey: String, val iv: String, val ciphertext: String,
    val enabled: Boolean = true
) {
    fun matches(pin: String): Boolean = kind == BindingKind.ACTION_PIN &&
        MessageDigest.isEqual(decode(pinHash), pinDigest(pin, decode(pinSalt)))
}

internal fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
internal fun decode(value: String): ByteArray = Base64.getDecoder().decode(value)
internal fun pinDigest(pin: String, salt: ByteArray): ByteArray {
    val spec = PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)
    return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
    finally { spec.clearPassword() }
}

class RemoteActionRepository(context: Context) {
    private val context = context.applicationContext
    private val preferences = OmsPreferences.get(context)
    fun bindings(): List<RemoteBinding> = readBindings(preferences).map { b ->
        b.copy(enabled = b.actions.any { label ->
            val state = RemoteManagementClient.entry(context, label.id)
            if (state == null) b.enabled else RemoteManagementClient.allowed(context, label.id)
        })
    }
    fun activeCredentials(credentials: List<RemoteCredential>) = credentials.filter { RemoteManagementClient.allowed(context, it.id) }
    fun actionPin(pin: String): RemoteBinding? = bindings().firstOrNull { it.enabled && it.matches(pin) }
    fun binding(kind: BindingKind): RemoteBinding? = bindings().firstOrNull { it.enabled && it.kind == kind }
    private fun alias(fingerprint: Boolean) = if (fingerprint) "oms_remote_fingerprint" else "oms_remote_pin"
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val oaep = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

    private fun ensureKey(fingerprint: Boolean) {
        val alias = alias(fingerprint)
        if (keyStore().containsAlias(alias)) return
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setUserAuthenticationRequired(fingerprint)
        if (fingerprint) spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply { initialize(spec.build()); generateKeyPair() }
    }
    private fun aad(b: RemoteBinding): ByteArray = OmsJson.encode(
        listOf(b.id, b.name, b.kind.name, b.fingerprint.toString(), b.pinSalt, b.pinHash,
            OmsJson.encode(b.actions))
    ).toByteArray()

    /** No credential copy is stored outside its binding's encrypted bundle. */
    fun save(name: String, kind: BindingKind, fingerprint: Boolean, pin: String,
             credentials: List<RemoteCredential>, previous: RemoteBinding? = null): RemoteBinding {
        require(name.isNotBlank() && name.length <= 128) { "Enter a binding name" }
        require(credentials.isNotEmpty() && credentials.size <= 32) { "Select between 1 and 32 actions" }
        require(kind != BindingKind.PANIC || !fingerprint) { "Panic actions cannot require fingerprint authentication" }
        val existing = bindings()
        require(existing.size < 32 || previous != null) { "At most 32 bindings" }
        require(kind == BindingKind.ACTION_PIN || existing.none { it.id != previous?.id && it.kind == kind }) { "This trigger already has a binding; add actions to it" }
        if (kind == BindingKind.ACTION_PIN) {
            require(pin.matches(Regex("[0-9]{4,32}")) || (pin.isEmpty() && previous?.kind == kind)) { "Use a PIN of 4 to 32 digits" }
            if (pin.isNotEmpty()) {
                require(pin != preferences.getString(PinSetupViewModel.PIN_VALUE, null) && pin != preferences.getString(PinSetupViewModel.PIN_PANIC, null)
                    && existing.none { it.id != previous?.id && it.matches(pin) }) { "PIN is already assigned" }
            }
        }
        val salt = if (kind == BindingKind.ACTION_PIN && pin.isNotEmpty()) encode(OmsProtocol.random(16)) else previous?.pinSalt ?: ""
        val hash = if (kind == BindingKind.ACTION_PIN && pin.isNotEmpty()) encode(pinDigest(pin, decode(salt))) else previous?.pinHash ?: ""
        val unique = credentials.distinctBy { it.id }.filterNot { RemoteManagementClient.entry(context, it.id)?.deleted == true }
        require(unique.isNotEmpty()) { "All selected actions have been revoked; enroll a new action" }
        var b = RemoteBinding(previous?.id ?: UUID.randomUUID().toString(), name, kind, fingerprint, salt, hash,
            unique.map { ActionLabel(it.id, it.name, it.machine) }, "", "", "")
        ensureKey(fingerprint)
        val key = OmsProtocol.random(32)
        val plain = OmsJson.encode(unique).toByteArray()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")); cipher.updateAAD(aad(b))
            val encrypted = cipher.doFinal(plain)
            val wrapper = Cipher.getInstance("RSA/ECB/OAEPPadding")
            wrapper.init(Cipher.ENCRYPT_MODE, keyStore().getCertificate(alias(fingerprint)).publicKey, oaep)
            b = b.copy(wrappedKey = encode(wrapper.doFinal(key)), iv = encode(cipher.iv), ciphertext = encode(encrypted))
            check(preferences.edit().putString(PROP_BINDINGS, OmsJson.encode(existing.filterNot { it.id == b.id } + b)).commit()) { "Could not save remote actions" }
            RemoteManagementClient.register(context, unique)
            return b
        } finally { key.fill(0); plain.fill(0) }
    }
    private fun decrypt(b: RemoteBinding, wrapper: Cipher): List<RemoteCredential> {
        val key = wrapper.doFinal(decode(b.wrappedKey))
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, decode(b.iv)))
            cipher.updateAAD(aad(b))
            val plain = cipher.doFinal(decode(b.ciphertext))
            try { return OmsJson.decode(String(plain, Charsets.UTF_8)) }
            finally { plain.fill(0) }
        } finally { key.fill(0) }
    }
    private fun wrapper(b: RemoteBinding): Cipher = Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
        init(Cipher.DECRYPT_MODE, keyStore().getKey(alias(b.fingerprint), null), oaep)
    }
    fun openWithoutFingerprint(b: RemoteBinding): List<RemoteCredential> {
        require(!b.fingerprint) { "Fingerprint authentication required" }
        return decrypt(b, wrapper(b))
    }
    fun open(activity: FragmentActivity, b: RemoteBinding, onError: (String) -> Unit,
             onSuccess: (List<RemoteCredential>) -> Unit) {
        fun opened(credentials: List<RemoteCredential>) {
            RemoteManagementClient.register(context, credentials)
            val retained = credentials.filterNot { RemoteManagementClient.entry(context, it.id)?.deleted == true }
            if (retained.isNotEmpty() && retained.size != credentials.size && readBindings(preferences).any { it.id == b.id })
                save(b.name, b.kind, b.fingerprint, "", retained, b)
            onSuccess(retained)
        }
        try {
            if (!b.fingerprint) { opened(openWithoutFingerprint(b)); return }
            val cipher = wrapper(b)
            BiometricPrompt(activity, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    try { opened(decrypt(b, requireNotNull(result.cryptoObject?.cipher))) }
                    catch (ex: Exception) { onError(ex.message ?: "Cannot open remote actions") }
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { onError(errString.toString()) }
            }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("Remote execution")
                .setSubtitle(b.name).setAllowedAuthenticators(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButtonText("Cancel").build(), BiometricPrompt.CryptoObject(cipher))
        } catch (ex: Exception) { onError(ex.message ?: "Cannot open remote actions") }
    }
    companion object {
        const val PROP_BINDINGS = "remote_execution_bindings"
        fun readBindings(prefs: android.content.SharedPreferences): List<RemoteBinding> =
            OmsJson.decode(prefs.getString(PROP_BINDINGS, "[]") ?: "[]")
        fun pinConflicts(prefs: android.content.SharedPreferences, pin: String): Boolean =
            pin.isNotEmpty() && readBindings(prefs).any { it.matches(pin) }
    }
}
