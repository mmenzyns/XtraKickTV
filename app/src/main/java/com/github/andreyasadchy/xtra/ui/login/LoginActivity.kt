package com.github.andreyasadchy.xtra.ui.login

import android.annotation.SuppressLint
import android.util.Log
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.AuthStateHelper
import com.github.andreyasadchy.xtra.util.applyTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Login to Kick for the TV, with the remote only: kick.com in a WebView with a cursor moved by the D-pad
 * ([DpadCursorWebViewLayout]), its login window opened by itself. When Kick creates the `session_token` cookie the
 * account is saved. RESULT_OK when the account changed (logged in or out), the app reloads then.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var root: FrameLayout
    private var screen: androidx.compose.ui.platform.ComposeView? = null
    private val uiState = mutableStateOf(TvKickLoginState(username = null))

    private var webLayout: DpadCursorWebViewLayout? = null
    private var webJob: Job? = null
    private var formJob: Job? = null
    private var changed = false

    companion object {
        const val EXTRA_EXPIRED = "tv_login_expired"
        // the addresses and the selectors of the login are the ones of Xtra-Kick (KickFollowImportDialog / Resolver)
        private const val KICK_HOME_URL = "https://kick.com/"
        private const val KICK_LOGIN_URL = "https://id.kick.com/login"
        private const val FORM_TRIES = 10

        /** "form" when the login form is shown, "clicked" after a click on "Log In", else "none". */
        private val OPEN_LOGIN_JS = """
            (function() {
              try {
                if (document.querySelector('input[type="password"],input[type="email"],input[name="email"],input[autocomplete="username"]')) return 'form';
                var button = document.querySelector('button[data-testid="login"]') ||
                  Array.from(document.querySelectorAll('button,a,[role="button"]')).find(function(node) {
                    var text = (node.textContent || '').replace(/\\s+/g, ' ').trim().toLowerCase();
                    return text === 'log in' || text === 'login' || text === 'sign in';
                  });
                if (!button) return 'none';
                button.click();
                return 'clicked';
              } catch (e) { return 'none'; }
            })();
        """.trimIndent()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTheme()
        root = FrameLayout(this)
        root.setBackgroundColor(0xFF0B0E0F.toInt())
        setContentView(root)

        val view = com.github.andreyasadchy.xtra.ui.tv.TvDialogs.composeView(this) {
            TvKickLoginScreen(
                state = uiState.value,
                onWebView = ::startWebLogin,
                onLogout = ::logout,
                onDone = ::finishWithResult,
            )
        }
        view.isFocusable = false
        root.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        screen = view

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    webLayout != null -> stopWebLogin()
                    else -> finishWithResult()
                }
            }
        })

        if (intent.getBooleanExtra(EXTRA_EXPIRED, false) && KickTvAuth.isLoggedIn(this)) {
            lifecycleScope.launch {
                KickTvAuth.logout(this@LoginActivity)
                changed = true
                refreshStatus(getString(R.string.kick_login_expired))
            }
        } else {
            refreshStatus(null)
        }
    }

    private fun refreshStatus(message: String?) {
        uiState.value = TvKickLoginState(
            username = if (KickTvAuth.isLoggedIn(this)) (KickTvAuth.username(this) ?: "?") else null,
            message = message,
        )
    }

    private fun finishWithResult() {
        setResult(if (changed) RESULT_OK else RESULT_CANCELED)
        finish()
    }

    private fun loggedIn() {
        changed = true
        setResult(RESULT_OK)
        finish()
    }

    // ---- WebView with a D-pad cursor ----

    @SuppressLint("SetJavaScriptEnabled")
    private fun startWebLogin() {
        if (webLayout != null) return
        // the cookies of the WebView must belong to the new account only
        AuthStateHelper.clearWebViewSession()
        val webView = WebView(this)
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        // the user agent of Chrome without the marks of a WebView, that Cloudflare does not like
        val cleanUa = webView.settings.userAgentString
            .replace(Regex(";\\s*wv"), "")
            .replace(Regex("Version/[0-9.]+\\s*"), "")
            .replace(Regex(";\\s*\\)"), ")")
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            userAgentString = cleanUa
        }
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                if (url == KICK_HOME_URL && formJob == null) openLoginForm(view)
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                stopWebLogin(getString(R.string.kick_login_web_crashed))
                return true
            }
        }
        val layout = DpadCursorWebViewLayout(this, webView)
        webLayout = layout
        screen?.visibility = View.GONE
        root.addView(layout, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        layout.requestFocus()
        // Go straight to the login form: the homepage auto-click flow was flaky and left
        // the user staring at the Kick homepage instead of the sign-in screen.
        webView.loadUrl(KICK_LOGIN_URL)
        Toast.makeText(this, R.string.kick_login_web_hint, Toast.LENGTH_LONG).show()

        // the session_token cookie appears when the login is done: save the account then
        webJob = lifecycleScope.launch {
            var tried: String? = null
            while (isActive) {
                delay(1500)
                runCatching { CookieManager.getInstance().flush() }
                val header = sequenceOf("https://kick.com", "https://web.kick.com")
                    .mapNotNull { runCatching { CookieManager.getInstance().getCookie(it) }.getOrNull() }
                    .firstOrNull { AuthStateHelper.extractKickSessionToken(it) != null }
                val token = AuthStateHelper.extractKickSessionToken(header)
                if (token != null && token != tried) {
                    tried = token
                    // a visitor can have the cookie too: only a token that Kick accepts as a user is the login
                    if (KickTvAuth.login(this@LoginActivity, token) == null) {
                        loggedIn()
                        return@launch
                    }
                }
            }
        }
    }

    /**
     * Kick shows its login in a window over the home page, it is opened here: finding the button with the cursor is
     * hard. The page draws its buttons after it is loaded, so it is tried for a while; without a form in the end the
     * login page of Kick is opened.
     */
    private fun openLoginForm(webView: WebView) {
        formJob = lifecycleScope.launch {
            var clicks = 0
            repeat(FORM_TRIES) {
                delay(1500)
                if (webLayout?.webView !== webView || webView.url != KICK_HOME_URL) return@launch
                val result = suspendCoroutine { continuation ->
                    webView.evaluateJavascript(OPEN_LOGIN_JS) { continuation.resume(it?.trim('"')) }
                }
                Log.i("KickWebLogin", "login form: $result")
                if (result == "form") return@launch
                // a second click could close the window opened by the first one: wait a few tries before it
                if (result == "clicked") {
                    if (++clicks >= 2) return@launch
                    delay(4500)
                }
            }
            if (webLayout?.webView === webView && clicks == 0) {
                Log.i("KickWebLogin", "no login button, opening the login page")
                webView.loadUrl(KICK_LOGIN_URL)
            }
        }
    }

    private fun stopWebLogin(message: String? = null) {
        formJob?.cancel()
        formJob = null
        webJob?.cancel()
        webJob = null
        webLayout?.let { layout ->
            root.removeView(layout)
            runCatching { layout.webView.stopLoading() }
            runCatching { layout.webView.destroy() }
        }
        webLayout = null
        screen?.visibility = View.VISIBLE
        refreshStatus(message)
    }

    // ---- logout ----

    private fun logout() {
        lifecycleScope.launch {
            val activeKey = com.github.andreyasadchy.xtra.ui.tv.TvAccounts.activeAccountKey(this@LoginActivity)
            if (activeKey != null) {
                com.github.andreyasadchy.xtra.ui.tv.TvAccounts.removeAccount(this@LoginActivity, activeKey)
            }
            // removeAccount switches to another saved account: the tokens and cookies go when no account is left
            if (com.github.andreyasadchy.xtra.ui.tv.TvAccounts.listAccounts(this@LoginActivity).isEmpty()) {
                KickTvAuth.logout(this@LoginActivity)
            }
            changed = true
            com.github.andreyasadchy.xtra.ui.tv.TvToast.makeText(this@LoginActivity, R.string.tv_login_logged_out, Toast.LENGTH_SHORT).show()
            refreshStatus(null)
        }
    }

    override fun onDestroy() {
        webJob?.cancel()
        formJob?.cancel()
        webLayout?.let { runCatching { it.webView.destroy() } }
        webLayout = null
        super.onDestroy()
    }
}
