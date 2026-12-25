package com.v2ray.ang

import android.app.UiAutomation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.mobile.main.MainActivity
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The app on a real Android system: two VLESS servers and their web sites run inside this test, the
 * app connects through VpnService, and the shell user stands for any other app on the phone.
 */
@RunWith(AndroidJUnit4::class)
class VpnEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val messages = CopyOnWriteArrayList<Int>()
    private val sites = ArrayList<ServerSocket>()
    private val servers = LinkedHashMap<String, CoreController>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent?.getIntExtra("key", 0)?.let(messages::add)
        }
    }

    @Before
    fun setUp() {
        shell("appops set ${context.packageName} ACTIVATE_VPN allow")
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        ContextCompat.registerReceiver(context, receiver, IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY), ContextCompat.RECEIVER_NOT_EXPORTED)
        MmkvManager.removeAllServer()
        SettingsManager.initAssets(context, context.assets)
        // The servers below answer everything with plain HTTP, so the health check must use it too.
        MmkvManager.encodeSettings(AppConfig.PREF_DELAY_TEST_URL, "http://check.example.com/generate_204")
        CoreNativeManager.initCoreEnv(context)
    }

    @After
    fun tearDown() {
        LauncherManager.stopService(context)
        Thread.sleep(1500)
        servers.values.forEach { runCatching { it.stopLoop() } }
        sites.forEach { runCatching { it.close() } }
        context.unregisterReceiver(receiver)
        shell("settings put system user_rotation 0")
    }

    @Test
    fun trafficGoesThroughTheServerAndMovesOnWhenItDies() {
        assertNull("The VPN permission was not granted", VpnService.prepare(context))
        addServer("first")
        addServer("second")
        val first = MmkvManager.decodeAllServerList().first { MmkvManager.decodeServerConfig(it)?.remarks == "first" }
        LauncherManager.startService(context, first)
        waitFor("the VPN to start", 40) { AppConfig.MSG_STATE_START_SUCCESS in messages }

        waitFor("traffic over the first server", 30) { "site of first" in request() }
        screenshot("connected")

        servers.getValue("first").stopLoop()
        // Until another server takes over, nothing may go around the VPN.
        val answer = request()
        assertFalse("Traffic left outside the VPN: $answer", "HTTP/1" in answer && "site of" !in answer)

        waitFor("the move to the second server", 240) { "site of second" in request() }
        assertTrue(AppConfig.MSG_SERVER_SWITCHED in messages)

        LauncherManager.stopService(context)
        waitFor("the VPN to stop", 20) { AppConfig.MSG_STATE_STOP_SUCCESS in messages }
        assertFalse("site of" in request())
    }

    @Test
    fun theMainScreenSurvivesRotationInBothLanguages() {
        addServer("Germany")
        for (language in listOf("fa", "en")) {
            shell("cmd locale set-app-locales ${context.packageName} --locales $language")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                Thread.sleep(2500)
                screenshot("main_$language")
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                Thread.sleep(2000)
                screenshot("main_${language}_landscape")
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                Thread.sleep(1500)
                scenario.onActivity { assertFalse(it.isFinishing) }
            }
        }
    }

    /** Starts a site and a VLESS server that sends every connection to it, then imports its link. */
    private fun addServer(name: String) {
        val site = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also(sites::add)
        Thread {
            while (!site.isClosed) runCatching {
                site.accept().use { client ->
                    val input = client.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) Unit
                    val body = "site of $name"
                    client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
            }
        }.apply { isDaemon = true }.start()
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val core = CoreNativeManager.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long = 0
            override fun shutdown(): Long = 0
            override fun onEmitStatus(code: Long, message: String?): Long = 0
        })
        core.startLoop(
            """{"log":{"loglevel":"warning"},"inbounds":[{"listen":"127.0.0.1","port":$port,"protocol":"vless",
            "settings":{"clients":[{"id":"$ID"}],"decryption":"none"}}],"outbounds":[{"protocol":"freedom",
            "settings":{"redirect":"127.0.0.1:${site.localPort}","firewall":[{"action":"allow"}]}}]}""", 0
        )
        servers[name] = core
        val link = "vless://$ID@127.0.0.1:$port?encryption=none&security=none&type=tcp#$name"
        assertEquals(1, AngConfigManager.importBatchConfig(link, AppConfig.DEFAULT_SUBSCRIPTION_ID, true).first)
    }

    /** One web request of another app. The address is public, so the rules send it to the server. */
    private fun request(): String = shell(
        "(printf 'GET / HTTP/1.1\\r\\nHost: any.example.com\\r\\nConnection: close\\r\\n\\r\\n'; sleep 2) | nc -w 6 93.184.215.14 80"
    )

    private fun shell(script: String): String {
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val (output, input) = automation.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write((script + "\n").toByteArray()) }
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString() }
    }

    private fun waitFor(what: String, seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(500)
        }
        throw AssertionError("Waited $seconds s for $what. Messages: $messages")
    }

    /** CI collects the pictures from this folder. */
    private fun screenshot(name: String) {
        val picture = instrumentation.uiAutomation.takeScreenshot() ?: return
        val file = File(checkNotNull(context.getExternalFilesDir("screenshots")), "$name.png")
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i("VpnEndToEndTest", "Saved ${file.name}")
    }

    private companion object {
        const val ID = "b831381d-6324-4d53-ad4f-8cda48b30811"
    }
}
