package com.silasha.diaryvault.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.silasha.diaryvault.R
import com.silasha.diaryvault.VaultViewModel
import com.silasha.diaryvault.auth.PhoneNumberNormalizer
import com.silasha.diaryvault.billing.BillingConfig
import com.silasha.diaryvault.config.MemorialConfig
import com.silasha.diaryvault.service.MemorialStatus
import com.silasha.diaryvault.ui.components.localizedString
import com.silasha.diaryvault.ui.theme.VaultColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private enum class MemorialStep { Overview, ConfirmPhrase, Otp }

/** Settings primary CTA pattern: white label on seal — cream paper washes out on burgundy. */
@Composable
private fun memorialPrimaryButtonColors() = ButtonDefaults.buttonColors(
    containerColor = VaultColors.seal,
    contentColor = Color.White,
    disabledContainerColor = VaultColors.seal.copy(alpha = 0.45f),
    disabledContentColor = Color.White.copy(alpha = 0.85f),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemorialModeScreen(
    viewModel: VaultViewModel,
    onBack: () -> Unit,
    onOpenPaywall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val scope = rememberCoroutineScope()
    val memorial by viewModel.memorialState.collectAsState()
    val memorialBusy by viewModel.memorialBusy.collectAsState()
    val memorialError by viewModel.memorialError.collectAsState()
    val billingTier by viewModel.billingTier.collectAsState()
    val hasLiveFirebase by viewModel.hasLiveFirebaseAuth.collectAsState()
    val phone = viewModel.accountPhone

    var step by remember { mutableStateOf(MemorialStep.Overview) }
    var confirmPhrase by remember { mutableStateOf("") }
    var otpCode by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) {
        viewModel.refreshBillingEntitlement()
        viewModel.refreshMemorialMode()
    }
    LaunchedEffect(memorial.status) {
        while (isActive && memorial.status == MemorialStatus.COOLING) {
            delay(30_000)
            tick += 1
            viewModel.refreshMemorialMode()
        }
    }

    val errorText = localError ?: memorialError
    // Same Plus/Pro source as Settings plan row (BillingStub prefs / future Play Billing).
    val isPaid = billingTier.isAtLeast(BillingConfig.Tier.AUTHOR_PLUS)
    val busy = memorialBusy

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        localizedString(R.string.memorial_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = localizedString(R.string.common_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                statusLabel(memorial.status),
                style = MaterialTheme.typography.titleMedium,
                color = VaultColors.ink,
            )
            Text(
                localizedString(R.string.memorial_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = VaultColors.inkMuted,
            )

            when (memorial.status) {
                MemorialStatus.NONE -> {
                    if (!hasLiveFirebase || phone.isNullOrBlank()) {
                        Text(
                            localizedString(R.string.memorial_need_phone),
                            style = MaterialTheme.typography.bodyMedium,
                            color = VaultColors.inkMuted,
                        )
                    } else if (!isPaid) {
                        Text(
                            localizedString(R.string.memorial_paywall_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = VaultColors.inkMuted,
                        )
                        Button(
                            onClick = onOpenPaywall,
                            colors = memorialPrimaryButtonColors(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                localizedString(R.string.memorial_paywall_cta),
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                    } else {
                        when (step) {
                            MemorialStep.Overview -> {
                                ConsequencesBlock()
                                Button(
                                    onClick = {
                                        localError = null
                                        step = MemorialStep.ConfirmPhrase
                                    },
                                    enabled = !busy,
                                    colors = memorialPrimaryButtonColors(),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        localizedString(R.string.memorial_continue),
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                }
                            }
                            MemorialStep.ConfirmPhrase -> {
                                ConsequencesBlock()
                                Text(
                                    localizedString(R.string.memorial_confirm_prompt),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VaultColors.inkMuted,
                                )
                                OutlinedTextField(
                                    value = confirmPhrase,
                                    onValueChange = { confirmPhrase = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    placeholder = { Text(MemorialConfig.CONFIRM_PHRASE) },
                                )
                                Button(
                                    onClick = {
                                        scope.launch {
                                            localError = null
                                            val ok = confirmPhrase.trim().uppercase() ==
                                                MemorialConfig.CONFIRM_PHRASE
                                            if (!ok) return@launch
                                            val err = viewModel.sendMemorialOtp(activity)
                                            if (err != null) {
                                                localError = err
                                            } else {
                                                step = MemorialStep.Otp
                                                otpCode = ""
                                            }
                                        }
                                    },
                                    enabled = !busy &&
                                        confirmPhrase.trim().uppercase() == MemorialConfig.CONFIRM_PHRASE,
                                    colors = memorialPrimaryButtonColors(),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        localizedString(R.string.memorial_confirm_send_otp),
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                }
                            }
                            MemorialStep.Otp -> {
                                Text(
                                    localizedString(R.string.memorial_otp_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = VaultColors.inkMuted,
                                )
                                Text(
                                    PhoneNumberNormalizer.maskedDisplay(phone),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VaultColors.ink,
                                )
                                OutlinedTextField(
                                    value = otpCode,
                                    onValueChange = { otpCode = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    placeholder = {
                                        Text(localizedString(R.string.auth_otp_placeholder))
                                    },
                                )
                                Button(
                                    onClick = {
                                        scope.launch {
                                            localError = null
                                            val err = viewModel.verifyMemorialOtpAndActivate(otpCode)
                                            if (err != null) {
                                                localError = err
                                            } else {
                                                step = MemorialStep.Overview
                                                otpCode = ""
                                                confirmPhrase = ""
                                            }
                                        }
                                    },
                                    enabled = !busy && otpCode.isNotBlank(),
                                    colors = memorialPrimaryButtonColors(),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        localizedString(R.string.memorial_otp_verify),
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                }
                            }
                        }
                    }
                }
                MemorialStatus.COOLING -> {
                    val remaining = memorial.coolingRemainingMs()
                    Text(
                        if (remaining == null) {
                            localizedString(R.string.memorial_cooling_countdown_unknown)
                        } else {
                            val hours = (remaining / 3_600_000L).toInt()
                            val minutes = ((remaining % 3_600_000L) / 60_000L).toInt()
                            localizedString(
                                R.string.memorial_cooling_countdown,
                                hours,
                                minutes,
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = VaultColors.ink,
                    )
                    // Force recomposition on tick.
                    Spacer(Modifier.height((tick % 2).dp))
                    Text(
                        localizedString(R.string.memorial_cooling_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultColors.inkMuted,
                    )
                    TextButton(
                        onClick = {
                            scope.launch {
                                localError = null
                                localError = viewModel.cancelMemorialCooling()
                            }
                        },
                        enabled = !busy,
                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFC0392B)),
                    ) {
                        Text(localizedString(R.string.memorial_cooling_cancel))
                    }
                }
                MemorialStatus.ACTIVE -> {
                    Text(
                        localizedString(R.string.memorial_active_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = VaultColors.inkMuted,
                    )
                    Text(
                        localizedString(R.string.memorial_active_no_reverse),
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultColors.inkMuted,
                    )
                }
            }

            if (!errorText.isNullOrBlank()) {
                Text(
                    errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFC0392B),
                )
            }
        }
    }
}

@Composable
private fun ConsequencesBlock() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            localizedString(R.string.memorial_consequences_title),
            style = MaterialTheme.typography.titleSmall,
            color = VaultColors.ink,
        )
        Bullet(localizedString(R.string.memorial_consequences_cooling))
        Bullet(localizedString(R.string.memorial_consequences_vault))
        Bullet(localizedString(R.string.memorial_consequences_mirror))
        Bullet(localizedString(R.string.memorial_consequences_irreversible))
    }
}

@Composable
private fun Bullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("•", color = VaultColors.seal)
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = VaultColors.inkMuted,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun statusLabel(status: MemorialStatus): String = when (status) {
    MemorialStatus.NONE -> localizedString(R.string.memorial_status_none)
    MemorialStatus.COOLING -> localizedString(R.string.memorial_status_cooling)
    MemorialStatus.ACTIVE -> localizedString(R.string.memorial_status_active)
}
