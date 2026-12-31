package com.ecosystem.continuity.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ecosystem.continuity.overlay.TabletOverlay
import org.json.JSONObject
import java.io.File

/** Налаштування вигляду й руху CatPix. Зберігаються разом з рештою даних лаунчера й читаються одним місцем. */
internal object LauncherSettings {
    var theme by mutableStateOf("dark")       // dark, light, system
    var iconScale by mutableStateOf(1f)       // 0.85 / 1 / 1.2
    var gridScale by mutableStateOf(1f)       // ширина клітинки сітки: 0.85 щільна / 1 / 1.2 вільна
    var labels by mutableStateOf(true)
    var animations by mutableStateOf(true)
    var hideSamsungBar by mutableStateOf(false)
    var show by mutableStateOf(false)         // діалог налаштувань відкритий
    private var loaded = false

    private fun prefs(c: Context) = c.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    fun load(c: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(c)
        theme = p.getString("ui_theme", "dark") ?: "dark"
        iconScale = p.getFloat("ui_icon", 1f); gridScale = p.getFloat("ui_grid", 1f)
        labels = p.getBoolean("ui_labels", true); animations = p.getBoolean("ui_anim", true); hideSamsungBar = p.getBoolean("ui_hidebar", false)
    }

    fun save(c: Context) {
        prefs(c).edit().putString("ui_theme", theme).putFloat("ui_icon", iconScale).putFloat("ui_grid", gridScale)
            .putBoolean("ui_labels", labels).putBoolean("ui_anim", animations).putBoolean("ui_hidebar", hideSamsungBar).apply()
    }

    /** Резервна копія розкладки й налаштувань у теку програми (її видно в «Файли» → Android/data). */
    fun backupFile(c: Context) = File(c.getExternalFilesDir(null), "catpix-backup.json")

    fun backup(c: Context): Boolean = runCatching {
        val o = JSONObject()
        prefs(c).all.forEach { (k, v) -> if (v != null) o.put(k, JSONObject().put("t", v.javaClass.simpleName).put("v", v.toString())) }
        backupFile(c).writeText(o.toString()); true
    }.getOrDefault(false)

    fun restore(c: Context): Boolean = runCatching {
        val o = JSONObject(backupFile(c).readText())
        val e = prefs(c).edit().clear()
        o.keys().forEach { k ->
            val t = o.getJSONObject(k); val v = t.getString("v")
            when (t.getString("t")) {
                "Boolean" -> e.putBoolean(k, v.toBoolean()); "Integer" -> e.putInt(k, v.toInt()); "Float" -> e.putFloat(k, v.toFloat())
                "Long" -> e.putLong(k, v.toLong()); else -> e.putString(k, v)
            }
        }
        e.commit()
    }.getOrDefault(false)

    fun reset(c: Context) { prefs(c).edit().clear().commit() }
}

