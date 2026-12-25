package com.v2ray.ang.service

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.smart.ProbeOutcome
import com.v2ray.ang.smart.ProxyEndpoint
import com.v2ray.ang.smart.SiteProbe
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.v2rayn.OutboundNode
import com.v2ray.ang.v2rayn.XrayConfigGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import libv2ray.CoreCallbackHandler
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom

/**
 * Tries servers in short-lived core instances. It runs in its own process for two reasons: a second
 * core in the VPN process would take over the log of the running one, and a crash of a test must
 * never take the VPN down.
 */
class ProbeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val instanceLock = Mutex()
    private val messenger by lazy {
        Messenger(Handler(Looper.getMainLooper()) { message -> handle(message); true })
    }

    override fun onCreate() {
        super.onCreate()
        CoreNativeManager.initCoreEnv(this)
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun handle(message: Message) {
        // The Message object is recycled after this method, so everything is copied out first.
        val replyTo = message.replyTo ?: return
        val request = message.data ?: return
        val what = message.what
        val id = message.arg1
        scope.launch {
            val result = Bundle()
            try {
                when (what) {
                    MSG_DELAY -> result.putLong(KEY_VALUE, measureDelay(request.getString(KEY_GUID).orEmpty()))
                    MSG_SPEED -> result.putLong(KEY_VALUE, measureSpeed(request.getString(KEY_GUID).orEmpty()))
                    MSG_SITE -> probeSite(request.getString(KEY_HOST).orEmpty(), request.getInt(KEY_PORT),
                        request.getStringArray(KEY_GUIDS).orEmpty().toList(), result)
                }
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "Probe failed: ${e.javaClass.simpleName}")
                result.putLong(KEY_VALUE, -1L)
            }
            try {
                replyTo.send(Message.obtain(null, what, id, 0).apply { data = result })
            } catch (_: RemoteException) {
                // The client process is gone, so nobody waits for the answer.
            }
        }
    }

    private fun measureDelay(guid: String): Long {
        val config = CoreConfigManager.getV2rayConfig4Speedtest(this, guid)
        if (!config.status) return -1
        return CoreNativeManager.measureOutboundDelay(config.content, SettingsManager.getDelayTestUrl())
    }

    private suspend fun measureSpeed(guid: String): Long {
        val nodes = CoreConfigManager.probeNodes(this, listOf(guid)).map { it.second }
        if (nodes.isEmpty()) return -1
        val url = MmkvManager.decodeSettingsString(AppConfig.PREF_SPEED_TEST_URL)?.takeIf { it.isNotBlank() } ?: AppConfig.SPEED_TEST_URL
        // One download at a time, otherwise the servers would share the bandwidth of the phone.
        return instanceLock.withLock {
            withServers(nodes) { endpoints ->
                val job = scope
                SiteProbe().measureDownload(url, endpoints[0], SPEED_TEST_MS) { !job.isActive }
            } ?: -1
        }
    }

    private suspend fun probeSite(host: String, port: Int, guids: List<String>, result: Bundle) {
        val nodes = CoreConfigManager.probeNodes(this, guids)
        val outcomes = arrayOfNulls<ProbeOutcome>(nodes.size)
        instanceLock.withLock {
            val together = withServers(nodes.map { it.second }) { endpoints -> probeAll(host, port, endpoints) }
            if (together != null) together.forEachIndexed { index, outcome -> outcomes[index] = outcome }
            else nodes.forEachIndexed { index, node ->
                // One server with bad settings makes the core refuse all of them; find the good ones.
                outcomes[index] = withServers(listOf(node.second)) { probeAll(host, port, it) }?.first()
            }
        }
        result.putStringArray(KEY_GUIDS, nodes.map { it.first }.toTypedArray())
        result.putIntArray(KEY_STATUS, outcomes.map { it?.status ?: 0 }.toIntArray())
        result.putLongArray(KEY_MILLIS, outcomes.map { it?.millis ?: -1L }.toLongArray())
    }

    private suspend fun probeAll(host: String, port: Int, endpoints: List<ProxyEndpoint>): List<ProbeOutcome> = coroutineScope {
        endpoints.map { endpoint -> async(Dispatchers.IO) { SiteProbe().probe(host, endpoint, port) } }.awaitAll()
    }

    private suspend fun <T> withServers(nodes: List<OutboundNode>, block: suspend (List<ProxyEndpoint>) -> T): T? {
        if (nodes.isEmpty()) return null
        val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val ports = freePorts(nodes.size)
        val controller = CoreNativeManager.newCoreController(SilentCallback)
        try {
            controller.startLoop(XrayConfigGenerator.toText(XrayConfigGenerator.probeConfig(nodes, ports, USER, secret)), 0)
        } catch (_: Exception) {
            return null
        }
        return try {
            block(ports.map { ProxyEndpoint(it, USER, secret) })
        } finally {
            runCatching { controller.stopLoop() }
        }
    }

    private fun freePorts(count: Int): List<Int> {
        val sockets = List(count) { ServerSocket(0, 1, InetAddress.getByName(AppConfig.LOOPBACK)) }
        return sockets.map { it.localPort }.also { sockets.forEach { socket -> socket.close() } }
    }

    private object SilentCallback : CoreCallbackHandler {
        override fun startup(): Long = 0
        override fun shutdown(): Long = 0
        override fun onEmitStatus(code: Long, message: String?): Long = 0
    }

    companion object {
        const val MSG_DELAY = 1
        const val MSG_SITE = 2
        const val MSG_SPEED = 3
        const val KEY_GUID = "guid"
        const val KEY_GUIDS = "guids"
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_VALUE = "value"
        const val KEY_STATUS = "status"
        const val KEY_MILLIS = "millis"
        private const val USER = "probe"
        private const val SPEED_TEST_MS = 8000L
    }
}
