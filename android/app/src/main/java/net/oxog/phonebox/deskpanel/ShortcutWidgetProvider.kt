package net.oxog.phonebox.deskpanel

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class WidgetShortcut(
    val id: String,
    val label: String,
    val icon: String = "",
    val computerId: String = "",
    val kind: String = "shortcut",
    val picture: String = "",
)

/** Native Android home-screen widget. Each tap runs one shortcut from the paired computer. */
open class ShortcutWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, widgetIds: IntArray) {
        widgetIds.forEach { widgetId -> refresh(context, widgetId, capacity(context, widgetId)) }
    }

    override fun onDeleted(context: Context, widgetIds: IntArray) {
        val edit = prefs(context).edit()
        widgetIds.forEach { edit.remove(key(it)) }
        edit.apply()
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_RUN) {
            super.onReceive(context, intent)
            return
        }

        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val slot = intent.getIntExtra(EXTRA_SLOT, -1)
        if (slot !in 0 until ownedCapacity(context, widgetId)) return
        val choice = readChoices(context, widgetId).getOrNull(slot) ?: return
        // A launcher can still display an older RemoteViews instance while the settings are being saved.
        if (!choice.isRunnable() || choice.id != intent.getStringExtra(EXTRA_SHORTCUT_ID) ||
            choice.computerId != intent.getStringExtra(EXTRA_COMPUTER_ID) ||
            choice.kind != (intent.getStringExtra(EXTRA_KIND) ?: "shortcut")) return

        val app = context.applicationContext
        val pending = goAsync()
        try {
            executor.execute {
                try {
                    val ok = runCatching { ShortcutWidgetLink.run(app, choice) }.getOrDefault(false)
                    if (!ok) showMessage(app, R.string.pb_widget_launch_failed)
                } finally {
                    pending.finish()
                }
            }
        } catch (_: RejectedExecutionException) {
            pending.finish()
            showMessage(app, R.string.pb_widget_busy)
        }
    }

    companion object {
        private const val ACTION_RUN = "net.oxog.phonebox.deskpanel.widget.RUN_SHORTCUT"
        private const val EXTRA_SLOT = "slot"
        private const val EXTRA_SHORTCUT_ID = "shortcut"
        private const val EXTRA_COMPUTER_ID = "computer"
        private const val EXTRA_KIND = "kind"
        private val slots = intArrayOf(
            R.id.pb_widget_slot_1, R.id.pb_widget_slot_2, R.id.pb_widget_slot_3, R.id.pb_widget_slot_4,
            R.id.pb_widget_slot_5, R.id.pb_widget_slot_6, R.id.pb_widget_slot_7, R.id.pb_widget_slot_8,
        )
        // Do not queue stale taps if several network requests are already in progress.
        private val executor = ThreadPoolExecutor(0, 2, 20L, TimeUnit.SECONDS, SynchronousQueue<Runnable>())
        private val main = Handler(Looper.getMainLooper())

        private fun prefs(context: Context) = context.getSharedPreferences("launcher_shortcuts", Context.MODE_PRIVATE)
        private fun key(widgetId: Int) = "widget.$widgetId"
        private fun WidgetShortcut.isRunnable() = id.isNotBlank() && computerId.isNotBlank()

        private fun ownedCapacity(context: Context, widgetId: Int): Int {
            if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return 0
            return when (AppWidgetManager.getInstance(context).getAppWidgetInfo(widgetId)?.provider) {
                ComponentName(context, ShortcutWidgetProvider::class.java) -> 4
                ComponentName(context, ShortcutWidgetWideProvider::class.java) -> 8
                else -> 0
            }
        }

        fun capacity(context: Context, widgetId: Int): Int = ownedCapacity(context, widgetId).takeIf { it > 0 } ?: 4

        fun readChoices(context: Context, widgetId: Int): List<WidgetShortcut> {
            val text = prefs(context).getString(key(widgetId), null) ?: return emptyList()
            val entries = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
            val count = minOf(entries.length(), capacity(context, widgetId))
            return List(count) { slot ->
                val objectValue = entries.optJSONObject(slot)
                WidgetShortcut(
                    objectValue?.optString("id").orEmpty(),
                    objectValue?.optString("label").orEmpty(),
                    objectValue?.optString("icon").orEmpty(),
                    objectValue?.optString("computerId").orEmpty(),
                    objectValue?.optString("kind", "shortcut") ?: "shortcut",
                    objectValue?.optString("picture").orEmpty(),
                )
            }
        }

        fun saveChoices(context: Context, widgetId: Int, choices: List<WidgetShortcut>): Boolean {
            val size = ownedCapacity(context, widgetId)
            if (size == 0) return false
            val entries = JSONArray()
            choices.take(size).forEach { choice ->
                entries.put(JSONObject().apply {
                    put("id", choice.id)
                    put("label", choice.label)
                    put("icon", choice.icon)
                    put("computerId", choice.computerId)
                    put("kind", choice.kind)
                    put("picture", choice.picture)
                })
            }
            prefs(context).edit().putString(key(widgetId), entries.toString()).apply()
            return true
        }

        fun refresh(context: Context, widgetId: Int, size: Int) {
            if (ownedCapacity(context, widgetId) != size || size == 0) return
            val wide = size == 8
            val views = RemoteViews(context.packageName, if (wide) R.layout.pb_shortcut_widget_wide else R.layout.pb_shortcut_widget_small)
            val choices = readChoices(context, widgetId)
            val edit = editIntent(context, widgetId)
            val hasChoices = choices.any { it.isRunnable() }
            views.setOnClickPendingIntent(R.id.pb_widget_edit, edit)
            views.setOnClickPendingIntent(R.id.pb_widget_empty, edit)
            views.setViewVisibility(R.id.pb_widget_grid, if (hasChoices) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.pb_widget_empty, if (hasChoices) View.GONE else View.VISIBLE)

            for (slot in 0 until size) {
                val viewId = slots[slot]
                val choice = choices.getOrNull(slot)?.takeIf { it.isRunnable() }
                if (choice == null) {
                    views.setTextViewText(viewId, "＋")
                    views.setContentDescription(viewId, context.getString(R.string.pb_widget_add_slot))
                    views.setOnClickPendingIntent(viewId, edit)
                } else {
                    val label = choice.label.ifBlank { choice.id }
                    val text = if (choice.icon.isBlank()) label else "${choice.icon} $label"
                    views.setTextViewText(viewId, text)
                    views.setContentDescription(viewId, label)
                    views.setOnClickPendingIntent(viewId, runIntent(context, widgetId, slot, choice, wide))
                }
            }
            AppWidgetManager.getInstance(context).updateAppWidget(widgetId, views)
        }

        private fun editIntent(context: Context, widgetId: Int): PendingIntent {
            val intent = Intent(context, ShortcutWidgetConfigActivity::class.java).apply {
                action = Intent.ACTION_EDIT
                data = Uri.Builder().scheme("phonebox-widget").authority("edit").appendPath(widgetId.toString()).build()
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            }
            return PendingIntent.getActivity(context, 0, intent, flags())
        }

        private fun runIntent(context: Context, widgetId: Int, slot: Int, choice: WidgetShortcut, wide: Boolean): PendingIntent {
            val receiver = if (wide) ShortcutWidgetWideProvider::class.java else ShortcutWidgetProvider::class.java
            val intent = Intent(context, receiver).apply {
                action = ACTION_RUN
                data = Uri.Builder().scheme("phonebox-widget").authority("run").appendPath(widgetId.toString())
                    .appendPath(slot.toString()).appendPath(choice.computerId).appendPath(choice.kind).appendPath(choice.id).build()
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                putExtra(EXTRA_SLOT, slot)
                putExtra(EXTRA_SHORTCUT_ID, choice.id)
                putExtra(EXTRA_COMPUTER_ID, choice.computerId)
                putExtra(EXTRA_KIND, choice.kind)
            }
            return PendingIntent.getBroadcast(context, 0, intent, flags())
        }

        private fun flags() = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)

        private fun showMessage(context: Context, message: Int) {
            main.post { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
        }
    }
}

class ShortcutWidgetWideProvider : ShortcutWidgetProvider()
