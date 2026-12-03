package com.silasha.diaryvault.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.silasha.diaryvault.R
import com.silasha.diaryvault.auth.PhoneNumberNormalizer
import com.silasha.diaryvault.service.MemorialChatErrors
import com.silasha.diaryvault.service.MemorialChatException
import com.silasha.diaryvault.service.MemorialChatService
import com.silasha.diaryvault.ui.components.AuthDialPhoneRow
import com.silasha.diaryvault.ui.components.dialCodeFromLabel
import com.silasha.diaryvault.ui.components.localizedString
import com.silasha.diaryvault.ui.theme.VaultColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FindMemorialScreen(
    onBack: () -> Unit,
    onOpenChat: (authorUid: String, displayName: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val scope = rememberCoroutineScope()
    val dialOptions = remember {
        listOf(
            activity.getString(R.string.auth_dial_tw),
            activity.getString(R.string.auth_dial_hk),
            activity.getString(R.string.auth_dial_cn),
            activity.getString(R.string.auth_dial_my),
            activity.getString(R.string.auth_dial_sg),
            activity.getString(R.string.auth_dial_th),
            activity.getString(R.string.auth_dial_jp),
        )
    }
    var dialCode by remember { mutableStateOf(activity.getString(R.string.auth_dial_hk)) }
    var dialExpanded by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val dial = PhoneNumberNormalizer.RegionDial.fromCode(dialCodeFromLabel(dialCode))
        ?: PhoneNumberNormalizer.RegionDial.HK
    val canSearch = phone.isNotBlank() && !busy &&
        PhoneNumberNormalizer.isPlausibleNationalNumber(dial, phone)

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        localizedString(R.string.memorial_find_title),
                        color = VaultColors.ink,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = localizedString(R.string.common_back),
                            tint = VaultColors.ink,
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
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                localizedString(R.string.memorial_find_intro),
                style = MaterialTheme.typography.bodyLarge,
                color = VaultColors.inkMuted,
            )
            AuthDialPhoneRow(
                dialLabel = dialCode,
                dialExpanded = dialExpanded,
                onDialExpandedChange = { dialExpanded = it },
                dialOptions = dialOptions,
                onDialSelected = { dialCode = it },
                phone = phone,
                onPhoneChange = {
                    phone = PhoneNumberNormalizer.normalizePhoneInput(it)
                    error = null
                },
                phonePlaceholder = localizedString(R.string.memorial_find_phone_placeholder),
                enabled = !busy,
            )
            if (error != null) {
                Text(
                    error ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = VaultColors.seal,
                )
            }
            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        error = null
                        try {
                            val e164 = PhoneNumberNormalizer.composeE164(dial, phone)
                            val hit = MemorialChatService.lookupByPhone(e164)
                            onOpenChat(hit.authorUid, hit.displayName)
                        } catch (_: MemorialChatException.NotFound) {
                            error = activity.getString(R.string.memorial_find_not_found)
                        } catch (_: MemorialChatException.NotSignedIn) {
                            error = activity.getString(R.string.memorial_find_need_sign_in)
                        } catch (e: MemorialChatException.Precondition) {
                            error = MemorialChatErrors.displayMessage(
                                e,
                                activity.getString(R.string.memorial_find_not_found),
                            )
                        } catch (e: Exception) {
                            error = MemorialChatErrors.displayMessage(
                                e,
                                activity.getString(R.string.memorial_find_error),
                            )
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = canSearch,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VaultColors.seal,
                    contentColor = Color.White,
                    disabledContainerColor = VaultColors.seal.copy(alpha = 0.45f),
                    disabledContentColor = Color.White.copy(alpha = 0.85f),
                ),
            ) {
                Text(
                    if (busy) {
                        localizedString(R.string.memorial_find_searching)
                    } else {
                        localizedString(R.string.memorial_find_submit)
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
