package id.web.shanev.space.ui.screens

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import id.web.shanev.space.R
import id.web.shanev.space.security.PinCrypto
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.theme.LocalShanevPalette

/**
 * App-lock gate. Unlocks with the Shanev PIN, or with biometrics / device
 * credential when the device supports it.
 */
@Composable
fun LockScreen(
    encryptedPinVerifier: String?,
    onUnlocked: () -> Unit
) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var attempts by remember { mutableIntStateOf(0) }

    val biometricAvailable = remember {
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun launchBiometric() {
        val activity = context as? FragmentActivity ?: return
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    onUnlocked()
                }

                override fun onAuthenticationError(
                    errorCode: Int,
                    errString: CharSequence
                ) {
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    ) {
                        error = errString.toString()
                    }
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Shanev Space")
            .setSubtitle("Use biometrics or your device credential")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        prompt.authenticate(info)
    }

    LaunchedEffect(Unit) {
        if (biometricAvailable) launchBiometric()
    }

    fun submitPin(candidate: String) {
        if (PinCrypto.verify(candidate, encryptedPinVerifier)) {
            onUnlocked()
        } else {
            attempts++
            pin = ""
            error = if (attempts >= 5) {
                "Too many attempts. Use biometrics or your device credential."
            } else {
                "Incorrect PIN"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .padding(horizontal = 36.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(24.dp))
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(
                    Brush.linearGradient(
                        listOf(palette.accent, palette.accent.copy(alpha = 0.55f))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            ShanevIcon(R.drawable.ic_lock, null, tint = Color.White, size = 34.dp)
        }
        Spacer(Modifier.height(22.dp))
        Text(
            "Shanev Space is locked",
            style = MaterialTheme.typography.headlineSmall,
            color = palette.textPrimary
        )
        Text(
            error ?: "Enter your PIN to continue",
            style = MaterialTheme.typography.bodyMedium,
            color = if (error != null) palette.danger else palette.textSecondary
        )
        Spacer(Modifier.height(28.dp))
        PinDots(pin = pin)
        Spacer(Modifier.height(28.dp))
        PinPad(
            onDigit = { digit ->
                if (pin.length < 6) {
                    error = null
                    pin += digit
                    // PINs are 4-6 digits; verify as soon as a valid length
                    // matches, and always at 6 digits.
                    if (pin.length == 6) submitPin(pin)
                }
            },
            onBackspace = { pin = pin.dropLast(1) }
        )
        Spacer(Modifier.height(14.dp))
        if (pin.length in 4..5) {
            TextButton(onClick = { submitPin(pin) }) {
                Text("Unlock", color = palette.accent)
            }
        }
        if (biometricAvailable) {
            TextButton(onClick = { launchBiometric() }) {
                ShanevIcon(
                    R.drawable.ic_fingerprint, null,
                    tint = palette.accent, size = 18.dp
                )
                Spacer(Modifier.padding(horizontal = 4.dp))
                Text("Use biometrics", color = palette.accent)
            }
        }
        Spacer(Modifier.weight(1f))
        Text(
            "Your sessions stay on this device.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
            modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
