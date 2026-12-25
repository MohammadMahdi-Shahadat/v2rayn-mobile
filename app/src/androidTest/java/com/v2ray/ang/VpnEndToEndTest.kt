package com.v2ray.ang

import android.app.Activity
import android.app.ActivityManager
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.VpnService
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Base64
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.V2rayNSettings
import com.v2ray.ang.service.QSTileService
import com.v2ray.ang.ui.mobile.compose.ThemeManager
import com.v2ray.ang.ui.mobile.main.MainActivity
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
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

    @get:Rule
    val testName = TestName()

    @Volatile
    private var lastAnswer = ""

    @Before
    fun setUp() {
        progress("starts")
        shell("appops set ${context.packageName} ACTIVATE_VPN allow")
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        ContextCompat.registerReceiver(context, receiver, IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY), ContextCompat.RECEIVER_NOT_EXPORTED)
        MmkvManager.removeAllServer()
        SettingsManager.initAssets(context, context.assets)
        // The servers below answer everything with plain HTTP, so the health check must use it too.
        MmkvManager.encodeSettings(AppConfig.PREF_DELAY_TEST_URL, "http://check.example.com/generate_204")
        MmkvManager.encodeSettings(AppConfig.PREF_LOGLEVEL, "info")
        CoreNativeManager.initCoreEnv(context)
    }

    @After
    fun tearDown() {
        progress("ends")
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
    fun theVpnComesBackAfterItsProcessIsKilledAndAfterANetworkChange() {
        addServer("steady")
        LauncherManager.startService(context, MmkvManager.decodeAllServerList().first())
        waitFor("traffic over the server", 60) { "site of steady" in request() }

        shell("svc data enable; svc wifi disable")
        try {
            waitFor("traffic after leaving the Wi-Fi", 60) { "site of steady" in request() }
        } finally {
            shell("svc wifi enable")
        }
        waitFor("traffic after coming back to the Wi-Fi", 60) { "site of steady" in request() }

        // Twice, because the restarted services must be able to do it again.
        repeat(2) {
            val before = daemonPid()
            assertNotNull("The VPN process was not found", before)
            Process.killProcess(checkNotNull(before))
            waitFor("a new VPN process", 60, ::serviceState) { daemonPid().let { it != null && it != before } }
            waitFor("traffic after the process was killed", 60, ::serviceState) { "site of steady" in request() }
        }

        // Switched off on purpose, it must stay off.
        LauncherManager.stopService(context)
        waitFor("the VPN to stop", 30) { "site of" !in request() }
        Process.killProcess(checkNotNull(daemonPid()))
        Thread.sleep(15_000)
        assertFalse("The VPN came back although it was switched off", "site of" in request())
    }

    @Test
    fun everyConnectionCarriesTraffic() {
        addServer("again")
        val server = MmkvManager.decodeAllServerList().first()
        repeat(15) { round ->
            LauncherManager.startService(context, server)
            waitFor("traffic in round $round", 20) { "site of again" in request() }
            // Every third time the next start comes at once, as with two quick taps.
            LauncherManager.stopService(context)
            if (round % 3 != 0) waitFor("the VPN to stop in round $round", 20) { "site of" !in request() }
        }
        // A stop at any moment while it is still connecting must win.
        repeat(8) { round ->
            LauncherManager.startService(context, server)
            Thread.sleep(round * 80L)
            LauncherManager.stopService(context)
            Thread.sleep(2500)
            assertFalse("Still connected after a stop ${round * 80} ms after the start\n${appState()}", "site of" in request())
        }
    }

    @Test
    fun theQuickSettingsTileTurnsTheVpnOnAndOff() {
        addServer("tile")
        MmkvManager.setSelectServer(MmkvManager.decodeAllServerList().first())
        val tile = "${context.packageName}/${QSTileService::class.java.name}"
        shell("cmd statusbar add-tile $tile; cmd statusbar expand-settings")
        try {
            Thread.sleep(4000)
            shell("cmd statusbar click-tile $tile")
            waitFor("the tile to connect", 60) { "site of tile" in request() }
            screenshot("tile_on")
            shell("cmd statusbar click-tile $tile")
            waitFor("the tile to disconnect", 30) { "site of" !in request() }
        } finally {
            shell("cmd statusbar remove-tile $tile; cmd statusbar collapse")
        }
    }

    @Test
    fun aSubscriptionBringsItsServersAndRefreshesThem() {
        fun link(name: String) = "vless://$ID@$name.example.com:443?encryption=none&security=tls&sni=$name.example.com&type=ws&path=%2F#$name"
        var names = listOf("a", "b", "c")
        val web = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also(sites::add)
        answer(web) { Base64.encodeToString(names.joinToString("\n", transform = ::link).toByteArray(), Base64.NO_WRAP) }
        val url = "http://127.0.0.1:${web.localPort}/sub"
        MmkvManager.encodeSubscription("test-sub", SubscriptionItem(remarks = "test", url = url, allowInsecureUrl = true))
        try {
            fun update() = AngConfigManager.updateConfigViaSub(MmkvManager.decodeSubscriptions().first { it.guid == "test-sub" })
            fun servers() = MmkvManager.decodeServerList("test-sub").associateBy { MmkvManager.decodeServerConfig(it)?.remarks }

            assertEquals(3, update().configCount)
            assertEquals(setOf("a", "b", "c"), servers().keys)
            MmkvManager.setSelectServer(checkNotNull(servers()["b"]))

            names = listOf("b", "d")
            assertEquals(2, update().configCount)
            assertEquals(setOf("b", "d"), servers().keys)
            assertEquals("The chosen server was lost", servers()["b"], MmkvManager.getSelectServer())

            // A subscription that cannot be reached must not take the servers away.
            web.close()
            assertEquals(1, update().failureCount)
            assertEquals(setOf("b", "d"), servers().keys)
        } finally {
            MmkvManager.removeSubscription("test-sub")
        }
    }

    @Test
    fun everyScreenOpensInBothLanguagesAndThemes() {
        shell("pm grant ${context.packageName} android.permission.CAMERA")
        addServer("Germany")
        val screens = checkNotNull(context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_ACTIVITIES).activities)
            .map { it.name }.filter { it.startsWith("com.v2ray.ang.ui.mobile.") }
        assertTrue("Too few screens: $screens", screens.size > 20)
        val problems = ArrayList<String>()
        for ((language, theme) in listOf("fa" to "1", "en" to "2")) {
            shell("cmd locale set-app-locales ${context.packageName} --locales $language")
            instrumentation.runOnMainSync { ThemeManager.setThemeMode(theme) }
            for (screen in screens) {
                val name = "${language}_${screen.substringAfterLast('.')}"
                ActivityScenario.launch<Activity>(Intent().setClassName(context, screen)).use { scenario ->
                    val texts = visibleTexts()
                    screenshot("screen_$name")
                    if (scenario.state != Lifecycle.State.RESUMED) problems += "$name: ${scenario.state}"
                    if (texts.isEmpty()) problems += "$name: nothing on the screen"
                    else if (language == "fa" && texts.none { text -> text.any { it in '\u0600'..'\u06FF' } }) problems += "$name: no Persian text, but $texts"
                    if (scenario.state == Lifecycle.State.RESUMED) scenario.recreate()
                }
            }
        }
        instrumentation.runOnMainSync { ThemeManager.setThemeMode("0") }
        assertEquals("", problems.joinToString("\n"))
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
        answer(site) { "site of $name" }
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

    /**
     * A small web site that gives the same kind of answer to every request. Every connection has
     * its own thread and a time limit, because the health check also tries HTTPS, and a TLS
     * greeting has no line end to wait for.
     */
    private fun answer(site: ServerSocket, body: () -> String) = background {
        while (!site.isClosed) runCatching {
            val client = site.accept()
            background {
                runCatching {
                    client.use {
                        it.soTimeout = 3000
                        val input = it.getInputStream().bufferedReader()
                        while (!input.readLine().isNullOrEmpty()) Unit
                        val text = body()
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".toByteArray())
                    }
                }
            }
        }
    }

    private fun background(block: () -> Unit) = Thread(block).apply { isDaemon = true }.start()

    private fun daemonPid(): Int? = context.getSystemService(ActivityManager::class.java)
        .runningAppProcesses.orEmpty().firstOrNull { it.processName.endsWith(":daemon") }?.pid

    /** What a screen reader finds on the current screen of the app. */
    private fun visibleTexts(): List<String> {
        val texts = ArrayList<String>()
        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null) return
            listOfNotNull(node.text, node.contentDescription).filter { it.isNotBlank() }.mapTo(texts) { it.toString() }
            for (index in 0 until node.childCount) collect(node.getChild(index))
        }
        val end = System.currentTimeMillis() + 8000
        while (texts.isEmpty() && System.currentTimeMillis() < end) {
            Thread.sleep(700)
            instrumentation.uiAutomation.rootInActiveWindow?.takeIf { it.packageName == context.packageName }?.let(::collect)
        }
        return texts
    }

    /** One web request of another app. The address is public, so the rules send it to the server. */
    private fun request(): String = shell(
        "(printf 'GET / HTTP/1.1\\r\\nHost: any.example.com\\r\\nConnection: close\\r\\n\\r\\n'; sleep 2) | nc -w 6 93.184.215.14 80 2>&1"
    ).also { lastAnswer = it.take(300) }

    private fun shell(script: String): String {
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val (output, input) = automation.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write((script + "\n").toByteArray()) }
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString() }
    }

    /** Shows in the output of "am instrument" which test runs and since when. */
    private fun progress(state: String) = instrumentation.sendStatus(0, Bundle().apply {
        putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n[${System.currentTimeMillis() / 1000}] ${testName.methodName} $state\n")
    })

    /** What the app itself did last. Only the servers of this test can be in there. */
    private fun appState(): String {
        val selected = MmkvManager.getSelectServer()
        return "Last answer: '$lastAnswer'\nSelected: ${selected?.let { MmkvManager.decodeServerConfig(it)?.remarks }}\n" +
            "Site routes: ${V2rayNSettings.siteRoutes()}\n" +
            shell("ps -A | grep ${context.packageName}; logcat -d | grep -E ' (${context.packageName}|GoLog) *:|VpnService|Vpn  |AndroidRuntime' | tail -70")
    }

    /** What Android knows about the services of the app, for the message of a failed test. */
    private fun serviceState(): String = shell(
        "ps -A | grep ${context.packageName}; dumpsys activity services ${context.packageName} | grep -vE '^ *$' | head -70; " +
            "logcat -d -b main,system,crash,events | grep -E '${context.packageName}|ActivityManager|am_|AndroidRuntime' | tail -80"
    )

    private fun waitFor(what: String, seconds: Int, details: () -> String = ::appState, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(500)
        }
        throw AssertionError("Waited $seconds s for $what. Messages: $messages\n${details()}")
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
