package com.ecosystem.continuity.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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

    // Зв'язок обірвався посеред перегляду: поки його немає, показуємо головну
    val shown = if (screen == Screen.FILES && !isReady) Screen.HOME else screen
    // Глибший екран в'їжджає справа, назад - зліва
    AnimatedContent(
        targetState = shown,
        transitionSpec = {
            val side = if (targetState.ordinal > initialState.ordinal) 1 else -1
            (slideInHorizontally(spring(dampingRatio = 0.9f, stiffness = 500f)) { side * it / 4 } + fadeIn(tween(220)))
                .togetherWith(slideOutHorizontally(tween(220)) { -side * it / 6 } + fadeOut(tween(140)))
        },
        label = "screen"
    ) { now ->
        when (now) {
            Screen.SETTINGS -> {
                BackHandler { screen = Screen.HOME }
                SettingsScreen(onBack = { screen = Screen.HOME }, onPhones = { screen = Screen.PHONES })
            }
            Screen.PHONES -> {
                BackHandler { screen = Screen.SETTINGS }
                PhoneScreen(onBack = { screen = Screen.SETTINGS })
            }
            Screen.FILES -> PcFilesScreen(onClose = { screen = Screen.HOME })
            Screen.HOME -> HomeScreen(onFiles = { screen = Screen.FILES }, onSettings = { screen = Screen.SETTINGS })
        }
    }
}
