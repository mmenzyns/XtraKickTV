package com.github.andreyasadchy.xtra.repository

import android.annotation.SuppressLint
import android.net.http.HttpEngine
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.model.id.DeviceCodeResponse
import com.github.andreyasadchy.xtra.model.id.TokenResponse
import com.github.andreyasadchy.xtra.model.id.ValidationResponse
import com.github.andreyasadchy.xtra.model.kick.auth.KickOAuthTokenResponse
import com.github.andreyasadchy.xtra.model.kick.auth.KickUsersResponse
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.HttpEngineAvailability
import com.github.andreyasadchy.xtra.util.HttpEngineUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import com.github.andreyasadchy.xtra.util.NetworkUtils.useCancellable
import com.github.andreyasadchy.xtra.util.getByteArrayCronetCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.chromium.net.CronetEngine
import org.chromium.net.apihelpers.UploadDataProviders
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

class AuthRepository(
    private val httpEngine: Lazy<HttpEngine?>,
    private val cronetEngine: Lazy<CronetEngine?>,
    private val cronetExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
    private val json: Json,
) {

    companion object {
        internal const val KICK_AUTH_REQUEST_TIMEOUT_MS = 15_000L
    }

    private val kickAuthOkHttpClient: OkHttpClient by lazy {
        okHttpClient.value.newBuilder()
            .connectTimeout(KICK_AUTH_REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(KICK_AUTH_REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(KICK_AUTH_REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(KICK_AUTH_REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun refreshKickToken(
        tokenEndpoint: String,
        clientId: String,
        refreshToken: String,
    ): KickOAuthTokenResponse = requestToken(
        tokenEndpoint,
        FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", clientId)
            .add("refresh_token", refreshToken)
            .build(),
    )

    suspend fun revokeKickToken(token: String, tokenTypeHint: String) = withContext(Dispatchers.IO) {
        val url = "https://id.kick.com/oauth/revoke".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("token", token)
            .addQueryParameter("token_hint_type", tokenTypeHint)
            .build()
        executeKickRequest(isBackendRequest = false) {
            executeOkHttp(Request.Builder().url(url).post(FormBody.Builder().build()).build())
        }
    }

    private suspend fun requestToken(endpoint: String, form: FormBody): KickOAuthTokenResponse = withContext(Dispatchers.IO) {
        executeKickRequest(isBackendRequest = true) {
            val request = Request.Builder().url(endpoint).header("Accept", "application/json").post(form).build()
            kickAuthOkHttpClient.newCall(request).useCancellable { response ->
                val body = response.body.string()
                if (!response.isSuccessful) {
                    // the status and the answer of an error hold no token
                    Log.e("KickOAuth", "token request failed: HTTP ${response.code} ${response.message}, body: $body")
                    throw KickAuthRequestException.HttpFailure(response.code, body = body)
                }
                json.decodeFromString<KickOAuthTokenResponse>(body)
            }
        }
    }

    suspend fun getKickCurrentUser(networkLibrary: String?, accessToken: String): KickUsersResponse = withContext(Dispatchers.IO) {
        executeKickRequest(isBackendRequest = false) {
            json.decodeFromString(kickGet(networkLibrary, "https://api.kick.com/public/v1/users", mapOf("Authorization" to "Bearer $accessToken")))
        }
    }

    private suspend fun kickGet(networkLibrary: String?, url: String, headers: Map<String, String>): String = withContext(Dispatchers.IO) {
        val cronet = NetworkUtils.resolveCronetEngine(networkLibrary, cronetEngine)
        when {
            networkLibrary == C.HTTP_ENGINE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 7 && canUseHttpEngine() ->
                executeHttpEngineGet(url, headers)
            networkLibrary == C.CRONET && cronet != null -> {
                val response = awaitTimedCronetResponse(cronet, url) {
                    headers.forEach { (k, v) -> addHeader(k, v) }
                }
                response.asCronetStringBody()
            }
            else -> executeOkHttp(
                Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            )
        }
    }

    private fun canUseHttpEngine(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            HttpEngineAvailability.isAvailable &&
            runCatching { httpEngine.value != null }.getOrDefault(false)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 7)
    private suspend fun executeHttpEngineGet(url: String, headers: Map<String, String>): String {
        val response = awaitTimedHttpEngineResponse(url) {
            headers.forEach { (k, v) -> addHeader(k, v) }
        }
        return response.asHttpEngineStringBody()
    }

    private suspend fun <T> executeKickRequest(isBackendRequest: Boolean, block: suspend () -> T): T {
        return try {
            block()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            throw KickAuthRequestException.classify(e, isBackendRequest)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 7)
    private suspend fun awaitTimedHttpEngineResponse(
        url: String,
        configure: android.net.http.UrlRequest.Builder.() -> Unit,
    ): Pair<android.net.http.UrlResponseInfo, ByteArray> = withTimeout(KICK_AUTH_REQUEST_TIMEOUT_MS) {
        val engine = runCatching { httpEngine.value }.getOrNull() ?: throw IllegalStateException("HttpEngine is not available")
        suspendCancellableCoroutine { continuation ->
            val request = engine.newUrlRequestBuilder(url, cronetExecutor.value, HttpEngineUtils.byteArrayUrlCallback(continuation))
                .apply(configure)
                .build()
            continuation.invokeOnCancellation { request.cancel() }
            request.start()
        }
    }

    private suspend fun awaitTimedCronetResponse(
        engine: CronetEngine,
        url: String,
        configure: org.chromium.net.UrlRequest.Builder.() -> Unit,
    ): Pair<org.chromium.net.UrlResponseInfo, ByteArray> = withTimeout(KICK_AUTH_REQUEST_TIMEOUT_MS) {
        suspendCancellableCoroutine { continuation ->
            val request = engine.newUrlRequestBuilder(url, getByteArrayCronetCallback(continuation), cronetExecutor.value)
                .apply(configure)
                .build()
            continuation.invokeOnCancellation { request.cancel() }
            request.start()
        }
    }

    private suspend fun executeOkHttp(request: Request): String =
        kickAuthOkHttpClient.newCall(request).useCancellable { response ->
            if (response.isSuccessful) {
                response.body.string()
            } else {
                throw KickAuthRequestException.HttpFailure(
                    response.code,
                    body = runCatching { response.body.string() }.getOrNull(),
                )
            }
        }

    @RequiresApi(Build.VERSION_CODES.S)
    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 7)
    private fun Pair<android.net.http.UrlResponseInfo, ByteArray>.asHttpEngineStringBody(): String {
        val statusCode = first.httpStatusCode
        if (statusCode in 200..299) return String(second)
        throw KickAuthRequestException.HttpFailure(statusCode, body = String(second))
    }

    private fun Pair<org.chromium.net.UrlResponseInfo, ByteArray>.asCronetStringBody(): String {
        val statusCode = first.httpStatusCode
        if (statusCode in 200..299) return String(second)
        throw KickAuthRequestException.HttpFailure(statusCode, body = String(second))
    }
}
