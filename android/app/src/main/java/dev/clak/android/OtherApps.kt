package dev.clak.android

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Resources
import android.content.res.XmlResourceParser
import org.xmlpull.v1.XmlPullParser

/**
 * The apps installed on this phone, and the intents each one says it answers. Android has no list
 * of an app's intent filters: they are read in the app's own manifest, which every app can open.
 * Nothing here opens an app.
 */
class OtherApps(context: Context) {
    private val context = context.applicationContext
    private val manager = this.context.packageManager

    /** [opens]: it has an icon in the launcher. */
    class App(val label: String, val packageName: String, val opens: Boolean)

    /**
     * An intent filter. [kind] is `activity`, `service` or `receiver`; [permission] is the one Android
     * wants from who calls it.
     */
    data class Filter(
        val kind: String,
        val component: String,
        val exported: Boolean,
        val permission: String?,
        val actions: List<String>,
        val categories: List<String>,
        val data: List<String>,
        val types: List<String>,
    )

    /** By name, those that can be opened first. */
    fun all(): List<App> {
        val opens = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.toSet()
        return manager.getInstalledApplications(0)
            .filter { it.packageName != context.packageName }
            .map { App(label(it), it.packageName, it.packageName in opens) }
            .sortedWith(compareBy({ !it.opens }, { it.label.lowercase() }))
    }

    private fun label(app: ApplicationInfo) = runCatching { manager.getApplicationLabel(app).toString() }.getOrDefault(app.packageName)

    fun label(name: String): String = runCatching { label(manager.getApplicationInfo(name, 0)) }.getOrDefault(name)

    /** The filters of [name]'s manifest, in its order. Throws if the app isn't installed. */
    fun filters(name: String): List<Filter> {
        val app = context.createPackageContext(name, 0)
        val found = LinkedHashSet<Filter>()
        // The app is one of several packages its resources are made of (Android's own, a library's),
        // and Android doesn't say which. An app in parts has a manifest for each.
        for (cookie in 1..COOKIES) {
            val parser = runCatching { app.assets.openXmlResourceParser(cookie, "AndroidManifest.xml") }.getOrNull() ?: continue
            parser.use { runCatching { read(it, name, app.resources, found) } }
        }
        return found.toList()
    }

    private fun read(xml: XmlResourceParser, name: String, resources: Resources, into: MutableSet<Filter>) {
        fun value(attribute: String): String? {
            val resource = xml.getAttributeResourceValue(ANDROID, attribute, 0)
            return if (resource != 0) runCatching { resources.getString(resource) }.getOrNull() else xml.getAttributeValue(ANDROID, attribute)
        }
        var kind = ""
        var component = ""
        var exported: Boolean? = null
        var permission: String? = null
        var open: Building? = null
        while (true) {
            when (xml.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.START_TAG -> when (xml.name) {
                    "manifest" -> if (xml.getAttributeValue(null, "package") != name) return
                    "activity", "activity-alias", "service", "receiver" -> {
                        kind = xml.name.removeSuffix("-alias")
                        component = value("name").orEmpty().let {
                            if (it.startsWith(".")) name + it else if ('.' in it) it else "$name.$it"
                        }
                        exported = value("exported")?.toBoolean()
                        permission = value("permission")
                    }
                    "intent-filter" -> open = Building()
                    "action" -> value("name")?.let { open?.actions?.add(it) }
                    "category" -> value("name")?.let { open?.categories?.add(it) }
                    "data" -> open?.run {
                        value("scheme")?.let(schemes::add)
                        value("host")?.let { host -> hosts += host + value("port")?.let { ":$it" }.orEmpty() }
                        for ((attribute, end) in PATHS) value(attribute)?.let { paths += it + end }
                        value("mimeType")?.let(types::add)
                    }
                }
                XmlPullParser.END_TAG -> if (xml.name == "intent-filter") {
                    val done = open ?: continue
                    open = null
                    // Before Android 12 a filter was enough to be open to the others.
                    into += Filter(
                        kind, component, exported ?: true, permission, done.actions, done.categories, done.data(), done.types.toList(),
                    )
                }
            }
        }
    }

    /** Android mixes the parts of a filter's `data`: every scheme goes with every host and path. */
    private class Building {
        val actions = ArrayList<String>()
        val categories = ArrayList<String>()
        val schemes = LinkedHashSet<String>()
        val hosts = LinkedHashSet<String>()
        val paths = LinkedHashSet<String>()
        val types = LinkedHashSet<String>()

        fun data(): List<String> = when {
            schemes.isEmpty() -> emptyList()
            hosts.isEmpty() -> schemes.map { "$it:" }
            else -> schemes.flatMap { scheme ->
                hosts.flatMap { host -> paths.ifEmpty { listOf("") }.map { "$scheme://$host$it" } }
            }
        }
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"

        /** More than the packages any app is made of. */
        const val COOKIES = 64
        val PATHS = listOf("path" to "", "pathPrefix" to "*", "pathPattern" to "", "pathAdvancedPattern" to "", "pathSuffix" to "")
    }
}

/** For a person and for an agent: one line for each thing there is to know. */
fun OtherApps.Filter.lines(): List<String> = listOfNotNull(
    actions.joinToString(prefix = "action: ") { it },
    data.takeIf { it.isNotEmpty() }?.let { "data: ${it.few()}" },
    types.takeIf { it.isNotEmpty() }?.let { "type: ${it.few()}" },
    categories.filter { it != Intent.CATEGORY_DEFAULT }.takeIf { it.isNotEmpty() }
        ?.joinToString(prefix = "category: ") { it.removePrefix("android.intent.category.") },
    permission?.let { "needs the permission: $it" },
)

private fun List<String>.few() = take(FEW).joinToString() + if (size > FEW) " and ${size - FEW} more" else ""

private const val FEW = 12
