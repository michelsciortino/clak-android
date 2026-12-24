package dev.clak.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONObject
import kotlin.math.ceil

/** Clak's notifications: that the hub is running, and one for each question. */
class Notices(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(HUB, context.getString(R.string.channel_hub), NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(QUESTIONS, context.getString(R.string.channel_questions), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(UPDATES, context.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }

    private fun notice(channel: String) = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notice)
        .setColor(context.getColor(R.color.accent))

    fun running(): Notification {
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            context, 0, HubService.stopping(context), PendingIntent.FLAG_IMMUTABLE,
        )
        return notice(HUB)
            .setContentTitle(context.getString(R.string.hub_running))
            .setContentText(context.getString(if (HubState.remote.optBoolean("on")) R.string.hub_reachable else R.string.hub_running_detail))
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.stop_short), stop).build())
            .build()
    }

    /** While it runs, it says whether it can be reached from outside. */
    fun update() = manager.notify(RUNNING, running())

    /** Android ended the hub, and only the user can start it again: a tap opens Clak. */
    fun stopped() {
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            STOPPED,
            notice(QUESTIONS)
                .setContentTitle(context.getString(R.string.hub_stopped))
                .setContentText(context.getString(R.string.stopped_by_android))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    fun clearStopped() = manager.cancel(STOPPED)

    /** A newer Clak is out: a tap opens Settings. */
    fun available(version: String, automatic: Boolean) = update(
        context.getString(R.string.update_available, version),
        context.getString(if (automatic) R.string.update_by_itself else R.string.update_from_settings),
        PendingIntent.getActivity(context, UPDATE, MainActivity.settings(context), PendingIntent.FLAG_IMMUTABLE),
    )

    /** Android wants a yes before it installs [version]: a tap opens its [question]. */
    fun confirm(version: String, question: Intent) = update(
        context.getString(R.string.update_ready, version),
        context.getString(R.string.update_confirm),
        PendingIntent.getActivity(context, UPDATE, question, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
    )

    private fun update(title: String, text: String, open: PendingIntent) = manager.notify(
        UPDATE,
        notice(UPDATES).setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build(),
    )

    fun clearUpdate() = manager.cancel(UPDATE)

    /**
     * Opening the question's page takes the user away from the app the command is for, so a
     * yes is also here, for the questions of [allowable]: the narrowest, and with the phone
     * unlocked. The others are allowed only on the page.
     */
    fun ask(question: JSONObject) {
        val id = question.getString("id")
        val code = id.hashCode()
        val open = PendingIntent.getActivity(
            context, code, MainActivity.question(context, id), PendingIntent.FLAG_IMMUTABLE,
        )
        val deny = PendingIntent.getService(
            context, code, HubService.denying(context, id), PendingIntent.FLAG_IMMUTABLE,
        )
        val text = text(question)
        val onLockScreen = notice(QUESTIONS).setContentTitle(context.getString(R.string.question_waiting)).build()
        val notice = notice(QUESTIONS)
            .setContentTitle(question.getString("title"))
            .setContentText(question.getString("question"))
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(onLockScreen)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.review), open).build())
            .addAction(Notification.Action.Builder(null, context.getString(R.string.deny), deny).build())
        // Before Android 12 an action can't ask to unlock the phone.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && allowable(question, text)) {
            val allow = PendingIntent.getService(
                context, code, HubService.allowing(context, id), PendingIntent.FLAG_IMMUTABLE,
            )
            val label = if (question.getString("kind") == "use") R.string.allow_session else R.string.allow_once
            // Last, so that the others stay where they were.
            notice.addAction(
                Notification.Action.Builder(null, context.getString(label), allow).setAuthenticationRequired(true).build(),
            )
        }
        manager.notify(id, QUESTION, notice.build())
    }

    /** What the notification says once expanded: the question, its warning and what the agent sends. */
    private fun text(question: JSONObject): String {
        val arguments = question.getJSONArray("arguments").objects()
            .map { "${it.getString("label")}: ${it.getString("value")}" }
        return (listOfNotNull(question.getString("question"), question.text("warning")) + arguments).joinToString("\n")
    }

    /**
     * Whether a yes can be given without the page: to run a command or to use a program, when
     * [text] says it all and there is room for it. Not when the page has more to read (what
     * changed in a command), for a destructive command, or for Clak's own settings, the only
     * use without choices.
     */
    private fun allowable(question: JSONObject, text: String): Boolean {
        if (question.getString("kind") !in listOf("call", "use") || question.isNull("choices")) return false
        val careful = question.getString("kind") == "call" && question.getJSONArray("tools").objects()
            .any { it.text("effect") == "destructive" || it.text("note") == "changed" }
        val scale = context.resources.configuration.fontScale.coerceAtLeast(1f)
        val lines = text.lines().sumOf { ceil(it.length * scale / COLUMNS).toInt() }
        return !careful && lines * scale <= LINES
    }

    /** An agent's intent, which Android lets Clak start only from the user's tap. */
    fun start(id: String, app: String, what: String, open: PendingIntent) = manager.notify(
        id,
        START,
        notice(QUESTIONS)
            .setContentTitle(context.getString(R.string.phone_open, app))
            .setContentText(what)
            .setStyle(Notification.BigTextStyle().bigText(what))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build(),
    )

    fun withdrawStart(id: String) = manager.cancel(id, START)

    fun withdraw(id: String) = manager.cancel(id, QUESTION)

    companion object {
        const val RUNNING = 1
        const val QUESTION = 2
        private const val STOPPED = 3
        private const val UPDATE = 4
        private const val START = 5

        /** What an expanded notification with actions shows, on a narrow phone. */
        private const val COLUMNS = 40
        private const val LINES = 8

        private const val HUB = "hub"
        private const val QUESTIONS = "questions"
        private const val UPDATES = "updates"
    }
}
