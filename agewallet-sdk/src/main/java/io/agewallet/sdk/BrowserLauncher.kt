package io.agewallet.sdk

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession

/**
 * Opens a URL in a Custom Tab of the default browser. Used by AgeWallet.startVerification().
 *
 * The tab carries a Custom Tabs session, which tells the browser which app opened it. With a session, Chrome follows
 * a verified app link back to that app however long the page was open.
 *
 * With no Custom Tabs browser, or no answer from it within [CONNECT_TIMEOUT_MS], the tab opens without a session.
 * Calling open() again before the tab has opened replaces the earlier call.
 */
internal class BrowserLauncher {
    companion object {
        private const val TAG = "AgeWallet"

        /** Longest wait for the browser's Custom Tabs service, in milliseconds. */
        const val CONNECT_TIMEOUT_MS = 2000L
    }

    private var latest: Launch? = null

    /**
     * @param context Context that starts the browser activity
     * @param uri Address to open
     */
    @Synchronized
    fun open(context: Context, uri: Uri) {
        latest?.release()
        latest = Launch(context, uri).also { it.start() }
    }

    /** One open() call. Holds its context until the tab opens or release() is called. */
    private class Launch(context: Context, private val uri: Uri) : CustomTabsServiceConnection() {
        private val appContext = context.applicationContext
        private val main = Handler(Looper.getMainLooper())
        private val onTimeout = Runnable { openTab(null) }
        private var target: Context? = context
        private var bound = false

        fun start() {
            val browser = CustomTabsClient.getPackageName(appContext, null)
            if (browser == null || !bind(browser)) {
                openTab(null)
                return
            }
            main.postDelayed(onTimeout, CONNECT_TIMEOUT_MS)
        }

        private fun bind(browser: String): Boolean {
            bound = true
            return try {
                CustomTabsClient.bindCustomTabsService(appContext, browser, this)
            } catch (e: SecurityException) {
                Log.w(TAG, "The browser refused a Custom Tabs connection", e)
                false
            }
        }

        override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
            openTab(client.newSession(null))
        }

        override fun onServiceDisconnected(name: ComponentName) = Unit

        /** Opens the tab once; later calls do nothing. */
        private fun openTab(session: CustomTabsSession?) {
            val context = takeTarget() ?: return
            try {
                CustomTabsIntent.Builder(session)
                    .setShowTitle(true)
                    .build()
                    .launchUrl(context, uri)
            } finally {
                release()
            }
        }

        @Synchronized
        private fun takeTarget(): Context? = target.also { target = null }

        /** Drops the context, the timeout and the browser connection. */
        @Synchronized
        fun release() {
            target = null
            main.removeCallbacks(onTimeout)
            if (bound) {
                bound = false
                try {
                    appContext.unbindService(this)
                } catch (e: IllegalArgumentException) {
                    Log.w(TAG, "The Custom Tabs connection was already closed", e)
                }
            }
        }
    }
}
