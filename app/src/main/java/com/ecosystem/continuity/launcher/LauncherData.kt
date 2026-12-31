package com.ecosystem.continuity.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.json.JSONArray
import org.json.JSONObject

/** Одна програма з меню: назва, пакет, куди запускати і готовий значок. */
class AppEntry(val label: String, val pkg: String, val component: ComponentName, val icon: ImageBitmap)

/** Те, що лежить на головному екрані: програма або папка. */
sealed interface Item {
    val id: String
}

data class AppItem(val pkg: String) : Item {
    override val id get() = "a:$pkg"
}

data class FolderItem(val key: String, val name: String, val pkgs: List<String>) : Item {
    override val id get() = "f:$key"
}

object LauncherApps {
    // Значки малюємо один раз за життя процесу; нова версія програми дає новий ключ
    private val icons = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

    /** Усі програми, які мають значок у меню. Читається у фоновому потоці. */
    fun load(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val size = (context.resources.displayMetrics.density * 56).toInt().coerceAtLeast(96)
        return pm.queryIntentActivities(intent, 0).mapNotNull { ri ->
            runCatching {
                val component = ComponentName(ri.activityInfo.packageName, ri.activityInfo.name)
                val stamp = runCatching { pm.getPackageInfo(ri.activityInfo.packageName, 0).lastUpdateTime }.getOrDefault(0L)
                val icon = icons.getOrPut("${component.flattenToString()}@$stamp") {
                    val drawable = ri.loadIcon(pm)
                    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                    drawable.setBounds(0, 0, size, size)
                    drawable.draw(Canvas(bitmap))
                    bitmap.asImageBitmap()
                }
                AppEntry(ri.loadLabel(pm).toString(), ri.activityInfo.packageName, component, icon)
            }.getOrNull()
        }.sortedBy { it.label.lowercase() }
    }

    fun launch(context: Context, app: AppEntry, options: android.os.Bundle? = null) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        runCatching { context.startActivity(intent, options) }.onFailure { LauncherJournal.note(context, LauncherJournal.LaunchFailed()) }
    }
}

/** Головний екран: список, що зберігається в налаштуваннях. Будь-яка зміна одразу записується. */
class HomeModel(private val context: Context) {
    private val prefs = context.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    val items = mutableStateListOf<Item>()
    /** Док: до п'яти програм біля нижнього краю. */
    val dock = mutableStateListOf<String>()
    /** Номери віджетів на головному екрані (їх видає система). */
    val widgets = mutableStateListOf<Int>()

    init {
        load()
        prefs.getString("widgets", null)?.split(',')?.mapNotNull { it.toIntOrNull() }?.let { widgets.addAll(it) }
        prefs.getString("dock", null)?.split('\n')?.filter { it.isNotBlank() }?.let { dock.addAll(it) }
    }

    fun addWidget(id: Int) { if (id !in widgets) { widgets.add(id); saveWidgets() } }
    fun removeWidget(id: Int) { widgets.remove(id); saveWidgets() }
    private fun saveWidgets() { prefs.edit().putString("widgets", widgets.joinToString(",")).apply() }

    fun addToDock(pkg: String) {
        if (pkg !in dock && dock.size < 5) { dock.add(pkg); saveDock() }
    }

    fun removeFromDock(pkg: String) { dock.remove(pkg); saveDock() }

    private fun saveDock() { prefs.edit().putString("dock", dock.joinToString("\n")).apply() }

