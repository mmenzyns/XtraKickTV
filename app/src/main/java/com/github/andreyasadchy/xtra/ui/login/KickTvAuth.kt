package com.github.andreyasadchy.xtra.ui.login

import android.content.Context
import android.util.Log
import com.github.andreyasadchy.xtra.util.KickOAuthConfig
import kotlinx.coroutines.CancellationException
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.util.AuthStateHelper
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs

/** Login and logout of the Kick account on the TV, of the login in the WebView. */
object KickTvAuth {

    /**
     * Checks the `session_token` of the website with Kick and saves the account when it is a valid one.
     * @return null when logged in, else the reason (shown to the user).
     */
    suspend fun login(context: Context, token: String): String? {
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
        // best effort: the tokens are removed from the TV even when Kick cannot be reached
        if (!AuthStateHelper.isKickGoogleSession(context)) {
            listOf(C.KICK_REFRESH_TOKEN to "refresh_token", C.KICK_ACCESS_TOKEN to "access_token").forEach { (key, hint) ->
                val token = context.tokenPrefs().getString(key, null)
                if (!token.isNullOrBlank()) {
                    try {
                        module.authRepository.revokeKickToken(token, hint)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("KickOAuth", "revoke of the $hint failed: ${e.message}")
                    }
                }
            }
        }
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
