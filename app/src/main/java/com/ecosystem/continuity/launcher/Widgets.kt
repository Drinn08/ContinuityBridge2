package com.ecosystem.continuity.launcher

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Віджети головного екрана через системний AppWidgetHost. Система сама оновлює їх у фоні,
 * лаунчер лише показує. Якщо віджет не вдалося створити, його номер просто викидається.
 */
class WidgetHub(context: Context) {
    private val app = context.applicationContext
    val manager: AppWidgetManager = AppWidgetManager.getInstance(app)
    val host = AppWidgetHost(app, 4242)

    fun providers(): List<AppWidgetProviderInfo> =
        runCatching { manager.installedProviders.sortedBy { it.loadLabel(app.packageManager).lowercase() } }.getOrDefault(emptyList())

    /** Новий номер віджета або -1. */
    fun allocate(): Int = runCatching { host.allocateAppWidgetId() }.getOrDefault(-1)

    /** Одразу прив'язати без запиту; false - треба показати системний дозвіл. */
    fun bind(id: Int, provider: ComponentName): Boolean =
        runCatching { manager.bindAppWidgetIdIfAllowed(id, provider) }.getOrDefault(false)

    fun bindIntent(id: Int, provider: ComponentName): Intent =
        Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)

    fun info(id: Int): AppWidgetProviderInfo? = runCatching { manager.getAppWidgetInfo(id) }.getOrNull()

    fun delete(id: Int) { runCatching { host.deleteAppWidgetId(id) } }

    fun configure(activity: Activity, id: Int, requestCode: Int) {
        runCatching { host.startAppWidgetConfigureActivityForResult(activity, id, 0, requestCode, null) }
    }

    fun start() { runCatching { host.startListening() } }
    fun stop() { runCatching { host.stopListening() } }
}
