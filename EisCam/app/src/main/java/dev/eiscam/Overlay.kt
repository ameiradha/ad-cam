package dev.eiscam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.TextureView
import android.view.View
import kotlin.math.abs

fun fitAr(ar: Float, w: Int, h: Int): Pair<Int, Int> {
    val mw = View.MeasureSpec.getSize(w)
    val mh = View.MeasureSpec.getSize(h)
    return if (mw > mh * ar) Pair((mh * ar).toInt(), mh) else Pair(mw, (mw / ar).toInt())
}

class AspectTextureView(ctx: Context) : TextureView(ctx) {
    var ar = 16f / 9f
    override fun onMeasure(w: Int, h: Int) {
        val (a, b) = fitAr(ar, w, h); setMeasuredDimension(a, b)
    }
}

class Overlay(ctx: Context) : View(ctx) {
    var ar = 16f / 9f
    var grid = false
    var level = false
    var hist = false
    var angle = 0f
    var bins = IntArray(32)
    private val line = Paint().apply { strokeWidth = 2f; style = Paint.Style.STROKE; color = Color.argb(170, 255, 255, 255) }
    private val fill = Paint().apply { style = Paint.Style.FILL; color = Color.argb(180, 255, 255, 255) }

    override fun onMeasure(w: Int, h: Int) {
        val (a, b) = fitAr(ar, w, h); setMeasuredDimension(a, b)
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (grid) for (i in 1..2) {
            cv.drawLine(w * i / 3, 0f, w * i / 3, h, line)
            cv.drawLine(0f, h * i / 3, w, h * i / 3, line)
        }
        if (level) {
            val p = Paint(line).apply { color = if (abs(angle) < 1f) Color.GREEN else Color.YELLOW; strokeWidth = 4f }
            cv.save(); cv.rotate(-angle, w / 2, h / 2); cv.drawLine(w * 0.3f, h / 2, w * 0.7f, h / 2, p); cv.restore()
        }
        if (hist) {
            val m = (bins.maxOrNull() ?: 1).coerceAtLeast(1)
            val bw = w * 0.25f / bins.size
            for (i in bins.indices) cv.drawRect(8f + i * bw, h - 8f - bins[i] * h * 0.2f / m, 8f + (i + 1) * bw - 1f, h - 8f, fill)
        }
    }
}