@Composable
private fun Section(title: String) = Text(title, Modifier.padding(top = 18.dp, bottom = 6.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)

@Composable
private fun <T> Choice(label: String, options: List<Pair<String, T>>, current: T, onPick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Row(Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)).padding(3.dp)) {
            options.forEach { (name, value) ->
                val on = value == current
                Text(name, Modifier.clip(RoundedCornerShape(50)).background(if (on) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { onPick(value) }.padding(horizontal = 14.dp, vertical = 8.dp),
                    fontSize = 13.sp, color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp); Switch(on, onChange)
    }
}

@Composable
private fun Action(label: String, hint: String? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)).clickable(onClick = onClick).padding(14.dp)) {
        Text(label, fontSize = 15.sp)
        hint?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Повні налаштування CatPix в одному вікні. */
@Composable
internal fun SettingsDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    var note by remember { mutableStateOf("") }
    var confirmReset by remember { mutableStateOf(false) }
    var cat by remember { mutableStateOf(TabletOverlay.enabled(context)) }
    fun restart() { android.os.Process.killProcess(android.os.Process.myPid()) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.widthIn(max = 680.dp).fillMaxWidth(0.92f).heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp - 140).coerceAtLeast(320).dp).clip(RoundedCornerShape(28.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 24.dp, vertical = 20.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Налаштування CatPix", Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text("Готово", Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary).clickable(onClick = onClose).padding(horizontal = 18.dp, vertical = 8.dp),
                    fontSize = 14.sp, color = MaterialTheme.colorScheme.onPrimary)
            }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Section("ВИГЛЯД")
                Choice("Тема", listOf("Темна" to "dark", "Світла" to "light", "Системна" to "system"), LauncherSettings.theme) { LauncherSettings.theme = it; LauncherSettings.save(context) }
                Choice("Розмір значків", listOf("Малі" to 0.85f, "Звичайні" to 1f, "Великі" to 1.15f), LauncherSettings.iconScale) { LauncherSettings.iconScale = it; LauncherSettings.save(context) }
                Choice("Щільність сітки", listOf("Щільна" to 0.85f, "Звичайна" to 1f, "Вільна" to 1.2f), LauncherSettings.gridScale) { LauncherSettings.gridScale = it; LauncherSettings.save(context) }
                Toggle("Підписи під значками", LauncherSettings.labels) { LauncherSettings.labels = it; LauncherSettings.save(context) }

                Section("РУХ")
                Toggle("Анімації (пружини, стискання, переходи)", LauncherSettings.animations) { LauncherSettings.animations = it; LauncherSettings.save(context) }

                Section("ГОЛОВНИЙ ЕКРАН")
                CardPrefs.load(context)
                CardPrefs.all.forEach { (key, name) -> Toggle(name, CardPrefs.on(key)) { CardPrefs.toggle(context, key) } }

                Section("РЕЖИМ СТІЛ")
                Choice("Коли вмикати", listOf("За клавіатурою" to "auto", "Завжди" to "on", "Ніколи" to "off"), DeskPrefs.mode) { DeskPrefs.set(context, it) }
                Action("Скинути панель завдань і віджети столу", "Закріплені на панелі повернуться до дока, віджети стануть у стовпчик") {
                    context.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit().remove("desk_pins").remove("deskw").apply(); note = "Скинуто, відкрий стіл знову"
                }

                Toggle("Ховати нижню панель Samsung у режимі столу", LauncherSettings.hideSamsungBar) { LauncherSettings.hideSamsungBar = it; LauncherSettings.save(context) }
                Section("КОТИК")
                Toggle("Острівець із котиком поверх програм", cat) { cat = it; TabletOverlay.setEnabled(context, it) }

                Section("ЗВ'ЯЗОК І ЗВУК")
                Action("Continuity Bridge: ПК, телефон, звук планшета на комп'ютері", "Відкриває налаштування зв'язку") {
                    runCatching { context.startActivity(Intent(context, com.ecosystem.continuity.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }

                Section("СИСТЕМА")
                Action("Головний екран за замовчуванням", "Обрати CatPix або повернути інший, наприклад Lawnchair") {
                    runCatching { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                Action("Доступ до всіх файлів", "Потрібен провіднику режиму столу") {
                    runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }

                Section("ТЕСТ ПЛАВНОСТІ")
                Action(if (Bench.running) "Іде вимірювання, не чіпай екран" else "Запустити тест плавності", "Сам відкриє й закриє меню й папку у 5 варіантах, ~1 хвилина") { if (!Bench.running) Bench.request = true }
                Bench.lines.forEach { Text(it, Modifier.padding(vertical = 2.dp), fontSize = 12.sp) }

                Section("РЕЗЕРВНА КОПІЯ")
                Action("Зберегти розкладку й налаштування", "Файл catpix-backup.json у теці програми") { note = if (LauncherSettings.backup(context)) "Збережено" else "Не вдалося зберегти" }
                Action("Відновити з копії", "Лаунчер перезапуститься") {
                    if (LauncherSettings.restore(context)) { note = "Відновлено, перезапуск"; restart() } else note = "Копії немає або вона пошкоджена"
                }
                Action(if (confirmReset) "Натисни ще раз: скинути все" else "Скинути до початкових", "Розкладка, док, віджети й налаштування повернуться до початку") {
                    if (confirmReset) { LauncherSettings.reset(context); restart() } else confirmReset = true
                }
                if (note.isNotEmpty()) Text(note, Modifier.padding(top = 10.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
