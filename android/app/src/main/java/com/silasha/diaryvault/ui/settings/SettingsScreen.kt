package com.silasha.diaryvault.ui.settings

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.silasha.diaryvault.R
import com.silasha.diaryvault.VaultViewModel
import com.silasha.diaryvault.auth.PhoneNumberNormalizer
import com.silasha.diaryvault.billing.BillingConfig
import com.silasha.diaryvault.model.AppLanguage
import com.silasha.diaryvault.service.FeedbackSubmitError
import com.silasha.diaryvault.service.FeedbackSubmitter
import com.silasha.diaryvault.ui.components.AuthDialPhoneRow
import com.silasha.diaryvault.ui.components.localizedString
import com.silasha.diaryvault.ui.theme.VaultColors
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CardBg = Color.White
private val CardRadius = 14.dp
private val Destructive = Color(0xFFC0392B)
private val DividerColor = Color(0xFFE8E2D8)

/**
 * Settings sections aligned with iOS SettingsView (#126) order:
 * 帳號 → 連結手機 → 訂閱 → 同步 → 隱私與資料 → 語言 → 建議 → 金庫 → 法律資訊
 * Customer UI only — no Developer / Firebase backend dumps (matches iOS SettingsDeveloperTools off).
 * No gray section footers (parity with iOS #126); transfer rows nest under one expandable group (#125).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: VaultViewModel,
    onOpenRecentlyDeleted: () -> Unit,
    onOpenMemorialMode: () -> Unit,
    onOpenFindMemorial: () -> Unit,
    onOpenPaywall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val scope = rememberCoroutineScope()
    val language by viewModel.language.collectAsState()
    val reminders by viewModel.gentleReminders.collectAsState()
    val name by viewModel.displayName.collectAsState()
    val accountSignedIn by viewModel.accountSignedIn.collectAsState()
    val billingActive by viewModel.billingActive.collectAsState()
    val billingTier by viewModel.billingTier.collectAsState()
    val billingExpirationMs by viewModel.billingExpirationMs.collectAsState()
    val hasLiveFirebase by viewModel.hasLiveFirebaseAuth.collectAsState()
    val hasLinkedPhone by viewModel.hasLinkedPhone.collectAsState()
    val otpSession by viewModel.otpSession.collectAsState()
    val authBusy by viewModel.authBusy.collectAsState()
    val authError by viewModel.authError.collectAsState()
    val authInfo by viewModel.authInfo.collectAsState()
    val lastSyncAt by viewModel.lastCloudSyncAt.collectAsState()
    val lastSyncError by viewModel.lastCloudSyncError.collectAsState()
    val isSyncing by viewModel.isSyncing.collectAsState()
    val recentlyDeleted by viewModel.recentlyDeletedEntries.collectAsState()
    val recentlyDeletedCount = recentlyDeleted.size
    val maskedPhone = viewModel.maskedAccountPhone

    LaunchedEffect(Unit) {
        viewModel.refreshBillingEntitlement()
    }

    var phoneNational by remember { mutableStateOf("") }
    var changePhoneNational by remember { mutableStateOf("") }
    var otpCode by remember { mutableStateOf("") }
    var changeOtpCode by remember { mutableStateOf("") }
    var dialRes by remember { mutableIntStateOf(R.string.auth_dial_tw) }
    var changeDialRes by remember { mutableIntStateOf(R.string.auth_dial_tw) }
    var dialExpanded by remember { mutableStateOf(false) }
    var changeDialExpanded by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var transferExpanded by remember { mutableStateOf(false) }
    var exportError by remember { mutableStateOf<String?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var importResultMessage by remember { mutableStateOf<String?>(null) }
    var showImportConfirm by remember { mutableStateOf(false) }
    var showNameEditDialog by remember { mutableStateOf(false) }
    var showChangePhoneDialog by remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf(name) }
    var isImporting by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var feedbackDraft by remember { mutableStateOf("") }
    var feedbackPhotoUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var isSubmittingFeedback by remember { mutableStateOf(false) }
    var feedbackStatusMessage by remember { mutableStateOf<String?>(null) }
    var resendCooldown by remember { mutableIntStateOf(0) }

    LaunchedEffect(otpSession?.verificationID) {
        if (otpSession == null) {
            resendCooldown = 0
            return@LaunchedEffect
        }
        resendCooldown = 60
        while (resendCooldown > 0) {
            delay(1_000)
            resendCooldown -= 1
        }
    }

    LaunchedEffect(authInfo, authBusy, showChangePhoneDialog) {
        if (!showChangePhoneDialog || authBusy) return@LaunchedEffect
        val info = authInfo ?: return@LaunchedEffect
        if (authError != null || info.isBlank()) return@LaunchedEffect
        // Success copy set by completePhoneAuth after changePhone.
        showChangePhoneDialog = false
        changePhoneNational = ""
        changeOtpCode = ""
    }

    val feedbackPhotoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = FeedbackSubmitter.MAX_IMAGES),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val room = FeedbackSubmitter.MAX_IMAGES - feedbackPhotoUris.size
        if (room <= 0) {
            feedbackStatusMessage = context.getString(R.string.settings_feedback_photos_max)
            return@rememberLauncherForActivityResult
        }
        val merged = (feedbackPhotoUris + uris).distinct().take(FeedbackSubmitter.MAX_IMAGES)
        if (uris.size > room || merged.size < feedbackPhotoUris.size + uris.size) {
            feedbackStatusMessage = context.getString(R.string.settings_feedback_photos_max)
        }
        feedbackPhotoUris = merged
    }

    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            importError = null
            importResultMessage = null
            try {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalArgumentException("unreadable")
                }
                val outcome = withContext(Dispatchers.IO) { viewModel.importVaultJson(bytes) }
                var message = context.getString(
                    R.string.settings_data_import_result,
                    outcome.added,
                    outcome.skippedDuplicates,
                    outcome.totalInFile,
                )
                if (outcome.mediaStripped > 0) {
                    message += "\n" + context.getString(
                        R.string.settings_data_import_media_note,
                        outcome.mediaStripped,
                    )
                }
                importResultMessage = message
            } catch (_: Exception) {
                importError = context.getString(R.string.settings_data_import_error)
            } finally {
                isImporting = false
            }
        }
    }

    fun presentExportShare() {
        exportError = null
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { viewModel.exportVaultJsonFile() }
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(
                        Intent.EXTRA_SUBJECT,
                        context.getString(R.string.settings_data_export_share_subject),
                    )
                    putExtra(
                        Intent.EXTRA_TEXT,
                        context.getString(R.string.settings_data_export_share_message),
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(
                        share,
                        context.getString(R.string.settings_data_export),
                    ),
                )
            } catch (_: Exception) {
                exportError = context.getString(R.string.settings_data_export_error)
            }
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
    val dialLabels = dialOptionRes.map { res -> res to localizedString(res) }
    val dialCode = localizedString(dialRes)
    val syncStatusText = when {
        hasLiveFirebase && lastSyncError != null ->
            localizedString(R.string.settings_cloud_status_error)
        hasLiveFirebase && lastSyncAt != null ->
            localizedString(R.string.settings_cloud_status_synced)
        hasLiveFirebase ->
            localizedString(R.string.settings_cloud_status_pending)
        accountSignedIn ->
            localizedString(R.string.settings_cloud_status_local_session)
        else ->
            localizedString(R.string.settings_cloud_status_signed_out)
    }
    val namePlaceholder = localizedString(R.string.onboarding_name_placeholder)
    val linkedPhoneLabel = when {
        maskedPhone != null -> maskedPhone
        hasLinkedPhone -> localizedString(R.string.settings_account_linked_yes)
        else -> localizedString(R.string.settings_change_phone_unlinked)
    }
    val canEditLinkedPhone = accountSignedIn && hasLiveFirebase && hasLinkedPhone
    val needsPhoneLink = accountSignedIn && hasLiveFirebase && !hasLinkedPhone
    val dialCodeChange = localizedString(changeDialRes)
    val linkOtpSent = otpSession != null && !showChangePhoneDialog
    val changeOtpSent = otpSession != null && showChangePhoneDialog
    val planName = when (billingTier) {
        BillingConfig.Tier.FREE -> localizedString(R.string.settings_billing_free)
        BillingConfig.Tier.AUTHOR_PLUS -> localizedString(R.string.settings_billing_active)
        BillingConfig.Tier.AUTHOR_PRO -> localizedString(R.string.settings_billing_active_pro)
    }
    val periodEnd = billingExpirationMs?.let { ms ->
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
    } ?: if (billingActive) {
        localizedString(R.string.settings_billing_period_play)
    } else {
        localizedString(R.string.settings_billing_period_none)
    }

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        // MainTabs owns bottom nav insets; TopAppBar still applies statusBars via defaults.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        localizedString(R.string.settings_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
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
                .padding(bottom = 24.dp),
        ) {
            // 1. 帳號
            SettingsCard(header = localizedString(R.string.settings_section_account)) {
                SettingsRow(
                    localizedString(R.string.settings_account_status),
                    localizedString(
                        if (accountSignedIn) R.string.settings_account_signed_in
                        else R.string.settings_account_signed_out,
                    ),
                )
                SettingsDivider()
                SettingsNameRow(
                    label = localizedString(R.string.settings_account_identity),
                    value = name,
                    placeholder = namePlaceholder,
                    onClick = {
                        nameDraft = name
                        showNameEditDialog = true
                    },
                )
                SettingsDivider()
                SettingsRow(
                    localizedString(R.string.settings_account_provider),
                    if (accountSignedIn) viewModel.accountProviderLabel
                    else "—",
                )
                SettingsDivider()
                if (canEditLinkedPhone) {
                    SettingsNameRow(
                        label = localizedString(R.string.settings_account_linked_phone),
                        value = linkedPhoneLabel,
                        placeholder = localizedString(R.string.settings_change_phone_unlinked),
                        onClick = {
                            changePhoneNational = ""
                            changeOtpCode = ""
                            viewModel.beginPhoneAuthIntent(VaultViewModel.PhoneAuthIntent.Change)
                            showChangePhoneDialog = true
                        },
                    )
                } else {
                    SettingsRow(
                        localizedString(R.string.settings_account_linked_phone),
                        localizedString(
                            if (hasLinkedPhone) R.string.settings_account_linked_yes
                            else R.string.settings_account_linked_no,
                        ),
                        valueColor = if (hasLinkedPhone) VaultColors.inkMuted else VaultColors.seal,
                    )
                }
                // Android: no 「已連結 Apple」 — Sign in with Apple is iOS-only backup.
                if (accountSignedIn) {
                    SettingsDivider()
                    SettingsActionRow(
                        title = localizedString(R.string.settings_account_sign_out),
                        color = Destructive,
                        onClick = viewModel::signOutAccount,
                    )
                }
            }

            // 2. 連結手機 — first-time link when signed in without phone (iOS needsPhoneLink parity).
            // Banner is phone-appropriate (not Apple-login copy). No Apple link section here.
            if (needsPhoneLink) {
                SettingsCard(
                    header = localizedString(R.string.settings_section_link_phone),
                ) {
                    Text(
                        localizedString(R.string.settings_link_phone_banner),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium,
                            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                            lineHeight = MaterialTheme.typography.bodyMedium.lineHeight,
                        ),
                        color = VaultColors.seal,
                        modifier = Modifier.padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 10.dp),
                    )
                    Text(
                        localizedString(R.string.auth_phone_label),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = VaultColors.inkMuted,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                    )
                    AuthDialPhoneRow(
                        dialLabel = dialCode,
                        dialExpanded = dialExpanded,
                        onDialExpandedChange = { dialExpanded = it },
                        dialOptions = dialLabels.map { it.second },
                        onDialSelected = { label ->
                            if (label != dialCode && linkOtpSent) {
                                otpCode = ""
                                viewModel.resetOtpSession()
                            }
                            dialRes = dialLabels.firstOrNull { it.second == label }?.first
                                ?: R.string.auth_dial_tw
                        },
                        phone = phoneNational,
                        onPhoneChange = {
                            val next = PhoneNumberNormalizer.normalizePhoneInput(it)
                            if (next != phoneNational && linkOtpSent) {
                                otpCode = ""
                                viewModel.resetOtpSession()
                            } else {
                                viewModel.clearAuthError()
                            }
                            phoneNational = next
                        },
                        phonePlaceholder = localizedString(R.string.auth_phone_placeholder),
                        enabled = !authBusy,
                        modifier = Modifier.padding(horizontal = 16.dp),
                        corner = 4.dp,
                    )
                    if (linkOtpSent) {
                        BasicTextField(
                            value = otpCode,
                            onValueChange = {
                                otpCode = PhoneNumberNormalizer.normalizeOtpDigits(it).take(6)
                                viewModel.clearAuthError()
                            },
                            enabled = !authBusy,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = TextStyle(
                                color = VaultColors.ink,
                                fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                            ),
                            cursorBrush = SolidColor(VaultColors.seal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .border(1.dp, VaultColors.line, RoundedCornerShape(4.dp))
                                .background(VaultColors.paper, RoundedCornerShape(4.dp))
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            decorationBox = { inner ->
                                if (otpCode.isEmpty()) {
                                    Text(
                                        localizedString(R.string.auth_otp_placeholder),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = VaultColors.inkMuted,
                                    )
                                }
                                inner()
                            },
                        )
                    }
                    authInfo?.takeIf { linkOtpSent || !authBusy }?.let { info ->
                        Text(
                            info,
                            style = MaterialTheme.typography.bodySmall,
                            color = VaultColors.inkMuted,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                    authError?.takeIf { !showChangePhoneDialog }?.let { err ->
                        Text(
                            err,
                            style = MaterialTheme.typography.bodySmall,
                            color = VaultColors.seal,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                    Button(
                        onClick = {
                            if (!linkOtpSent) {
                                viewModel.beginPhoneAuthIntent(VaultViewModel.PhoneAuthIntent.Link)
                                viewModel.sendPhoneCode(activity, phoneNational.trim(), dialCode)
                            } else {
                                viewModel.verifyPhoneCode(otpCode)
                            }
                        },
                        enabled = !authBusy &&
                            phoneNational.trim().length >= 6 &&
                            (!linkOtpSent || otpCode.length >= 4),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .height(44.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VaultColors.seal,
                            contentColor = Color.White,
                            disabledContainerColor = VaultColors.seal.copy(alpha = 0.35f),
                            disabledContentColor = Color.White.copy(alpha = 0.85f),
                        ),
                        elevation = ButtonDefaults.buttonElevation(
                            defaultElevation = 0.dp,
                            pressedElevation = 0.dp,
                        ),
                        shape = RoundedCornerShape(4.dp),
                    ) {
                        if (authBusy && !showChangePhoneDialog) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                color = Color.White,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(
                                localizedString(
                                    if (linkOtpSent) R.string.settings_link_phone_action
                                    else R.string.settings_link_phone_send,
                                ),
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                    }
                    if (linkOtpSent) {
                        TextButton(
                            onClick = {
                                otpCode = ""
                                viewModel.sendPhoneCode(
                                    activity,
                                    phoneNational.trim(),
                                    dialCode,
                                    resend = true,
                                )
                            },
                            enabled = !authBusy && resendCooldown <= 0,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                        ) {
                            Text(
                                if (resendCooldown > 0) {
                                    localizedString(
                                        R.string.settings_link_phone_resend_cooldown,
                                        resendCooldown,
                                    )
                                } else {
                                    localizedString(R.string.settings_link_phone_resend)
                                },
                                color = if (resendCooldown > 0) VaultColors.seal else VaultColors.inkMuted,
                            )
                        }
                    }
                }
            }

            // 3. 訂閱 (iOS #126 — above Sync)
            SettingsCard(
                header = localizedString(R.string.settings_section_billing),
            ) {
                SettingsRow(localizedString(R.string.settings_billing_plan), planName)
                SettingsDivider()
                SettingsRow(localizedString(R.string.settings_billing_expires), periodEnd)
                SettingsDivider()
                SettingsActionRow(
                    title = localizedString(R.string.settings_billing_manage),
                    color = VaultColors.seal,
                    onClick = onOpenPaywall,
                )
            }

            // 4. 同步
            SettingsCard(
                header = localizedString(R.string.settings_section_cloud),
            ) {
                SettingsRow(
                    localizedString(R.string.settings_cloud_status),
                    syncStatusText,
                )
                if (!lastSyncError.isNullOrBlank()) {
                    SettingsDivider()
                    Text(
                        lastSyncError ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = VaultColors.seal,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                SettingsDivider()
                SettingsActionRow(
                    title = localizedString(
                        if (isSyncing) R.string.settings_cloud_syncing
                        else R.string.settings_cloud_sync_now,
                    ),
                    color = if (hasLiveFirebase) VaultColors.seal else VaultColors.inkMuted,
                    onClick = {
                        if (hasLiveFirebase && !isSyncing) viewModel.syncNow()
                    },
                )
            }

            // 5. 隱私與資料 — nest export+import; delete stays outer (#125)
            SettingsCard(
                header = localizedString(R.string.settings_section_data),
            ) {
                SettingsExpandRow(
                    title = localizedString(R.string.settings_data_transfer),
                    expanded = transferExpanded,
                    onClick = { transferExpanded = !transferExpanded },
                )
                AnimatedVisibility(visible = transferExpanded) {
                    Column {
                        SettingsDivider()
                        SettingsActionRow(
                            title = localizedString(R.string.settings_data_export),
                            color = VaultColors.seal,
                            onClick = { presentExportShare() },
                            indented = true,
                        )
                        if (exportError != null) {
                            Text(
                                exportError ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = VaultColors.seal,
                                modifier = Modifier.padding(
                                    start = 28.dp,
                                    end = 16.dp,
                                    bottom = 10.dp,
                                ),
                            )
                        }
                        SettingsDivider()
                        if (accountSignedIn) {
                            SettingsActionRow(
                                title = localizedString(R.string.settings_data_import),
                                color = if (isImporting) VaultColors.inkMuted else VaultColors.seal,
                                onClick = {
                                    if (!isImporting) {
                                        importError = null
                                        importResultMessage = null
                                        showImportConfirm = true
                                    }
                                },
                                indented = true,
                            )
                        } else {
                            Text(
                                localizedString(R.string.settings_data_import_sign_in_required),
                                style = MaterialTheme.typography.bodySmall,
                                color = VaultColors.inkMuted,
                                modifier = Modifier.padding(
                                    start = 28.dp,
                                    end = 16.dp,
                                    top = 10.dp,
                                    bottom = 12.dp,
                                ),
                            )
                        }
                        if (importResultMessage != null) {
                            Text(
                                importResultMessage ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = VaultColors.inkMuted,
                                modifier = Modifier.padding(
                                    start = 28.dp,
                                    end = 16.dp,
                                    bottom = 10.dp,
                                ),
                            )
                        }
                        if (importError != null) {
                            Text(
                                importError ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = VaultColors.seal,
                                modifier = Modifier.padding(
                                    start = 28.dp,
                                    end = 16.dp,
                                    bottom = 10.dp,
                                ),
                            )
                        }
                    }
                }
                if (accountSignedIn) {
                    SettingsDivider()
                    SettingsActionRow(
                        title = localizedString(R.string.settings_data_delete),
                        color = Destructive,
                        onClick = { /* stub delete — cloud wipe wiring later */ },
                    )
                }
            }

            // 6. 語言 — tap row → dialog choices (no nested ExposedDropdown frames)
            SettingsCard(
                header = localizedString(R.string.settings_section_language),
            ) {
                SettingsNavRow(
                    title = localizedString(R.string.settings_language),
                    value = languageDisplayName(language),
                    onClick = { showLanguageDialog = true },
                )
            }

            // 7. 建議
            SettingsCard(
                header = localizedString(R.string.settings_section_advice),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        localizedString(R.string.settings_reminders),
                        style = MaterialTheme.typography.bodyLarge,
                        color = VaultColors.ink,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    Switch(
                        checked = reminders,
                        onCheckedChange = viewModel::setGentleReminders,
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = VaultColors.seal,
                            checkedThumbColor = VaultColors.paper,
                        ),
                    )
                }
            }

            // 8. 金庫／紀念 — Memorial Mode row + recently-deleted drill-in.
            SettingsCard(
                header = localizedString(R.string.settings_section_vault),
            ) {
                if (name.isNotBlank()) {
                    SettingsRow(
                        localizedString(R.string.settings_name),
                        name,
                        valueColor = VaultColors.ink,
                    )
                    SettingsDivider()
                }
                SettingsNavRow(
                    title = localizedString(R.string.memorial_title),
                    value = "",
                    onClick = onOpenMemorialMode,
                )
                SettingsDivider()
                SettingsNavRow(
                    title = localizedString(R.string.memorial_find_title),
                    value = "",
                    onClick = onOpenFindMemorial,
                )
                SettingsDivider()
                SettingsNavRow(
                    title = localizedString(R.string.settings_vault_recently_deleted),
                    value = if (recentlyDeletedCount > 0) recentlyDeletedCount.toString() else "",
                    onClick = onOpenRecentlyDeleted,
                )
            }

            // 9. 法律資訊 — privacy / terms / 意見提供
            SettingsCard(
                header = localizedString(R.string.settings_section_legal),
            ) {
                SettingsActionRow(
                    title = localizedString(R.string.settings_legal_privacy),
                    color = VaultColors.seal,
                    onClick = { /* stub */ },
                )
                SettingsDivider()
                SettingsActionRow(
                    title = localizedString(R.string.settings_legal_terms),
                    color = VaultColors.seal,
                    onClick = { /* stub */ },
                )
                SettingsDivider()
                SettingsActionRow(
                    title = localizedString(R.string.settings_feedback),
                    color = VaultColors.seal,
                    onClick = {
                        feedbackDraft = ""
                        feedbackPhotoUris = emptyList()
                        showFeedbackDialog = true
                    },
                )
            }

        }
    }

    if (showLanguageDialog) {
        LanguagePickerDialog(
            selected = language,
            onSelect = { lang ->
                viewModel.setLanguage(lang)
                showLanguageDialog = false
            },
            onDismiss = { showLanguageDialog = false },
        )
    }

    if (showNameEditDialog) {
        NameEditDialog(
            title = localizedString(R.string.settings_account_identity),
            value = nameDraft,
            placeholder = namePlaceholder,
            onValueChange = { nameDraft = it },
            onConfirm = {
                val trimmed = nameDraft.trim()
                if (trimmed.isNotEmpty() && trimmed != name) {
                    viewModel.setDisplayName(trimmed)
                }
                showNameEditDialog = false
            },
            onDismiss = { showNameEditDialog = false },
        )
    }

    if (showChangePhoneDialog) {
        ChangePhoneDialog(
            currentMasked = maskedPhone
                ?: localizedString(R.string.settings_account_linked_yes),
            dialLabel = dialCodeChange,
            dialExpanded = changeDialExpanded,
            onDialExpandedChange = { changeDialExpanded = it },
            dialOptions = dialLabels.map { it.second },
            onDialSelected = { label ->
                if (label != dialCodeChange && changeOtpSent) {
                    changeOtpCode = ""
                    viewModel.resetOtpSession()
                    viewModel.beginPhoneAuthIntent(VaultViewModel.PhoneAuthIntent.Change)
                }
                changeDialRes = dialLabels.firstOrNull { it.second == label }?.first
                    ?: R.string.auth_dial_tw
            },
            phone = changePhoneNational,
            onPhoneChange = {
                val next = PhoneNumberNormalizer.normalizePhoneInput(it)
                if (next != changePhoneNational && changeOtpSent) {
                    changeOtpCode = ""
                    viewModel.resetOtpSession()
                    viewModel.beginPhoneAuthIntent(VaultViewModel.PhoneAuthIntent.Change)
                } else {
                    viewModel.clearAuthError()
                }
                changePhoneNational = next
            },
            otpCode = changeOtpCode,
            onOtpChange = {
                changeOtpCode = PhoneNumberNormalizer.normalizeOtpDigits(it).take(6)
                viewModel.clearAuthError()
            },
            otpSent = changeOtpSent,
            busy = authBusy,
            error = authError,
            info = authInfo,
            resendCooldown = resendCooldown,
            onSend = {
                viewModel.beginPhoneAuthIntent(VaultViewModel.PhoneAuthIntent.Change)
                viewModel.sendPhoneCode(activity, changePhoneNational.trim(), dialCodeChange)
            },
            onResend = {
                changeOtpCode = ""
                viewModel.sendPhoneCode(
                    activity,
                    changePhoneNational.trim(),
                    dialCodeChange,
                    resend = true,
                )
            },
            onVerify = { viewModel.verifyPhoneCode(changeOtpCode) },
            onDismiss = {
                showChangePhoneDialog = false
                changePhoneNational = ""
                changeOtpCode = ""
                viewModel.beginPhoneAuthIntent(VaultViewModel.PhoneAuthIntent.SignIn)
            },
        )
    }

    if (showFeedbackDialog) {
        FeedbackDialog(
            value = feedbackDraft,
            photoUris = feedbackPhotoUris,
            isSubmitting = isSubmittingFeedback,
            onValueChange = { feedbackDraft = it },
            onAddPhotos = {
                val room = FeedbackSubmitter.MAX_IMAGES - feedbackPhotoUris.size
                if (room <= 0) {
                    feedbackStatusMessage = context.getString(R.string.settings_feedback_photos_max)
                    return@FeedbackDialog
                }
                feedbackPhotoPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            },
            onRemovePhoto = { uri ->
                feedbackPhotoUris = feedbackPhotoUris.filterNot { it == uri }
            },
            onConfirm = {
                val trimmed = feedbackDraft.trim()
                if (trimmed.length < 3) {
                    feedbackStatusMessage = context.getString(R.string.settings_feedback_empty)
                    return@FeedbackDialog
                }
                if (feedbackPhotoUris.size > FeedbackSubmitter.MAX_IMAGES) {
                    feedbackStatusMessage = context.getString(R.string.settings_feedback_photos_max)
                    return@FeedbackDialog
                }
                scope.launch {
                    isSubmittingFeedback = true
                    try {
                        val version = try {
                            context.packageManager
                                .getPackageInfo(context.packageName, 0)
                                .versionName
                                .orEmpty()
                        } catch (_: Exception) {
                            ""
                        }
                        val encoded = withContext(Dispatchers.IO) {
                            feedbackPhotoUris.mapNotNull { uri ->
                                FeedbackSubmitter.encodeImage(context, uri)
                            }
                        }
                        if (feedbackPhotoUris.isNotEmpty() && encoded.isEmpty()) {
                            feedbackStatusMessage =
                                context.getString(R.string.settings_feedback_photos_failed)
                            return@launch
                        }
                        val result = withContext(Dispatchers.IO) {
                            FeedbackSubmitter.submit(trimmed, version, encoded)
                        }
                        result.fold(
                            onSuccess = {
                                showFeedbackDialog = false
                                feedbackDraft = ""
                                feedbackPhotoUris = emptyList()
                                feedbackStatusMessage =
                                    context.getString(R.string.settings_feedback_done)
                            },
                            onFailure = { err ->
                                feedbackStatusMessage = context.getString(
                                    when (err) {
                                        is FeedbackSubmitError.Empty ->
                                            R.string.settings_feedback_empty
                                        is FeedbackSubmitError.TooManyImages ->
                                            R.string.settings_feedback_photos_max
                                        else -> R.string.settings_feedback_error
                                    },
                                )
                            },
                        )
                    } finally {
                        isSubmittingFeedback = false
                    }
                }
            },
            onDismiss = {
                if (!isSubmittingFeedback) {
                    showFeedbackDialog = false
                    feedbackPhotoUris = emptyList()
                }
            },
        )
    }

    feedbackStatusMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { feedbackStatusMessage = null },
            title = {
                Text(
                    localizedString(R.string.settings_feedback_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = VaultColors.ink,
                )
            },
            text = {
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = VaultColors.inkMuted,
                )
            },
            confirmButton = {
                TextButton(onClick = { feedbackStatusMessage = null }) {
                    Text(localizedString(R.string.common_confirm), color = VaultColors.seal)
                }
            },
            containerColor = VaultColors.paper,
        )
    }

    if (showImportConfirm) {
        AlertDialog(
            onDismissRequest = { showImportConfirm = false },
            title = {
                Text(
                    localizedString(R.string.settings_data_import_confirm_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = VaultColors.ink,
                )
            },
            text = {
                Text(
                    localizedString(R.string.settings_data_import_confirm_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = VaultColors.inkMuted,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showImportConfirm = false
                        importPicker.launch(
                            arrayOf(
                                "application/json",
                                "text/json",
                                "text/plain",
                                "application/octet-stream",
                            ),
                        )
                    },
                ) {
                    Text(
                        localizedString(R.string.settings_data_import_confirm),
                        color = VaultColors.seal,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportConfirm = false }) {
                    Text(localizedString(R.string.common_cancel), color = VaultColors.inkMuted)
                }
            },
            containerColor = VaultColors.paper,
        )
    }
}

