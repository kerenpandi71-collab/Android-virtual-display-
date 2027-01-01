package com.kerenpandi.virtualdisplay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Lapisan gambar di atas layar HP mengambang: bezel tipis membulat,
 * punch-hole kamera kecil di tengah atas, dan tanda pegangan resize
 * di sudut kanan bawah. Murni gambar (tidak menerima sentuhan),
 * digambar Canvas sekali per layout — bukan per frame — jadi tidak
 * menambah beban komposisi selama sesi. Warna datar, aset vektor
 * buatan sendiri.
 */
class FloatingFrameOverlayView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.parseColor("#2E333B")
    }
    private val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
    }
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#1C2733")
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#A8AEC0")
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = dp(24f)
        val inset = dp(1f)
        canvas.drawRoundRect(
            RectF(inset, inset, w - inset, h - inset),
            radius, radius, bezelPaint,
        )
        // Punch-hole kamera: lingkaran hitam kecil + lensa di tengah.
        val cx = w / 2f
        val cy = dp(16f)
        canvas.drawCircle(cx, cy, dp(7f), holePaint)
        canvas.drawCircle(cx, cy, dp(3f), lensPaint)
        // Tanda pegangan resize sudut kanan bawah (dua garis diagonal).
        val hx = w - dp(10f)
        val hy = h - dp(10f)
        canvas.drawLine(hx - dp(12f), hy, hx, hy - dp(12f), handlePaint)
        canvas.drawLine(hx - dp(6f), hy, hx, hy - dp(6f), handlePaint)
    }
}
