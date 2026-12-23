package com.scr01.nettool.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.scr01.nettool.R

class SignalChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var samples: List<Int> = emptyList()
    private val minDbm = -125f
    private val maxDbm = -65f

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
        color = ContextCompat.getColor(context, R.color.oneui_divider)
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.oneui_text_secondary)
        textSize = dp(9.5f)
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ContextCompat.getColor(context, R.color.oneui_accent)
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.oneui_accent)
    }

    private val linePath = Path()
    private val fillPath = Path()
    private var cachedChartH: Float = -1f
    private var cachedAccentColor: Int = 0
    private var cachedShader: LinearGradient? = null

    fun setSamples(values: List<Int>) {
        samples = values
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padLeft = dp(28f)
        val padRight = dp(6f)
        val padTop = dp(8f)
        val padBottom = dp(8f)
        val chartW = (w - padLeft - padRight).coerceAtLeast(1f)
        val chartH = (h - padTop - padBottom).coerceAtLeast(1f)

        val guides = listOf(-85, -95, -105)
        for (g in guides) {
            val y = yForDbm(g.toFloat(), padTop, chartH)
            canvas.drawLine(padLeft, y, w - padRight, y, gridPaint)
            canvas.drawText("$g", dp(0f), y + dp(3f), labelPaint)
        }

        if (samples.size < 2) {
            val msg = context.getString(R.string.chart_collecting)
            val tw = labelPaint.measureText(msg)
            canvas.drawText(msg, padLeft + (chartW - tw) / 2f, padTop + chartH / 2f, labelPaint)
            return
        }

        val accentColor = ContextCompat.getColor(context, R.color.oneui_accent)
        if (cachedShader == null || cachedChartH != chartH || cachedAccentColor != accentColor) {
            cachedChartH = chartH
            cachedAccentColor = accentColor
            cachedShader = LinearGradient(
                0f,
                padTop,
                0f,
                padTop + chartH,
                (accentColor and 0x00FFFFFF) or 0x1A000000,
                (accentColor and 0x00FFFFFF) or 0x00000000,
                Shader.TileMode.CLAMP
            )
        }
        fillPaint.shader = cachedShader

        linePath.reset()
        fillPath.reset()

        val count = samples.size
        val span = maxOf(count - 1, 15)
        val stepX = chartW / span

        var lastX = 0f
        var lastY = 0f
        var firstX = 0f

        for (i in samples.indices) {
            val x = padLeft + i * stepX
            val y = yForDbm(samples[i].toFloat(), padTop, chartH)
            if (i == 0) {
                firstX = x
                linePath.moveTo(x, y)
                fillPath.moveTo(x, padTop + chartH)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            lastX = x
            lastY = y
        }

        fillPath.lineTo(lastX, padTop + chartH)
        fillPath.lineTo(firstX, padTop + chartH)
        fillPath.close()

        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)
        canvas.drawCircle(lastX, lastY, dp(2.5f), dotPaint)
    }

    private fun yForDbm(dbm: Float, padTop: Float, chartH: Float): Float {
        val clamped = dbm.coerceIn(minDbm, maxDbm)
        val ratio = (maxDbm - clamped) / (maxDbm - minDbm)
        return padTop + ratio * chartH
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
