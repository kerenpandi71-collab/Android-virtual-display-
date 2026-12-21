package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * Activity demo bawaan untuk membuktikan virtual display benar-benar hidup:
 * jam berjalan, animasi bergerak, dan info display tempat ia berjalan.
 * Kalau kamu melihat ini di pratinjau, virtual display-nya bekerja.
 */
class DemoActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var clockText: TextView
    private lateinit var dateText: TextView
    private var tapCount = 0
    private lateinit var tapText: TextView

    private val ticker = object : Runnable {
        override fun run() {
            val now = Date()
            clockText.text = SimpleDateFormat("HH:mm:ss", Locale("id", "ID")).format(now)
            dateText.text = SimpleDateFormat("EEEE, d MMMM yyyy", Locale("id", "ID")).format(now)
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val displayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId ?: -1
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.displayId
        }
        val metrics = resources.displayMetrics

        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.parseColor("#0B1E3A"),
                    Color.parseColor("#12325E"),
                    Color.parseColor("#1D4E89"),
                ),
            )
        }
        root.addView(OrbitView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        })

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        content.addView(label("HALO DARI VIRTUAL DISPLAY", 13f, Color.parseColor("#A8C7FA"), bold = true))
        clockText = label("--:--:--", 64f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        content.addView(clockText)
        dateText = label("", 16f, Color.parseColor("#C9D9F2"))
        content.addView(dateText)
        content.addView(label(
            "Display ID #$displayId  •  ${metrics.widthPixels} × ${metrics.heightPixels}  •  ${metrics.densityDpi} dpi",
            15f, Color.WHITE, bold = true,
        ).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#33FFFFFF"))
            }
            setPadding(dp(18), dp(9), dp(18), dp(9))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(22) }
        })
        tapText = label(
            "Sentuh pratinjau di aplikasi utama untuk menguji input Shizuku — ketukan di sini terhitung.",
            14f, Color.parseColor("#C9D9F2"),
        ).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(22) }
        }
        content.addView(tapText)
        content.addView(Button(this).apply {
            text = "Tutup Demo"
            textSize = 15f
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor("#0A2A57"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#A8C7FA"))
            }
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(dp(200), dp(52)).apply { topMargin = dp(26) }
            setOnClickListener { finish() }
        })
        root.addView(content)
        setContentView(root)

        root.setOnClickListener {
            tapCount++
            tapText.text = "Ketukan diterima di virtual display: $tapCount kali. Input Shizuku bekerja!"
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun label(s: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = sizeSp
            setTextColor(color)
            gravity = Gravity.CENTER
            includeFontPadding = false
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    /** Animasi lingkaran mengorbit sederhana sebagai bukti frame terus dirender. */
    private class OrbitView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val colors = intArrayOf(
            Color.parseColor("#A8C7FA"), Color.parseColor("#7BD88F"),
            Color.parseColor("#F2C572"), Color.parseColor("#F2B8B5"),
        )

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = minOf(width, height) * 0.34f
            val t = System.currentTimeMillis() / 1400.0
            for (i in colors.indices) {
                val angle = t + i * (Math.PI / 2)
                paint.color = colors[i]
                paint.alpha = 90
                canvas.drawCircle(
                    cx + (cos(angle) * radius).toFloat(),
                    cy + (sin(angle) * radius * 0.62).toFloat(),
                    minOf(width, height) * 0.045f,
                    paint,
                )
            }
            postInvalidateOnAnimation()
        }
    }
}
