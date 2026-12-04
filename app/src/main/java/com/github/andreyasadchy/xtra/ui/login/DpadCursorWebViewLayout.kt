package com.github.andreyasadchy.xtra.ui.login

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import android.widget.FrameLayout

/**
 * A WebView that can be used with a remote: the D-pad moves a cursor (faster the longer a key is held), OK taps where
 * the cursor is (a field, a button, the Cloudflare checkbox), and at the top or the bottom edge the same keys scroll
 * the page. A tap on a text field opens the keyboard of the TV, which takes the keys while it is shown.
 */
class DpadCursorWebViewLayout(context: Context, val webView: WebView) : FrameLayout(context) {

    private var cursorX = 0f
    private var cursorY = 0f
    private var placed = false
    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = com.github.andreyasadchy.xtra.ui.tv.TvAccent.focus; style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2f * density }

    init {
        addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setWillNotDraw(false)
        isFocusable = true
        isFocusableInTouchMode = true
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!placed && w > 0 && h > 0) {
            cursorX = w / 2f
            cursorY = h / 2f
            placed = true
        }
        cursorX = cursorX.coerceIn(0f, w.toFloat())
        cursorY = cursorY.coerceIn(0f, h.toFloat())
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val dx = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
            else -> 0
        }
        val dy = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 1
            else -> 0
        }
        if (dx != 0 || dy != 0) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val step = (8 + minOf(event.repeatCount, 20) * 3) * density
                val newX = cursorX + dx * step
                val newY = cursorY + dy * step
                // pushing against the top or the bottom edge scrolls the page
                if (dy != 0 && (newY < 0f || newY > height)) {
                    webView.scrollBy(0, (dy * step * 3).toInt())
                }
                cursorX = newX.coerceIn(0f, (width - 1).toFloat())
                cursorY = newY.coerceIn(0f, (height - 1).toFloat())
                invalidate()
            }
            return true
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                tap()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun tap() {
        webView.requestFocus()
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0)
        val up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, cursorX, cursorY, 0)
        webView.dispatchTouchEvent(down)
        webView.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!placed) return
        val r = 9f * density
        canvas.drawCircle(cursorX, cursorY, r, fill)
        canvas.drawCircle(cursorX, cursorY, r, stroke)
    }
}
