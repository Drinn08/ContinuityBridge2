package com.ecosystem.continuity.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.ecosystem.continuity.pc.PcBridge

private enum class Screen { HOME, FILES, SETTINGS, PHONES }

/** Вирішує, який екран показати. */
@Composable
fun MainScreen() {
    val context = LocalContext.current
    val isReady by PcBridge.isReady.collectAsState()
    val pairingRequest by PcBridge.pairingRequest.collectAsState()
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }

    LaunchedEffect(Unit) { PcBridge.loadSaved(context) }
    val wantFiles by PcBridge.openFiles.collectAsState()
    LaunchedEffect(wantFiles) {
        if (wantFiles) { screen = Screen.FILES; PcBridge.openFiles.value = false }
    }
    pairingRequest?.let { PcPairingDialog(it.code) }

    when {
        screen == Screen.SETTINGS -> {
            BackHandler { screen = Screen.HOME }
            SettingsScreen(onBack = { screen = Screen.HOME }, onPhones = { screen = Screen.PHONES })
        }
        screen == Screen.PHONES -> {
            BackHandler { screen = Screen.SETTINGS }
            PhoneScreen(onBack = { screen = Screen.SETTINGS })
        }
        // Зв'язок обірвався посеред перегляду: поки його немає, показуємо головну
        screen == Screen.FILES && isReady -> PcFilesScreen(onClose = { screen = Screen.HOME })
        else -> HomeScreen(onFiles = { screen = Screen.FILES }, onSettings = { screen = Screen.SETTINGS })
    }
}
