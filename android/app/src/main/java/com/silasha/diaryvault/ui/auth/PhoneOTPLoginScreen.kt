package com.silasha.diaryvault.ui.auth

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silasha.diaryvault.R
import com.silasha.diaryvault.VaultViewModel
import com.silasha.diaryvault.auth.PhoneNumberNormalizer
import com.silasha.diaryvault.auth.SmsAuthPath
import com.silasha.diaryvault.config.AuthConfig
import com.silasha.diaryvault.ui.components.AuthCreamField
import com.silasha.diaryvault.ui.components.AuthDialPhoneRow
import com.silasha.diaryvault.ui.components.VaultBrandHeader
import com.silasha.diaryvault.ui.components.dialCodeFromLabel
import com.silasha.diaryvault.ui.components.localizedString
import com.silasha.diaryvault.ui.theme.VaultBackground
import com.silasha.diaryvault.ui.theme.VaultColors
import kotlinx.coroutines.delay

/**
 * Phone SMS OTP gate — dial **+86** → Aliyun when secrets are set (Firebase fallback if not);
 * other dials → Firebase Phone Auth when `google-services.json` is present, else local stub.
 * Customer UI only — no DEBUG / stub / local-session chrome (prefs: no developer chrome).
 *
 * Layout hierarchy mirrors iOS AuthGate: brand → headline → phone → OTP → verify,
 * with a readable resend countdown. Phone stays editable after send (edit resets session);
 * no separate “change number” link. SMS routing untouched.
 */
