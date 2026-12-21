package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Home bawaan yang berjalan di virtual display, meniru bahasa desain
 * Minimal OS: latar hitam pekat, tipografi putih besar (hari + tanggal
 * asli), aksen merah kecil, daftar agenda ringkas, dan grid ikon garis
 * minimal. Ikon membuka aplikasi terkait ke display yang sama via Shizuku
 * bila tersedia.
 */
class DemoActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var timeText: TextView
    private lateinit var dayText: TextView
    private lateinit var dateText: TextView
    private var ownDisplayId: Int = -1

    private val ticker = object : Runnable {
        override fun run() {
            val now = Date()
            val locale = Locale("id", "ID")
            timeText.text = SimpleDateFormat("HH:mm", locale).format(now)
            dayText.text = SimpleDateFormat("EEEE", locale).format(now)
                .replaceFirstChar { it.uppercase(locale) }
            dateText.text = SimpleDateFormat("d MMMM yyyy", locale).format(now)
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ownDisplayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId ?: -1
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.displayId
        }
        setContentView(buildUi())
        // Siapkan proses privileged agar ikon grid bisa meluncurkan aplikasi.
        ShizukuShell.ensureBound(this)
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

    private fun label(
        s: String, sizeSp: Float, color: Int = Color.WHITE, bold: Boolean = false,
    ): TextView = TextView(this).apply {
        text = s
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(26), dp(20), dp(26), dp(24))
        }

        // Baris status kecil: jam + info display
        val statusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        timeText = label("--:--", 13f, Color.parseColor("#C9CDD4"), bold = true)
        statusRow.addView(timeText)
        statusRow.addView(label(
            "  •  Display #$ownDisplayId",
            13f, Color.parseColor("#8E949E"),
        ))
        statusRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        statusRow.addView(label("VIRTUAL DISPLAY", 11f, Color.parseColor("#8E949E"), bold = true))
        root.addView(statusRow)

        // Hari besar + tanggal + aksen merah
        dayText = label("", 44f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(22) }
        }
        root.addView(dayText)
        dateText = label("", 17f, Color.parseColor("#C9CDD4")).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) }
        }
        root.addView(dateText)

        val accentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        accentRow.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E5484D"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9))
        })
        accentRow.addView(label(
            "  Layar virtual aktif",
            13.5f, Color.parseColor("#C9CDD4"),
        ))
        root.addView(accentRow)

        // Pemisah titik-titik
        root.addView(DottedDivider(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(18),
            ).apply { topMargin = dp(14) }
        })

        // Agenda ringkas
        root.addView(agendaRow("Siapkan Shizuku & beri izin", "1"))
        root.addView(agendaRow("Pilih aplikasi untuk layar ini", "2"))
        root.addView(agendaRow("Ketik dengan keyboard BlackBerry", "3"))

        // Grid ikon
        val grid = GridLayout(this).apply {
            columnCount = 4
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(26) }
        }
        val items = listOf(
            Triple(LineIconView.Kind.NOTE, "Catatan", ::openNotes),
            Triple(LineIconView.Kind.CALENDAR, "Kalender", ::openCalendar),
            Triple(LineIconView.Kind.CLOCK, "Jam", ::openClock),
            Triple(LineIconView.Kind.TASKS, "Tugas", ::openTasks),
            Triple(LineIconView.Kind.PHONE, "Telepon", ::openPhone),
            Triple(LineIconView.Kind.MESSAGE, "Pesan", ::openMessages),
            Triple(LineIconView.Kind.CAMERA, "Kamera", ::openCamera),
            Triple(LineIconView.Kind.MEMO, "Memo", ::openMemo),
        )
        items.forEach { (kind, name, action) ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(12), 0, dp(12))
                isClickable = true
                isFocusable = true
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                }
                setOnClickListener { action() }
            }
            cell.addView(LineIconView(this, kind).apply {
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            })
            cell.addView(label(name, 12.5f, Color.parseColor("#E6E8EC")).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(7) }
            })
            grid.addView(cell)
        }
        root.addView(grid)

        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
        })
        root.addView(label(
            "Tekan Back di bar navigasi untuk kembali. " +
                "Resolusi layar ini mengikuti area pratinjau di HP-mu.",
            12f, Color.parseColor("#8E949E"),
        ).apply { setLineSpacing(0f, 1.35f) })

        return ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFillViewport = true
            addView(root)
        }
    }

    private fun agendaRow(title: String, badge: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(13) }
        }
        row.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(Color.parseColor("#E5484D"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(4), dp(20))
        })
        row.addView(label(title, 15.5f, Color.WHITE).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(14); marginEnd = dp(10) }
        })
        row.addView(label(badge, 12f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E5484D"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
        })
        row.addView(label("  ›", 16f, Color.parseColor("#8E949E")))
        return row
    }

    // ------------------------------------------------- Meluncurkan aplikasi

    private fun launchIntentOnThisDisplay(intent: Intent, label: String) {
        val resolved = packageManager.queryIntentActivities(intent, 0)
            .firstOrNull { it.activityInfo.packageName != packageName }
        if (resolved == null) {
            toast("Tidak ada aplikasi $label yang ditemukan di HP ini.")
            return
        }
        val component = ComponentName(
            resolved.activityInfo.packageName, resolved.activityInfo.name,
        )
        if (!ShizukuShell.isReady()) {
            ShizukuShell.ensureBound(this) { ok ->
                runOnUiThread {
                    if (ok) launchIntentOnThisDisplay(intent, label)
                    else toast("Shizuku belum siap — beri izin dulu di aplikasi utama.")
                }
            }
            return
        }
        ShizukuShell.run(
            arrayOf(
                "am", "start", "--display", ownDisplayId.toString(),
                "-n", "${component.packageName}/${component.className}",
            ),
        ) { result ->
            runOnUiThread {
                if (!result.startsWith("exit=0")) {
                    toast("Gagal membuka $label: ${result.substringAfter('\n').take(120)}")
                }
            }
        }
    }

    private fun openNotes() = launchIntentOnThisDisplay(
        Intent("android.intent.action.CREATE_NOTE"),
        "Catatan",
    )

    private fun openCalendar() = launchIntentOnThisDisplay(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR),
        "Kalender",
    )

    private fun openClock() = launchIntentOnThisDisplay(
        Intent(AlarmClock.ACTION_SHOW_ALARMS),
        "Jam",
    )

    private fun openTasks() = launchIntentOnThisDisplay(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR),
        "Tugas",
    )

    private fun openPhone() = launchIntentOnThisDisplay(
        Intent(Intent.ACTION_DIAL),
        "Telepon",
    )

    private fun openMessages() = launchIntentOnThisDisplay(
        Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
        "Pesan",
    )

    private fun openCamera() = launchIntentOnThisDisplay(
        Intent(MediaStore.ACTION_IMAGE_CAPTURE),
        "Kamera",
    )

    private fun openMemo() = launchIntentOnThisDisplay(
        Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION),
        "Memo",
    )

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    /** Pemisah garis titik-titik putih seperti referensi Minimal OS. */
    private class DottedDivider(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cy = height / 2f
            val step = 14f * resources.displayMetrics.density
            var x = step / 2
            while (x < width) {
                canvas.drawCircle(x, cy, 2.2f * resources.displayMetrics.density, paint)
                x += step
            }
        }
    }

    /** Ikon garis putih minimal yang digambar dengan Canvas. */
    private class LineIconView(context: Context, private val kind: Kind) : View(context) {
        enum class Kind { NOTE, CALENDAR, CLOCK, TASKS, PHONE, MESSAGE, CAMERA, MEMO }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val u = w / 30f // satuan desain 30x30
            fun x(v: Float) = v * u
            fun y(v: Float) = v * (h / 30f)
            when (kind) {
                Kind.NOTE -> {
                    canvas.drawRoundRect(RectF(x(7f), y(4f), x(23f), y(26f)), x(2f), x(2f), paint)
                    canvas.drawLine(x(11f), y(11f), x(19f), y(11f), paint)
                    canvas.drawLine(x(11f), y(16f), x(19f), y(16f), paint)
                    canvas.drawLine(x(11f), y(21f), x(16f), y(21f), paint)
                }
                Kind.CALENDAR -> {
                    canvas.drawRoundRect(RectF(x(5f), y(7f), x(25f), y(25f)), x(2f), x(2f), paint)
                    canvas.drawLine(x(5f), y(13f), x(25f), y(13f), paint)
                    canvas.drawLine(x(10f), y(4f), x(10f), y(9f), paint)
                    canvas.drawLine(x(20f), y(4f), x(20f), y(9f), paint)
                    canvas.drawCircle(x(15f), y(19f), x(1.6f), fillPaint)
                }
                Kind.CLOCK -> {
                    canvas.drawCircle(x(15f), y(15f), x(10f), paint)
                    canvas.drawLine(x(15f), y(15f), x(15f), y(9f), paint)
                    canvas.drawLine(x(15f), y(15f), x(19f), y(17f), paint)
                }
                Kind.TASKS -> {
                    listOf(9f, 15f, 21f).forEach { yy ->
                        canvas.drawLine(x(13f), y(yy), x(24f), y(yy), paint)
                    }
                    canvas.drawLine(x(6f), y(9f), x(8f), y(11f), paint)
                    canvas.drawLine(x(8f), y(11f), x(11f), y(6f), paint)
                    canvas.drawCircle(x(8f), y(15f), x(1.6f), fillPaint)
                    canvas.drawCircle(x(8f), y(21f), x(1.6f), fillPaint)
                }
                Kind.PHONE -> {
                    val path = android.graphics.Path().apply {
                        moveTo(x(8f), y(5f))
                        lineTo(x(12f), y(5f)); lineTo(x(14f), y(11f)); lineTo(x(11f), y(14f))
                        quadTo(x(13f), y(19f), x(18f), y(21f))
                        lineTo(x(21f), y(18f)); lineTo(x(25f), y(20f)); lineTo(x(25f), y(24f))
                        quadTo(x(15f), y(26f), x(9f), y(20f))
                        quadTo(x(5f), y(15f), x(8f), y(5f))
                        close()
                    }
                    canvas.drawPath(path, paint)
                }
                Kind.MESSAGE -> {
                    canvas.drawRoundRect(RectF(x(5f), y(6f), x(25f), y(21f)), x(3f), x(3f), paint)
                    val tail = android.graphics.Path().apply {
                        moveTo(x(10f), y(21f)); lineTo(x(10f), y(26f)); lineTo(x(16f), y(21f))
                    }
                    canvas.drawPath(tail, paint)
                    canvas.drawCircle(x(11f), y(13.5f), x(1.5f), fillPaint)
                    canvas.drawCircle(x(15f), y(13.5f), x(1.5f), fillPaint)
                    canvas.drawCircle(x(19f), y(13.5f), x(1.5f), fillPaint)
                }
                Kind.CAMERA -> {
                    canvas.drawRoundRect(RectF(x(4f), y(9f), x(26f), y(24f)), x(2f), x(2f), paint)
                    canvas.drawLine(x(10f), y(9f), x(12f), y(5f), paint)
                    canvas.drawLine(x(12f), y(5f), x(18f), y(5f), paint)
                    canvas.drawLine(x(18f), y(5f), x(20f), y(9f), paint)
                    canvas.drawCircle(x(15f), y(16.5f), x(4.5f), paint)
                }
                Kind.MEMO -> {
                    canvas.drawRoundRect(RectF(x(12f), y(4f), x(18f), y(17f)), x(3f), x(3f), paint)
                    val arc = android.graphics.Path().apply {
                        moveTo(x(8f), y(14f))
                        quadTo(x(8f), y(22f), x(15f), y(22f))
                        quadTo(x(22f), y(22f), x(22f), y(14f))
                    }
                    canvas.drawPath(arc, paint)
                    canvas.drawLine(x(15f), y(22f), x(15f), y(26f), paint)
                }
            }
        }
    }
}
