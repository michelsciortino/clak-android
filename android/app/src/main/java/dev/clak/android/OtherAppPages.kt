package dev.clak.android

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.LinearLayout

/** The apps installed on the phone, and the intents of each: what [PhoneServer] tells the agents. */
class OtherAppPages(private val activity: MainActivity, private val ui: Ui) {
    private val others = OtherApps(activity)
    private var apps: List<OtherApps.App>? = null
    private var search = ""
    private var all = false

    private fun string(id: Int, vararg with: Any) = activity.getString(id, *with)

    fun link(into: LinearLayout) {
        ui.card(into, { load(); activity.go(Place.OtherApps) }) {
            ui.text(this, string(R.string.others), bold = true)
            ui.quiet(this, string(R.string.others_detail))
        }
    }

    /** There can be hundreds, and their names are in their files. */
    private fun load() {
        Thread {
            val found = others.all()
            activity.runOnUiThread {
                apps = found
                if (!activity.isDestroyed) activity.redraw(Place.OtherApps)
            }
        }.start()
    }

    fun list(into: LinearLayout) {
        ui.title(into, string(R.string.others), activity::back)
        ui.card(into, ::openOverlay) {
            ui.text(this, string(R.string.others_alone), bold = true)
            ui.quiet(this, string(if (Settings.canDrawOverlays(activity)) R.string.others_alone_on else R.string.others_alone_off))
        }
        if (apps == null) {
            // The window was made again here.
            load()
            ui.quiet(into, string(R.string.others_loading))
            return
        }
        val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        ui.card(into) {
            val field = ui.field(this, string(R.string.others_search), search, InputType.TYPE_CLASS_TEXT)
            field.addTextChangedListener(
                object : TextWatcher {
                    override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(text: Editable) {
                        search = text.toString()
                        fill(rows)
                    }
                },
            )
            val box = CheckBox(activity).apply {
                text = string(R.string.others_all)
                minHeight = ui.size(R.dimen.target)
                isChecked = all
                setOnCheckedChangeListener { _, now ->
                    all = now
                    fill(rows)
                }
            }
            addView(box)
        }
        into.addView(rows, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        fill(rows)
    }

    private fun fill(rows: LinearLayout) {
        rows.removeAllViews()
        val words = search.trim()
        val shown = apps.orEmpty().filter {
            (all || it.opens) && (it.label.contains(words, ignoreCase = true) || it.packageName.contains(words, ignoreCase = true))
        }
        if (shown.isEmpty()) ui.card(rows) { ui.quiet(this, string(R.string.others_none)) }
        for (app in shown) {
            ui.card(rows, { activity.go(Place.OtherApp(app.packageName)) }) {
                ui.text(this, app.label, bold = true)
                ui.quiet(this, app.packageName, mono = true)
            }
        }
    }

    fun app(into: LinearLayout, name: String) {
        ui.title(into, others.label(name), activity::back)
        ui.quiet(into, name, mono = true)
        val (open, closed) = runCatching { others.filters(name) }.getOrDefault(emptyList()).partition { it.exported }
        if (open.isEmpty()) ui.card(into) { ui.quiet(this, string(R.string.others_no_intents)) }
        for ((component, filters) in open.groupBy { it.kind to it.component }) {
            ui.card(into) {
                ui.text(this, component.second.substringAfterLast('.'), bold = true)
                ui.quiet(this, "${component.first} ${component.second}", mono = true)
                for (filter in filters) {
                    val text = ui.quiet(this, filter.lines().joinToString("\n"))
                    text.setPadding(0, ui.size(R.dimen.space_2), 0, 0)
                    text.setTextIsSelectable(true)
                }
            }
        }
        if (closed.isNotEmpty()) ui.quiet(into, string(R.string.others_closed, closed.size))
    }

    private fun openOverlay() {
        val page = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", activity.packageName, null))
        runCatching { activity.startActivity(page) }
    }
}
