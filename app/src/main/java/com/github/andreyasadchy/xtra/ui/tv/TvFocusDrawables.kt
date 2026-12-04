package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import androidx.core.graphics.ColorUtils

/**
 * TV: the focus backgrounds of the screens made of views, in the ambiance color ([TvAccent.focus]). A drawable of the
 * resources cannot take a color chosen while the app runs, they are built here with the shapes of the XML ones.
 */
object TvFocusDrawables {

    private fun shape(context: Context, fill: Int, radiusDp: Float, oval: Boolean = false, strokeDp: Float = 0f, stroke: Int = 0): GradientDrawable {
        val density = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            if (oval) this.shape = GradientDrawable.OVAL else cornerRadius = radiusDp * density
            setColor(fill)
            if (strokeDp > 0f) setStroke((strokeDp * density).toInt().coerceAtLeast(1), stroke)
        }
    }

    private fun states(focused: Drawable, normal: Drawable) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), focused)
        addState(intArrayOf(), normal)
    }

    /** Frame over a focused row or tab (it covers the content: the fill is light). */
    fun row(context: Context): Drawable = states(
        shape(context, ColorUtils.setAlphaComponent(TvAccent.focus, 0x26), 8f, strokeDp = 2f, stroke = TvAccent.focus),
        shape(context, 0, 8f),
    )

    /** Pill of a header button or of a recent search. */
    fun pill(context: Context, normalColor: Int = 0xD9191B1F.toInt(), normalStroke: Int = 0): Drawable = states(
        shape(context, TvAccent.focus, 24f),
        shape(context, normalColor, 24f, strokeDp = if (normalStroke != 0) 1f else 0f, stroke = normalStroke),
    )

    /** Row of the TV settings. */
    fun settingsRow(context: Context): Drawable = states(
        shape(context, TvAccent.focus, 16f),
        shape(context, 0, 16f),
    )

    /** Disc of a focused button of the player, nothing on the others. */
    fun playerButton(context: Context): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), shape(context, TvAccent.focus, 0f, oval = true))
        addState(intArrayOf(android.R.attr.state_pressed), shape(context, ColorUtils.setAlphaComponent(TvAccent.focus, 0xCC), 0f, oval = true))
        addState(intArrayOf(), shape(context, 0, 0f, oval = true))
    }

    /** Name of the focused button of the player, above it. */
    fun tooltip(context: Context): Drawable = shape(context, TvAccent.focus, 6f)
}
