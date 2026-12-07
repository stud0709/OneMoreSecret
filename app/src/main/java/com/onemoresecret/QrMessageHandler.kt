package com.onemoresecret

import org.onemoresecret.protocol.OmsProtocol

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.biometric.BiometricPrompt

import com.onemoresecret.crypto.AESUtil
import com.onemoresecret.crypto.CryptographyManager
import com.onemoresecret.crypto.MessageComposer
import com.onemoresecret.crypto.OneTimePassword
import java.io.ByteArrayInputStream
import java.util.Arrays
import java.util.NoSuchElementException
import javax.crypto.Cipher

import android.content.Context
import android.content.SharedPreferences
import androidx.navigation.NavController
import java.util.concurrent.atomic.AtomicBoolean
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers

interface QrMessageHandlerCallbacks {
    val context: Context
    val activity: MainActivity
    val navController: NavController
    val preferences: SharedPreferences
    val messageReceived: AtomicBoolean
    var nextPinRequestTimestamp: Long
    fun runPinProtected(onSuccess: Runnable, onCancel: Runnable?, evaluateNextPinRequestTimestamp: Boolean)
}

class QrMessageHandler(
    private val callbacks: QrMessageHandlerCallbacks,
    private val cryptographyManager: CryptographyManager
) {
    companion object {
        private val TAG = QrMessageHandler::class.java.simpleName
    }

    fun onMessage(message: String, callSetRecent: Boolean, popBackStack: Boolean = false, isFromNostr: Boolean = false) {
        Log.d(TAG, "onMessage entered. isFromNostr=$isFromNostr, length=${message.length}")
        if (!isFromNostr && callbacks.messageReceived.get()) {
            Log.d(TAG, "onMessage: callbacks.messageReceived is already true, returning")
            return
        }
        callbacks.messageReceived.set(true)

        val bArr = try { MessageComposer.decode(message) } catch (e: Exception) {
            callbacks.messageReceived.set(false)
            callbacks.activity.sendReply(ByteArray(0), true)
            Toast.makeText(callbacks.context, e.message ?: "Invalid OMS message", Toast.LENGTH_LONG).show()
            return
        }
        if (bArr == null) {
            Log.e(TAG, "MessageComposer.decode returned null for message!")
            Toast.makeText(
                callbacks.context,
                callbacks.context.getString(R.string.could_not_decode),
                Toast.LENGTH_LONG
            ).show()
            callbacks.messageReceived.set(false)
            callbacks.activity.sendReply(ByteArray(0), true)
            return
        }

        try {
            ByteArrayInputStream(bArr).use { bais ->
                OmsDataInputStream(bais).use { dataInputStream ->
                    val applicationId = if (OmsProtocol.hasMagic(bArr)) {
                        val h = OmsProtocol.readHeader(dataInputStream)
                        dataInputStream.reset()
                        when (h.kind) {
                            OmsProtocol.RSA -> MessageComposer.APPLICATION_RSA_AES_GENERIC
                            OmsProtocol.PASSWORD -> MessageComposer.APPLICATION_AES_ENCRYPTED_PRIVATE_KEY_TRANSFER
                            OmsProtocol.CONTROL -> {
                                OmsProtocol.readHeader(dataInputStream)
                                val id = OmsProtocol.readApplication(dataInputStream)
                                dataInputStream.reset()
                                id
                            }
                            else -> error("Unsupported OMS envelope")
                        }
                    } else dataInputStream.readUnsignedShort()
                    require(applicationId != MessageComposer.APPLICATION_KEY_REQUEST_PAIRING || isFromNostr) { "Paired key requests require authenticated Nostr" }
                    val bundle = Bundle().apply {
                        putByteArray(QRScreen.ARG_MESSAGE, bArr)
                        putInt(QRScreen.ARG_APPLICATION_ID, applicationId)
                    }


                    if (OneTimePassword(message).valid) {
                        Log.d(TAG, "calling TotpImportScreen")
                        navigateToTotpImport(bundle, popBackStack)
                    } else {
                        Log.d(TAG, String.format("Application-ID: %d", applicationId))

                        var closeSocketWaitingForReply = true

                        when (applicationId) {
                            MessageComposer.APPLICATION_AES_ENCRYPTED_PRIVATE_KEY_TRANSFER -> {
                                Log.d(TAG, "calling KeyImportScreen")
                                navigateToKeyImport(bundle, popBackStack)
                            }
                            MessageComposer.APPLICATION_KEY_REQUEST,
                            MessageComposer.APPLICATION_KEY_REQUEST_PAIRING,
                            MessageComposer.APPLICATION_OMS4WEB_CALLBACK_REQUEST -> {
                                closeSocketWaitingForReply = false
                                callbacks.runPinProtected(
                                    onSuccess = {
                                        Log.d(TAG, "calling " + "MessageScreen")
                                        navigateToMessage(bundle, popBackStack)
                                    },
                                    onCancel = {
                                        callbacks.activity.sendReply(ByteArray(0), true)
                                        callbacks.messageReceived.set(false)
                                    },
                                    evaluateNextPinRequestTimestamp = true
                                )
                            }
                            MessageComposer.APPLICATION_NOSTR_PAIRING -> {
                                closeSocketWaitingForReply = false
                                callbacks.runPinProtected(
                                    onSuccess = {
                                        Log.d(TAG, "calling MessageScreen for Nostr pairing")
                                        val payload = ByteArray(dataInputStream.available())
                                        dataInputStream.read(payload)
                                        bundle.putByteArray(QRScreen.ARG_MESSAGE, payload)

                                        navigateToMessage(bundle, popBackStack)
                                    },
                                    onCancel = {
                                        callbacks.messageReceived.set(false)
                                    },
                                    evaluateNextPinRequestTimestamp = true
                                )
                            }
                            MessageComposer.APPLICATION_ENCRYPTED_FILE,
                            MessageComposer.APPLICATION_ENCRYPTED_MESSAGE_DEPRECATED,
                            MessageComposer.APPLICATION_TOTP_URI_DEPRECATED,
                            MessageComposer.APPLICATION_RSA_AES_GENERIC -> {
                                dataInputStream.reset()
                                val rsaAesEnvelope = MessageComposer.readRsaAesEnvelope(dataInputStream)
                                val cipherText = if (rsaAesEnvelope.protocolHeader != null) dataInputStream.readBytes() else dataInputStream.readByteArray()

                                callbacks.runPinProtected(
                                    onSuccess = {
                                        showBiometricPromptForDecryption(
                                            rsaAesEnvelope,
                                            getAuthenticationCallback(
                                                rsaAesEnvelope,
                                                cipherText,
                                                if (callSetRecent) message else null,
                                                popBackStack
                                            )
                                        )
                                    },
                                    onCancel = {
                                        callbacks.activity.sendReply(ByteArray(0), true)
                                        callbacks.messageReceived.set(false)
                                    },
                                    evaluateNextPinRequestTimestamp = true
                                )
                            }
                            else -> Log.e(TAG, "No processor defined for application ID " + Integer.toHexString(applicationId))
                        }

                        if (closeSocketWaitingForReply) {
                            callbacks.activity.sendReply(ByteArray(0), true)
                        }
                    }
                }
            }
        } catch (ex: Exception) {
            Util.printStackTrace(ex)
            callbacks.messageReceived.set(false)
            callbacks.activity.sendReply(ByteArray(0), true)
        }
    }

    private fun showBiometricPromptForDecryption(
        rsaAesEnvelope: MessageComposer.RsaAesEnvelope,
        authenticationCallback: BiometricPrompt.AuthenticationCallback
    ) {
        try {
            val keyStoreEntry = cryptographyManager.getByFingerprint(rsaAesEnvelope.fingerprint, callbacks.preferences)
                ?: throw NoSuchElementException(
                    String.format(
                        callbacks.context.getString(R.string.no_key_found),
                        Util.byteArrayToHex(rsaAesEnvelope.fingerprint)
                    )
                )

            val biometricPrompt = BiometricPrompt(callbacks.activity, authenticationCallback)

            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle(callbacks.context.getString(R.string.prompt_info_title))
                .setSubtitle(
                    String.format(
                        callbacks.context.getString(R.string.prompt_info_subtitle),
                        keyStoreEntry.alias
                    )
                )
                .setDescription(callbacks.context.getString(R.string.prompt_info_description))
                .setNegativeButtonText(callbacks.context.getString(android.R.string.cancel))
                .setConfirmationRequired(false)
                .build()

            val cipher = cryptographyManager.getInitializedMasterRsaCipher(Cipher.DECRYPT_MODE)

            callbacks.context.mainExecutor.execute {
                biometricPrompt.authenticate(
                    promptInfo,
                    BiometricPrompt.CryptoObject(cipher)
                )
            }
        } catch (ex: Exception) {
            callbacks.messageReceived.set(false)
            callbacks.activity.sendReply(ByteArray(0), true)
            Util.printStackTrace(ex)
            callbacks.context.mainExecutor.execute {
                Toast.makeText(
                    callbacks.context,
                    ex.message ?: ex.javaClass.name,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun getAuthenticationCallback(
        rsaAesEnvelope: MessageComposer.RsaAesEnvelope,
        cipherText: ByteArray,
        optOriginalMessage: String?,
        popBackStack: Boolean
    ): BiometricPrompt.AuthenticationCallback {
        return object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                callbacks.messageReceived.set(false)
                val activity = callbacks.activity
                activity.lifecycleScope.launch(Dispatchers.IO) { activity.sendReply(ByteArray(0), true) }
                callbacks.nextPinRequestTimestamp = 0
                activity.lifecycleScope.launch(Dispatchers.IO) { OmsFileProvider.purgeTmp(callbacks.context) }
                Log.d(TAG, String.format("Authentication failed: %s (%s)", errString, errorCode))
                callbacks.context.mainExecutor.execute {
                    Toast.makeText(callbacks.context, "$errString ($errorCode)", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val masterRsaCipher = result.cryptoObject?.cipher!!
                val keyStoreEntry = cryptographyManager.getByFingerprint(rsaAesEnvelope.fingerprint, callbacks.preferences)!!

                val userRsaCipherBox = cryptographyManager.getInitializedUserRsaCipher(
                    masterRsaCipher,
                    keyStoreEntry,
                    rsaAesEnvelope.rsaTransformation,
                    Cipher.DECRYPT_MODE
                )

                try {
                    val aesSecretKeyData = try { userRsaCipherBox.cipher.doFinal(rsaAesEnvelope.encryptedAesSecretKey) } finally { userRsaCipherBox.wipe.invoke() }

                    val payload = try { if (rsaAesEnvelope.protocolHeader != null) OmsProtocol.open(rsaAesEnvelope.protocolHeader, aesSecretKeyData, cipherText) else AESUtil.process(
                        Cipher.DECRYPT_MODE,
                        cipherText,
                        aesSecretKeyData,
                        rsaAesEnvelope.iv,
                        rsaAesEnvelope.aesTransformation
                    )

                    } finally { aesSecretKeyData.fill(0) }

                    afterDecrypt(rsaAesEnvelope, payload, optOriginalMessage, popBackStack, keyStoreEntry.public)
                } catch (ex: Exception) {
                    Util.printStackTrace(ex)
                    callbacks.messageReceived.set(false)
                    callbacks.activity.sendReply(ByteArray(0), true)
                    Toast.makeText(
                        callbacks.activity,
                        ex.message ?: String.format(
                            callbacks.context.getString(R.string.authentication_failed_s),
                            ex.javaClass.name
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            override fun onAuthenticationFailed() {
                callbacks.messageReceived.set(false)
                callbacks.nextPinRequestTimestamp = 0
                Log.d(TAG, "User biometrics rejected")
                callbacks.context.mainExecutor.execute {
                    Toast.makeText(
                        callbacks.context,
                        callbacks.context.getString(R.string.auth_failed),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun afterDecrypt(
        rsaAesEnvelope: MessageComposer.RsaAesEnvelope,
        payload: ByteArray,
        optOriginalMessage: String?,
        popBackStack: Boolean,
        publicKeyMaterial: ByteArray
    ) {
        ByteArrayInputStream(payload).use { bais ->
            OmsDataInputStream(bais).use { dataInputStream ->
                val bundle = Bundle().apply {
                    putByteArray(QRScreen.ARG_MESSAGE, payload)
                    if (rsaAesEnvelope.protocolHeader == null) putByteArray(QRScreen.ARG_UPGRADE_PUBLIC_KEY, publicKeyMaterial)
                }

                when (rsaAesEnvelope.applicationId) {
                    MessageComposer.APPLICATION_RSA_AES_GENERIC -> {
                        val applicationId = if (rsaAesEnvelope.protocolHeader != null) OmsProtocol.readApplication(dataInputStream) else dataInputStream.readUnsignedShort()
                        Log.d(TAG, "payload AI $applicationId")
                        bundle.putInt(QRScreen.ARG_APPLICATION_ID, applicationId)

                        when (applicationId) {
                            MessageComposer.APPLICATION_BITCOIN_ADDRESS,
                            MessageComposer.APPLICATION_ENCRYPTED_MESSAGE,
                            MessageComposer.APPLICATION_ENCRYPTED_OTP,
                            org.onemoresecret.protocol.RemoteExecution.APPLICATION_ENROLLMENT,
                            MessageComposer.APPLICATION_TOTP_URI,
                            MessageComposer.APPLICATION_NOSTR_PAIRING -> {
                                bundle.putByteArray(QRScreen.ARG_MESSAGE, if (rsaAesEnvelope.protocolHeader != null) dataInputStream.readBytes() else dataInputStream.readByteArray())
                                Log.d(TAG, "calling MessageScreen")
                                navigateToMessage(bundle, popBackStack)
                            }
                            else -> throw IllegalArgumentException(
                                "No processor defined for application ID " + Integer.toHexString(rsaAesEnvelope.applicationId)
                            )
                        }
                    }
                    MessageComposer.APPLICATION_ENCRYPTED_MESSAGE_DEPRECATED,
                    MessageComposer.APPLICATION_TOTP_URI_DEPRECATED -> {
                        bundle.putInt(QRScreen.ARG_APPLICATION_ID, rsaAesEnvelope.applicationId)
                        Log.d(TAG, "calling MessageScreen")
                        navigateToMessage(bundle, popBackStack)
                    }
                    else -> throw IllegalArgumentException(
                        "No processor defined for application ID " + Integer.toHexString(rsaAesEnvelope.applicationId)
                    )
                }

                if (optOriginalMessage == null) return

                val applicationId = bundle.getInt(QRScreen.ARG_APPLICATION_ID)
                if (!MessageComposer.isApplicationIdStorableInRecent(applicationId)) return

                QrRecentManager.setRecent(
                    callbacks.preferences,
                    optOriginalMessage,
                    applicationId
                )
            }
        }
    }

    private fun navigateToMessage(bundle: Bundle, popBackStack: Boolean) {
        try {
            val qrEntry = callbacks.navController.getBackStackEntry<com.onemoresecret.navigation.QrRoute>()
            qrEntry.savedStateHandle[QRScreen.ARG_UPGRADE_PUBLIC_KEY] = bundle.getByteArray(QRScreen.ARG_UPGRADE_PUBLIC_KEY)
            qrEntry.savedStateHandle[QRScreen.ARG_MESSAGE] = bundle.getByteArray(QRScreen.ARG_MESSAGE)
            qrEntry.savedStateHandle[QRScreen.ARG_APPLICATION_ID] = bundle.getInt(QRScreen.ARG_APPLICATION_ID)
            callbacks.navController.popBackStack<com.onemoresecret.navigation.QrRoute>(inclusive = false)
            callbacks.navController.navigate(com.onemoresecret.navigation.MessageRoute(popBackStack = popBackStack))
        } catch (_: Exception) {
            callbacks.navController.currentBackStackEntry?.savedStateHandle?.let {
                it[QRScreen.ARG_UPGRADE_PUBLIC_KEY] = bundle.getByteArray(QRScreen.ARG_UPGRADE_PUBLIC_KEY)
                it[QRScreen.ARG_MESSAGE] = bundle.getByteArray(QRScreen.ARG_MESSAGE)
                it[QRScreen.ARG_APPLICATION_ID] = bundle.getInt(QRScreen.ARG_APPLICATION_ID)
            }
            callbacks.navController.navigate(com.onemoresecret.navigation.MessageRoute(popBackStack = popBackStack))
        }
    }

    private fun navigateToTotpImport(bundle: Bundle, popBackStack: Boolean) {
        try {
            val qrEntry = callbacks.navController.getBackStackEntry<com.onemoresecret.navigation.QrRoute>()
            qrEntry.savedStateHandle[QRScreen.ARG_MESSAGE] = bundle.getByteArray(QRScreen.ARG_MESSAGE)
            qrEntry.savedStateHandle[QRScreen.ARG_APPLICATION_ID] = bundle.getInt(QRScreen.ARG_APPLICATION_ID)
            callbacks.navController.popBackStack<com.onemoresecret.navigation.QrRoute>(inclusive = false)
            callbacks.navController.navigate(com.onemoresecret.navigation.TotpImportRoute(popBackStack = popBackStack))
        } catch (_: Exception) {
            callbacks.navController.currentBackStackEntry?.savedStateHandle?.let {
                it[QRScreen.ARG_MESSAGE] = bundle.getByteArray(QRScreen.ARG_MESSAGE)
                it[QRScreen.ARG_APPLICATION_ID] = bundle.getInt(QRScreen.ARG_APPLICATION_ID)
            }
            callbacks.navController.navigate(com.onemoresecret.navigation.TotpImportRoute(popBackStack = popBackStack))
        }
    }

    private fun navigateToKeyImport(bundle: Bundle, popBackStack: Boolean) {
        try {
            val qrEntry = callbacks.navController.getBackStackEntry<com.onemoresecret.navigation.QrRoute>()
            qrEntry.savedStateHandle[QRScreen.ARG_MESSAGE] = bundle.getByteArray(QRScreen.ARG_MESSAGE)
            qrEntry.savedStateHandle[QRScreen.ARG_APPLICATION_ID] = bundle.getInt(QRScreen.ARG_APPLICATION_ID)
            callbacks.navController.popBackStack<com.onemoresecret.navigation.QrRoute>(inclusive = false)
            callbacks.navController.navigate(com.onemoresecret.navigation.KeyImportRoute(popBackStack = popBackStack))
        } catch (_: Exception) {
            callbacks.navController.currentBackStackEntry?.savedStateHandle?.let {
                it[QRScreen.ARG_MESSAGE] = bundle.getByteArray(QRScreen.ARG_MESSAGE)
                it[QRScreen.ARG_APPLICATION_ID] = bundle.getInt(QRScreen.ARG_APPLICATION_ID)
            }
            callbacks.navController.navigate(com.onemoresecret.navigation.KeyImportRoute(popBackStack = popBackStack))
        }
    }
}

