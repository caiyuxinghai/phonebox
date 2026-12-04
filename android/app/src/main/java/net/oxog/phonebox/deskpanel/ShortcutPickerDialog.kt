package net.oxog.phonebox.deskpanel

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Search the local snapshot of the paired PC's catalog. Artwork is fetched only as rows become visible. */
internal class ShortcutPickerDialog(
    private val activity: Activity,
    private val slot: Int,
    private val current: WidgetShortcut,
    catalog: List<WidgetShortcut>,
    initialKind: String?,
    initialQuery: String,
    private val onPick: (WidgetShortcut) -> Unit,
    private val onRename: () -> Unit,
    private val onClear: () -> Unit,
) : Dialog(activity, android.R.style.Theme_Material_NoActionBar) {
    private val page = 0xFF0C1622.toInt()
    private val surface = 0xFF172739.toInt()
    private val outline = 0xFF263B51.toInt()
    private val ink = 0xFFF4F8FD.toInt()
    private val muted = 0xFFABBED0.toInt()
    private val accent = 0xFF72E3CF.toInt()
    private val landscape = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val worker = ThreadPoolExecutor(2, 2, 20L, TimeUnit.SECONDS, ArrayBlockingQueue(16)).apply {
        allowCoreThreadTimeOut(true)
    }
    private val icons = LruCache<String, Bitmap>(80)
    private val missing = mutableSetOf<String>()
    private val waiting = mutableMapOf<String, MutableList<WeakReference<IconBadge>>>()
    private val rows = PickerAdapter()
    private var data = catalog
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var count: TextView
    private lateinit var help: TextView
    private lateinit var shortcutsTab: TextView
    private lateinit var appsTab: TextView
    var kind: String = initialKind?.takeIf { it == "app" || it == "shortcut" }
        ?: current.kind.takeIf { current.id.isNotBlank() }
        ?: if (catalog.none { it.kind == "shortcut" } && catalog.any { it.kind == "app" }) "app" else "shortcut"
        private set
    var query: String = initialQuery
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = column().apply {
            setBackgroundColor(page)
            setPadding(dp(16), dp(if (landscape) 4 else 12), dp(16), 0)
            isFocusableInTouchMode = true
        }
        val header = row()
        val back = button("‹").apply {
            textSize = 29f
            contentDescription = activity.getString(R.string.pb_picker_back)
            setOnClickListener { dismiss() }
        }
        header.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
        val heading = column().apply { setPadding(dp(11), 0, 0, 0) }
        heading.addView(label(activity.getString(R.string.pb_picker_title), 23f, ink, true))
        heading.addView(label(activity.getString(R.string.pb_config_slot, slot + 1), 12f, accent))
        header.addView(heading, weighted())
        root.addView(header)

        val search = EditText(activity).apply {
            setSingleLine()
            setText(query)
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            textSize = 15f
            setTextColor(ink)
            setHintTextColor(muted)
            setHint(R.string.pb_picker_search)
            background = round(surface, 13, outline)
            setPadding(dp(14), 0, dp(14), 0)
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) false
                else {
                    hideKeyboard(this)
                    true
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = s?.toString().orEmpty()
                    render()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        root.addView(search, full(dp(45), if (landscape) 4 else 12))

        val tabs = row().apply {
            background = round(surface, 12)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        shortcutsTab = tab(R.string.pb_picker_shortcuts, "shortcut")
        appsTab = tab(R.string.pb_picker_apps, "app")
        tabs.addView(shortcutsTab, weighted(height = dp(37)))
        tabs.addView(appsTab, weighted(height = dp(37), start = 4))
        root.addView(tabs, full(ViewGroup.LayoutParams.WRAP_CONTENT, if (landscape) 4 else 10))

        val resultsHeader = row()
        count = label("", 12f, muted)
        resultsHeader.addView(count, weighted())
        if (current.id.isNotBlank()) {
            val rename = button(activity.getString(R.string.pb_picker_rename)).apply {
                setOnClickListener { dismiss(); onRename() }
            }
            val clear = button(activity.getString(R.string.pb_picker_clear)).apply {
                setOnClickListener { dismiss(); onClear() }
            }
            resultsHeader.addView(rename, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
            resultsHeader.addView(clear, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
                marginStart = dp(6)
            })
        }
        root.addView(resultsHeader, full(dp(36), if (landscape) 0 else 5))

        val results = FrameLayout(activity)
        list = ListView(activity).apply {
            adapter = rows
            divider = null
            clipToPadding = false
            setPadding(0, 0, 0, dp(10))
            setOnItemClickListener { _, _, position, _ ->
                val choice = rows.items[position]
                hideKeyboard(search)
                dismiss()
                onPick(choice)
            }
        }
        empty = label("", 14f, muted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(15), dp(16), dp(15), dp(16))
        }
        results.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        results.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(results, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        help = label(activity.getString(R.string.pb_picker_custom_help), 11f, muted).apply {
            setPadding(dp(2), dp(5), dp(2), dp(8))
        }
        root.addView(help)
        BridgeTheme(activity).keepClearOfSystemBars(root)
        setContentView(root)
        window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            statusBarColor = page
            navigationBarColor = page
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        root.requestFocus()
        render()
    }

    fun updateCatalog(catalog: List<WidgetShortcut>) {
        data = catalog
        if (::list.isInitialized) render()
    }

    override fun onStop() {
        worker.shutdownNow()
        waiting.clear()
        super.onStop()
    }

    private fun render() {
        val base = data.filter { it.kind == kind }
        val needle = query.trim()
        rows.items = if (needle.isEmpty()) base else base.filter {
            it.label.contains(needle, ignoreCase = true) || it.id.contains(needle, ignoreCase = true)
        }
        rows.notifyDataSetChanged()
        list.setSelection(0)
        count.text = activity.resources.getQuantityString(R.plurals.pb_picker_results, rows.items.size, rows.items.size)
        empty.setText(when {
            base.isNotEmpty() -> R.string.pb_picker_no_results
            data.isEmpty() -> R.string.pb_picker_no_connection
            kind == "app" -> R.string.pb_picker_no_apps
            else -> R.string.pb_picker_no_shortcuts
        })
        list.visibility = if (rows.items.isEmpty()) View.GONE else View.VISIBLE
        empty.visibility = if (rows.items.isEmpty()) View.VISIBLE else View.GONE
        help.visibility = if (kind == "shortcut") View.VISIBLE else View.GONE
        for ((view, key) in listOf(shortcutsTab to "shortcut", appsTab to "app")) {
            val selected = key == kind
            view.isSelected = selected
            view.setTextColor(if (selected) accent else muted)
            view.background = if (selected) round(outline, 9) else null
        }
    }

    private fun tab(title: Int, key: String) = button(activity.getString(title)).apply {
        setOnClickListener {
            if (kind != key) {
                kind = key
                render()
            }
        }
    }

    private inner class PickerAdapter : BaseAdapter() {
        var items = emptyList<WidgetShortcut>()
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val holder = (recycled?.tag as? ItemRow) ?: ItemRow()
            holder.bind(items[position])
            return holder.root
        }
    }

    private inner class ItemRow {
        val root = row().apply {
            minimumHeight = dp(60)
            setPadding(dp(9), dp(6), dp(9), dp(6))
        }
        private val icon = IconBadge()
        private val name = label("", 15f, ink, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(9), 0)
        }
        private val mark = label("", 19f, accent).apply { gravity = Gravity.CENTER }

        init {
            root.tag = this
            root.addView(icon.root, LinearLayout.LayoutParams(dp(40), dp(40)))
            root.addView(name, weighted())
            root.addView(mark, LinearLayout.LayoutParams(dp(27), ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        fun bind(item: WidgetShortcut) {
            val selected = current.id == item.id && current.kind == item.kind && current.computerId == item.computerId
            val fill = if (selected) surface else page
            root.background = RippleDrawable(ColorStateList.valueOf(0x2272E3CF), round(fill, 12), round(fill, 12))
            root.isSelected = selected
            name.text = item.label.ifBlank { item.id }
            mark.text = if (selected) "✓" else ""
            root.contentDescription = name.text
            icon.bind(item)
        }
    }

    private inner class IconBadge {
        val root = FrameLayout(activity).apply { background = round(surface, 10, outline) }
        private val fallback = label("", 19f, accent).apply { gravity = Gravity.CENTER }
        private val image = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        private var key = ""

        init {
            root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            root.addView(fallback, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            root.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        fun bind(item: WidgetShortcut) {
            key = "${item.computerId}/${item.kind}/${item.id}/${item.picture}"
            val first = item.label.firstOrNull { it.isLetterOrDigit() }?.uppercase().orEmpty()
            fallback.text = item.icon.ifBlank { first.ifBlank { "◇" } }
            setBitmap(key, icons.get(key))
            if (image.visibility != View.VISIBLE && (item.kind == "app" || item.picture.isNotEmpty())) queueIcon(key, item, this)
        }

        fun setBitmap(forKey: String, bitmap: Bitmap?) {
            if (key != forKey) return
            image.setImageBitmap(bitmap)
            image.visibility = if (bitmap == null) View.GONE else View.VISIBLE
            fallback.visibility = if (bitmap == null) View.VISIBLE else View.GONE
        }
    }

    private fun queueIcon(key: String, item: WidgetShortcut, badge: IconBadge) {
        if (key in missing) return
        waiting[key]?.let { waitingBadges ->
            if (waitingBadges.none { it.get() === badge }) waitingBadges.add(WeakReference(badge))
            return
        }
        waiting[key] = mutableListOf(WeakReference(badge))
        try {
            worker.execute {
                val bitmap = runCatching { ShortcutWidgetLink.icon(activity.applicationContext, item) }.getOrNull()
                activity.runOnUiThread {
                    if (!isShowing) return@runOnUiThread
                    if (bitmap == null) missing.add(key) else icons.put(key, bitmap)
                    waiting.remove(key)?.forEach { it.get()?.setBitmap(key, bitmap) }
                }
            }
        } catch (_: RejectedExecutionException) {
            waiting.remove(key)
        }
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()
    private fun hideKeyboard(input: EditText) {
        (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(input.windowToken, 0)
    }
    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun full(height: Int, top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply {
        topMargin = dp(top)
    }
    private fun weighted(height: Int = ViewGroup.LayoutParams.WRAP_CONTENT, start: Int = 0) =
        LinearLayout.LayoutParams(0, height, 1f).apply { marginStart = dp(start) }
    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun button(value: String) = label(value, 13f, accent, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(8), 0, dp(8), 0)
        isFocusable = true
        background = round(surface, 9)
    }
    private fun round(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }
}
