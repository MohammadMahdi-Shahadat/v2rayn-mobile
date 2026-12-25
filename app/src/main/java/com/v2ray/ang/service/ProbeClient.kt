package com.v2ray.ang.service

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
import android.os.RemoteException
import com.v2ray.ang.smart.ProbeOutcome
import com.v2ray.ang.smart.ServerOutcome
import com.v2ray.ang.smart.ServerRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Client of [ProbeService]. Every call returns a failure value when the other process dies. */
class ProbeClient(private val context: Context) {
    private val nextId = AtomicInteger()
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Bundle?>>()
    private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
        waiting.remove(message.arg1)?.complete(message.data)
        true
    })

    @Volatile
    private var remote = CompletableDeferred<Messenger>()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null) return
            if (remote.isCompleted) remote = CompletableDeferred()
            remote.complete(Messenger(service))
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // Android restarts a bound service by itself; only the open questions are lost.
            remote = CompletableDeferred()
            waiting.keys.toList().forEach { waiting.remove(it)?.complete(null) }
        }
    }

    private var bound = false

    fun bind() {
        if (!bound) bound = context.bindService(Intent(context, ProbeService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    fun unbind() {
        if (bound) runCatching { context.unbindService(connection) }
        bound = false
        waiting.keys.toList().forEach { waiting.remove(it)?.complete(null) }
    }

    suspend fun delay(guid: String): Long =
        ask(ProbeService.MSG_DELAY, Bundle().apply { putString(ProbeService.KEY_GUID, guid) }, 20_000)
            ?.getLong(ProbeService.KEY_VALUE, -1L) ?: -1L

    /** Bytes per second. */
    suspend fun speed(guid: String): Long =
        ask(ProbeService.MSG_SPEED, Bundle().apply { putString(ProbeService.KEY_GUID, guid) }, 40_000)
            ?.getLong(ProbeService.KEY_VALUE, -1L) ?: -1L

    suspend fun site(host: String, port: Int, servers: List<ServerRef>): List<ServerOutcome> {
        if (servers.isEmpty()) return emptyList()
        val answer = ask(ProbeService.MSG_SITE, Bundle().apply {
            putString(ProbeService.KEY_HOST, host)
            putInt(ProbeService.KEY_PORT, port)
            putStringArray(ProbeService.KEY_GUIDS, servers.map { it.guid }.toTypedArray())
        }, 60_000) ?: return emptyList()
        val guids = answer.getStringArray(ProbeService.KEY_GUIDS) ?: return emptyList()
        val status = answer.getIntArray(ProbeService.KEY_STATUS) ?: return emptyList()
        val millis = answer.getLongArray(ProbeService.KEY_MILLIS) ?: return emptyList()
        return guids.mapIndexedNotNull { index, guid ->
            val server = servers.firstOrNull { it.guid == guid } ?: return@mapIndexedNotNull null
            ServerOutcome(server, ProbeOutcome(status[index].takeIf { it > 0 }, millis[index]))
        }
    }

    private suspend fun ask(what: Int, request: Bundle, timeoutMs: Long): Bundle? {
        val id = nextId.incrementAndGet()
        val answer = CompletableDeferred<Bundle?>()
        waiting[id] = answer
        return try {
            withTimeoutOrNull(timeoutMs) {
                remote.await().send(Message.obtain(null, what, id, 0).apply { data = request; replyTo = replies })
                answer.await()
            }
        } catch (_: RemoteException) {
            null
        } finally {
            waiting.remove(id)
        }
    }
}