@Composable
private fun LanguagePickerDialog(
    selected: AppLanguage,
    onSelect: (AppLanguage) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                localizedString(R.string.settings_language),
                style = MaterialTheme.typography.titleMedium,
                color = VaultColors.ink,
            )
        },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                AppLanguage.entries.forEach { lang ->
                    val checked = lang == selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = checked,
                                onClick = { onSelect(lang) },
                                role = Role.RadioButton,
                            )
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(
                            selected = checked,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = VaultColors.seal,
                                unselectedColor = VaultColors.inkMuted,
                            ),
                        )
                        Text(
                            languageDisplayName(lang),
                            style = MaterialTheme.typography.bodyLarge,
                            color = VaultColors.ink,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(localizedString(R.string.common_cancel), color = VaultColors.seal)
            }
        },
        containerColor = VaultColors.paper,
    )
}

@Composable
private fun languageDisplayName(language: AppLanguage): String = when (language) {
    AppLanguage.ZhHant -> localizedString(R.string.lang_zh_hant_full)
    AppLanguage.ZhHans -> localizedString(R.string.lang_zh_hans_full)
    AppLanguage.English -> localizedString(R.string.lang_en_full)
    AppLanguage.Japanese -> localizedString(R.string.lang_ja_full)
    AppLanguage.Thai -> localizedString(R.string.lang_th_full)
}

