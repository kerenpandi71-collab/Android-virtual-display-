package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Secondary home launcher: home khusus display sekunder
 * (kategori SECONDARY_HOME), berjalan DI DALAM virtual display.
 *
 * Ini launcher-nya layar virtual: grid ikon cepat + drawer semua aplikasi
 * (dengan pencarian) tinggal di sini, dan aplikasi dibuka DARI home ini
 * secara fullscreen (--windowingMode 1 via Shizuku) — bukan diluncurkan
 * satu-satu dari MainActivity. Peluncuran freeform dihindari karena task
 * freeform di virtual display non-trusted membuat SystemUI crash
 * (CaptionWindowDecoration NPE, terjadi di HyperOS v2.0.1).
 *
 * Catatan: sistem hanya meluncurkan secondary home secara otomatis di
 * virtual display milik sistem. Di virtual display buatan aplikasi/shell
 * ini, MainActivity yang meluncurkannya satu kali ke display tersebut.
 */
class SecondaryHomeActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var timeText: TextView
    private lateinit var dayText: TextView
    private lateinit var dateText: TextView
    private var ownDisplayId: Int = -1

    // Drawer semua aplikasi
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerSearch: EditText
    private lateinit var drawerList: ListView
    private lateinit var drawerLoading: TextView
    private var drawerAdapter: AppAdapter? = null
    private var drawerLoaded = false

    companion object {
        const val EXTRA_OPEN_DRAWER = "open_drawer"
    }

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
        // Siapkan proses privileged agar aplikasi bisa dibuka fullscreen.
        ShizukuShell.ensureBound(this)
        if (intent?.getBooleanExtra(EXTRA_OPEN_DRAWER, false) == true) {
            openDrawer()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        ownDisplayId = currentDisplayId()
        if (intent?.getBooleanExtra(EXTRA_OPEN_DRAWER, false) == true) {
            openDrawer()
        } else {
            closeDrawer()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::drawerPanel.isInitialized && drawerPanel.visibility == View.VISIBLE) {
            closeDrawer()
        }
        // Di home, Back tidak keluar ke mana-mana (perilaku launcher).
    }

    private fun currentDisplayId(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId ?: -1
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.displayId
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
        root.addView(agendaRow("Semua aplikasi di layar ini", "2") { openDrawer() })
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

        val allApps = label("Semua Aplikasi  ›", 15.5f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#E5484D"))
            }
            setPadding(dp(20), dp(13), dp(20), dp(13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(18) }
            setOnClickListener { openDrawer() }
        }
        root.addView(allApps)

        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
        })
        root.addView(label(
            "Tekan Home di bar navigasi untuk kembali ke sini. " +
                "Aplikasi dibuka fullscreen dari home ini.",
            12f, Color.parseColor("#8E949E"),
        ).apply { setLineSpacing(0f, 1.35f) })

        val homeScroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFillViewport = true
            addView(root)
        }
        drawerPanel = buildDrawer()
        return FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(
                homeScroll,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            addView(
                drawerPanel,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }

    // ------------------------------------------------------------- Drawer

    private fun buildDrawer(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(22), dp(20), dp(22), dp(16))
            visibility = View.GONE
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("Semua Aplikasi", 24f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            )
        })
        header.addView(label("Tutup ✕", 14f, Color.parseColor("#E5484D"), bold = true).apply {
            isClickable = true
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { closeDrawer() }
        })
        panel.addView(header)

        drawerSearch = EditText(this).apply {
            hint = "Cari aplikasi… (ketik pakai keyboard di bawah)"
            setHintTextColor(Color.parseColor("#8E949E"))
            setTextColor(Color.WHITE)
            textSize = 15f
            isSingleLine = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#16181C"))
                setStroke(dp(1), Color.parseColor("#2E333B"))
            }
            setPadding(dp(18), dp(12), dp(18), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    drawerAdapter?.filter(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        panel.addView(drawerSearch)

        drawerLoading = label(
            "Memuat daftar aplikasi…", 14f, Color.parseColor("#8E949E"),
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, dp(28))
        }
        panel.addView(drawerLoading)

        drawerList = ListView(this).apply {
            divider = null
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            ).apply { topMargin = dp(8) }
            setOnItemClickListener { _, _, position, _ ->
                val app = drawerAdapter?.getItem(position) ?: return@setOnItemClickListener
                closeDrawer()
                launchComponentFullscreen(
                    ComponentName(app.packageName, app.activityName), app.label,
                )
            }
        }
        panel.addView(drawerList)
        return panel
    }

    private fun openDrawer() {
        if (!::drawerPanel.isInitialized) return
        drawerPanel.visibility = View.VISIBLE
        drawerSearch.requestFocus()
        if (!drawerLoaded) {
            drawerLoaded = true
            Thread {
                val apps = loadLaunchableApps()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val adapter = AppAdapter(apps)
                    drawerAdapter = adapter
                    drawerList.adapter = adapter
                    drawerLoading.visibility = View.GONE
                    drawerList.visibility = View.VISIBLE
                    adapter.filter(drawerSearch.text?.toString().orEmpty())
                }
            }.start()
        }
    }

    private fun closeDrawer() {
        if (::drawerPanel.isInitialized) drawerPanel.visibility = View.GONE
    }

    private data class AppEntry(
        val label: String,
        val packageName: String,
        val activityName: String,
        val icon: Drawable,
    )

    private fun loadLaunchableApps(): List<AppEntry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map {
                AppEntry(
                    label = it.loadLabel(packageManager).toString(),
                    packageName = it.activityInfo.packageName,
                    activityName = it.activityInfo.name,
                    icon = it.loadIcon(packageManager),
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private inner class AppAdapter(private val all: List<AppEntry>) : BaseAdapter() {
        private var shown: List<AppEntry> = all

        fun filter(query: String) {
            val q = query.trim().lowercase()
            shown = if (q.isEmpty()) all else all.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
            notifyDataSetChanged()
        }

        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): AppEntry = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val app = shown[position]
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@SecondaryHomeActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(10), dp(6), dp(10))
                addView(ImageView(this@SecondaryHomeActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                    tag = "icon"
                })
                val texts = LinearLayout(this@SecondaryHomeActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
                    ).apply { marginStart = dp(14) }
                    addView(label("", 15f, Color.WHITE, bold = true).apply { tag = "label" })
                    addView(
                        label("", 12f, Color.parseColor("#8E949E")).apply { tag = "pkg" },
                    )
                }
                addView(texts)
            }
            (row.findViewWithTag<View>("icon") as ImageView).setImageDrawable(app.icon)
            (row.findViewWithTag<View>("label") as TextView).text = app.label
            (row.findViewWithTag<View>("pkg") as TextView).text = app.packageName
            return row
        }
    }

    private fun agendaRow(title: String, badge: String, onClick: (() -> Unit)? = null): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(13) }
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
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
        launchComponentFullscreen(
            ComponentName(resolved.activityInfo.packageName, resolved.activityInfo.name),
            label,
        )
    }

    /**
     * Buka aplikasi dari secondary home ini, selalu fullscreen
     * (windowingMode 1) di display yang sama. Freeform sengaja dihindari:
     * task freeform di virtual display membuat SystemUI crash di HyperOS.
     * Jalur utama lewat Shizuku; tanpa Shizuku dicoba startActivity biasa
     * (kemungkinan ditolak sistem untuk aplikasi pihak ketiga).
     */
    private fun launchComponentFullscreen(component: ComponentName, label: String) {
        val displayId = ownDisplayId
        if (!ShizukuShell.isReady()) {
            ShizukuShell.ensureBound(this) { ok ->
                runOnUiThread {
                    if (ok) {
                        launchComponentFullscreen(component, label)
                    } else {
                        launchDirectFullscreen(component, label)
                    }
                }
            }
            return
        }
        ShizukuShell.run(
            arrayOf(
                "am", "start",
                "--display", displayId.toString(),
                "--windowingMode", "1",
                "-a", Intent.ACTION_MAIN,
                "-c", Intent.CATEGORY_LAUNCHER,
                "-f", "0x10200000", // NEW_TASK | RESET_TASK_IF_NEEDED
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

    private fun launchDirectFullscreen(component: ComponentName, label: String) {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(component)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(ownDisplayId)
        try {
            // setLaunchWindowingMode tersembunyi dari SDK; coba refleksi,
            // abaikan bila ditolak (task tetap mengikuti display ini).
            val method = ActivityOptions::class.java
                .getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
            method.invoke(options, 1) // WINDOWING_MODE_FULLSCREEN
        } catch (e: Throwable) {
            // Abaikan: jalur Shizuku adalah jalur utama fullscreen.
        }
        try {
            startActivity(intent, options.toBundle())
        } catch (e: Exception) {
            toast(
                "Tidak bisa membuka $label tanpa Shizuku " +
                    "(${e.javaClass.simpleName}). Beri izin Shizuku dulu bro.",
            )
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
