package dev.clak.android

import android.app.NotificationManager
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import android.widget.CheckBox
import android.widget.LinearLayout
import dev.clak.android.Place.Tab
import dev.clak.android.Ui.Kind
import org.json.JSONObject
import java.util.Date

/** What each place shows, from [HubState]. */
class Pages(private val activity: MainActivity) {
    val ui = Ui(activity)
    private val commands = CommandPages(activity, ui)
    val servers = ServerPages(activity, ui, commands)
    private val extensions = ExtensionPages(activity, ui, commands)
    private val others = OtherAppPages(activity, ui)
    private val question = QuestionPage(activity, ui)
    private val remote = RemotePage(activity, ui)

    private fun string(id: Int, vararg with: Any) = activity.getString(id, *with)

    fun draw(into: LinearLayout, place: Place) = when (place) {
        Tab.STATUS -> status(into)
        Tab.PROGRAMS -> {
            servers.list(into)
            extensions.list(into)
            others.link(into)
        }
        Tab.LOG -> log(into)
        Tab.SETTINGS -> settings(into)
        is Place.Program -> extensions.program(into, place.id)
        is Place.Command -> commands.command(into, place)
        is Place.Question -> question.draw(into, place.id)
        Place.Remote -> remote.draw(into)
        Place.Add -> servers.add(into)
        is Place.Server -> servers.server(into, place.id)
        Place.OtherApps -> others.list(into)
        is Place.OtherApp -> others.app(into, place.packageName)
    }

    /** Whether drawing [place] again would lose what the user is choosing or writing. */
    fun holds(place: Place) = when (place) {
        is Place.Question, is Place.Command, Place.Add, Place.OtherApps, is Place.OtherApp -> true
        Place.Remote -> remote.holds()
        else -> false
    }

    /** What a place needs from the hub besides its state. */
    fun refresh(place: Place?) = commands.refresh(place)

    // --- Status -----------------------------------------------------------------------------

    private fun status(into: LinearLayout) {
        ui.title(into, string(R.string.status))
        val running = HubState.port != null
        val error = HubState.error
        ui.card(into) {
            when {
                running -> ui.text(this, string(R.string.hub_running), R.color.ok, bold = true)
                error != null -> ui.text(this, string(R.string.hub_failed), R.color.danger, bold = true)
                else -> ui.text(this, string(R.string.hub_stopped), bold = true)
            }
            ui.quiet(this, if (running) string(R.string.hub_running_detail) else error ?: string(R.string.hub_stopped_detail))
            HubState.snapshot.optJSONObject("broker")?.let {
                ui.quiet(this, string(R.string.started, activity.ago(it.getDouble("since"))))
            }
            if (running) {
                ui.button(this, string(R.string.stop), click = activity::stopHub)
            } else {
                ui.button(this, string(R.string.start), Kind.MAIN, activity::startHub)
            }
        }
        if (!running) return
        needs(into)
        ui.section(into, string(R.string.agents))
        val sessions = HubState.list("sessions")
        if (sessions.isEmpty()) ui.card(into) { ui.quiet(this, string(R.string.no_agents)) }
        sessions.forEach { agent(into, it) }
        for (block in HubState.list("blocks").filter { it.isNull("session_id") }) ui.card(into) { blocked(this, block) }
    }

    /** What waits for the user, first of all. */
    private fun needs(into: LinearLayout) {
        val silent = !notificationsOn()
        if (HubState.questions.isEmpty() && !silent) return
        ui.section(into, string(R.string.needs_you))
        for ((id, question) in HubState.questions) {
            ui.card(into, { activity.go(Place.Question(id)) }) {
                ui.text(this, question.getString("title"), bold = true)
                ui.text(this, string(R.string.waiting_answer), R.color.caution, R.dimen.text_small)
            }
        }
        if (silent) {
            ui.card(into, ::openNotifications) {
                ui.text(this, string(R.string.silent), R.color.caution, bold = true)
                ui.quiet(this, string(R.string.silent_detail))
            }
        }
    }

    /** An agent and the programs it may use, each with its way out. */
    private fun agent(into: LinearLayout, session: JSONObject) = ui.card(into) {
        val id = session.getString("id")
        val end = ui.words(string(R.string.disconnect), Kind.DANGER) { tell("forget_session", "session_id", id) }
        ui.line(this, null, end) {
            ui.text(this, session.getString("label"), bold = true)
            ui.quiet(this, string(R.string.connected_when, activity.ago(session.getDouble("since"))))
        }
        val grants = HubState.list("grants").filter { it.getString("session_id") == id }
        val blocks = HubState.list("blocks").filter { it.text("session_id") == id }
        if (grants.isEmpty() && blocks.isEmpty()) ui.quiet(this, string(R.string.no_programs_in_use))
        for (grant in grants) {
            val program = HubState.list("resources").find { it.getString("id") == grant.getString("resource_id") } ?: continue
            val calls = grant.getInt("calls")
            val revoke = ui.words(string(R.string.revoke)) { tell("revoke", "grant_id", grant.getString("id")) }
            ui.line(this, ui.iconOf(program.getJSONObject("origin").text("exe")), revoke) {
                ui.text(this, program.getJSONObject("resource").getString("app"))
                ui.quiet(
                    this,
                    if (calls == 0) {
                        string(R.string.not_used)
                    } else {
                        string(
                            R.string.last_call,
                            activity.resources.getQuantityString(R.plurals.calls, calls, calls),
                            activity.ago(grant.optDouble("last_call", grant.getDouble("since"))),
                        )
                    },
                )
            }
        }
        blocks.forEach { blocked(this, it) }
    }

