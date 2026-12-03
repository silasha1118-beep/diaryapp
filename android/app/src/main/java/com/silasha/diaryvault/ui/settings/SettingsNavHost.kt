package com.silasha.diaryvault.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.silasha.diaryvault.VaultViewModel
import com.silasha.diaryvault.ui.paywall.PaywallScreen

@Composable
fun SettingsNavHost(viewModel: VaultViewModel, modifier: Modifier = Modifier) {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = "settings", modifier = modifier) {
        composable("settings") {
            SettingsScreen(
                viewModel = viewModel,
                onOpenRecentlyDeleted = { nav.navigate("recently_deleted") },
                onOpenMemorialMode = { nav.navigate("memorial") },
                onOpenFindMemorial = { nav.navigate("find_memorial") },
                onOpenPaywall = { nav.navigate("paywall") },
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
                onOpenPaywall = { nav.navigate("paywall") },
            )
        }
        composable("find_memorial") {
            FindMemorialScreen(
                onBack = { nav.popBackStack() },
                onOpenChat = { authorUid, _ ->
                    nav.navigate("memorial_chat/$authorUid")
                },
            )
        }
        composable(
            route = "memorial_chat/{authorUid}",
            arguments = listOf(
                navArgument("authorUid") { type = NavType.StringType },
            ),
        ) { entry ->
            val authorUid = entry.arguments?.getString("authorUid").orEmpty()
            MemorialGuestChatScreen(
                authorUid = authorUid,
                initialDisplayName = null,
                onBack = { nav.popBackStack() },
            )
        }
        composable("paywall") {
            PaywallScreen(
                viewModel = viewModel,
                onClose = { nav.popBackStack() },
            )
        }
    }
}
