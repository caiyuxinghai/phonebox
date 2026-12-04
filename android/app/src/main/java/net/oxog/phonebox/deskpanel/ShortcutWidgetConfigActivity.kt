package net.oxog.phonebox.deskpanel

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputFilter
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/** Configures one launcher widget. Slot positions and display overrides belong to that widget. */
class ShortcutWidgetConfigActivity : Activity() {
    private val loader = Executors.newSingleThreadExecutor()
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var refresh: Button
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var choices = mutableListOf<WidgetShortcut>()
    private var catalog = listOf<WidgetShortcut>()
    private var picker: ShortcutPickerDialog? = null
    private var pickerSlot = -1
    private val ink = Color.rgb(244, 248, 253)
    private val muted = Color.rgb(176, 191, 209)
    private val accent = Color.rgb(89, 221, 190)
    private val panel = Color.rgb(24, 37, 53)
    private val action = Color.rgb(37, 57, 74)

    override fun onCreate(state: Bundle?) {
        setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        setResult(RESULT_CANCELED)
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (!ownsWidget()) {
            finish()
            return
        }
        val capacity = ShortcutWidgetProvider.capacity(this, widgetId)
        val saved = ShortcutWidgetProvider.readChoices(this, widgetId)
        choices = MutableList(capacity) { index ->
            val id = state?.getString("id.$index")
            if (id == null) saved.getOrNull(index) ?: emptyChoice()
            else WidgetShortcut(id = id, label = state?.getString("label.$index").orEmpty(),
                icon = state?.getString("icon.$index").orEmpty(), computerId = state?.getString("computer.$index").orEmpty(),
                kind = state?.getString("kind.$index") ?: "shortcut", picture = state?.getString("picture.$index").orEmpty())
        }
        showEditor()
        loadCatalog()
        val restoredSlot = state?.getInt("picker_slot", -1) ?: -1
        if (restoredSlot in choices.indices) {
            chooseShortcut(restoredSlot, state?.getString("picker_kind"), state?.getString("picker_query").orEmpty())
        }
    }

    private fun ownsWidget(): Boolean {
        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider ?: return false
        return provider.packageName == packageName &&
            provider.className in setOf(ShortcutWidgetProvider::class.java.name, ShortcutWidgetWideProvider::class.java.name)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        choices.forEachIndexed { index, shortcut ->
            outState.putString("id.$index", shortcut.id)
            outState.putString("label.$index", shortcut.label)
            outState.putString("icon.$index", shortcut.icon)
            outState.putString("computer.$index", shortcut.computerId)
            outState.putString("kind.$index", shortcut.kind)
            outState.putString("picture.$index", shortcut.picture)
        }
        picker?.let {
            outState.putInt("picker_slot", pickerSlot)
            outState.putString("picker_kind", it.kind)
            outState.putString("picker_query", it.query)
        }
    }

    override fun onDestroy() {
        picker?.dismiss()
        loader.shutdownNow()
        super.onDestroy()
    }

    private fun showEditor() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        window.statusBarColor = Color.rgb(12, 22, 34)
        window.navigationBarColor = window.statusBarColor
        val root = column().apply {
            setBackgroundColor(window.statusBarColor)
            setPadding(dp(16), dp(if (landscape) 6 else 14), dp(16), dp(if (landscape) 6 else 12))
        }
        val title = text(getString(R.string.pb_config_title), 24f, ink).apply {
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(title)
        root.addView(text(getString(R.string.pb_config_capacity, choices.size), 14f, muted),
            margin(top = 3, bottom = if (landscape) 7 else 14))

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = column()
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val connection = (if (landscape) horizontal() else column()).apply {
            background = shape(panel, 14)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            if (landscape) gravity = Gravity.CENTER_VERTICAL
        }
        status = text("", 14f, muted).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        if (landscape) connection.addView(status, weighted()) else connection.addView(status)
        val tools = horizontal()
        refresh = button(getString(R.string.pb_config_reload)) { loadCatalog() }
        val openPhoneBox = button(getString(R.string.pb_config_open)) {
            startActivity(Intent(this, MainActivity::class.java))
        }
        tools.addView(refresh, weighted())
        tools.addView(openPhoneBox, weighted(start = 8))
        connection.addView(tools, if (landscape) weighted(start = 8) else margin(top = 8))
        body.addView(connection, margin(bottom = 12))
        list = column()
        body.addView(list)

        val bottom = horizontal()
        bottom.addView(button(getString(android.R.string.cancel)) { finish() }, weighted())
        bottom.addView(button(getString(R.string.pb_config_save), primary = true) { save() }, weighted(start = 8))
        root.addView(bottom, margin(top = if (landscape) 5 else 10))
        BridgeTheme(this).keepClearOfSystemBars(root)
        setContentView(root)
        drawChoices()
    }

    private fun loadCatalog() {
        refresh.isEnabled = false
        status.setText(R.string.pb_config_loading)
        loader.execute {
            val result = runCatching { ShortcutWidgetLink.list(applicationContext) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                refresh.isEnabled = true
                result.fold(
                    onSuccess = { available ->
                        catalog = available
                        picker?.updateCatalog(available)
                        status.text = if (available.isEmpty()) getString(R.string.pb_config_none_available)
                        else resources.getQuantityString(R.plurals.pb_config_available, available.size, available.size)
                    },
                    onFailure = { status.setText(R.string.pb_config_offline) },
                )
            }
        }
    }