@Composable
private fun SettingsCard(
    header: String,
    content: @Composable () -> Unit,
) {
    // Slightly looser than the prior 18.dp — parity with iOS #127 (~16pt section gap).
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
    ) {
        Text(
            header,
            style = MaterialTheme.typography.labelLarge,
            color = VaultColors.inkMuted,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .background(CardBg, RoundedCornerShape(CardRadius)),
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsRow(
    label: String,
    value: String,
    valueColor: Color = VaultColors.inkMuted,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = VaultColors.ink,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/**
 * Clean account name row — tap opens [NameEditDialog].
 * Confirm writes prefs + Auth + Firestore `users/{uid}.displayName` (#149).
 */
@Composable
private fun SettingsNameRow(
    label: String,
    value: String,
    placeholder: String,
    onClick: () -> Unit,
) {
    val display = value.ifBlank { placeholder }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = VaultColors.ink,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            display,
            style = MaterialTheme.typography.bodyMedium,
            color = VaultColors.inkMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = localizedString(R.string.common_edit),
            tint = VaultColors.inkMuted.copy(alpha = 0.55f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun FeedbackDialog(
    value: String,
    photoUris: List<Uri>,
    isSubmitting: Boolean,
    onValueChange: (String) -> Unit,
    onAddPhotos: () -> Unit,
    onRemovePhoto: (Uri) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val canSubmit = value.trim().length >= 3 && !isSubmitting
    val canAddPhotos = photoUris.size < FeedbackSubmitter.MAX_IMAGES && !isSubmitting
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                localizedString(R.string.settings_feedback_title),
                style = MaterialTheme.typography.titleMedium,
                color = VaultColors.ink,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    localizedString(R.string.settings_feedback_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = VaultColors.inkMuted,
                )
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = !isSubmitting,
                    textStyle = TextStyle(
                        color = VaultColors.ink,
                        fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                    ),
                    cursorBrush = SolidColor(VaultColors.seal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 100.dp)
                        .border(1.dp, VaultColors.line, RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    decorationBox = { inner ->
                        if (value.isEmpty()) {
                            Text(
                                localizedString(R.string.settings_feedback_placeholder),
                                style = MaterialTheme.typography.bodyLarge,
                                color = VaultColors.inkMuted,
                            )
                        }
                        inner()
                    },
                )
                if (photoUris.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        photoUris.forEach { uri ->
                            FeedbackPhotoThumb(
                                uri = uri,
                                enabled = !isSubmitting,
                                onRemove = { onRemovePhoto(uri) },
                            )
                        }
                    }
                }
                Text(
                    localizedString(
                        R.string.settings_feedback_photos_hint,
                        photoUris.size,
                        FeedbackSubmitter.MAX_IMAGES,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultColors.inkMuted,
                )
                TextButton(
                    onClick = onAddPhotos,
                    enabled = canAddPhotos,
                ) {
                    Text(
                        localizedString(R.string.settings_feedback_add_photos),
                        color = if (canAddPhotos) VaultColors.seal else VaultColors.inkMuted,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = canSubmit,
            ) {
                Text(
                    localizedString(
                        if (isSubmitting) R.string.settings_feedback_sending
                        else R.string.settings_feedback_submit,
                    ),
                    color = if (canSubmit) VaultColors.seal else VaultColors.inkMuted,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
            ) {
                Text(localizedString(R.string.common_cancel), color = VaultColors.inkMuted)
            }
        },
        containerColor = VaultColors.paper,
    )
}

@Composable
private fun FeedbackPhotoThumb(
    uri: Uri,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap = remember(uri) {
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                BitmapFactory.decodeStream(input, null, opts)
            }
        }.getOrNull()
    }
    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, VaultColors.line, RoundedCornerShape(8.dp))
            .background(VaultColors.paper),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(2.dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f))
                .then(
                    if (enabled) Modifier.clickable(onClick = onRemove) else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = localizedString(R.string.common_cancel),
                tint = Color.White,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

@Composable
private fun ChangePhoneDialog(
    currentMasked: String,
    dialLabel: String,
    dialExpanded: Boolean,
    onDialExpandedChange: (Boolean) -> Unit,
    dialOptions: List<String>,
    onDialSelected: (String) -> Unit,
    phone: String,
    onPhoneChange: (String) -> Unit,
    otpCode: String,
    onOtpChange: (String) -> Unit,
    otpSent: Boolean,
    busy: Boolean,
    error: String?,
    info: String?,
    resendCooldown: Int,
    onSend: () -> Unit,
    onResend: () -> Unit,
    onVerify: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                localizedString(R.string.settings_change_phone_title),
                style = MaterialTheme.typography.titleMedium,
                color = VaultColors.ink,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    localizedString(R.string.settings_change_phone_current, currentMasked),
                    style = MaterialTheme.typography.bodyMedium,
                    color = VaultColors.inkMuted,
                )
                Text(
                    localizedString(R.string.settings_change_phone_banner),
                    style = MaterialTheme.typography.bodyMedium,
                    color = VaultColors.inkMuted,
                )
                AuthDialPhoneRow(
                    dialLabel = dialLabel,
                    dialExpanded = dialExpanded,
                    onDialExpandedChange = onDialExpandedChange,
                    dialOptions = dialOptions,
                    onDialSelected = onDialSelected,
                    phone = phone,
                    onPhoneChange = onPhoneChange,
                    phonePlaceholder = localizedString(R.string.auth_phone_placeholder),
                    enabled = !busy,
                    corner = 4.dp,
                )
                if (otpSent) {
                    BasicTextField(
                        value = otpCode,
                        onValueChange = onOtpChange,
                        enabled = !busy,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = TextStyle(
                            color = VaultColors.ink,
                            fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                        ),
                        cursorBrush = SolidColor(VaultColors.seal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, VaultColors.line, RoundedCornerShape(4.dp))
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        decorationBox = { inner ->
                            if (otpCode.isEmpty()) {
                                Text(
                                    localizedString(R.string.auth_otp_placeholder),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = VaultColors.inkMuted,
                                )
                            }
                            inner()
                        },
                    )
                }
                info?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = VaultColors.inkMuted)
                }
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = VaultColors.seal)
                }
                Button(
                    onClick = { if (otpSent) onVerify() else onSend() },
                    enabled = !busy &&
                        phone.trim().length >= 6 &&
                        (!otpSent || otpCode.length >= 4),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VaultColors.seal,
                        contentColor = Color.White,
                        disabledContainerColor = VaultColors.seal.copy(alpha = 0.35f),
                        disabledContentColor = Color.White.copy(alpha = 0.85f),
                    ),
                    shape = RoundedCornerShape(4.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(
                            localizedString(
                                if (otpSent) R.string.settings_change_phone_action
                                else R.string.settings_change_phone_send,
                            ),
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }
                if (otpSent) {
                    TextButton(
                        onClick = onResend,
                        enabled = !busy && resendCooldown <= 0,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (resendCooldown > 0) {
                                localizedString(
                                    R.string.settings_link_phone_resend_cooldown,
                                    resendCooldown,
                                )
                            } else {
                                localizedString(R.string.settings_link_phone_resend)
                            },
                            color = if (resendCooldown > 0) VaultColors.seal else VaultColors.inkMuted,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(localizedString(R.string.common_cancel), color = VaultColors.inkMuted)
            }
        },
        containerColor = VaultColors.paper,
    )
}

