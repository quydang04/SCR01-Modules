package com.scr01.nettool.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.scr01.nettool.R

class SignalBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var level: Int = 0
    private var activeColor: Int = ContextCompat.getColor(context, R.color.signal_excellent)
    private val inactiveColor: Int = ContextCompat.getColor(context, R.color.oneui_divider)

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val heights = floatArrayOf(0.35f, 0.56f, 0.78f, 1.0f)

    fun setSignal(bars: Int, color: Int) {
        level = bars.coerceIn(0, 4)
        activeColor = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val gap = (w * 0.14f).coerceAtLeast(1.5f)
        val barW = (w - gap * 3f) / 4f
        val radius = barW * 0.45f

        for (i in 0 until 4) {
            val barH = h * heights[i]
            val left = i * (barW + gap)
            val top = h - barH
            rect.set(left, top, left + barW, h)
            barPaint.color = if (i < level) activeColor else inactiveColor
            canvas.drawRoundRect(rect, radius, radius, barPaint)
        }
    }
}