    private fun drawChoices() {
        list.removeAllViews()
        choices.forEachIndexed { index, shortcut ->
            val row = horizontal().apply {
                gravity = Gravity.CENTER_VERTICAL
                background = shape(panel, 12)
                setPadding(dp(8), dp(4), dp(4), dp(4))
            }
            val number = text((index + 1).toString(), 14f, accent).apply { gravity = Gravity.CENTER }
            row.addView(number, LinearLayout.LayoutParams(dp(23), dp(48)))
            val display = if (shortcut.id.isBlank()) getString(R.string.pb_config_empty_slot) else
                listOf(shortcut.icon, shortcut.label).filter { it.isNotBlank() }.joinToString("  ")
            val choose = button(display) { showSlotOptions(index) }.apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                contentDescription = getString(R.string.pb_config_slot_description, index + 1, display)
            }
            row.addView(choose, weighted())
            val up = button("↑") { move(index, index - 1) }.apply {
                isEnabled = index > 0
                contentDescription = getString(R.string.pb_config_up, index + 1)
            }
            val down = button("↓") { move(index, index + 1) }.apply {
                isEnabled = index + 1 < choices.size
                contentDescription = getString(R.string.pb_config_down, index + 1)
            }
            for (arrow in listOf(up, down)) {
                row.addView(arrow, LinearLayout.LayoutParams(dp(44), dp(48)).apply { marginStart = dp(4) })
            }
            list.addView(row, margin(bottom = 7))
        }
    }

    private fun move(from: Int, to: Int) {
        if (to !in choices.indices) return
        val item = choices[from]
        choices[from] = choices[to]
        choices[to] = item
        drawChoices()
    }

    private fun showSlotOptions(index: Int) = chooseShortcut(index)

    private fun chooseShortcut(index: Int, kind: String? = null, query: String = "") {
        val chooser = ShortcutPickerDialog(this, index, choices[index], catalog, kind, query,
            onPick = { shortcut ->
                val current = choices[index]
                if (shortcut.id != current.id || shortcut.kind != current.kind || shortcut.computerId != current.computerId) {
                    setChoice(index, shortcut)
                }
            },
            onRename = { editAppearance(index) },
            onClear = { setChoice(index, emptyChoice()) },
        )
        picker = chooser
        pickerSlot = index
        chooser.setOnDismissListener { if (picker === chooser) picker = null }
        chooser.show()
    }

    private fun editAppearance(index: Int) {
        val current = choices[index]
        val fields = column().apply { setPadding(dp(18), dp(16), dp(18), dp(12)) }
        val title = text(getString(R.string.pb_config_customize), 19f, ink).apply {
            typeface = Typeface.DEFAULT_BOLD
        }
        val name = editField(current.label, R.string.pb_config_name, 48)
        val icon = editField(current.icon, R.string.pb_config_icon, 20)
        fields.addView(title)
        fields.addView(text(getString(R.string.pb_config_name), 12f, muted), margin(top = 12, bottom = 3))
        fields.addView(name)
        fields.addView(text(getString(R.string.pb_config_icon), 12f, muted), margin(top = 8, bottom = 3))
        fields.addView(icon)
        val dialog = AlertDialog.Builder(this).setView(fields)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val original = catalog.firstOrNull {
                    it.id == current.id && it.kind == current.kind && it.computerId == current.computerId
                }?.label.orEmpty()
                setChoice(index, current.copy(label = name.text.toString().trim().ifBlank { original.ifBlank { current.id } },
                    icon = icon.text.toString().trim()))
            }.setNegativeButton(android.R.string.cancel, null).create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(shape(panel, 16))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(accent)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(muted)
    }

    private fun editField(value: String, hint: Int, maxLength: Int) = EditText(this).apply {
        setSingleLine()
        setText(value)
        setHint(hint)
        setTextColor(ink)
        setHintTextColor(muted)
        textSize = 15f
        minHeight = dp(45)
        setPadding(dp(12), 0, dp(12), 0)
        background = shape(action, 10)
        filters = arrayOf(InputFilter.LengthFilter(maxLength))
    }

    private fun setChoice(index: Int, shortcut: WidgetShortcut) {
        choices[index] = shortcut
        drawChoices()
    }

    private fun save() {
        if (!ownsWidget()) {
            finish()
            return
        }
        if (!ShortcutWidgetProvider.saveChoices(this, widgetId, choices)) {
            status.setText(R.string.pb_config_save_error)
            return
        }
        ShortcutWidgetProvider.refresh(this, widgetId, choices.size)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }

    private fun emptyChoice() = WidgetShortcut("", "")
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun horizontal() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun margin(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }
    private fun weighted(start: Int = 0) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(start)
    }
    private fun text(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun button(label: String, primary: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        minimumHeight = dp(48)
        val foreground = if (primary) Color.rgb(14, 36, 36) else ink
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(muted, foreground)))
        setPadding(dp(6), dp(3), dp(6), dp(3))
        stateListAnimator = null
        val fill = if (primary) accent else action
        background = RippleDrawable(ColorStateList.valueOf(0x3369DBBE), shape(fill, 10), null)
        setOnClickListener { click() }
    }
}
