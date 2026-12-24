package dev.clak.android

import android.content.Intent
import android.text.InputType
import android.widget.LinearLayout
import dev.clak.android.Ui.Kind
import mcp.android.Contract
import org.json.JSONObject

/** The MCP servers, which the user adds here: they know nothing of Clak. */
class ServerPages(private val activity: MainActivity, private val ui: Ui, private val commands: CommandPages) {
    private val apps = AppServers(activity)
    private var trying = false
    private var error: String? = null

    /** What the user has written, to draw it again after an error. */
    private var draft = Triple("", "", "")

    private fun string(id: Int, vararg with: Any) = activity.getString(id, *with)

    // --- the list -----------------------------------------------------------------------------

    fun list(into: LinearLayout) {
        ui.title(into, string(R.string.programs))
        if (HubState.port == null) {
            ui.card(into) { ui.quiet(this, string(R.string.hub_needed)) }
            return
        }
        val servers = HubState.list("connectors")
        if (servers.isEmpty()) ui.card(into) { ui.quiet(this, string(R.string.no_servers)) }
        for (server in servers) {
            ui.card(into, { activity.go(Place.Server(server.getString("id"))) }) {
                ui.line(this, ui.iconOf(packageOf(server))) {
                    ui.text(this, server.getString("name"), bold = true)
                    state(this, server)
                }
            }
        }
        ui.button(into, string(R.string.add), Kind.MAIN) {
            error = null
            draft = Triple("", "", "")
            activity.go(Place.Add)
        }
    }

    private fun packageOf(server: JSONObject): String? =
        server.text("url")?.takeIf { it.startsWith("app:") }?.removePrefix("app:")?.substringBefore('/')

    private fun state(into: LinearLayout, server: JSONObject) {
        val count = server.getInt("tools")
        when (server.getString("state")) {
            "active" -> ui.quiet(into, activity.resources.getQuantityString(R.plurals.command_count, count, count))
            "connecting" -> ui.quiet(into, string(R.string.connecting))
            "off" -> ui.quiet(into, string(R.string.turned_off))
            else -> {
                val why = server.text("error") ?: server.getString("state")
                ui.text(into, string(R.string.not_answering, why), R.color.danger, R.dimen.text_small)
            }
        }
    }

    // --- one server ----------------------------------------------------------------------------

    fun server(into: LinearLayout, id: String) {
        val server = HubState.list("connectors").find { it.getString("id") == id }
        if (server == null) {
            ui.title(into, string(R.string.programs), activity::back)
            ui.card(into) { ui.quiet(this, string(R.string.server_gone)) }
            return
        }
        ui.title(into, server.getString("name"), activity::back)
        ui.card(into) {
            ui.line(this, ui.iconOf(packageOf(server))) {
                state(this, server)
                ui.quiet(this, packageOf(server) ?: server.getString("url"), mono = true)
            }
            val on = server.getBoolean("enabled")
            if (on && server.getString("state") == "unreachable" && packageOf(server) != null) {
                ui.button(this, string(R.string.retry)) { say("retry", id) }
            }
            ui.button(this, string(if (on) R.string.turn_off else R.string.turn_on)) { say("enable", id) { put("on", !on) } }
            ui.button(this, string(R.string.remove), Kind.DANGER) { say("remove", id) }
        }
        server.text("resource_id")?.let { commands.list(into, it) }
    }

    // --- adding one ----------------------------------------------------------------------------

    fun add(into: LinearLayout) {
        ui.title(into, string(R.string.add), activity::back)
        if (HubState.port == null) {
            ui.card(into) { ui.quiet(this, string(R.string.hub_needed)) }
            return
        }
        error?.let { ui.card(into) { ui.text(this, it, R.color.danger) } }
        ui.section(into, string(R.string.apps_here))
        val here = HubState.list("connectors").map { it.optString("url") }.toSet()
        val phone = apps.phone()
        val found = apps.found()
        for (app in listOfNotNull(phone) + found) {
            val added = app.address in here
            ui.card(into, if (added) null else ({ if (app === phone) authorized(app, true) else authorize(app) })) {
                ui.line(this, ui.iconOf(app.packageName)) {
                    ui.text(this, app.label, bold = true)
                    if (app === phone) ui.quiet(this, string(R.string.phone_detail)) else ui.quiet(this, app.packageName, mono = true)
                    if (added) ui.quiet(this, string(R.string.already_added))
                }
            }
        }
        if (found.isEmpty()) ui.card(into) { ui.quiet(this, string(R.string.no_apps_here)) }
        ui.section(into, string(R.string.by_address))
        ui.card(into) {
            ui.quiet(this, string(R.string.by_address_detail))
            val text = InputType.TYPE_CLASS_TEXT
            val name = ui.field(this, string(R.string.server_name), draft.first, text or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            val address = ui.field(this, string(R.string.server_address), draft.second, text or InputType.TYPE_TEXT_VARIATION_URI)
            val token = ui.field(this, string(R.string.server_token), draft.third, text or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            ui.button(this, string(if (trying) R.string.trying else R.string.try_and_add), Kind.MAIN) {
                draft = Triple(name.text.toString(), address.text.toString(), token.text.toString())
                add {
                    put("do", "add").put("name", draft.first).put("url", draft.second.trim()).put("token", draft.third)
                }
            }.isEnabled = !trying
        }
    }

    /** The app asks the user itself, on a page of its own, and says who we are. */
    private fun authorize(app: AppServers.Found) {
        val intent = Intent(Contract.AUTHORIZE).setPackage(app.packageName)
        activity.askApp(intent, app)
    }

    /** Back from the app's question. */
    fun authorized(app: AppServers.Found, yes: Boolean) {
        if (!yes) {
            error = string(R.string.app_said_no, app.label)
            activity.redraw(Place.Add)
            return
        }
        add { put("do", "add_app").put("name", app.label).put("address", app.address) }
    }

    private fun add(message: JSONObject.() -> Unit) {
        trying = true
        error = null
        activity.call({ done -> Clak.hub.servers(JSONObject().apply(message).toString(), done) }) { answer ->
            trying = false
            if (answer.optBoolean("ok")) {
                activity.go(Place.Tab.PROGRAMS)
            } else {
                error = answer.optString("error")
                activity.redraw(Place.Add)
            }
        }
        activity.redraw(Place.Add)
    }

    /** What comes of it is in the hub's state. */
    private fun say(what: String, id: String, with: JSONObject.() -> Unit = {}) {
        val message = JSONObject().put("do", what).put("id", id).apply(with)
        activity.call({ done -> Clak.hub.servers(message.toString(), done) }) {}
    }
}
