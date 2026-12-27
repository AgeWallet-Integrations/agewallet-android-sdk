package io.agewallet.sdk

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.customtabs.CustomTabsSessionToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

private const val BROWSER = "com.browser.example"

/** BrowserLauncher.open(): the tab it opens with, without and while waiting for the browser's Custom Tabs service. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserLauncherTest {
    private val first = Uri.parse("https://app.example/authorize?n=1")
    private val second = Uri.parse("https://app.example/authorize?n=2")

    private lateinit var activity: Activity
    private lateinit var context: BindingContext
    private val launcher = BrowserLauncher()

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        context = BindingContext(activity)
    }

    /** Makes BROWSER the default browser, with a Custom Tabs service. */
    private fun installBrowser() {
        val packages = shadowOf(activity.packageManager)
        val page = ComponentName(BROWSER, "$BROWSER.Main")
        packages.addActivityIfNotPresent(page)
        packages.addIntentFilterForActivity(page, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("http")
            addDataScheme("https")
        })
        val tabs = ComponentName(BROWSER, "$BROWSER.Tabs")
        packages.addServiceIfNotPresent(tabs)
        packages.addIntentFilterForService(tabs, IntentFilter(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION))
    }

    private fun opened(): Intent? = shadowOf(activity).nextStartedActivity

    private fun session(intent: Intent): IBinder? = intent.extras?.getBinder(CustomTabsIntent.EXTRA_SESSION)

    private fun waitFor(milliseconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(milliseconds, TimeUnit.MILLISECONDS)

    @Test
    fun theTabCarriesASessionOfTheDefaultBrowser() {
        installBrowser()

        launcher.open(context, first)
        assertNull(opened())
        context.answer()

        val tab = opened()!!
        assertEquals(Intent.ACTION_VIEW, tab.action)
        assertEquals(first, tab.data)
        assertEquals(BROWSER, tab.`package`)
        assertNotNull(session(tab))
        assertEquals(listOf(BROWSER), context.boundTo)
        assertEquals(0, context.open.size)
    }

    @Test
    fun withoutACustomTabsBrowserTheTabOpensAtOnce() {
        launcher.open(context, first)

        val tab = opened()!!
        assertEquals(first, tab.data)
        assertNull(session(tab))
        assertEquals(emptyList<String>(), context.boundTo)
    }

    @Test
    fun aRefusedConnectionOpensTheTabAtOnce() {
        installBrowser()

        for (refusal in listOf<() -> Boolean>({ false }, { throw SecurityException("no") })) {
            context.onBind = refusal
            launcher.open(context, first)

            val tab = opened()!!
            assertEquals(first, tab.data)
            assertNull(session(tab))
            assertEquals(0, context.open.size)
        }
    }

    @Test
    fun aSilentBrowserGetsTheTabAfterTheTimeoutAndOnlyOnce() {
        installBrowser()

        launcher.open(context, first)
        val connection = context.open.single()
        waitFor(BrowserLauncher.CONNECT_TIMEOUT_MS - 1)
        assertNull(opened())
        waitFor(1)

        val tab = opened()!!
        assertEquals(first, tab.data)
        assertNull(session(tab))
        assertEquals(0, context.open.size)

        context.answer(connection)
        assertNull(opened())
    }

    @Test
    fun anAnswerInTimeCancelsTheTimeout() {
        installBrowser()

        launcher.open(context, first)
        context.answer()
        assertNotNull(opened())
        waitFor(BrowserLauncher.CONNECT_TIMEOUT_MS * 2)

        assertNull(opened())
    }

    @Test
    fun aSecondCallReplacesOneStillWaiting() {
        installBrowser()

        launcher.open(context, first)
        val replaced = context.open.single()
        launcher.open(context, second)
        context.answer(replaced)
        assertNull(opened())
        context.answer()

        assertEquals(second, opened()!!.data)
        waitFor(BrowserLauncher.CONNECT_TIMEOUT_MS * 2)
        assertNull(opened())
        assertEquals(0, context.open.size)
    }
}

/**
 * A context over [base] that records service connections. answer() plays the browser's reply to one.
 * boundTo: packages asked for; open: connections made and not yet closed.
 */
private class BindingContext(base: Context) : ContextWrapper(base) {
    val boundTo = mutableListOf<String?>()
    val open = mutableListOf<ServiceConnection>()
    var onBind: () -> Boolean = { true }

    override fun getApplicationContext(): Context = this

    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        boundTo += service.`package`
        open += conn
        return onBind()
    }

    override fun unbindService(conn: ServiceConnection) {
        require(open.remove(conn)) { "Service not registered" }
    }

    fun answer(connection: ServiceConnection = open.single()) {
        val browser = Robolectric.setupService(TabsService::class.java)
        connection.onServiceConnected(ComponentName(BROWSER, "$BROWSER.Tabs"), browser.onBind(Intent()))
    }
}

/** A Custom Tabs service that accepts every session and does nothing else. */
class TabsService : CustomTabsService() {
    override fun warmup(flags: Long) = true
    override fun newSession(sessionToken: CustomTabsSessionToken) = true
    override fun mayLaunchUrl(sessionToken: CustomTabsSessionToken, url: Uri?, extras: Bundle?, otherLikelyBundles: List<Bundle>?) = true
    override fun extraCommand(commandName: String, args: Bundle?): Bundle? = null
    override fun updateVisuals(sessionToken: CustomTabsSessionToken, bundle: Bundle?) = false
    override fun requestPostMessageChannel(sessionToken: CustomTabsSessionToken, postMessageOrigin: Uri) = false
    override fun postMessage(sessionToken: CustomTabsSessionToken, message: String, extras: Bundle?) = RESULT_FAILURE_DISALLOWED
    override fun validateRelationship(sessionToken: CustomTabsSessionToken, relation: Int, origin: Uri, extras: Bundle?) = false
    override fun receiveFile(sessionToken: CustomTabsSessionToken, uri: Uri, purpose: Int, extras: Bundle?) = false
}
