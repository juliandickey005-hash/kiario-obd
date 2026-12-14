package com.kiario.obd.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

class LiveGraphView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Series(val name: String, val color: Int, val maxExpected: Float)

    private val series = listOf(
        Series("RPM", Color.parseColor("#4FC3F7"), 6000f),
        Series("Speed", Color.parseColor("#7CFF6B"), 200f),
        Series("ATF°C", Color.parseColor("#FFB74D"), 160f),
        Series("Throttle%", Color.parseColor("#E8EEF5"), 100f)
    )

    private val history = series.associate { it.name to ArrayDeque<Float>() }.toMutableMap()
    private val maxPoints = 120

    private val gridPaint = Paint().apply { color = Color.parseColor("#223040"); strokeWidth = 1f; style = Paint.Style.STROKE }
    private val linePaint = Paint().apply { strokeWidth = 2.5f; style = Paint.Style.STROKE; isAntiAlias = true }
    private val textPaint = Paint().apply { color = Color.parseColor("#9AA7B4"); textSize = 22f; isAntiAlias = true }
    private val bgPaint = Paint().apply { color = Color.parseColor("#0C1014") }

    fun addSample(values: Map<String, Float>) {
        for (s in series) {
            val q = history.getOrPut(s.name) { ArrayDeque() }
            val v = values[s.name]
            q.addLast(v ?: (q.lastOrNull() ?: 0f))
            while (q.size > maxPoints) q.removeFirst()
        }
        invalidate()
    }

    fun clear() { history.values.forEach { it.clear() }; invalidate() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // grid
        for (i in 0..4) {
            val y = h * i / 4f
            canvas.drawLine(0f, y, w, y, gridPaint)
        }
        for (i in 0..6) {
            val x = w * i / 6f
            canvas.drawLine(x, 0f, x, h, gridPaint)
        }
        canvas.drawText("live (newest right)", 8f, 20f, textPaint)

        for (s in series) {
            val pts = history[s.name] ?: continue
            if (pts.size < 2) continue
            linePaint.color = s.color
            val path = Path()
            val maxV = maxOf(s.maxExpected, pts.maxOrNull() ?: s.maxExpected, 1f)
            pts.forEachIndexed { i, v ->
                val x = w * i / (maxPoints - 1).coerceAtLeast(1)
                val y = h - (v.coerceIn(0f, maxV) / maxV) * (h - 10f) - 5f
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, linePaint)
            // current value label
            val last = pts.lastOrNull()
            if (last != null) {
                val label = "${s.name}:${last.toInt()}"
                val idx = series.indexOf(s)
                textPaint.color = s.color
                canvas.drawText(label, 8f + idx * 150f, h - 6f, textPaint)
            }
        }
        textPaint.color = Color.parseColor("#9AA7B4")
    }
}
