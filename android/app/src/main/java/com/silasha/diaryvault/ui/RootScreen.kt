package com.silasha.diaryvault.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.silasha.diaryvault.R
import com.silasha.diaryvault.VaultViewModel
import com.silasha.diaryvault.service.MemorialStatus
import com.silasha.diaryvault.ui.auth.PhoneOTPLoginScreen
import com.silasha.diaryvault.ui.components.localizedString
import com.silasha.diaryvault.ui.diary.DiaryNavHost
import com.silasha.diaryvault.ui.memorial.AuthorMemorialScreen
import com.silasha.diaryvault.ui.mirror.MirrorTabScreen
import com.silasha.diaryvault.ui.onboarding.OnboardingScreen
import com.silasha.diaryvault.ui.settings.SettingsNavHost
import com.silasha.diaryvault.ui.theme.VaultBackground
import com.silasha.diaryvault.ui.theme.VaultColors

@Composable
fun RootScreen(viewModel: VaultViewModel) {
    val done by viewModel.didCompleteOnboarding.collectAsState()
    val signedIn by viewModel.accountSignedIn.collectAsState()

    AnimatedContent(
        targetState = when {
            !done -> "onboarding"
            !signedIn -> "auth"
            else -> "main"
        },
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "root",
    ) { stage ->
        when (stage) {
            "onboarding" -> OnboardingScreen(viewModel)
            "auth" -> PhoneOTPLoginScreen(viewModel)
            else -> MainTabs(viewModel)
        }
    }
}

@Composable
private fun MainTabs(viewModel: VaultViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // Once Mirror has been opened, keep it composed (iOS TabView parity) so draft /
    // list scroll survive leaving the tab. Message text also persists via MirrorChatStore.
    var mirrorOpened by rememberSaveable { mutableStateOf(false) }
    val memorial by viewModel.memorialState.collectAsState()
    val memorialShell = memorial.status == MemorialStatus.COOLING ||
        memorial.status == MemorialStatus.ACTIVE
    // Memorial shell: 0 = Memorial page, 1 = Settings.
    // Normal shell: 0 = Vault, 1 = Mirror, 2 = Settings.
    val mirrorSelected = !memorialShell && tab == 1
    val keepMirrorComposed = !memorialShell && (mirrorOpened || mirrorSelected)
    LaunchedEffect(mirrorSelected) {
        if (mirrorSelected) mirrorOpened = true
    }
    LaunchedEffect(memorialShell) {
        // Clamp selection when swapping between 2-tab memorial and 3-tab normal shells.
        if (memorialShell) {
            if (tab > 1) tab = 1
        } else if (tab > 2) {
            tab = 2
        }
    }
    // Hide tab bar while IME is open so nested imePadding (Mirror composer, etc.)
    // is not stacked on top of NavigationBar height (large empty gap above keyboard).
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    VaultBackground {
        Scaffold(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            // Child tabs own status-bar / top chrome. Zero content insets so nested Scaffolds
            // + FAB are not double-padded against MIUI 3-button nav (Redmi 9C overlap).
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!imeVisible) {
                    // NavigationBarDefaults.windowInsets pads above system nav buttons.
                    NavigationBar(containerColor = VaultColors.paper.copy(alpha = 0.94f)) {
                        if (memorialShell) {
                            NavigationBarItem(
                                selected = tab == 0,
                                onClick = { tab = 0 },
                                icon = { Icon(Icons.Default.FavoriteBorder, contentDescription = null) },
                                label = { Text(localizedString(R.string.tab_memorial)) },
                                colors = navColors(),
                            )
                            NavigationBarItem(
                                selected = tab == 1,
                                onClick = { tab = 1 },
                                icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                label = { Text(localizedString(R.string.tab_settings)) },
                                colors = navColors(),
                            )
                        } else {
                            NavigationBarItem(
                                selected = tab == 0,
                                onClick = { tab = 0 },
                                icon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                                label = { Text(localizedString(R.string.tab_vault)) },
                                colors = navColors(),
                            )
                            NavigationBarItem(
                                selected = tab == 1,
                                onClick = { tab = 1 },
                                icon = { Icon(Icons.Default.AutoAwesome, contentDescription = null) },
                                label = { Text(localizedString(R.string.tab_mirror)) },
                                colors = navColors(),
                            )
                            NavigationBarItem(
                                selected = tab == 2,
                                onClick = { tab = 2 },
                                icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                label = { Text(localizedString(R.string.tab_settings)) },
                                colors = navColors(),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            // Banner sits above child tabs that own their own statusBarsPadding. When the
            // banner is visible it claims the status-bar inset; only the tab Box consumes
            // that inset so Vault / Mirror / Settings top chrome is not double-padded.
            // Memorial shell embeds its own status strip — skip the legacy top banner.
            val showMemorialBanner = !memorialShell &&
                (memorial.status == MemorialStatus.COOLING ||
                    memorial.status == MemorialStatus.ACTIVE)
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                when {
                    showMemorialBanner && memorial.status == MemorialStatus.COOLING ->
                        MemorialStatusBanner(localizedString(R.string.memorial_banner_cooling))
                    showMemorialBanner && memorial.status == MemorialStatus.ACTIVE ->
                        MemorialStatusBanner(localizedString(R.string.memorial_banner_active))
                    else -> Unit
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(
                            if (showMemorialBanner) {
                                Modifier.consumeWindowInsets(WindowInsets.statusBars)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    if (keepMirrorComposed) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .zIndex(if (mirrorSelected) 1f else 0f)
                                .graphicsLayer {
                                    alpha = if (mirrorSelected) 1f else 0f
                                },
                        ) {
                            MirrorTabScreen(viewModel, Modifier.fillMaxSize())
                        }
                    }
                    if (memorialShell) {
                        when (tab) {
                            0 -> AuthorMemorialScreen(viewModel, Modifier.fillMaxSize())
                            1 -> SettingsNavHost(viewModel, Modifier.fillMaxSize())
                        }
                    } else {
                        when (tab) {
                            0 -> DiaryNavHost(viewModel, Modifier.fillMaxSize())
                            2 -> SettingsNavHost(viewModel, Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemorialStatusBanner(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = VaultColors.ink,
        modifier = Modifier
            .fillMaxWidth()
            // Tint may draw under the status bar; pad text below clock/battery (edge-to-edge).
            .background(VaultColors.seal.copy(alpha = 0.12f))
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun navColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = VaultColors.seal,
    selectedTextColor = VaultColors.seal,
    indicatorColor = VaultColors.userBubble,
    unselectedIconColor = VaultColors.inkMuted,
    unselectedTextColor = VaultColors.inkMuted,
)
