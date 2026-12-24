package dev.clak.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import mcp.android.Contract

/**
 * The apps on this phone that offer MCP (docs/android-mcp.md): which there are, and the way in.
 * They know nothing of Clak. On the main thread.
 */
class AppServers(context: Context) {
    private val context = context.applicationContext
    private val doors = HashMap<String, Door>()

    /** The connections to [PhoneServer], which is here and not in another app. */
    private val inside = HashMap<String, ParcelFileDescriptor>()

    /** [address] is what the hub keeps: the app, its service, and who signed it. */
    class Found(val label: String, val packageName: String, val address: String)

    /** Clak's own commands about this phone. */
    fun phone(): Found? = Contract.certificate(context, context.packageName)?.let {
        Found(context.getString(R.string.phone), context.packageName, "app:${context.packageName}/$PHONE#$it")
    }

    fun found(): List<Found> = context.packageManager.queryIntentServices(Intent(Contract.SERVER), 0).mapNotNull { info ->
        val service = info.serviceInfo ?: return@mapNotNull null
        val certificate = Contract.certificate(context, service.packageName) ?: return@mapNotNull null
        if (!service.exported) return@mapNotNull null
        Found(
            info.loadLabel(context.packageManager).toString(),
            service.packageName,
            "app:${service.packageName}/${service.name}#$certificate",
        )
    }.sortedBy { it.label.lowercase() }

    /** The hub wants to speak with the app at [address]: it gets a socket, or why it can't. */
    fun open(id: String, address: String) {
        val (name, service, certificate) = parts(address)
        val now = Contract.certificate(context, name)
        when {
            now == null -> refuse(id, "the app isn't installed any more")
            // Another app, with the name of the one the user chose.
            now != certificate -> refuse(id, "the app is signed by someone else: remove it, and add it again if you trust it")
            name == context.packageName -> openPhone(id)
            else -> {
                val door = Door(id)
                doors[id] = door
                val intent = Intent(Contract.SERVER).setComponent(ComponentName(name, service))
                val bound = runCatching { context.bindService(intent, door, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
                if (!bound) refuse(id, "the app doesn't offer MCP any more")
            }
        }
    }

    private fun openPhone(id: String) {
        val (mine, theirs) = ParcelFileDescriptor.createSocketPair()
        inside[id] = theirs
        Thread({
            runCatching {
                PhoneServer(context).server.serve(
                    ParcelFileDescriptor.AutoCloseInputStream(theirs.dup()),
                    ParcelFileDescriptor.AutoCloseOutputStream(theirs.dup()),
                )
            }
        }, "phone").start()
        runCatching { Clak.hub.opened(id, mine.detachFd()) }
    }

    /** The hub is done with it: the app goes back to being like the others. */
    fun close(id: String) {
        doors.remove(id)?.let { runCatching { context.unbindService(it) } }
        inside.remove(id)?.let {
            // It also wakes the thread that reads.
            runCatching { Os.shutdown(it.fileDescriptor, OsConstants.SHUT_RDWR) }
            it.close()
        }
    }

    fun closeAll() = (doors.keys + inside.keys).toList().forEach(::close)

    private fun refuse(id: String, why: String) {
        close(id)
        // The hub can have stopped in the meantime.
        runCatching { Clak.hub.refused(id, why) }
    }

    private fun parts(address: String): Triple<String, String, String> {
        val (app, certificate) = address.removePrefix("app:").split('#', limit = 2)
        val (name, service) = app.split('/', limit = 2)
        return Triple(name, service, certificate)
    }

    private companion object {
        /** In the place of a service's name. */
        const val PHONE = "phone"
    }

    private inner class Door(private val id: String) : ServiceConnection {
        /** Our end, until the app says that the user lets us in. */
        private var ours: ParcelFileDescriptor? = null
        private var asked = false

        private val answers = Messenger(
            object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(message: Message) {
                    val socket = ours ?: return
                    ours = null
                    if (message.what == Contract.CONNECTED && doors[id] != null) {
                        runCatching { Clak.hub.opened(id, socket.detachFd()) }
                    } else {
                        socket.close()
                        refuse(id, "the app doesn't let Clak in: remove it, and add it again")
                    }
                }
            },
        )

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            // Android starts an app that crashed again: the hub will ask by itself.
            if (asked) return
            asked = true
            val (mine, theirs) = ParcelFileDescriptor.createSocketPair()
            ours = mine
            val message = Message.obtain(null, Contract.CONNECT).apply {
                data = Bundle().apply { putParcelable(Contract.STREAM, theirs) }
                replyTo = answers
            }
            runCatching { Messenger(binder).send(message) }.onFailure { refuse(id, "the app stopped") }
            theirs.close()
        }

        override fun onServiceDisconnected(name: ComponentName) = Unit

        override fun onNullBinding(name: ComponentName) = refuse(id, "the app doesn't offer MCP any more")
    }
}
