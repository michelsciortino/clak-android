package dev.clak.android

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.provider.Settings
import mcp.android.McpServer
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The commands of the phone itself: which apps there are, which intents they answer, and starting
 * one. An experiment (docs/android.md, "Other apps' intents"). To the hub it is a server like the
 * others: the user adds it, and allows its commands.
 */
class PhoneServer(context: Context) {
    private val context = context.applicationContext
    private val manager = this.context.packageManager
    private val apps = OtherApps(context)

    val server = McpServer("This phone", "1", INSTRUCTIONS).apply {
        tool(
            "apps",
            "Lists the apps installed on the phone, with their packages.",
            schema(
                """"search": {"type": "string", "description": "Only the apps whose name or package has this."},
                "all": {"type": "boolean", "description": "Also the ones without an icon in the launcher. Default false."}""",
            ),
            readOnly = true,
        ) { list(it.optString("search"), it.optBoolean("all")) }
        tool(
            "intents",
            "The intents an app says it answers: actions, data, types.",
            schema(
                """"package": {"type": "string", "description": "The app's package, from apps."},
                "search": {"type": "string", "description": "Only the filters that mention this, such as SEND or https."}""",
                "package",
            ),
            readOnly = true,
        ) { intents(it.getString("package"), it.optString("search")) }
        tool(
            "who_answers",
            "Which apps would answer an intent. It doesn't start it.",
            schema(INTENT, "action"),
            readOnly = true,
        ) { whoAnswers(intent(it)) }
        tool(
            "start",
            "Starts an intent: opens another app's page. wait: what the app gives back.",
            schema(
                """$INTENT, "wait": {"type": "boolean", "description":
                "true: wait up to $WAIT s for the user to finish there, and return what the app gives back. Only for actions that return something, such as PICK. Default false."}""",
                "action",
            ),
        ) { start(intent(it), it.optBoolean("wait")) }
    }

    private fun schema(properties: String, vararg required: String) = JSONObject("""{"type": "object", "properties": {$properties}}""")
        .put("required", JSONArray(required.toList()))

    private fun list(search: String, all: Boolean): String {
        val found = apps.all().filter {
            (all || it.opens) && (it.label.contains(search, ignoreCase = true) || it.packageName.contains(search, ignoreCase = true))
        }
        return found.joinToString("\n") { "${it.label} (${it.packageName})" }.ifEmpty { "No app like that." }
    }

    private fun intents(name: String, search: String): String {
        val filters = runCatching { apps.filters(name) }.getOrElse { throw IllegalArgumentException("$name isn't installed") }
        val (open, closed) = filters.partition { it.exported }
        val texts = open.map { "${it.kind} ${it.component}\n" + it.lines().joinToString("\n") { line -> "  $line" } }
            .filter { it.contains(search, ignoreCase = true) }
        val shown = ArrayList<String>()
        var size = 0
        for (text in texts) {
            size += text.length
            if (size > LONG) break
            shown += text
        }
        return buildString {
            append("${texts.size} intent filters open to other apps")
            if (closed.isNotEmpty()) append(", and ${closed.size} the app keeps to itself")
            if (shown.size < texts.size) append(". Only the first ${shown.size} are here: use search")
            shown.forEach { append("\n\n").append(it) }
        }
    }

    // --- an intent ------------------------------------------------------------------------------

    private fun intent(arguments: JSONObject): Intent {
        fun text(name: String) = arguments.text(name)?.trim()?.takeIf { it.isNotEmpty() }
        val intent = Intent(requireNotNull(text("action")) { "action is missing" })
        val data = text("data")?.let { Uri.parse(it).normalizeScheme() }
        val type = text("type")
        when {
            data != null && type != null -> intent.setDataAndType(data, type)
            data != null -> intent.data = data
            type != null -> intent.type = type
        }
        text("category")?.let(intent::addCategory)
        val name = text("package")
        val activity = text("activity")
        if (activity != null) {
            requireNotNull(name) { "activity needs its package too" }
            intent.component = ComponentName(name, if (activity.startsWith(".")) name + activity else activity)
        } else if (name != null) {
            intent.setPackage(name)
            // «Open this app»: the launcher's way, as Android doesn't answer this one by package.
            if (intent.action == Intent.ACTION_MAIN) {
                manager.getLaunchIntentForPackage(name)?.let { intent.component = it.component }
            }
        }
        val extras = arguments.optJSONObject("extras") ?: JSONObject()
        for (key in extras.keys()) extra(intent, key, extras.get(key))
        return intent
    }

