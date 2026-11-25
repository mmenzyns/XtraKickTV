package com.github.andreyasadchy.xtra.ui.login

import android.content.Context
import android.webkit.CookieManager
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.util.AuthStateHelper
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import java.net.URLDecoder

/** Login and logout of the Kick account on the TV, shared by the QR companion page and the login in the WebView. */
object KickTvAuth {

    /**
     * The token in what was pasted: the plain token, `Bearer <token>`, `session_token=<value>` or a whole `Cookie`
     * header / cookie row with the `session_token` in it.
     */
    fun normalizeToken(raw: String): String? {
        var text = raw.trim().trim('"', '\'')
        if (text.startsWith("Bearer ", ignoreCase = true)) {
            text = text.substring(7).trim()
        }
        if (text.contains("session_token", ignoreCase = true)) {
            if (text.contains("session_token=", ignoreCase = true)) {
                AuthStateHelper.extractKickSessionToken(text.replace('\n', ';'))?.let { return it }
            }
            // a row of the cookie table of the browser: "session_token  value  kick.com ..."
            val row = text.split(Regex("\\s+")).dropWhile { !it.equals("session_token", true) }.getOrNull(1)
            if (!row.isNullOrBlank()) text = row
        }
        text = text.substringBefore(';').trim()
        if (text.isBlank() || text.any { it.isWhitespace() }) return null
        return runCatching { URLDecoder.decode(text, Charsets.UTF_8.name()) }.getOrDefault(text).takeIf { it.isNotBlank() }
    }

    /**
     * Checks the token with Kick and saves the account when it is a valid one.
     * @return null when logged in, else the reason (shown to the user).
     */
    suspend fun login(context: Context, raw: String, fromWebView: Boolean = false): String? {
        val token = normalizeToken(raw) ?: return "The text is not a Kick token."
        val module = (context.applicationContext as XtraApp).xtraModule
        val user = try {
            module.kickRepository.getKickMobileUser(token)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return if (e.javaClass.simpleName.contains("HttpFailure")) "Kick rejected the token (expired or wrong)." else "Kick could not be reached."
        } ?: return "Kick did not accept the token."
        val userId = user.optString("id").takeIf { it.isNotBlank() && it != "null" }
        val loginName = user.optString("username").takeIf { it.isNotBlank() && it != "null" } ?: userId
        if (userId == null && loginName == null) return "Kick did not return the account."

        AuthStateHelper.clearLegacyWebAuth(context)
        if (!fromWebView) {
            // the cookie jar of the WebView must belong to this account only
            AuthStateHelper.clearWebViewSession()
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                listOf("https://kick.com", "https://web.kick.com").forEach { setCookie(it, "session_token=$token; Secure; Path=/") }
                flush()
            }
        }
        context.tokenPrefs().edit {
            putString(C.KICK_ACCESS_TOKEN, token)
            remove(C.KICK_REFRESH_TOKEN)
            putLong(C.KICK_ACCESS_TOKEN_EXPIRES_AT, 0L)
            putString(C.KICK_TOKEN_TYPE, "Bearer")
            // like the Google login: a token of the kick.com / mobile API, not an OAuth token of api.kick.com
            putString(C.KICK_LOGIN_METHOD, C.KICK_LOGIN_METHOD_GOOGLE)
            putString(C.KICK_USER_ID, userId)
            putString(C.KICK_USER_LOGIN, loginName)
            putString(C.USER_ID, userId)
            putString(C.USERNAME, loginName)
        }
        val networkLibrary = context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        module.kickFollowImporter.schedulePostLoginImport(networkLibrary)
        AuthStateHelper.notifyAuthStateChanged(true)
        return null
    }

    /** Removes the account of this TV: its tokens, the cookies and storage of the WebView and the follows kept locally. */
    suspend fun logout(context: Context, clearLocalFollows: Boolean = false) {
        val module = (context.applicationContext as XtraApp).xtraModule
        runCatching {
            if (clearLocalFollows) module.localChannelFollowsRepository.deleteAllFollows()
            else module.localChannelFollowsRepository.clearKickFollows()
        }
        AuthStateHelper.clearUnexpectedLogoutNotice(context)
        AuthStateHelper.clearKickAuth(context)
        AuthStateHelper.clearLegacyWebAuth(context)
        context.tokenPrefs().edit {
            remove(C.TOKEN)
            remove(C.USER_ID)
            remove(C.USERNAME)
        }
        runCatching { module.kickFollowImporter.resetState() }
    }

    fun isLoggedIn(context: Context): Boolean = AuthStateHelper.isKickLoggedIn(context)

    fun username(context: Context): String? =
        context.tokenPrefs().getString(C.KICK_USER_LOGIN, null)?.takeIf { it.isNotBlank() }
}