@Composable
fun PhoneOTPLoginScreen(viewModel: VaultViewModel) {
    val activity = LocalContext.current as ComponentActivity
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var dialCode by remember { mutableStateOf(activity.getString(R.string.auth_dial_tw)) }
    var dialExpanded by remember { mutableStateOf(false) }

    val session by viewModel.otpSession.collectAsState()
    val busy by viewModel.authBusy.collectAsState()
    val error by viewModel.authError.collectAsState()
    val sent = session != null
    // Firebase Phone Auth may open Play Integrity / reCAPTCHA; real Aliyun +86 does not.
    // Pre-send +86 assumes Aliyun (no browser check); after send, trust session.path.
    val usesFirebaseAppVerification =
        viewModel.smsProviderKind == AuthConfig.SMSProviderKind.FIREBASE &&
            when {
                sent -> session?.path == SmsAuthPath.FIREBASE
                else -> dialCodeFromLabel(dialCode) != "+86"
            }

    var resendCooldown by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        // Gate is always sign-in — clear any leftover Settings link/change intent.
        viewModel.beginPhoneAuthIntent(VaultViewModel.PhoneAuthIntent.SignIn)
    }
    LaunchedEffect(session?.verificationID) {
        if (session != null) {
            resendCooldown = 60
            while (resendCooldown > 0) {
                delay(1000)
                resendCooldown--
            }
        } else {
            resendCooldown = 0
        }
    }

    val dialOptionRes = listOf(
        R.string.auth_dial_tw,
        R.string.auth_dial_hk,
        R.string.auth_dial_cn,
        R.string.auth_dial_my,
        R.string.auth_dial_sg,
        R.string.auth_dial_th,
        R.string.auth_dial_jp,
    )
    val dialOptions = dialOptionRes.map { localizedString(it) }
    // Redmi 9C-class (~360×640–800dp usable): slight compacting; keep brand→headline→fields airy.
    val compact = LocalConfiguration.current.screenHeightDp < 720
    val sectionGap = if (compact) 22.dp else 28.dp
    val headlineSize = if (compact) 20.sp else 22.sp

    VaultBackground {
        Column(
            Modifier
                .fillMaxSize()
                // enableEdgeToEdge() — pad status / nav / cutout / IME (fixed 48.dp top was not enough on MIUI).
                .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 24.dp else 28.dp)
                .padding(top = if (compact) 20.dp else 32.dp, bottom = 32.dp),
        ) {
            // brand → headline (iOS AuthGate: no tagline / body clutter under brand)
            VaultBrandHeader(
                title = localizedString(R.string.brand_name),
                subtitle = null,
                compact = compact,
            )

            Spacer(Modifier.height(sectionGap))

            Text(
                localizedString(R.string.auth_headline),
                fontFamily = FontFamily.Serif,
                fontSize = headlineSize,
                fontWeight = FontWeight.Normal,
                color = VaultColors.ink,
            )

            Spacer(Modifier.height(sectionGap))

            // phone
            Text(
                localizedString(R.string.auth_phone_label),
                style = MaterialTheme.typography.bodyMedium,
                color = VaultColors.inkMuted,
            )
            Spacer(Modifier.height(10.dp))
            AuthDialPhoneRow(
                dialLabel = dialCode,
                dialExpanded = dialExpanded,
                onDialExpandedChange = { dialExpanded = it },
                dialOptions = dialOptions,
                onDialSelected = { label ->
                    if (label != dialCode && sent) {
                        code = ""
                        viewModel.resetOtpSession()
                    }
                    dialCode = label
                },
                phone = phone,
                onPhoneChange = {
                    // ASCII-normalize full-width MIUI digits so E.164 matches Console test list.
                    val next = PhoneNumberNormalizer.normalizePhoneInput(it)
                    // iOS parity: phone stays editable after send; editing drops the OTP challenge.
                    if (next != phone && sent) {
                        code = ""
                        viewModel.resetOtpSession()
                    } else {
                        viewModel.clearAuthError()
                    }
                    phone = next
                },
                phonePlaceholder = localizedString(R.string.auth_phone_placeholder),
                // Keep dial + national number editable before and after send (backspace / select-all /
                // clear). Only lock briefly while a network send/verify is in flight.
                enabled = !busy,
            )

            if (!sent) {
                if (busy && usesFirebaseAppVerification) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        localizedString(R.string.auth_sms_sending_security),
                        style = MaterialTheme.typography.bodyMedium,
                        color = VaultColors.inkMuted,
                    )
                }

                error?.let {
                    Spacer(Modifier.height(14.dp))
                    Text(it, color = VaultColors.seal, style = MaterialTheme.typography.bodyMedium)
                }

                Spacer(Modifier.height(if (compact) 22.dp else 28.dp))
                // Theme typography hardcodes ink — must set label color explicitly or seal CTA
                // becomes illegible (dark-on-dark on Redmi). White on seal matches Settings link CTA.
                Button(
                    onClick = { viewModel.sendPhoneCode(activity, phone.trim(), dialCode) },
                    enabled = !busy && phone.trim().length >= 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VaultColors.seal,
                        contentColor = Color.White,
                        disabledContainerColor = VaultColors.seal.copy(alpha = 0.35f),
                        disabledContentColor = Color.White.copy(alpha = 0.85f),
                    ),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(
                            localizedString(R.string.auth_phone_send),
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            } else {
                // OTP → verify (separate from phone send, matching iOS step rhythm)
                Spacer(Modifier.height(sectionGap))
                AuthCreamField(
                    value = code,
                    onValueChange = {
                        // ASCII-normalize full-width MIUI digits so Console `123456` matches.
                        code = PhoneNumberNormalizer.normalizeOtpDigits(it).take(6)
                        viewModel.clearAuthError()
                    },
                    enabled = !busy,
                    label = localizedString(R.string.auth_otp_label),
                    placeholder = localizedString(R.string.auth_otp_placeholder),
                    keyboardType = KeyboardType.Number,
                )

                error?.let {
                    Spacer(Modifier.height(14.dp))
                    Text(it, color = VaultColors.seal, style = MaterialTheme.typography.bodyMedium)
                }

                Spacer(Modifier.height(if (compact) 22.dp else 28.dp))
                Button(
                    onClick = { viewModel.verifyPhoneCode(code) },
                    enabled = !busy && code.length >= 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VaultColors.seal,
                        contentColor = Color.White,
                        disabledContainerColor = VaultColors.seal.copy(alpha = 0.35f),
                        disabledContentColor = Color.White.copy(alpha = 0.85f),
                    ),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(
                            localizedString(R.string.auth_otp_verify),
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                // Resend countdown — seal ink on light seal wash while cooling (iOS polish parity).
                Spacer(Modifier.height(12.dp))
                val cooling = resendCooldown > 0
                TextButton(
                    onClick = {
                        code = ""
                        viewModel.sendPhoneCode(activity, phone.trim(), dialCode, resend = true)
                    },
                    enabled = !busy && !cooling,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (cooling) {
                                Modifier.background(
                                    VaultColors.seal.copy(alpha = 0.22f),
                                    RoundedCornerShape(12.dp),
                                )
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    Text(
                        if (cooling) {
                            localizedString(R.string.auth_phone_resend_in, resendCooldown)
                        } else {
                            localizedString(R.string.auth_phone_resend)
                        },
                        color = if (cooling) VaultColors.seal else VaultColors.inkMuted,
                        fontWeight = if (cooling) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
