package com.ecosystem.continuity.ui

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** Кольори дій: ті самі, що на острівці ПК (Tint у Parts.cs). Ink — значок поверх кольору. */
object Tint {
    val Green = Color(0xFF48CF85)
    val Blue = Color(0xFF60A5FA)
    val Amber = Color(0xFFFFB040)
    val Violet = Color(0xFFA68CFF)
    val Red = Color(0xFFFF5C5C)
    val Ink = Color(0xFF16141C)
}

// surfaceContainer, primaryContainer і tertiaryContainer напівпрозорі: це скло над плямами GlassBackground.
// Вікна й меню беруть surfaceContainerHigh, тому він суцільний
private val Dark = darkColorScheme(
    primary = Color.White, onPrimary = Tint.Ink,
    primaryContainer = Color(0x4D48CF85), onPrimaryContainer = Color.White,
    secondary = Color.White, onSecondary = Tint.Ink,
    secondaryContainer = Color(0xFF2A2B30), onSecondaryContainer = Color.White,
    tertiary = Tint.Amber, onTertiary = Tint.Ink,
    tertiaryContainer = Color(0x40FFB040), onTertiaryContainer = Color(0xFFFFE6C2),
    background = Color.Black, onBackground = Color.White,
    surface = Color.Black, onSurface = Color.White,
    surfaceVariant = Color(0xFF2A2B30), onSurfaceVariant = Color(0xFFAAAAB0),
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF111215),
    surfaceContainer = Color(0x1FFFFFFF), surfaceContainerHigh = Color(0xFF1A1B1F), surfaceContainerHighest = Color(0x26FFFFFF),
    surfaceTint = Color.Transparent, outline = Color(0xFF5A5B63), outlineVariant = Color(0xFF34353B),
    error = Tint.Red, onError = Tint.Ink
)

private val Light = lightColorScheme(
    primary = Color(0xFF1A1A1A), onPrimary = Color.White,
    primaryContainer = Color(0x6648CF85), onPrimaryContainer = Color(0xFF1A1A1A),
    secondary = Color(0xFF1A1A1A), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6E7EB), onSecondaryContainer = Color(0xFF1A1A1A),
    tertiary = Color(0xFF8A5A00), onTertiary = Color.White,
    tertiaryContainer = Color(0xB3FFE6BC), onTertiaryContainer = Color(0xFF3D2A06),
    background = Color(0xFFF1F2F5), onBackground = Color(0xFF1A1A1A),
    surface = Color(0xFFF1F2F5), onSurface = Color(0xFF1A1A1A),
    surfaceVariant = Color(0xFFE6E7EB), onSurfaceVariant = Color(0xFF5F5F66),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xA6FFFFFF), surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0x14000000),
    surfaceTint = Color.Transparent, outline = Color(0xFFA0A1A8), outlineVariant = Color(0xFFD9DADF)
)

/** Вигляд спільний з острівцем на ПК; світла чи темна тема — як у системі. */
@Composable
fun ContinuityTheme(glass: Boolean = true, forceDark: Boolean = false, dynamic: Boolean = false, forceLight: Boolean = false, content: @Composable () -> Unit) {
    val dark = !forceLight && (forceDark || isSystemInDarkTheme())
    val context = androidx.compose.ui.platform.LocalContext.current
    // Лаунчер бере кольори зі шпалер (Material You), решта програми має свою схему
    val scheme = androidx.compose.runtime.remember(dark, dynamic, context) { when {
        dynamic && android.os.Build.VERSION.SDK_INT >= 31 -> if (dark) androidx.compose.material3.dynamicDarkColorScheme(context) else androidx.compose.material3.dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    } }
    MaterialTheme(colorScheme = scheme) {
        // glass = false: фон не малюємо, його дають шпалери за вікном (лаунчер)
        if (glass) GlassBackground { content() } else content()
    }
}

/** Значок у кольоровому квадратику із заокругленими кутами. */
@Composable
fun Badge(@DrawableRes icon: Int, color: Color, ink: Color = Tint.Ink, size: Int = 40) {
    Surface(shape = RoundedCornerShape((size * 0.32f).dp), color = color, contentColor = ink, modifier = Modifier.size(size.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size((size / 2).dp))
        }
    }
}

/** Екран із заголовком, кнопкою «назад» і вмістом, що прокручується. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                        }
                    }
                },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
            )
        }
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        Column(
            modifier = (if (scroll) modifier.verticalScroll(rememberScrollState()) else modifier)
                .padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

/** Велика плитка дії. Без зв'язку колір значка гасне. */
@Composable
fun ActionTile(
    title: String, @DrawableRes icon: Int, color: Color, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit
) {
    val touch = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(pressCorner(touch, 28.dp))
    Card(
        onClick = onClick,
        enabled = enabled,
        interactionSource = touch,
        shape = shape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = modifier.height(116.dp).glassEdge(shape)
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            if (enabled) Badge(icon, color)
            else Badge(icon, MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Група налаштувань із підписом. */
@Composable
fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, top = 8.dp)
        )
        Card(
            shape = CardShape,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth().glassEdge(CardShape),
            content = content
        )
    }
}

@Composable
fun SettingsRow(
    title: String, text: String, enabled: Boolean = true,
    trailing: @Composable () -> Unit = {}, onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (text.isNotEmpty()) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        trailing()
    }
}

/** Значення, яке могло змінитися, поки користувач був у налаштуваннях системи. */
@Composable
fun <T> rememberOnResume(read: (Context) -> T): State<T> {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val value = remember { mutableStateOf(read(context)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) value.value = read(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return value
}
