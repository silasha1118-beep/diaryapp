package com.silasha.diaryvault.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silasha.diaryvault.R
import com.silasha.diaryvault.service.MemorialChatErrors
import com.silasha.diaryvault.service.MemorialChatException
import com.silasha.diaryvault.service.MemorialChatMessage
import com.silasha.diaryvault.service.MemorialChatRole
import com.silasha.diaryvault.service.MemorialChatService
import com.silasha.diaryvault.ui.components.localizedString
import com.silasha.diaryvault.ui.theme.VaultColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemorialGuestChatScreen(
    authorUid: String,
    initialDisplayName: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages = remember { mutableStateListOf<MemorialChatMessage>() }
    var displayName by remember { mutableStateOf(initialDisplayName) }
    var draft by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val title = displayName?.takeIf { it.isNotBlank() }
        ?: localizedString(R.string.memorial_guest_title)

    LaunchedEffect(authorUid) {
        loading = true
        error = null
        try {
            val session = MemorialChatService.openChat(authorUid)
            displayName = session.displayName ?: displayName
            messages.clear()
            messages.addAll(session.messages)
        } catch (_: MemorialChatException.NotFound) {
            error = context.getString(R.string.memorial_find_not_found)
        } catch (e: Exception) {
            error = MemorialChatErrors.displayMessage(
                e,
                context.getString(R.string.memorial_guest_error),
            )
        } finally {
            loading = false
        }
    }

    LaunchedEffect(messages.size, sending, error) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex.coerceAtLeast(0))
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(title, style = MaterialTheme.typography.titleLarge, color = VaultColors.ink)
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
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = Color.Transparent,
                ),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                item {
                    Text(
                        localizedString(R.string.memorial_guest_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = VaultColors.inkMuted,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                if (loading) {
                    item {
                        Text(
                            localizedString(R.string.memorial_guest_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = VaultColors.inkMuted,
                            fontStyle = FontStyle.Italic,
                        )
                    }
                }
                items(messages, key = { it.id }) { msg ->
                    MemorialGuestBubble(msg)
                }
                if (sending) {
                    item {
                        Text(
                            localizedString(R.string.memorial_guest_thinking),
                            style = MaterialTheme.typography.bodyMedium,
                            color = VaultColors.inkMuted,
                            fontStyle = FontStyle.Italic,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                    }
                }
                if (error != null) {
                    item {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(
                                    VaultColors.seal.copy(alpha = 0.08f),
                                    RoundedCornerShape(8.dp),
                                )
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                error ?: "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = VaultColors.seal,
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                            )
                            TextButton(
                                onClick = { error = null },
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text(
                                    localizedString(R.string.mirror_error_dismiss),
                                    color = VaultColors.seal,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                )
                            }
                        }
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(VaultColors.paperDeep.copy(alpha = 0.85f))
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        if (error != null) error = null
                    },
                    modifier = Modifier
                        .weight(1f)
                        .background(VaultColors.paper, RoundedCornerShape(8.dp))
                        .border(1.dp, VaultColors.line.copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Serif,
                        fontSize = 16.sp,
                        color = VaultColors.ink,
                    ),
                    cursorBrush = SolidColor(VaultColors.seal),
                    enabled = !sending && !loading,
                )
                val canSend = draft.isNotBlank() && !sending && !loading
                IconButton(
                    onClick = {
                        val text = draft.trim()
                        if (text.isEmpty()) return@IconButton
                        scope.launch {
                            sending = true
                            error = null
                            draft = ""
                            try {
                                val (visitor, memorial) =
                                    MemorialChatService.sendMessage(authorUid, text)
                                messages.add(visitor)
                                messages.add(memorial)
                            } catch (e: Exception) {
                                draft = text
                                error = MemorialChatErrors.displayMessage(
                                    e,
                                    context.getString(R.string.memorial_guest_error),
                                )
                            } finally {
                                sending = false
                            }
                        }
                    },
                    enabled = canSend,
                    modifier = Modifier
                        .size(44.dp)
                        .background(
                            if (canSend) VaultColors.seal else VaultColors.line,
                            CircleShape,
                        ),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = localizedString(R.string.memorial_guest_send),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MemorialGuestBubble(message: MemorialChatMessage) {
    val isVisitor = message.role == MemorialChatRole.Visitor
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (isVisitor) Arrangement.End else Arrangement.Start,
    ) {
        Box(
            Modifier
                .widthIn(max = 300.dp)
                .background(
                    if (isVisitor) {
                        VaultColors.seal.copy(alpha = 0.12f)
                    } else {
                        VaultColors.paperDeep.copy(alpha = 0.9f)
                    },
                    RoundedCornerShape(14.dp),
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                message.text,
                style = MaterialTheme.typography.bodyLarge,
                color = VaultColors.ink,
                fontFamily = FontFamily.Serif,
                fontSize = 16.sp,
                lineHeight = 24.sp,
            )
        }
    }
    Spacer(Modifier.height(2.dp))
}
