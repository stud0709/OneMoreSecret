package com.onemoresecret.msg_fragment_plugins

import androidx.compose.runtime.Composable
import androidx.fragment.app.FragmentActivity
import com.onemoresecret.remote.RemoteActionsContent
import com.onemoresecret.remote.RemoteCredential

/** Reached only after decrypting an OMS RSA envelope with biometric authentication. */
class MsgPluginRemoteEnrollment(activity: FragmentActivity, data: ByteArray?, onBack: () -> Unit) : MessageFragmentPlugin(activity, onBack) {
    private var credential: RemoteCredential? = RemoteCredential.enroll(requireNotNull(data))
    override val showVisibilityButton = false
    override fun showBiometricPromptForDecryption() { /* The enrollment envelope has already been authenticated. */ }
    @Composable override fun MessageView(hiddenState: Boolean) {
        credential?.let { RemoteActionsContent(it) { credential = null; onNavigateBack() } }
    }
    override fun onDestroyView() { credential = null }
}
