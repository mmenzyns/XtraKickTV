package com.github.andreyasadchy.xtra.util

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import coil3.network.HttpException
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.repository.KickPublicApiRepository
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object DiagnosticLogger {
    private const val DIRECTORY = "diagnostics"
    private const val FILE_NAME = "xtra-diagnostic.log"
    private const val PREVIOUS_FILE_NAME = "xtra-diagnostic.previous.log"
    private const val MAX_BYTES = 512L * 1024L
    private const val LEVEL_CRASH = "crash"
    private const val LEVEL_ERROR = "error"
    private const val LEVEL_WARNING = "warning"

    private val writeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "xtra-diag-writer").apply { isDaemon = true }
    }

    @Volatile
    private var context: Application? = null

    @Volatile
    private var lastResumedActivity: String? = null

    @Volatile
    private var isAppInForeground: Boolean = false

    val isForeground: Boolean
        get() = isAppInForeground

    fun init(application: Application) {
        this.context = application
    }

    fun updateAppState(isForeground: Boolean, resumedActivity: String? = lastResumedActivity) {
        isAppInForeground = isForeground
        lastResumedActivity = resumedActivity
    }

    internal fun redact(message: String): String {
        var out = message
        out = BEARER_REGEX.replace(out, "$1REDACTED")
        out = COOKIE_REGEX.replace(out, "$1REDACTED")
        out = SENSITIVE_QUERY_PARAM_REGEX.replace(out, "$1REDACTED")
        out = URL_QUERY_REGEX.replace(out, "$1?REDACTED")
        return out
    }

    private val BEARER_REGEX =
        Regex("""(?i)(authorization["'=:]*(?:\s*bearer\s+)?|bearer\s+)[A-Za-z0-9._\-]{8,}""")
    private val COOKIE_REGEX =
        Regex("""(?i)((?:set-)?cookie["'=:]\s*)[^\r\n]+""")
    private val SENSITIVE_QUERY_PARAM_REGEX =
        Regex("""(?i)([?&](?:access_token|refresh_token|api_token|session_token|token|sig|signature|secret|password)=)[^&\s"']+""")
    private val URL_QUERY_REGEX =
        Regex("""(https?://\S+?)\?\S+""")

    fun d(tag: String?, message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) {
            Log.d(tag ?: "XtraKickTV", logcatMessage(redact(message), throwable))
        }
    }

    fun i(tag: String?, message: String, throwable: Throwable? = null) {
        Log.i(tag ?: "XtraKickTV", logcatMessage(redact(message), throwable))
    }

    fun w(tag: String?, message: String, throwable: Throwable? = null) {
        val safeTag = tag ?: "XtraKickTV"
        val safeMessage = redact(message)
        Log.w(safeTag, logcatMessage(safeMessage, throwable))
        writeIfEnabled(LEVEL_WARNING, safeTag, safeMessage, throwable)
    }

    fun wIfForeground(tag: String?, message: String, throwable: Throwable? = null) {
        if (isAppInForeground) {
            w(tag, message, throwable)
        } else {
            i(tag, message, throwable)
        }
    }

    fun e(tag: String?, message: String, throwable: Throwable? = null) {
        val safeTag = tag ?: "XtraKickTV"
        val safeMessage = redact(message)
        Log.e(safeTag, logcatMessage(safeMessage, throwable))
        writeIfEnabled(LEVEL_ERROR, safeTag, safeMessage, throwable)
    }

    fun logCrash(throwable: Throwable) {
        val ctx = context ?: return
        if (!ctx.prefs().getBoolean(C.DEBUG_DIAGNOSTIC_FILE_LOGGING, false)) return
        write(ctx, LEVEL_CRASH, "Crash", "Uncaught exception", throwable, synchronous = true)
    }

    private fun writeIfEnabled(level: String, tag: String, message: String, throwable: Throwable?) {
        val ctx = context ?: return
        if (!ctx.prefs().getBoolean(C.DEBUG_DIAGNOSTIC_FILE_LOGGING, false)) return
        write(ctx, level, tag, message, throwable)
    }

    private fun write(
        context: Context,
        level: String,
        tag: String,
        message: String,
        throwable: Throwable?,
        synchronous: Boolean = false,
    ) {
        val callerThreadName = Thread.currentThread().name
        val task = Runnable {
            synchronized(this) {
                runCatching {
                    val file = currentFile(context)
                    file.parentFile?.mkdirs()
                    rotateIfNeeded(context, file)
                    file.appendText(formatEntry(context, level, tag, message, throwable, callerThreadName))
                }
            }
        }
        if (synchronous) {
            task.run()
        } else {
            runCatching { writeExecutor.execute(task) }.onFailure { task.run() }
        }
    }

    private fun rotateIfNeeded(context: Context, file: File) {
        if (!file.exists() || file.length() < MAX_BYTES) return
        val previous = previousFile(context)
        previous.delete()
        file.renameTo(previous)
    }

    private fun formatEntry(
        context: Context,
        level: String,
        tag: String,
        message: String,
        throwable: Throwable?,
        callerThreadName: String = Thread.currentThread().name,
    ): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())
        val runtime = Runtime.getRuntime()
        val memoryClass = runCatching {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.memoryClass
        }.getOrNull()
        val nativeHeapKb = Debug.getNativeHeapAllocatedSize() / 1024L
        return buildString {
            appendLine("[$timestamp] ${level.uppercase(Locale.US)}/$tag")
            appendLine("message=$message")
            appendLine("app=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.BUILD_TYPE}")
            appendLine("device=${Build.MANUFACTURER} ${Build.MODEL}; sdk=${Build.VERSION.SDK_INT}")
            appendLine("thread=$callerThreadName; foreground=$isAppInForeground; activity=${lastResumedActivity ?: "unknown"}")
            appendLine("memory=usedKb:${(runtime.totalMemory() - runtime.freeMemory()) / 1024L} maxKb:${runtime.maxMemory() / 1024L} nativeKb:$nativeHeapKb classMb:${memoryClass ?: "unknown"}")
            throwable?.let {
                if (level == LEVEL_WARNING && isNetworkException(it)) {
                    val causeMsg = it.cause?.let { cause ->
                        " (cause: ${cause.javaClass.simpleName}: ${cause.message})"
                    } ?: ""
                    appendLine(redact("cause=${it.javaClass.simpleName}: ${it.message ?: "network error"}$causeMsg"))
                } else {
                    appendLine(stackTrace(it))
                }
            }
            appendLine()
        }
    }

    internal fun isNetworkException(throwable: Throwable): Boolean {
        var current: Throwable? = throwable
        while (current != null) {
            when (current) {
                is java.net.SocketException,
                is java.net.UnknownHostException,
                is javax.net.ssl.SSLException,
                is java.io.InterruptedIOException,
                is KickPublicApiRepository.KickPublicApiHttpException,
                is HttpException -> return true
            }
            if (current.javaClass.name.contains("HttpException")) return true
            current = current.cause
        }
        return false
    }

    internal fun logcatMessage(safeMessage: String, throwable: Throwable?): String =
        if (throwable == null) safeMessage else "$safeMessage\n${stackTrace(throwable)}"

    private fun stackTrace(throwable: Throwable): String {
        val writer = StringWriter()
        throwable.printStackTrace(PrintWriter(writer))
        return redact(writer.toString())
    }

    private fun currentFile(context: Context) = File(File(context.filesDir, DIRECTORY), FILE_NAME)

    private fun previousFile(context: Context) = File(File(context.filesDir, DIRECTORY), PREVIOUS_FILE_NAME)
}