    private fun extra(intent: Intent, key: String, value: Any) {
        when (value) {
            is String -> if (key == Intent.EXTRA_STREAM) intent.putExtra(key, Uri.parse(value)) else intent.putExtra(key, value)
            is Boolean -> intent.putExtra(key, value)
            is Int -> intent.putExtra(key, value)
            is Long -> intent.putExtra(key, value)
            is Double -> intent.putExtra(key, value)
            is JSONArray -> {
                val items = List(value.length(), value::get)
                when {
                    items.all { it is Int } -> intent.putIntegerArrayListExtra(key, ArrayList(items.map { it as Int }))
                    items.all { it is String } -> intent.putExtra(key, items.map { it as String }.toTypedArray())
                    else -> throw IllegalArgumentException("The extra $key can be a list of texts or of whole numbers")
                }
            }
            else -> throw IllegalArgumentException("The extra $key can't be an object, nor null")
        }
    }

    private fun name(found: ResolveInfo) = with(found.activityInfo) { "${apps.label(packageName)} ($packageName), $name" }

    private fun whoAnswers(intent: Intent): String {
        val found = manager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .filter { it.activityInfo.exported && it.activityInfo.packageName != context.packageName }
        if (found.isEmpty()) return "No app answers it."
        return found.joinToString("\n") { name(it) }
    }

    /** Never Clak's own pages: from Clak, Android would open even those closed to the others. */
    private fun start(intent: Intent, wait: Boolean): String {
        val found = requireNotNull(manager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)) { "No app answers it." }
        val target = found.activityInfo
        require(target.packageName != context.packageName) { "Clak doesn't open its own pages for an agent" }
        require(target.exported) { "${target.name} isn't open to other apps" }
        // Several can answer, and no one is the usual: then Android asks the user.
        val chooser = target.packageName == "android"
        val who = if (chooser) context.getString(R.string.phone_choose) else apps.label(target.packageName)

        val asked = StartActivity.ask(intent, wait)
        val page = StartActivity.page(context, asked)
        val direct = MainActivity.onScreen || Settings.canDrawOverlays(context)
        val notices = Notices(context)
        if (direct) {
            context.startActivity(page)
        } else {
            notices.start(
                asked.id,
                who,
                intent.dataString ?: intent.action.orEmpty(),
                PendingIntent.getActivity(
                    context, asked.id.hashCode(), page, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                ),
            )
        }
        return try {
            asked.answer.get(WAIT, TimeUnit.SECONDS) + if (chooser) "\nAndroid asked the user which app." else ""
        } catch (_: TimeoutException) {
            StartActivity.forget(asked)
            notices.withdrawStart(asked.id)
            when {
                asked.answer.isDone -> asked.answer.get()
                asked.started -> "It was opened, but the user hasn't finished there in $WAIT seconds: what it gives back is lost."
                direct -> "Android didn't open it: is the phone locked?"
                else -> "Not opened, or not finished: Clak left a notification for $WAIT seconds, as Android lets it open an app by itself only if the user allows it."
            }
        }
    }

    private companion object {
        const val WAIT = 90L

        /** What an agent can read at once. */
        const val LONG = 24_000

        const val INSTRUCTIONS =
            "The apps of the phone and their intents. An intent shows something to the user or hands it to an app: " +
                "it doesn't tell you what is on that app's screen. Look with who_answers before start. " +
                "If the user hasn't let Clak open apps by itself, start leaves a notification to tap."

        const val INTENT =
            """"action": {"type": "string", "description": "Such as android.intent.action.VIEW."},
            "data": {"type": "string", "description": "The URI, such as geo:0,0?q=Torino."},
            "type": {"type": "string", "description": "The MIME type, such as text/plain."},
            "category": {"type": "string", "description": "A category, if it needs one."},
            "package": {"type": "string", "description": "Only this app."},
            "activity": {"type": "string", "description": "Only this activity of package, with its full name."},
            "extras": {"type": "object", "description": "The extras by name: texts, numbers, booleans, or lists of texts or whole numbers."}"""
    }
}