    private fun blocked(into: LinearLayout, block: JSONObject) {
        val lift = ui.words(string(R.string.unblock)) { tell("unblock", "id", block.getString("id")) }
        ui.line(into, null, lift) {
            ui.text(this, block.getString("program"))
            ui.text(this, string(R.string.blocked, block.getString("agent")), R.color.danger, R.dimen.text_small)
        }
    }

    private fun tell(type: String, field: String, value: String) =
        Clak.hub.panel(JSONObject().put("type", type).put(field, value).toString())

    // --- Log --------------------------------------------------------------------------------

    private fun log(into: LinearLayout) {
        ui.title(into, string(R.string.log))
        if (HubState.log.isEmpty()) ui.card(into) { ui.quiet(this, string(R.string.no_log)) }
        val clock = DateFormat.getTimeFormat(activity)
        for (item in HubState.log.reversed().take(SHOWN)) {
            ui.quiet(into, clock.format(Date((item.getDouble("ts") * 1000).toLong())))
            val color = when (item.optString("kind")) {
                "err" -> R.color.danger
                "warn" -> R.color.caution
                else -> R.color.text
            }
            ui.text(into, item.getString("text"), color).setPadding(0, 0, 0, ui.size(R.dimen.space_3))
        }
    }

    // --- Settings ---------------------------------------------------------------------------

    private fun settings(into: LinearLayout) {
        ui.title(into, string(R.string.settings))
        ui.card(into, ::openNotifications) {
            ui.text(this, string(R.string.notifications), bold = true)
            if (notificationsOn()) {
                ui.quiet(this, string(R.string.notifications_detail))
            } else {
                ui.text(this, string(R.string.silent), R.color.caution, R.dimen.text_small)
            }
        }
        ui.card(into, ::openBattery) {
            ui.text(this, string(R.string.battery), bold = true)
            val free = activity.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(activity.packageName)
            ui.quiet(this, string(if (free) R.string.battery_ok else R.string.battery_detail))
        }
        ui.card(into, { activity.go(Place.Remote) }) {
            ui.text(this, string(R.string.remote), bold = true)
            if (HubState.remote.optBoolean("on")) {
                ui.text(this, string(R.string.remote_on), R.color.ok, R.dimen.text_small)
            } else {
                ui.quiet(this, string(R.string.remote_off_detail))
            }
        }
        ui.card(into) {
            ui.text(this, string(R.string.about), bold = true)
            ui.quiet(this, string(R.string.version, Clak.hub.version()))
            updates(this)
        }
    }

    /** Where the updates stand, as in the desktop's About. */
    private fun updates(into: LinearLayout) {
        if (!Updates.possible(activity)) {
            ui.quiet(into, string(R.string.update_test_build))
            return
        }
        val newer = Updates.newer
        val progress = Updates.progress
        val checked = Updates.checked
        val error = Updates.error
        when {
            progress != null -> ui.quiet(into, string(R.string.update_installing, progress))
            Updates.checking -> ui.quiet(into, string(R.string.update_checking))
            newer != null -> ui.text(into, string(R.string.update_available, newer.version), bold = true)
            error == null && checked != null -> ui.quiet(into, string(R.string.update_none, activity.ago(checked)))
        }
        if (error != null) ui.text(into, string(R.string.update_failed, error), R.color.danger, R.dimen.text_small)
        if (newer != null && !Updates.allowed(activity)) ui.quiet(into, string(R.string.update_permission))
        val still = progress == null && !Updates.checking
        if (newer != null) ui.button(into, string(R.string.update_install), Kind.MAIN, ::install).isEnabled = still
        ui.button(into, string(R.string.update_check)) { Updates.check(activity, asked = true) }.isEnabled = still
        toggle(into, R.string.update_look, Updates.looks(activity)) { Updates.looks(activity, it) }
        if (!Updates.looks(activity)) return
        toggle(into, R.string.update_automatic, Updates.automatic(activity)) {
            Updates.automatic(activity, it)
            if (it && !Updates.allowed(activity)) openInstalls()
        }
        ui.quiet(into, string(R.string.update_automatic_detail))
    }

    private fun toggle(into: LinearLayout, words: Int, on: Boolean, set: (Boolean) -> Unit) {
        val box = CheckBox(activity).apply {
            text = string(words)
            minHeight = ui.size(R.dimen.target)
            isChecked = on
            setOnCheckedChangeListener { _, now ->
                set(now)
                HubState.redraw()
            }
        }
        into.addView(box)
    }

    private fun install() {
        if (!Updates.allowed(activity)) return openInstalls()
        if (HubState.list("sessions").isEmpty() && !HubState.remote.optBoolean("on")) return Updates.install(activity)
        AlertDialog.Builder(activity)
            .setTitle(R.string.update_now)
            .setMessage(R.string.update_now_detail)
            .setPositiveButton(R.string.update_install) { _, _ -> Updates.install(activity) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Where the user lets Clak install apps. */
    private fun openInstalls() = open(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", activity.packageName, null)),
    )

    private fun notificationsOn() = activity.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    private fun openNotifications() = open(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName),
    )

    private fun openBattery() = open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

    /** Not every phone has every page of the settings: the app's own is always there. */
    private fun open(page: Intent) {
        runCatching { activity.startActivity(page) }.onFailure {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)),
            )
        }
    }

    private companion object {
        /** The log's lines on the page. */
        const val SHOWN = 150
    }
}
