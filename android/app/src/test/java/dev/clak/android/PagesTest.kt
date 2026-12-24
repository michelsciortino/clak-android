package dev.clak.android

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import mcp.android.Contract
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.function.Consumer

/** A hub that only remembers what it is told, and answers with [reply]. */
private class FakeHub : Hub {
    val told = ArrayList<String>()
    var reply = "{}"

    override fun start(home: String, key: ByteArray) = 1
    override fun stop() = Unit
    override fun connect(socket: Int, packageName: String, certificate: String) = Unit
    override fun next(): String? = null
    override fun answer(id: String, answer: String, always: Boolean) = told.add("$id $answer $always")
    override fun panel(message: String) { told += message }
    override fun run(resource: String, tool: String, arguments: String, done: Consumer<String>) {
        told += "$tool $arguments"
        done.accept(reply)
    }
    override fun request(request: String, done: Consumer<String>) { told += request }
    override fun servers(message: String, done: Consumer<String>) {
        told += message
        done.accept(reply)
    }
    override fun opened(id: String, socket: Int) = Unit
    override fun refused(id: String, why: String) { told += "$id $why" }
    override fun remote(message: String) { told += message }
    override fun version() = "0"
}

/**
 * The window as the user goes through it, on a simulated phone, with a [FakeHub]. Each test
 * leaves pictures of its pages in `build/pages`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PagesTest {
    @get:Rule
    val name = TestName()

    private val hub = FakeHub()
    private val now = System.currentTimeMillis() / 1000.0
    private lateinit var window: ActivityController<MainActivity>
    private lateinit var activity: MainActivity

    @Before
    fun open() {
        Clak.use(hub)
        HubState.stopped()
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions("android.permission.HIDE_OVERLAY_WINDOWS")
        window = Robolectric.buildActivity(MainActivity::class.java).setup()
        activity = window.get()
        // Where the user was outlives the window, and so the test before.
        activity.go(Place.Tab.STATUS)
    }

    @After
    fun close() {
        Updates.reset()
        Updates.released = null
    }

    // --- the page, as the user sees it --------------------------------------------------------

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private fun views(from: View = activity.window.decorView): List<View> =
        listOf(from) + if (from is ViewGroup) (0 until from.childCount).flatMap { views(from.getChildAt(it)) } else listOf()

    private fun sees(text: String): Boolean {
        settle()
        return views().any { it is TextView && it.text.toString() == text }
    }

    /** Taps what has this text, or the card around it. */
    private fun tap(text: String) {
        settle()
        var view: View? = views().first { it is TextView && it.text.toString() == text }
        while (view != null && !view.hasOnClickListeners()) view = view.parent as? View
        assertNotNull("“$text” can't be tapped", view)
        view!!.performClick()
        settle()
    }

    private fun fields(): List<EditText> {
        settle()
        return views().filterIsInstance<EditText>()
    }

    private fun picture(of: String) {
        settle()
        val (width, height) = 822 to 1600
        val view = activity.window.decorView
        view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).also {
            it.drawColor(activity.getColor(R.color.solid))
            view.draw(it)
        }
        val file = File("build/pages/${name.methodName}-$of.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // --- what the hub says ----------------------------------------------------------------------

    private fun say(message: String) {
        HubState.told(JSONObject(message))
        settle()
    }

    private fun anAppIsConnected() {
        HubState.running(1)
        say(
            """{"type":"state","broker":{"since":$now},"blocks":[],"pending":[],"commands":[{"key":"C","approved":1}],
            "sessions":[{"id":"s","label":"An agent","since":$now}],
            "resources":[{"id":"r","name":"notes","resource":{"app":"Notes","title":"com.example.notes"},
              "origin":{"kind":"connector","transport":"app","exe":"com.example.notes"},"cache":"C","since":$now,"tools":["read_note","add_line"]}],
            "connectors":[{"id":"c","name":"Notes","url":"app:com.example.notes/.Mcp#aa","tools":2,"enabled":true,"resource_id":"r",
              "state":"active","error":null}],
            "grants":[{"id":"g","resource_id":"r","session_id":"s","since":$now,"calls":3,"last_call":$now}],
            "apps":[]}""",
        )
        say(
            """{"type":"commands","key":"C","commands":[
            {"name":"read_note","digest":"d1","status":"approved","description":"Returns the note.","missing_since":null,
              "input_schema":{"type":"object"}},
            {"name":"add_line","digest":"d2","status":"new","description":"Adds a line.","missing_since":null,
              "input_schema":{"type":"object","properties":{"line":{"type":"string","description":"The line to add."}}}}]}""",
        )
    }

    private fun question(id: String) = JSONObject(
        """{"id":"$id","kind":"call","title":"An agent wants to run add_line","question":"Allow An agent to run “add_line” in Notes?",
        "warning":"A command you haven't approved yet.","note":"","who":[{"label":"Agent","value":"An agent"}],
        "what":[{"label":"Program","value":"Notes"}],"arguments":[{"label":"line","value":"milk"}],
        "tools":[{"name":"add_line","description":"Adds a line.","note":"new","changes":[],"parameters":[]}],
        "choices":{"scopes":[{"value":"once","label":"This call only"},{"value":"session","label":"This session"}],
          "always":null,"block":"Block Notes for An agent"}}""",
    )

    // --- the tests ------------------------------------------------------------------------------

    @Test
    fun theUserRunsACommand() {
        anAppIsConnected()
        activity.go(Place.Tab.PROGRAMS)
        picture("programs")
        tap("Notes")
        picture("program")
        assertTrue(hub.told.any { "\"commands\"" in it })

        tap("add_line")
        fields().single().setText("milk")
        hub.reply = """{"ok":true,"is_error":false,"content":"Added"}"""
        tap("Run")
        assertTrue("""add_line {"line":"milk"}""" in hub.told)
        assertTrue(sees("Added"))
        picture("command")

        // Approved as it was read: with the digest of this version.
        views().filterIsInstance<RadioButton>().first().performClick()
        assertTrue("\"state\":\"approved\"" in hub.told.last() && "\"digest\":\"d2\"" in hub.told.last())
    }

    @Test
    fun theUserAddsAServer() {
        HubState.running(1)
        // An app that offers MCP, and knows nothing of Clak.
        val app = RuntimeEnvironment.getApplication()
        val service = ComponentName("com.example.notes", "com.example.notes.Mcp")
        shadowOf(app.packageManager).run {
            installPackage(
                PackageInfo().apply {
                    packageName = service.packageName
                    applicationInfo = ApplicationInfo().apply {
                        packageName = service.packageName
                        name = "Notes"
                    }
                    signingInfo = Shadow.newInstanceOf(SigningInfo::class.java)
                    shadowOf(signingInfo).setSignatures(arrayOf(Signature("aa")))
                },
            )
            addServiceIfNotPresent(service).exported = true
            addIntentFilterForService(service, IntentFilter(Contract.SERVER))
        }
        activity.go(Place.Tab.PROGRAMS)
        tap("Add a server")
        assertTrue(sees("com.example.notes"))
        picture("add")

        // The app asks the user, and only then the hub knows of it.
        tap("com.example.notes")
        val asked = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Contract.AUTHORIZE, asked.intent.action)
        assertTrue(hub.told.isEmpty())
        shadowOf(activity).receiveResult(asked.intent, Activity.RESULT_CANCELED, null)
        assertTrue(hub.told.isEmpty())
        hub.reply = """{"ok":true}"""
        tap("com.example.notes")
        shadowOf(activity).receiveResult(shadowOf(activity).nextStartedActivityForResult.intent, Activity.RESULT_OK, null)
        val added = JSONObject(hub.told.last())
        assertEquals("add_app", added.getString("do"))
        assertTrue(added.getString("address").startsWith("app:com.example.notes/com.example.notes.Mcp#"))
        assertFalse("back in Programs", sees("By address"))

        // By address: an error leaves what was written.
        tap("Add a server")
        fields().let { (name, address) ->
            name.setText("Weather")
            address.setText("https://example.com/mcp")
        }
        hub.reply = """{"ok":false,"error":"It doesn't answer."}"""
        tap("Try it and add it")
        assertTrue(sees("It doesn't answer."))
        assertEquals("https://example.com/mcp", fields()[1].text.toString())
        picture("error")
    }

    /** An app with an icon and a page for `VIEW` of `geo:` and one for `PICK`. */
    private fun anotherApp() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).run {
            installPackage(
                PackageInfo().apply {
                    packageName = "com.example.maps"
                    applicationInfo = ApplicationInfo().apply {
                        packageName = "com.example.maps"
                        name = "Maps"
                        nonLocalizedLabel = "Maps"
                    }
                },
            )
            val page = ComponentName("com.example.maps", "com.example.maps.Page")
            addActivityIfNotPresent(page).exported = true
            addIntentFilterForActivity(page, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
            for (action in listOf(Intent.ACTION_VIEW, Intent.ACTION_PICK)) {
                addIntentFilterForActivity(
                    page,
                    IntentFilter(action).apply {
                        addCategory(Intent.CATEGORY_DEFAULT)
                        addDataScheme("geo")
                    },
                )
            }
        }
    }

    /** What an agent is told by a command of the phone. */
    private fun phone(command: String, arguments: String = "{}"): JSONObject {
        val answer = CompletableFuture.supplyAsync { call(command, arguments) }
        until { answer.isDone }
        return answer.get()
    }

    /** Not on the main thread: it waits. */
    private fun call(command: String, arguments: String): JSONObject {
        val request = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$command","arguments":${JSONObject(arguments)}}}"""
        val input = PipedInputStream()
        val output = PipedOutputStream(input)
        val answers = PipedInputStream()
        val server = PhoneServer(activity).server
        val replies = PipedOutputStream(answers)
        Thread { server.serve(input, replies) }.start()
        output.write("$request\n".toByteArray())
        output.flush()
        val answer = answers.bufferedReader().readLine()
        output.close()
        return JSONObject(answer).getJSONObject("result")
    }

    private fun JSONObject.said() = getJSONArray("content").getJSONObject(0).getString("text")

    @Test
    fun theOtherAppsAndTheirIntents() {
        anotherApp()
        HubState.running(1)
        activity.go(Place.Tab.PROGRAMS)
        tap("Apps on this phone and their intents")
        until { sees("Maps") }
        picture("apps")
        fields().single().setText("nothing like it")
        assertTrue(sees("No app like that."))
        fields().single().setText("MAPS")
        tap("Maps")
        assertTrue("its simulated files have no manifest", sees("It has no intents open to other apps."))

        // The one manifest there is here is Clak's own.
        val own = OtherApps(activity).filters(activity.packageName)
        val window = own.single { it.component == "dev.clak.android.MainActivity" }
        assertEquals(listOf(Intent.ACTION_MAIN), window.actions)
        assertTrue(window.exported && "category: LAUNCHER" in window.lines())
        assertFalse(own.single { it.component == "dev.clak.android.UpdateReceiver" }.exported)
        assertTrue("without a filter there is nothing to list", own.none { it.component.endsWith("HubService") })

        assertEquals("Maps (com.example.maps)", phone("apps", """{"search":"map"}""").said())
        assertTrue("com.example.maps.Page" in phone("who_answers", """{"action":"android.intent.action.VIEW","data":"geo:0,0?q=Torino"}""").said())
        assertEquals("No app answers it.", phone("who_answers", """{"action":"android.intent.action.VIEW","data":"tel:1"}""").said())
        assertTrue(phone("intents", """{"package":"com.example.none"}""").getBoolean("isError"))
    }

    @Test
    fun theUserAddsThePhone() {
        HubState.running(1)
        val signed = Shadow.newInstanceOf(SigningInfo::class.java)
        shadowOf(signed).setSignatures(arrayOf(Signature("aa")))
        shadowOf(activity.packageManager).getInternalMutablePackageInfo(activity.packageName).signingInfo = signed
        activity.go(Place.Tab.PROGRAMS)
        tap("Add a server")
        picture("add")
        hub.reply = """{"ok":true}"""
        tap("This phone")
        assertNull("Clak doesn't ask itself", shadowOf(activity).nextStartedActivityForResult)
        assertTrue(JSONObject(hub.told.last()).getString("address").startsWith("app:${activity.packageName}/phone#"))
    }

    @Test
    fun anAgentStartsAnIntent() {
        anotherApp()
        val app = shadowOf(RuntimeEnvironment.getApplication())
        val notices = shadowOf(activity.getSystemService(NotificationManager::class.java))
        val view = """{"action":"android.intent.action.VIEW","data":"geo:0,0?q=Torino"}"""

        val own = phone("start", """{"action":"android.intent.action.MAIN","package":"${activity.packageName}","activity":"dev.clak.android.MainActivity"}""")
        assertTrue(own.said(), own.getBoolean("isError") && "its own pages" in own.said())
        assertTrue(phone("start", """{"action":"android.intent.action.VIEW","data":"tel:1"}""").getBoolean("isError"))
        assertNull(app.nextStartedActivity)

        // On screen it opens at once; the page that opens it has no window of its own.
        fun answering(command: String, then: () -> Unit): String {
            val said = CompletableFuture.supplyAsync { call("start", command).said() }
            then()
            until { said.isDone }
            return said.get()
        }
        fun opened(intent: Intent) = Robolectric.buildActivity(StartActivity::class.java, intent).create()
        assertTrue(
            answering(view) {
                var page: Intent? = null
                until { app.nextStartedActivity.also { page = it } != null }
                val target = shadowOf(opened(page!!).get()).nextStartedActivity
                assertEquals("geo:0,0?q=Torino", target.dataString)
            }.startsWith("Opened."),
        )

        // Elsewhere Android wants a tap; and what the app gives back reaches the agent.
        window.pause().stop()
        val pick = """{"action":"android.intent.action.PICK","data":"geo:0,0","wait":true}"""
        val said = answering(pick) {
            until { notices.size() == 1 }
            assertNull(app.nextStartedActivity)
            val notice = notices.allNotifications.single()
            assertEquals("Tap to open: Maps", notice.extras.getString(Notification.EXTRA_TITLE))
            val page = opened(shadowOf(notice.contentIntent).savedIntent).get()
            val target = shadowOf(page).nextStartedActivityForResult.intent
            shadowOf(page).receiveResult(target, Activity.RESULT_OK, Intent().setData(Uri.parse("geo:45,7")).putExtra("name", "Porta Susa"))
        }
        assertTrue(said, "OK" in said && "data: geo:45,7" in said && "name: Porta Susa" in said)

        // Used once: what is left of the notification opens nothing.
        assertTrue(opened(Intent().putExtra("id", "gone")).get().isFinishing)
    }

    @Test
    fun aServerShowsHowItIs() {
        HubState.running(1)
        fun server(state: String) = say(
            """{"type":"state","broker":{"since":$now},"sessions":[],"grants":[],"blocks":[],"pending":[],"apps":[],"commands":[],
            "resources":[],"connectors":[{"id":"c","name":"Notes","url":"app:com.example.notes/.Mcp#aa","tools":3,"enabled":true,
              "resource_id":null,$state}]}""",
        )
        server(""""state":"active","error":null""")
        activity.go(Place.Tab.PROGRAMS)
        assertTrue(sees("3 commands"))
        tap("Notes")
        server(""""state":"unreachable","error":"the app stopped"""")
        assertTrue(sees("It can't be used now: the app stopped"))
        picture("unreachable")
        tap("Try again")
        assertEquals("""{"do":"retry","id":"c"}""", hub.told.last())
        tap("Turn off")
        assertEquals("""{"do":"enable","id":"c","on":false}""", hub.told.last())
    }

    @Test
    fun anAppWithAnExtensionCanBeForgotten() {
        HubState.running(1)
        say(
            """{"type":"state","broker":{"since":$now},"sessions":[],"grants":[],"blocks":[],"pending":[],"commands":[],"connectors":[],
            "resources":[{"id":"r","name":"draw","resource":{"app":"Draw","title":"Sketch"},"origin":{"kind":"package",
              "exe":"com.example.draw"},"key":"K","cache":"C","since":$now,"tools":["line"]}],
            "apps":[{"key":"K","name":"Draw","exe":"com.example.draw","since":$now},{"key":"Z","name":"Old","exe":"com.example.old","since":$now}]}""",
        )
        activity.go(Place.Tab.PROGRAMS)
        assertTrue("one connected, one away", sees("Sketch · 1 command") && sees("Old"))
        picture("programs")
        tap("Draw")
        tap("Forget this app")
        assertEquals("""{"type":"forget_app","key":"K"}""", hub.told.last())
    }

    @Test
    fun aQuestionIsNeverLost() {
        anAppIsConnected()
        val notices = shadowOf(activity.getSystemService(NotificationManager::class.java))
        HubState.asked(question("q"))
        assertTrue("it opens by itself", sees("Allow once"))
        picture("question")

        // Out of Clak it is a notification; back in, it is still there.
        window.pause().stop()
        assertEquals(1, notices.size())
        window.restart().start().resume()
        assertEquals(0, notices.size())
        assertTrue(sees("Allow once"))

        // Back isn't an answer: it waits in Status.
        activity.back()
        assertFalse(sees("Allow once"))
        picture("status")
        tap("An agent wants to run add_line")
        tap("Allow once")
        assertEquals("q once false", hub.told.last())
        assertFalse(sees("Allow once"))
    }

    @Test
    fun aYesFromTheNotification() {
        anAppIsConnected()
        val notices = Notices(activity)
        val manager = shadowOf(activity.getSystemService(NotificationManager::class.java))
        fun asked(change: JSONObject.() -> Unit = {}): Notification {
            val question = question("q").apply(change)
            HubState.asked(question)
            notices.ask(question)
            return manager.getNotification("q", Notices.QUESTION)
        }
        fun Notification.labels() = actions.map { it.title.toString() }

        val command = asked()
        assertEquals(listOf("Review", "Deny", "Allow once"), command.labels())
        assertTrue("only with the phone unlocked", command.actions.last().isAuthenticationRequired)
        val text = command.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(text, "haven't approved" in text && "line: milk" in text)
        val intent = shadowOf(command.actions.last().actionIntent).savedIntent
        Robolectric.buildService(HubService::class.java, intent).create().startCommand(0, 1)
        assertEquals("q once false", hub.told.last())
        assertEquals(0, manager.size())
        assertTrue(HubState.questions.isEmpty())

        assertEquals("Allow session", asked { put("kind", "use") }.labels().last())

        // What the notification can't say in full, or deserves a second look, is only on the page.
        val onlyOnThePage = listOf<JSONObject.() -> Unit>(
            { put("kind", "session").put("choices", JSONObject.NULL) },
            { put("kind", "use").put("choices", JSONObject.NULL) },
            { getJSONArray("tools").getJSONObject(0).put("effect", "destructive") },
            { getJSONArray("tools").getJSONObject(0).put("note", "changed") },
            { getJSONArray("arguments").getJSONObject(0).put("value", "milk ".repeat(60)) },
        )
        for (change in onlyOnThePage) assertEquals(listOf("Review", "Deny"), asked(change).labels())
    }

    private fun release(version: String, size: Int) =
        """{"tag_name":"v$version","assets":[{"name":"Clak_${version}_android.apk","size":$size,
        "browser_download_url":"https://github.com/clakproject/clak/releases/download/v$version/Clak_${version}_android.apk"}]}"""

    /** Until the thread that talks to GitHub has done, and the page knows. */
    private fun until(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!what()) {
            assertTrue("it never happened: ${Updates.error}", System.currentTimeMillis() < end)
            Thread.sleep(10)
            settle()
        }
    }

    @Test
    fun aNewerReleaseIsOne() {
        assertTrue(Updates.isNewer("0.4.10", "0.4.9") && Updates.isNewer("1.0.0", "0.9.9"))
        assertFalse(Updates.isNewer("0.4.9", "0.4.9") || Updates.isNewer("0.4.8", "0.4.9") || Updates.isNewer("nightly", "0.4.9"))
        val good = release("0.5.1", 3)
        assertEquals("0.5.1", Updates.releaseOf(good)?.version)
        assertNull("another's", Updates.releaseOf(good.replace("clakproject", "someone")))
        assertNull("without the app", Updates.releaseOf(good.replace("_android", "_linux")))
        assertNull(Updates.releaseOf(good.replaceFirst("{", """{"prerelease":true,""")))
    }

    @Test
    fun theUserUpdatesClak() {
        activity.go(Place.Tab.SETTINGS)
        assertTrue(sees("A test build: it doesn't update itself."))

        Updates.released = true
        Updates.ask = { throw IOException("no network") }
        activity.draw()
        tap("Check now")
        until { Updates.error != null }
        assertTrue(sees("The update didn't work: no network"))
        Updates.ask = { Updates.Answer(release("99.0.0", 4), "e") }
        tap("Check now")
        until { Updates.newer != null }
        assertTrue(sees("Clak 99.0.0 is available"))
        picture("available")

        // First Android's permission, on its own page.
        shadowOf(activity.packageManager).setCanRequestPackageInstalls(false)
        tap("Install")
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(activity).nextStartedActivity.action)
        shadowOf(activity.packageManager).setCanRequestPackageInstalls(true)

        // Cut short, it isn't installed.
        Updates.download = { ByteArrayInputStream(ByteArray(2)) }
        tap("Install")
        until { Updates.error != null }
        assertTrue(activity.packageManager.packageInstaller.mySessions.isEmpty())

        Updates.download = { ByteArrayInputStream(ByteArray(4)) }
        HubState.running(1)
        tap("Install")
        // The simulated Android installs nothing, and says so to the receiver.
        until { Updates.error != null }
        assertEquals("Android refused it", Updates.error)

        // Android asks: at once, because the user is here. Then a no isn't an error.
        fun said(status: Int, question: Intent? = null) = UpdateReceiver().onReceive(
            activity,
            Intent(UpdateReceiver.SAID).putExtra(UpdateReceiver.VERSION, "99.0.0")
                .putExtra(PackageInstaller.EXTRA_STATUS, status).putExtra(Intent.EXTRA_INTENT, question),
        )
        said(PackageInstaller.STATUS_PENDING_USER_ACTION, Intent("sure"))
        assertEquals("sure", shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity.action)
        said(PackageInstaller.STATUS_FAILURE_ABORTED)
        assertNull(Updates.error)
        assertFalse("nothing to start again", Updates.resumes(activity))
    }

    @Test
    fun anUpdateWaitsForAQuietMoment() {
        Updates.released = true
        Updates.ask = { Updates.Answer(release("99.0.0", 4), "e") }
        var downloads = 0
        Updates.download = { downloads++; ByteArrayInputStream(ByteArray(4)) }
        shadowOf(activity.packageManager).setCanRequestPackageInstalls(true)
        val notices = shadowOf(activity.getSystemService(NotificationManager::class.java))
        anAppIsConnected()
        window.pause().stop()

        Updates.tick(activity)
        until { Updates.newer != null }
        assertEquals("the user is told", 1, notices.size())
        HubState.running(1)
        HubState.told(JSONObject("""{"type":"state","sessions":[]}"""))
        Updates.tick(activity)
        settle()
        assertEquals("not unless the user wants", null, Updates.progress)

        Updates.automatic(activity, true)
        HubState.told(JSONObject("""{"type":"state","sessions":[{"id":"s"}]}"""))
        Updates.tick(activity)
        assertEquals("an agent is connected", null, Updates.progress)
        HubState.told(JSONObject("""{"type":"state","sessions":[]}"""))
        HubState.told(JSONObject("""{"type":"remote","on":true}"""))
        Updates.tick(activity)
        assertEquals("an agent could come", null, Updates.progress)
        HubState.told(JSONObject("""{"type":"remote"}"""))
        Updates.tick(activity)
        until { Updates.error != null }
        assertFalse("still the old Clak, with its hub", Updates.resumes(activity))
        Updates.tick(activity)
        settle()
        assertEquals("it doesn't insist", 1, downloads)

        // The new Clak starts the hub again, once.
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("updates", 0).edit().putBoolean("resume", true).commit()
        UpdateReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(HubService::class.java.name, shadowOf(app).nextStartedService.component?.className)
        UpdateReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun remoteAccessThroughAnyTunnel() {
        HubState.running(1)
        activity.go(Place.Tab.SETTINGS)
        picture("settings")
        tap("Remote access")
        picture("off")
        tap("Turn on")
        assertTrue("without its settings nothing starts", hub.told.isEmpty())

        val (token, domain) = fields()
        token.setText("secret")
        tap("Turn on")
        assertTrue("the domain is needed too", hub.told.isEmpty())
        domain.setText("me.ngrok-free.dev")
        say("""{"type":"log","items":[]}""")
        assertSame("news don't take away what the user is writing", token, fields().first())
        tap("Turn on")
        assertEquals("""{"do":"on","tunnel":"ngrok","token":"secret","domain":"me.ngrok-free.dev"}""", hub.told.last())

        say("""{"type":"remote","error":"The authtoken isn't valid.","agents":[]}""")
        assertTrue(sees("The authtoken isn't valid."))
        tap("A tunnel of yours")
        picture("own")
        fields().let { (address, port) ->
            address.setText("https://clak.example.com")
            port.setText("8787")
        }
        tap("Turn on")
        val on = JSONObject(hub.told.last())
        assertEquals("own", on.getString("tunnel"))
        assertEquals("https://clak.example.com", on.getString("address"))
        assertEquals("8787", on.getString("port"))
    }

    @Test
    fun anAgentSignsInAndIsRevoked() {
        HubState.running(1)
        activity.go(Place.Remote)
        val state = """"type":"remote","on":true,"until":${now + 40000},"address":"https://clak.example.com/mcp""""
        say("""{$state,"pairing_until":null,"agents":[]}""")
        assertTrue(sees("https://clak.example.com/mcp"))
        picture("on")
        tap("Connect an agent")
        assertEquals("""{"do":"pair"}""", hub.told.last())

        say(
            """{$state,"pairing_until":${now + 600},
            "agents":[{"id":"x","name":"An agent","from":"agent.example.com","since":$now,"last":$now}]}""",
        )
        assertTrue(sees("Waiting for the agent") && sees("agent.example.com"))
        picture("signed-in")
        tap("Revoke")
        assertEquals("""{"do":"revoke","id":"x"}""", hub.told.last())
    }
}