    private fun load() {
        val raw = prefs.getString("home", null)
        if (raw == null) {
            // Перший запуск: кілька звичних програм, решту користувач додасть сам
            val pm = context.packageManager
            listOf(context.packageName, "com.android.chrome", "com.sec.android.app.camera", "com.sec.android.gallery3d")
                .filter { pm.getLaunchIntentForPackage(it) != null }
                .forEach { items.add(AppItem(it)) }
            save()
            return
        }
        val ok = runCatching {
            val parsed = ArrayList<Item>()
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                if (o.getString("t") == "a") parsed.add(AppItem(o.getString("p")))
                else {
                    val list = o.getJSONArray("p")
                    parsed.add(FolderItem(o.getString("k"), o.getString("n"), List(list.length()) { list.getString(it) }))
                }
            }
            items.addAll(parsed)
        }.isSuccess
        if (!ok) {
            // Файл розкладки пошкоджено: лишаємо копію, повертаємо початкові значки й повідомляємо агента
            prefs.edit().putString("home_broken", raw).apply()
            items.clear()
            prefs.edit().remove("home").apply()
            load()
            LauncherJournal.note(context, LauncherJournal.LayoutRepaired())
        }
    }

    private fun save() {
        val array = JSONArray()
        for (item in items) array.put(
            when (item) {
                is AppItem -> JSONObject().put("t", "a").put("p", item.pkg)
                is FolderItem -> JSONObject().put("t", "f").put("k", item.key).put("n", item.name).put("p", JSONArray(item.pkgs))
            }
        )
        prefs.edit().putString("home", array.toString()).apply()
    }

    /** Чи програма вже десь на головному екрані (сама чи в папці). */
    fun contains(pkg: String) = items.any { (it is AppItem && it.pkg == pkg) || (it is FolderItem && pkg in it.pkgs) }

    fun add(pkg: String) {
        if (!contains(pkg)) { items.add(AppItem(pkg)); save() }
    }

    fun remove(pkg: String) {
        items.removeAll { it is AppItem && it.pkg == pkg }
        replaceFolders { it.copy(pkgs = it.pkgs - pkg) }
        save()
    }

    /** Кладе програму в наявну папку. */
    fun moveToFolder(pkg: String, key: String) {
        items.removeAll { it is AppItem && it.pkg == pkg }
        replaceFolders { if (it.key == key && pkg !in it.pkgs) it.copy(pkgs = it.pkgs + pkg) else it }
        save()
    }

    /** Переносить значок на нове місце (індекс у списку). */
    fun move(id: String, to: Int) {
        val from = items.indexOfFirst { it.id == id }
        if (from < 0) return
        val item = items.removeAt(from)
        items.add(to.coerceIn(0, items.size), item)
        save()
    }

    /** Кидає значок на інший: на папку - кладе всередину, на програму - робить нову папку з обох. */
    fun mergeInto(id: String, targetId: String) {
        val moving = items.firstOrNull { it.id == id } as? AppItem ?: return
        val target = items.firstOrNull { it.id == targetId } ?: return
        if (target is FolderItem) { moveToFolder(moving.pkg, target.key); return }
        if (target is AppItem && target.pkg != moving.pkg) {
            val at = items.indexOfFirst { it.id == targetId }
            items.removeAll { it.id == id }
            val i = items.indexOfFirst { it.id == targetId }.coerceAtLeast(0)
            items[i] = FolderItem(System.nanoTime().toString(), "Папка", listOf(target.pkg, moving.pkg))
            save()
        }
    }

    fun newFolder(pkg: String, name: String) {
        val at = items.indexOfFirst { it is AppItem && it.pkg == pkg }
        val folder = FolderItem(System.nanoTime().toString(), name.ifBlank { "Папка" }, listOf(pkg))
        if (at >= 0) items[at] = folder else items.add(folder)
        save()
    }

    fun rename(key: String, name: String) {
        replaceFolders { if (it.key == key) it.copy(name = name.ifBlank { it.name }) else it }
        save()
    }

    /** Виносить програму з папки на головний екран. */
    fun takeOut(pkg: String) {
        replaceFolders { it.copy(pkgs = it.pkgs - pkg) }
        items.add(AppItem(pkg))
        save()
    }

    /** Розбирає папку: її програми стають окремо. */
    fun dissolve(key: String) {
        val at = items.indexOfFirst { it is FolderItem && it.key == key }
        if (at < 0) return
        val folder = items.removeAt(at) as FolderItem
        items.addAll(at, folder.pkgs.filter { p -> items.none { it is AppItem && it.pkg == p } }.map { AppItem(it) })
        save()
    }

    // Порожні папки зникають самі
    private fun replaceFolders(change: (FolderItem) -> FolderItem) {
        for (i in items.indices.reversed()) {
            val item = items[i]
            if (item is FolderItem) {
                val next = change(item)
                if (next.pkgs.isEmpty()) items.removeAt(i) else if (next != item) items[i] = next
            }
        }
    }
}