@Composable
private fun NameEditDialog(
    title: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val canConfirm = value.trim().isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = VaultColors.ink,
            )
        },
        text = {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = VaultColors.ink,
                    fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                ),
                cursorBrush = SolidColor(VaultColors.seal),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = { if (canConfirm) onConfirm() },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, VaultColors.line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                decorationBox = { inner ->
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = VaultColors.inkMuted,
                        )
                    }
                    inner()
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = canConfirm,
            ) {
                Text(
                    localizedString(R.string.common_confirm),
                    color = if (canConfirm) VaultColors.seal else VaultColors.inkMuted,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(localizedString(R.string.common_cancel), color = VaultColors.inkMuted)
            }
        },
        containerColor = VaultColors.paper,
    )
}

@Composable
private fun SettingsActionRow(
    title: String,
    color: Color,
    onClick: () -> Unit,
    indented: Boolean = false,
) {
    Text(
        title,
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                start = if (indented) 28.dp else 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = 14.dp,
            ),
    )
}

@Composable
private fun SettingsExpandRow(
    title: String,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            color = VaultColors.ink,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            if (expanded) "▾" else "▸",
            style = MaterialTheme.typography.bodyLarge,
            color = VaultColors.inkMuted,
        )
    }
}

@Composable
private fun SettingsNavRow(
    title: String,
    value: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            color = VaultColors.ink,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (value.isNotEmpty()) {
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = VaultColors.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            "›",
            style = MaterialTheme.typography.bodyLarge,
            color = VaultColors.inkMuted,
        )
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        color = DividerColor,
        thickness = 0.5.dp,
        modifier = Modifier.padding(start = 16.dp),
    )
}
