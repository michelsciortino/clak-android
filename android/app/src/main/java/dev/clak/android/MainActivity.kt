package dev.clak.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import org.json.JSONObject
import java.text.NumberFormat
import kotlin.math.max

/** Where the user is: one of the four tabs, or a page opened from one. */
sealed interface Place {
    enum class Tab(val title: Int, val icon: Int) : Place {
        STATUS(R.string.status, R.drawable.ic_status),
        PROGRAMS(R.string.programs, R.drawable.ic_programs),
        LOG(R.string.log, R.drawable.ic_log),
        SETTINGS(R.string.settings, R.drawable.ic_settings),
    }

    data class Program(val id: String) : Place

    data class Command(val program: String, val name: String) : Place

    data class Question(val id: String) : Place

    data object Remote : Place

    /** Adding an MCP server. */
    data object Add : Place

    data class Server(val id: String) : Place

    /** The apps installed on the phone, and one of them with its intents. */
    data object OtherApps : Place

    data class OtherApp(val packageName: String) : Place
}

/**
 * Clak's one window, with the desktop's tabs: Status, Programs, Log and Settings. A question
 * opens here too, over the page the user was on, and leaves them there once it is answered.
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var page: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var bar: LinearLayout
    private lateinit var pages: Pages
    private var drawn: Place? = null
    private var redrawing = false
    private val hubChanged = ::changed
    private var goBack: OnBackInvokedCallback? = null

    /** «3 min ago» gets old. */
    private val tick = object : Runnable {
        override fun run() {
            changed()
            Updates.tick(this@MainActivity)
            main.postDelayed(this, 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Nothing may be drawn over a question.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setHideOverlayWindows(true)
        pages = Pages(this)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val side = pages.ui.size(R.dimen.space_4)
            setPadding(side, side, side, side)
        }
        scroll = ScrollView(this).apply { addView(page) }
        bar = LinearLayout(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(View(context).apply { setBackgroundResource(R.color.stroke) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        setContentView(root)
        keepClearOfTheBars(root)
        HubState.listen(hubChanged)
        opened(intent)
        draw()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        opened(intent)
        draw()
    }

    /** From a question's notification, or an update's. */
    private fun opened(intent: Intent) {
        if (intent.getBooleanExtra(SETTINGS, false)) {
            intent.removeExtra(SETTINGS)
            above.clear()
            tab = Place.Tab.SETTINGS
        }
        val id = intent.getStringExtra(QUESTION)
        if (id in HubState.questions) ask(id!!)
    }

    override fun onStart() {
        super.onStart()
        onScreen = true
        val notices = Notices(this)
        HubState.questions.keys.forEach(notices::withdraw)
        tick.run()
    }

    /** The questions without an answer go back to their notifications: the hub still waits. */
    override fun onStop() {
        onScreen = false
        main.removeCallbacks(tick)
        if (!isChangingConfigurations) {
            val notices = Notices(this)
            HubState.questions.values.forEach(notices::ask)
        }
        super.onStop()
    }

    override fun onDestroy() {
        HubState.forget(hubChanged)
        super.onDestroy()
    }

    // --- where the user is ------------------------------------------------------------------

    fun go(to: Place) {
        if (to is Place.Tab) {
            above.clear()
            tab = to
        } else if (above.lastOrNull() != to) {
            above += to
        }
        draw()
    }

    fun back() {
        if (above.isNotEmpty()) above.removeAt(above.lastIndex) else tab = Place.Tab.STATUS
        draw()
    }

    private fun canGoBack() = above.isNotEmpty() || tab != Place.Tab.STATUS

    @Deprecated("Until Android 13; then the callback of followBack")
    @Suppress("DEPRECATION")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        if (canGoBack()) back() else super.onBackPressed()
    }

    /** Since Android 13 the system wants to know in advance whether Back stays in the app. */
    private fun followBack() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val stays = canGoBack()
        val callback = goBack
        if (stays && callback == null) {
            goBack = OnBackInvokedCallback(::back).also {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        } else if (!stays && callback != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
            goBack = null
        }
    }

    private fun ask(id: String) {
        shown += id
        above.removeAll { it is Place.Question }
        above += Place.Question(id)
    }

    /** The hub has something new. Several changes together are drawn once. */
    private fun changed() {
        if (redrawing) return
        redrawing = true
        main.post {
            redrawing = false
            if (!isDestroyed) follow()
        }
    }

    private fun follow() {
        shown.retainAll(HubState.questions.keys)
        val answering = above.lastOrNull() as? Place.Question
        val gone = answering != null && answering.id !in HubState.questions
        if (gone) above.removeAt(above.lastIndex)
        // A new question opens by itself, once: after Back it waits in Status.
        val next = HubState.questions.keys.firstOrNull { it !in shown }
        if (next != null && onScreen && (answering == null || gone)) ask(next)
        val place = above.lastOrNull() ?: tab
        if (place != drawn || !pages.holds(place)) {
            draw()
        } else {
            pages.refresh(place)
            drawBar()
        }
    }

    fun draw() {
        val place = above.lastOrNull() ?: tab
        val moved = place != drawn
        drawn = place
        page.removeAllViews()
        pages.refresh(place)
        pages.draw(page, place)
        if (moved) scroll.scrollTo(0, 0)
        drawBar()
        followBack()
    }

    /** Draws [place] again, if the user is still there. */
    fun redraw(place: Place) {
        if (place == drawn) draw()
    }

    private fun drawBar() {
        bar.removeAllViews()
        for (item in Place.Tab.entries) {
            val selected = item == tab
            val color = getColor(if (selected) R.color.accent else R.color.quiet)
            val title = getString(item.title)
            val waiting = if (item == Place.Tab.STATUS) HubState.questions.size else 0
            val icon = FrameLayout(this).apply {
                val size = pages.ui.size(R.dimen.tile)
                addView(
                    ImageView(context).apply {
                        setImageResource(item.icon)
                        setColorFilter(color)
                        scaleType = ImageView.ScaleType.CENTER
                    },
                    FrameLayout.LayoutParams(size, size * 3 / 4, Gravity.CENTER),
                )
                if (waiting > 0) {
                    addView(
                        TextView(context).apply {
                            text = NumberFormat.getInstance().format(waiting)
                            gravity = Gravity.CENTER
                            setTextColor(getColor(R.color.accent_text))
                            setBackgroundResource(R.drawable.count)
                            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.text_label))
                        },
                        FrameLayout.LayoutParams(size / 2, size / 2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { leftMargin = size / 2 },
                    )
                }
            }
            val button = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.pressed)
                setPadding(0, pages.ui.size(R.dimen.space_1), 0, pages.ui.size(R.dimen.space_1))
                addView(icon, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(
                    TextView(context).apply {
                        text = title
                        gravity = Gravity.CENTER
                        setTextColor(color)
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.text_label))
                    },
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
                )
                contentDescription = if (waiting > 0) "$title, ${getString(R.string.question_waiting)}" else title
                isSelected = selected
                setOnClickListener { go(item) }
            }
            bar.addView(button, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }

    /** Since Android 15 a window is drawn behind the system's bars, and the keyboard. */
    private fun keepClearOfTheBars(root: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, max(bars.bottom, keyboard.bottom))
            WindowInsets.CONSUMED
        }
    }

    // --- the hub ----------------------------------------------------------------------------

    fun startHub() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
        HubService.start(this)
    }

    fun stopHub() {
        startService(HubService.stopping(this))
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        // The service was already running: only now can its notification be shown.
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED && HubState.port != null) HubService.start(this)
        changed()
    }

    /** An app asks the user whether Clak may use it. */
    fun askApp(question: Intent, app: AppServers.Found) {
        asking = app
        // Without a question of its own, the app has nothing to ask.
        runCatching { startActivityForResult(question, ASK_APP) }.onFailure { answered(true) }
    }

    @Deprecated("The replacement needs a library")
    @Suppress("DEPRECATION")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == ASK_APP) answered(result == RESULT_OK)
    }

    private fun answered(yes: Boolean) {
        asking?.let { pages.servers.authorized(it, yes) }
        asking = null
    }

    /** Calls the hub, and [then] with its answer, on the main thread. */
    fun call(what: (java.util.function.Consumer<String>) -> Unit, then: (JSONObject) -> Unit) {
        runCatching {
            what { answer -> main.post { if (!isDestroyed) then(JSONObject(answer)) } }
        }.onFailure { then(JSONObject().put("ok", false).put("error", it.message)) }
    }

    companion object {
        private const val QUESTION = "question"
        private const val SETTINGS = "settings"
        private const val ASK_APP = 1

        /** Whether the user is looking at Clak: then a question needs no notification. */
        var onScreen = false
            private set

        // They outlive the window, which Android makes again when the theme changes.
        private var tab = Place.Tab.STATUS
        private val above = ArrayList<Place>()

        /** The app that is asking the user. */
        private var asking: AppServers.Found? = null

        /** The questions that have already opened by themselves. */
        private val shown = HashSet<String>()

        fun settings(context: Context): Intent =
            Intent(context, MainActivity::class.java).putExtra(SETTINGS, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun question(context: Context, id: String): Intent =
            Intent(context, MainActivity::class.java).putExtra(QUESTION, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
