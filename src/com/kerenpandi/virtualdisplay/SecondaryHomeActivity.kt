package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Desktop Windows buatan kita (v3.0.0) — home layar virtual gaya
 * Windows: wallpaper pengguna tembus di belakang, ikon aplikasi di
 * desktop, taskbar bawah (tombol Start, aplikasi berjalan + indikator,
 * jam/tanggal), menu Start (cari + semua aplikasi + matikan desktop).
 *
 * Aplikasi dibuka sebagai jendela FREEFORM bawaan Android di dalam VD
 * (windowingMode 5 + launch bounds cascade lewat proses privileged
 * Shizuku): jendela bisa digeser/diubah ukuran oleh sistem, dan
 * caption bar + minimize/maximize/close adalah dekorasi sistem
 * (WMShell), BUKAN gambar kita — batas platform dinyatakan jujur.
 * Sejarah: caption freeform pernah crash SystemUI ROM di VD trusted
 * lama (v2.0.1); di overlay display decorated sekarang freeform +
 * minimize terbukti berfungsi, jadi jalur ini dipakai dengan guard
 * yang ada dan kegagalan dicatat di log diagnosis.
 *
 * Pencarian menu Start memakai [DrawerBridge] dari keyboard
 * BlackBerry (tanpa EditText/IME sistem). Ikon di-cache bitmap
 * ukuran tampil; tidak ada blur live.
 */
class SecondaryHomeActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var ownDisplayId: Int = -1
    private var lastMinuteStamp = -1L
    private var cascadeStep = 0
    private var freeformMode = true

    private lateinit var clockText: TextView
    private lateinit var dateText: TextView
    private lateinit var taskbarApps: LinearLayout
    private lateinit var startPanel: LinearLayout
    private lateinit var startSearchText: TextView
    private lateinit var startList: LinearLayout
    private lateinit var startLoading: TextView
    private lateinit var desktopGrid: GridView
    private lateinit var desktopLoading: TextView
    private var apps: List<AppEntry> = emptyList()
    private var appsLoaded = false
    private val startRows = mutableMapOf<String, View>()
    private val running = LinkedHashMap<String, RunningApp>()

    companion object {
        const val EXTRA_OPEN_DRAWER = "open_drawer"
        private val iconCache = HashMap<String, Bitmap>()
        /** Aplikasi yang dibuka dari desktop ini (bertahan antar-resume). */
        private val launchedApps = LinkedHashMap<String, RunningApp>()
    }

    private data class AppEntry(
        val label: String,
        val packageName: String,
        val activityName: String,
        val icon: Bitmap?,
    )

    private data class RunningApp(
        val label: String,
        val packageName: String,
        val activityName: String,
        val icon: Bitmap?,
        var taskId: Int = -1,
    )

    private val ticker = object : Runnable {
        override fun run() {
            updateClock()
            val now = Calendar.getInstance()
            val msToNextMinute = 60_000L -
                (now.get(Calendar.SECOND) * 1000L + now.get(Calendar.MILLISECOND)) + 60L
            handler.postDelayed(this, msToNextMinute)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        ownDisplayId = currentDisplayId()
        DrawerBridge.homeDisplayId = ownDisplayId
        running.putAll(launchedApps)
        setContentView(buildUi())
        DrawerBridge.onQueryChanged = { q -> runOnUiThread { applyQuery(q) } }
        DrawerBridge.onEnter = { runOnUiThread { launchFirstResult() } }
        ShizukuShell.ensureBound(this)
        hideSystemIme()
        loadApps()
        if (intent?.getBooleanExtra(EXTRA_OPEN_DRAWER, false) == true) openStart()
        refreshRunning()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        ownDisplayId = currentDisplayId()
        DrawerBridge.homeDisplayId = ownDisplayId
        hideSystemIme()
        if (intent?.getBooleanExtra(EXTRA_OPEN_DRAWER, false) == true) openStart()
        else closeStart()
        refreshRunning()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::startPanel.isInitialized && startPanel.visibility == View.VISIBLE) {
            closeStart()
        }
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
        ownDisplayId = currentDisplayId()
        DrawerBridge.homeDisplayId = ownDisplayId
        hideSystemIme()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        refreshRunning()
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onDestroy() {
        if (DrawerBridge.homeDisplayId == ownDisplayId) {
            DrawerBridge.homeDisplayId = -1
        }
        DrawerBridge.updateDrawerOpen(false)
        DrawerBridge.onQueryChanged = null
        DrawerBridge.onEnter = null
        super.onDestroy()
    }

    private fun hideSystemIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.hide(WindowInsets.Type.ime())
            }
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        } catch (e: Throwable) {
            // IME tidak tampil adalah keadaan normal di desktop ini.
        }
    }

    private fun updateClock() {
        val now = Date()
        val minuteStamp = now.time / 60_000L
        if (minuteStamp == lastMinuteStamp) return
        lastMinuteStamp = minuteStamp
        val locale = Locale("id", "ID")
        if (::clockText.isInitialized) {
            clockText.text = SimpleDateFormat("HH:mm", locale).format(now)
        }
        if (::dateText.isInitialized) {
            dateText.text = SimpleDateFormat("dd/MM/yyyy", locale).format(now)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun label(
        s: String, sizeSp: Float, color: Int = Color.WHITE, bold: Boolean = false,
    ): TextView = TextView(this).apply {
        text = s
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        isFocusable = false
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun rounded(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (stroke != null) setStroke(dp(1), stroke)
        }

    // ------------------------------------------------------------------- UI

    private fun buildUi(): View {
        // Wallpaper pengguna tembus; lapisan gelap tipis agar ikon terbaca.
        val desktop = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#59000000"),
                    Color.parseColor("#8C000000"),
                ),
            )
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(2))
        }
        header.addView(label("⊞  Desktop", 15f, Color.WHITE, bold = true).apply {
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        })
        header.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        header.addView(label("Display #$ownDisplayId", 11f, Color.parseColor("#D6DAE1")).apply {
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        })
        desktop.addView(header)

        desktopLoading = label("Memuat aplikasi…", 13f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            setPadding(0, dp(24), 0, dp(24))
        }
        desktop.addView(desktopLoading)

        desktopGrid = GridView(this).apply {
            numColumns = 4
            horizontalSpacing = dp(4)
            verticalSpacing = dp(6)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
            setPadding(dp(10), dp(6), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            setOnItemClickListener { _, _, position, _ ->
                val app = (adapter as? AppAdapter)?.getItem(position)
                    ?: return@setOnItemClickListener
                launchApp(app)
            }
            setOnItemLongClickListener { _, _, position, _ ->
                val app = (adapter as? AppAdapter)?.getItem(position)
                    ?: return@setOnItemLongClickListener false
                showWindowMenu(
                    RunningApp(app.label, app.packageName, app.activityName, app.icon),
                )
                true
            }
        }
        desktop.addView(desktopGrid)
        desktop.addView(taskbar())

        startPanel = buildStartPanel()
        return FrameLayout(this).apply {
            addView(desktop, FrameLayout.LayoutParams(-1, -1))
            addView(
                startPanel,
                FrameLayout.LayoutParams(
                    (resources.displayMetrics.widthPixels * 0.92f).toInt(),
                    (resources.displayMetrics.heightPixels * 0.72f).toInt(),
                    Gravity.BOTTOM or Gravity.START,
                ).apply {
                    leftMargin = dp(8)
                    bottomMargin = dp(52)
                },
            )
        }
    }

    /** Taskbar bawah ala Windows: Start, aplikasi berjalan, jam/tanggal. */
    private fun taskbar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#E61B1E24"))
            setPadding(dp(6), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(-1, dp(46))
        }
        val startButton = label("⊞", 22f, Color.parseColor("#4CC2FF"), bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            background = rounded(Color.parseColor("#2A2E35"), 8)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(38))
            setOnClickListener {
                if (startPanel.visibility == View.VISIBLE) closeStart() else openStart()
            }
        }
        bar.addView(startButton)

        taskbarApps = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
        }
        bar.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
            addView(taskbarApps)
        })

        val clockBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        clockText = label("--:--", 12.5f, Color.WHITE, bold = true).apply {
            gravity = Gravity.END
        }
        dateText = label("", 10f, Color.parseColor("#B9BFC9")).apply {
            gravity = Gravity.END
        }
        clockBox.addView(clockText)
        clockBox.addView(dateText)
        bar.addView(clockBox)
        rebuildTaskbar()
        return bar
    }

    private fun rebuildTaskbar() {
        if (!::taskbarApps.isInitialized) return
        taskbarApps.removeAllViews()
        for (app in running.values) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                background = rounded(Color.parseColor("#2A2E35"), 8)
                setPadding(dp(8), dp(4), dp(8), dp(2))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(38),
                ).apply { marginEnd = dp(6) }
                setOnClickListener { bringToFront(app) }
                setOnLongClickListener { showWindowMenu(app); true }
            }
            val icon = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                scaleType = ImageView.ScaleType.FIT_CENTER
                if (app.icon != null) setImageBitmap(app.icon)
            }
            cell.addView(icon)
            // Indikator aplikasi berjalan ala Windows.
            cell.addView(View(this).apply {
                background = rounded(Color.parseColor("#4CC2FF"), 2)
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(3)).apply {
                    topMargin = dp(2)
                }
            })
            taskbarApps.addView(cell)
        }
    }

    /** Menu Start: cari, semua aplikasi, mode jendela, matikan desktop. */
    private fun buildStartPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.parseColor("#F21E2128"), 14, Color.parseColor("#3A3F47"))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
        }
        panel.addView(label("Start", 17f, Color.WHITE, bold = true))
        startSearchText = label("", 13.5f, Color.WHITE).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = rounded(Color.parseColor("#14161A"), 999, Color.parseColor("#3A3F47"))
            setPadding(dp(14), dp(9), dp(14), dp(9))
            layoutParams = LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        panel.addView(startSearchText)
        panel.addView(label(
            "Ketik pakai keyboard BlackBerry · Enter membuka hasil pertama",
            10.5f, DIM,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6) }
        })

        startLoading = label("Memuat aplikasi…", 13f, DIM).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(20))
        }
        panel.addView(startLoading)
        startList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f).apply {
                topMargin = dp(8)
            }
            addView(startList)
        })

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        val modeButton = label("", 12f, Color.WHITE, bold = true).apply {
            isClickable = true
            background = rounded(Color.parseColor("#2A2E35"), 8)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setOnClickListener {
                freeformMode = !freeformMode
                text = modeLabel()
                toast(
                    if (freeformMode) "Aplikasi dibuka sebagai jendela (freeform)."
                    else "Aplikasi dibuka layar penuh.",
                )
            }
        }
        modeButton.text = modeLabel()
        footer.addView(modeButton)
        footer.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        footer.addView(label("⏻  Matikan desktop", 12f, Color.parseColor("#FF6B6B"), bold = true).apply {
            isClickable = true
            background = rounded(Color.parseColor("#2A2E35"), 8)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setOnClickListener {
                closeStart()
                DiagLog.append("Desktop Windows: matikan desktop dari menu Start.")
                OverlayBridge.handler?.stopOverlay()
                finish()
            }
        })
        panel.addView(footer)
        applyQuery(DrawerBridge.query)
        return panel
    }

    private fun modeLabel(): String =
        if (freeformMode) "▢ Mode jendela" else "⛶ Mode layar penuh"

    private fun openStart() {
        if (!::startPanel.isInitialized) return
        hideSystemIme()
        startPanel.visibility = View.VISIBLE
        DrawerBridge.updateDrawerOpen(true)
        applyQuery(DrawerBridge.query)
    }

    private fun closeStart() {
        DrawerBridge.updateDrawerOpen(false)
        if (::startPanel.isInitialized) startPanel.visibility = View.GONE
    }

    private fun applyQuery(query: String) {
        if (::startSearchText.isInitialized) {
            startSearchText.text = if (query.isEmpty()) "⌕  Cari aplikasi…" else "⌕  $query▌"
            startSearchText.setTextColor(if (query.isEmpty()) DIM else Color.WHITE)
        }
        val q = query.trim().lowercase()
        for (app in apps) {
            val row = startRows[app.packageName] ?: continue
            row.visibility = if (
                q.isEmpty() || app.label.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q)
            ) View.VISIBLE else View.GONE
        }
    }

    private fun launchFirstResult() {
        val q = DrawerBridge.query.trim().lowercase()
        val app = apps.firstOrNull {
            q.isEmpty() || it.label.lowercase().contains(q) ||
                it.packageName.lowercase().contains(q)
        } ?: return
        closeStart()
        launchApp(app)
    }

    // ------------------------------------------------------------- Aplikasi

    private fun loadApps() {
        if (appsLoaded) return
        appsLoaded = true
        Thread {
            val loaded = loadLaunchableApps()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                apps = loaded
                desktopGrid.adapter = AppAdapter(loaded)
                desktopLoading.visibility = View.GONE
                desktopGrid.visibility = View.VISIBLE
                buildStartRows()
                startLoading.visibility = View.GONE
                applyQuery(DrawerBridge.query)
                // Ikon aplikasi berjalan yang belum punya ikon dilengkapi.
                var changed = false
                for (app in running.values) {
                    val match = loaded.firstOrNull { it.packageName == app.packageName }
                    if (match != null && app.icon == null && match.icon != null) {
                        running[app.packageName] = app.copy(icon = match.icon)
                        changed = true
                    }
                }
                if (changed) rebuildTaskbar()
            }
        }.start()
    }

    private fun buildStartRows() {
        startList.removeAllViews()
        startRows.clear()
        for (app in apps) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setPadding(dp(8), dp(7), dp(8), dp(7))
                setOnClickListener {
                    closeStart()
                    launchApp(app)
                }
                setOnLongClickListener {
                    showWindowMenu(
                        RunningApp(app.label, app.packageName, app.activityName, app.icon),
                    )
                    true
                }
            }
            row.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
                scaleType = ImageView.ScaleType.FIT_CENTER
                if (app.icon != null) setImageBitmap(app.icon)
            })
            row.addView(label(app.label, 13.5f, Color.parseColor("#E6E8EC")).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(12) }
            })
            startRows[app.packageName] = row
            startList.addView(row)
        }
    }

    private fun loadLaunchableApps(): List<AppEntry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val sizePx = dp(44)
        return packageManager.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map { info ->
                val key = info.activityInfo.packageName + "/" + info.activityInfo.name
                AppEntry(
                    label = info.loadLabel(packageManager).toString(),
                    packageName = info.activityInfo.packageName,
                    activityName = info.activityInfo.name,
                    icon = iconBitmap(key, sizePx) { info.loadIcon(packageManager) },
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private fun iconBitmap(cacheKey: String, sizePx: Int, loader: () -> Drawable): Bitmap? {
        synchronized(iconCache) { iconCache[cacheKey]?.let { return it } }
        return try {
            val drawable = loader()
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            synchronized(iconCache) { iconCache[cacheKey] = bitmap }
            bitmap
        } catch (e: Throwable) {
            null
        }
    }

    private inner class AppAdapter(private val all: List<AppEntry>) : BaseAdapter() {
        override fun getCount(): Int = all.size
        override fun getItem(position: Int): AppEntry = all[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val app = all[position]
            val cell: LinearLayout
            val holder: Holder
            if (convertView == null) {
                val icon = ImageView(this@SecondaryHomeActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                val text = label("", 10.5f, Color.WHITE).apply {
                    gravity = Gravity.CENTER
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setShadowLayer(4f, 0f, 1f, Color.BLACK)
                    layoutParams = LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { topMargin = dp(4) }
                }
                cell = LinearLayout(this@SecondaryHomeActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(2), dp(7), dp(2), dp(6))
                    addView(icon)
                    addView(text)
                }
                holder = Holder(icon, text)
                cell.tag = holder
            } else {
                cell = convertView as LinearLayout
                holder = cell.tag as Holder
            }
            if (app.icon != null) holder.icon.setImageBitmap(app.icon)
            else holder.icon.setImageDrawable(null)
            holder.label.text = app.label
            return cell
        }
    }

    // ------------------------------------------------- Jendela aplikasi

    /** Bounds cascade ala Windows: jendela berikutnya bergeser. */
    private fun cascadeBounds(): Rect {
        val metrics = resources.displayMetrics
        val w = (metrics.widthPixels * 0.88f).toInt()
        val h = (metrics.heightPixels * 0.66f).toInt()
        val step = dp(22)
        val maxLeft = (metrics.widthPixels - w).coerceAtLeast(0)
        val maxTop = (metrics.heightPixels - dp(46) - h).coerceAtLeast(0)
        val offset = (cascadeStep % 4) * step
        cascadeStep++
        val left = offset.coerceAtMost(maxLeft)
        val top = (dp(18) + offset).coerceAtMost(maxTop)
        return Rect(left, top, left + w, top + h)
    }

    private fun launchApp(app: AppEntry) {
        val runningApp = RunningApp(app.label, app.packageName, app.activityName, app.icon)
        running[app.packageName] = runningApp
        launchedApps[app.packageName] = runningApp
        rebuildTaskbar()
        launchWindow(runningApp, if (freeformMode) 5 else 1)
    }

    private fun bringToFront(app: RunningApp) {
        launchWindow(app, if (freeformMode) 5 else 1)
    }

    private fun launchWindow(app: RunningApp, windowingMode: Int) {
        val bounds = cascadeBounds()
        DiagLog.append(
            "Desktop Windows: buka ${app.label} mode=" +
                (if (windowingMode == 5) "freeform" else "fullscreen") +
                " bounds=${bounds.left},${bounds.top}-${bounds.right},${bounds.bottom}" +
                " display=#$ownDisplayId",
        )
        if (!ShizukuShell.isReady()) {
            ShizukuShell.ensureBound(this) { ok ->
                runOnUiThread {
                    if (ok) launchWindow(app, windowingMode)
                    else launchViaShell(app, windowingMode)
                }
            }
            return
        }
        ShizukuShell.launchWindow(
            app.packageName, app.activityName, ownDisplayId, windowingMode,
            bounds.left, bounds.top, bounds.right, bounds.bottom,
        ) { result ->
            runOnUiThread {
                if (result != "ok") {
                    DiagLog.append(
                        "Desktop Windows: launchWindow privileged gagal " +
                            "(${result.take(160)}), fallback am start.",
                    )
                    launchViaShell(app, windowingMode)
                } else {
                    handler.postDelayed({ refreshRunning() }, 1200)
                }
            }
        }
    }

    private fun launchViaShell(app: RunningApp, windowingMode: Int) {
        ShizukuShell.run(
            arrayOf(
                "am", "start",
                "--display", ownDisplayId.toString(),
                "--windowingMode", windowingMode.toString(),
                "-a", Intent.ACTION_MAIN,
                "-c", Intent.CATEGORY_LAUNCHER,
                "-f", "0x10200000",
                "-n", "${app.packageName}/${app.activityName}",
            ),
        ) { result ->
            runOnUiThread {
                if (!result.startsWith("exit=0")) {
                    toast("Gagal membuka ${app.label} bro — beri izin Shizuku dulu.")
                } else {
                    handler.postDelayed({ refreshRunning() }, 1200)
                }
            }
        }
    }

    /**
     * Samakan taskbar dengan task nyata di VD (am stack list): aplikasi
     * yang sudah ditutup hilang dari taskbar, taskId dicatat untuk
     * menu tutup jendela. Kegagalan parse = taskbar apa adanya.
     */
    private fun refreshRunning() {
        if (ownDisplayId < 0 || !ShizukuShell.isReady()) return
        val target = ownDisplayId
        ShizukuShell.run(arrayOf("am", "stack", "list")) { out ->
            val found = mutableMapOf<String, Int>()
            val blocks = out.substringAfter('\n')
                .split(Regex("(?m)^(?=(Stack|RootTask) id=)"))
            val taskRegex = Regex("taskId=(\\d+)")
            val compRegex =
                Regex("([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+)/([a-zA-Z0-9_.$]+)")
            for (block in blocks) {
                val header = block.lineSequence().firstOrNull().orEmpty()
                if (!Regex("displayId=$target\\b").containsMatchIn(header)) continue
                val taskId = taskRegex.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                for (m in compRegex.findAll(block)) {
                    val pkg = m.groupValues[1]
                    if (pkg == packageName || pkg == "android") continue
                    if (pkg !in found) found[pkg] = taskId
                    break
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                var changed = false
                // Tambah task nyata yang belum ada di taskbar.
                for ((pkg, taskId) in found) {
                    val existing = running[pkg]
                    if (existing == null) {
                        val match = apps.firstOrNull { it.packageName == pkg }
                        val entry = RunningApp(
                            match?.label ?: pkg.substringAfterLast('.'),
                            pkg,
                            match?.activityName ?: "",
                            match?.icon,
                            taskId,
                        )
                        running[pkg] = entry
                        launchedApps[pkg] = entry
                        changed = true
                    } else if (existing.taskId != taskId) {
                        existing.taskId = taskId
                        changed = true
                    }
                }
                // Buang yang task-nya sudah tidak ada (hanya bila daftar
                // task terbaca, agar kegagalan parse tidak mengosongkan).
                if (found.isNotEmpty()) {
                    val dead = running.keys.filter { it !in found }
                    if (dead.isNotEmpty()) {
                        dead.forEach {
                            running.remove(it)
                            launchedApps.remove(it)
                        }
                        changed = true
                    }
                }
                if (changed) rebuildTaskbar()
            }
        }
    }

    /** Menu jendela ala Windows (tekan lama ikon desktop/taskbar/Start). */
    private fun showWindowMenu(app: RunningApp) {
        val items = arrayOf(
            "Bawa ke depan",
            "Jendela (freeform)",
            "Layar penuh (maximize)",
            "Tutup jendela",
        )
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> bringToFront(app)
                    1 -> launchWindow(app, 5)
                    2 -> launchWindow(app, 1)
                    3 -> closeWindow(app)
                }
            }
            .show()
    }

    private fun closeWindow(app: RunningApp) {
        DiagLog.append(
            "Desktop Windows: tutup jendela ${app.label} taskId=${app.taskId}",
        )
        fun done() {
            running.remove(app.packageName)
            launchedApps.remove(app.packageName)
            rebuildTaskbar()
            handler.postDelayed({ refreshRunning() }, 800)
        }
        if (app.taskId > 0) {
            ShizukuShell.run(
                arrayOf("cmd", "activity", "remove-task", app.taskId.toString()),
            ) { result ->
                runOnUiThread {
                    if (!result.startsWith("exit=0")) {
                        // Jalur lain ROM: am task remove / force-stop terakhir.
                        ShizukuShell.run(
                            arrayOf("am", "force-stop", app.packageName),
                        ) { runOnUiThread { done() } }
                    } else {
                        done()
                    }
                }
            }
        } else {
            ShizukuShell.run(arrayOf("am", "force-stop", app.packageName)) {
                runOnUiThread { done() }
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}

private val DIM = Color.parseColor("#8E949E")

private class Holder(val icon: ImageView, val label: TextView)
