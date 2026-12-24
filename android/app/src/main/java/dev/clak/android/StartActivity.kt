package dev.clak.android

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * Starts another app's page for [PhoneServer]: only an activity can receive what it gives back.
 * It shows nothing of its own. Which intent is kept here, never in what starts this.
 */
class StartActivity : Activity() {
    private val id get() = intent.getStringExtra(ID)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Made again while the other page is open: the result will still come.
        if (savedInstanceState != null) {
            if (asked[id] == null) finish()
            return
        }
        val now = asked[id]
        if (now == null || now.started) {
            finish()
            return
        }
        now.started = true
        try {
            if (now.wait) {
                startActivityForResult(now.intent, 0)
            } else {
                startActivity(now.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                end("Opened. What is on its screen now, only the user sees.")
            }
        } catch (e: RuntimeException) {
            // Not found any more, or a permission that Clak doesn't have.
            end("Android refused it: ${e.message}")
        }
    }

    @Deprecated("The replacement needs a library")
    @Suppress("DEPRECATION")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        // What the other app lets Clak read, it lets only while this is open.
        Thread {
            val said = runCatching { describe(contentResolver, result, data) }.getOrElse { "It gave back something unreadable: $it" }
            runOnUiThread { end(said) }
        }.start()
    }

    private fun end(answer: String) {
        asked.remove(id)?.answer?.complete(answer)
        finish()
    }

    /** An intent to start, and what to say of it once done. */
    class Asked(val intent: Intent, val wait: Boolean) {
        val id = UUID.randomUUID().toString()
        val answer = CompletableFuture<String>()
        var started = false
    }

    companion object {
        private const val ID = "id"
        private const val COLUMNS = 40
        private const val LONG = 500
        private val asked = ConcurrentHashMap<String, Asked>()

        fun ask(intent: Intent, wait: Boolean): Asked = Asked(intent, wait).also { asked[it.id] = it }

        /** Too late: whoever asked has stopped waiting. */
        fun forget(what: Asked) {
            asked.remove(what.id)
        }

        fun page(context: Context, what: Asked): Intent = Intent(context, StartActivity::class.java).putExtra(ID, what.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)

        /** All that came back, as text: for a `content:` address, also its first row. */
        internal fun describe(resolver: ContentResolver, result: Int, data: Intent?): String = buildString {
            append(
                when (result) {
                    RESULT_OK -> "The app answered: OK."
                    RESULT_CANCELED -> "The app gave back nothing: the user went back, or this action returns nothing."
                    else -> "The app answered with the code $result."
                },
            )
            val uris = listOfNotNull(data?.data) + data?.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it).uri } }.orEmpty().filterNotNull()
            for (uri in uris.distinct()) {
                append("\ndata: $uri")
                if (uri.scheme == ContentResolver.SCHEME_CONTENT) append(row(resolver, uri))
            }
            val extras = data?.extras ?: return@buildString
            @Suppress("DEPRECATION")
            for (key in extras.keySet()) append("\n$key: ${extras.get(key).toString().take(LONG)}")
        }

        private fun row(resolver: ContentResolver, uri: Uri): String = buildString {
            runCatching { resolver.getType(uri) }.getOrNull()?.let { append(" ($it)") }
            runCatching {
                resolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use
                    for (column in 0 until minOf(cursor.columnCount, COLUMNS)) {
                        val value = runCatching { cursor.getString(column) }.getOrNull() ?: continue
                        append("\n  ${cursor.getColumnName(column)}: ${value.take(LONG)}")
                    }
                }
            }.onFailure { append("\n  Clak can't read it: ${it.message}") }
        }
    }
}
