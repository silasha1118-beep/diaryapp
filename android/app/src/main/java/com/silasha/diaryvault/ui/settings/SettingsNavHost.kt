package com.silasha.diaryvault.ui.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.silasha.diaryvault.R
import com.silasha.diaryvault.VaultViewModel
import com.silasha.diaryvault.ui.components.localizedString

@Composable
fun SettingsNavHost(viewModel: VaultViewModel, modifier: Modifier = Modifier) {
    val nav = rememberNavController()
    var showPaywallDialog by remember { mutableStateOf(false) }

    if (showPaywallDialog) {
        AlertDialog(
            onDismissRequest = { showPaywallDialog = false },
            title = { Text(localizedString(R.string.memorial_paywall_title)) },
            text = { Text(localizedString(R.string.memorial_paywall_body)) },
            confirmButton = {
                TextButton(onClick = { showPaywallDialog = false }) {
                    Text(localizedString(R.string.common_confirm))
                }
            },
        )
    }

    NavHost(navController = nav, startDestination = "settings", modifier = modifier) {
        composable("settings") {
            SettingsScreen(
                viewModel = viewModel,
                onOpenRecentlyDeleted = { nav.navigate("recently_deleted") },
                onOpenMemorialMode = { nav.navigate("memorial") },
            )
        }
        composable("recently_deleted") {
            RecentlyDeletedScreen(
                viewModel = viewModel,
                onBack = { nav.popBackStack() },
            )
        }
        composable("memorial") {
            MemorialModeScreen(
                viewModel = viewModel,
                onBack = { nav.popBackStack() },
                onOpenPaywall = { showPaywallDialog = true },
            )
        }
    }
}
