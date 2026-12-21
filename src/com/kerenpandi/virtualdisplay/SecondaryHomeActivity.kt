package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
 * Secondary home (kategori SECONDARY_HOME): lapisan desktop virtual
 * display, mengikuti cara desktop display sistem (seperti Dextop, kode
 * orisinal). singleTask + taskAffinity sendiri + tema wallpaper fullscreen
 * membuatnya selalu di bawah jendela aplikasi; pada display
 * trusted+decorated WindowManager sendiri yang memulainya, MainActivity
 * hanya fallback manual. Wallpaper sistem tembus di belakang lapisan
 * Minimal OS gelap semi-transparan; jam/tanggal/agenda adalah widget
 * desktop, dock aplikasi cepat menempel di bawah area display.
 *
 * Pencarian drawer adalah TextView kustom lewat [DrawerBridge] dari
 * keyboard BlackBerry — tanpa EditText, tanpa fokus IME. Ikon aplikasi
 * asli di-cache sebagai bitmap ukuran tampil; drawer grid 4 kolom.
 */
class SecondaryHomeActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var timeText: TextView
    private lateinit var dayText: TextView
    private lateinit var dateText: TextView
    private var ownDisplayId: Int = -1
    private var lastMinuteStamp = -1L

    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerSearch: TextView
    private lateinit var drawerLoading: TextView
    private lateinit var drawerGrid: GridView
    private var drawerAdapter: AppAdapter? = null
    private var drawerLoaded = false
    private val quickIconViews = mutableMapOf<String, ImageView>()

    companion object {
        const val EXTRA_OPEN_DRAWER = "open_drawer"
        const val EXTRA_SAFE_MODE = "safe_mode"
        private val iconCache = HashMap<String, Bitmap>()
    }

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
        // Lapisan desktop: wallpaper sistem tampil di belakang home ini.
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        ownDisplayId = currentDisplayId()
        DrawerBridge.homeDisplayId = ownDisplayId
        DrawerBridge.safeMode = intent?.getBooleanExtra(EXTRA_SAFE_MODE, false) == true
        setContentView(buildUi())
        DrawerBridge.onQueryChanged = { q -> runOnUiThread { applyQuery(q) } }
        DrawerBridge.onEnter = { runOnUiThread { launchFirstResult() } }
        ShizukuShell.ensureBound(this)
        hideSystemIme()
        if (intent?.getBooleanExtra(EXTRA_OPEN_DRAWER, false) == true) openDrawer()
        loadQuickIcons()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        ownDisplayId = currentDisplayId()
        DrawerBridge.homeDisplayId = ownDisplayId
        if (intent?.hasExtra(EXTRA_SAFE_MODE) == true) {
            DrawerBridge.safeMode = intent.getBooleanExtra(EXTRA_SAFE_MODE, false)
        }
        hideSystemIme()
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
            // IME tidak tampil adalah keadaan normal di home ini.
        }
    }

    private fun updateClock() {
        val now = Date()
        val minuteStamp = now.time / 60_000L
        if (minuteStamp == lastMinuteStamp) return
        lastMinuteStamp = minuteStamp
        val locale = Locale("id", "ID")
        timeText.text = SimpleDateFormat("HH:mm", locale).format(now)
        dayText.text = SimpleDateFormat("EEEE", locale).format(now)
            .replaceFirstChar { it.uppercase(locale) }
        dateText.text = SimpleDateFormat("d MMMM yyyy", locale).format(now)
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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Gradasi hitam semi-transparan: wallpaper sistem tetap tembus
            // samar di belakang widget Minimal OS (lapisan desktop).
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#D9000000"),
                    Color.parseColor("#F2000000"),
                ),
            )
            setPadding(dp(24), dp(14), dp(24), dp(10))
        }

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusRow.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E5484D"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7))
        })
        timeText = label("--:--", 13f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8) }
        }
        statusRow.addView(timeText)
        statusRow.addView(label("  ·  Display #$ownDisplayId", 12.5f, DIM))
        statusRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        statusRow.addView(label("VIRTUAL DISPLAY", 10.5f, DIM, bold = true).apply {
            letterSpacing = 0.14f
        })
        root.addView(statusRow)

        dayText = label("", 43f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        root.addView(dayText)
        dateText = label("", 16f, Color.parseColor("#C9CDD4")).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(3) }
        }
        root.addView(dateText)

        // Garis aksen merah + titik-titik, rapat dan tidak bertabrakan.
        val accent = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        }
        accent.addView(View(this).apply {
            background = rounded(Color.parseColor("#E5484D"), 2)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(3))
        })
        accent.addView(DottedDivider(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(10), 1f).apply {
                marginStart = dp(10)
            }
        })
        root.addView(accent)

        root.addView(agendaCard())
        root.addView(quickGrid())

        val homeScroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(root)
        }
        val desktop = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(homeScroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(dock())
        }
        drawerPanel = buildDrawer()
        return FrameLayout(this).apply {
            addView(desktop, FrameLayout.LayoutParams(-1, -1))
            addView(drawerPanel, FrameLayout.LayoutParams(-1, -1))
        }
    }

    /**
     * Dock desktop menempel di bawah area display: aplikasi cepat +
     * tombol Semua Aplikasi di tengah membuka drawer.
     */
    private fun dock(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.parseColor("#E6121418"), 22, Color.parseColor("#2A2E35"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(dp(16), dp(6), dp(16), dp(12)) }
        }
        val items = quickItems()
        fun dockCell(item: QuickItem): View {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                setPadding(dp(2), dp(2), dp(2), dp(2))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { launchIntentOnThisDisplay(item.intent(), item.name) }
            }
            val iconFrame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            }
            iconFrame.addView(LineIconView(this, item.kind), FrameLayout.LayoutParams(-1, -1))
            val realIcon = ImageView(this).apply {
                visibility = View.GONE
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            iconFrame.addView(realIcon, FrameLayout.LayoutParams(-1, -1))
            quickIconViews["dock-" + item.key] = realIcon
            cell.addView(iconFrame)
            cell.addView(label(item.name, 10f, Color.parseColor("#E6E8EC")).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(3) }
            })
            return cell
        }
        // Telepon, Pesan | Semua Aplikasi | Kamera, Jam
        bar.addView(dockCell(items[4]))
        bar.addView(dockCell(items[5]))
        val allApps = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            setPadding(dp(2), dp(2), dp(2), dp(2))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { openDrawer() }
        }
        allApps.addView(label("▦", 20f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E5484D"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        })
        allApps.addView(label("Semua Aplikasi", 10f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(3) }
        })
        bar.addView(allApps)
        bar.addView(dockCell(items[6]))
        bar.addView(dockCell(items[2]))
        return bar
    }

    private fun agendaCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.parseColor("#101215"), 18, Color.parseColor("#23262C"))
            setPadding(dp(16), dp(6), dp(16), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        card.addView(agendaRow("Layar virtual aktif", "●", null))
        card.addView(divider())
        card.addView(agendaRow("Semua aplikasi di layar ini", "2") { openDrawer() })
        card.addView(divider())
        card.addView(agendaRow("Ketik pakai keyboard BlackBerry", "3", null))
        return card
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(Color.parseColor("#1E2126"))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1),
        )
    }

    private fun agendaRow(title: String, badge: String, onClick: (() -> Unit)?): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
            if (onClick != null) {
                isClickable = true
                setOnClickListener { onClick() }
            }
        }
        row.addView(View(this).apply {
            background = rounded(Color.parseColor("#E5484D"), 2)
            layoutParams = LinearLayout.LayoutParams(dp(3), dp(18))
        })
        row.addView(label(title, 14.5f, Color.WHITE).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(12); marginEnd = dp(10) }
        })
        row.addView(label(badge, 11f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E5484D"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(21), dp(21))
        })
        row.addView(label("  ›", 15f, DIM))
        return row
    }

    private data class QuickItem(
        val key: String, val name: String, val kind: LineIconView.Kind,
        val intent: () -> Intent,
    )

    private fun quickItems(): List<QuickItem> = listOf(
        QuickItem("note", "Catatan", LineIconView.Kind.NOTE) {
            Intent("android.intent.action.CREATE_NOTE")
        },
        QuickItem("calendar", "Kalender", LineIconView.Kind.CALENDAR) {
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
        },
        QuickItem("clock", "Jam", LineIconView.Kind.CLOCK) {
            Intent(AlarmClock.ACTION_SHOW_ALARMS)
        },
        QuickItem("tasks", "Tugas", LineIconView.Kind.TASKS) {
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
        },
        QuickItem("phone", "Telepon", LineIconView.Kind.PHONE) {
            Intent(Intent.ACTION_DIAL)
        },
        QuickItem("message", "Pesan", LineIconView.Kind.MESSAGE) {
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))
        },
        QuickItem("camera", "Kamera", LineIconView.Kind.CAMERA) {
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        },
        QuickItem("memo", "Memo", LineIconView.Kind.MEMO) {
            Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)
        },
    )

    private fun quickGrid(): View {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        quickItems().chunked(4).forEachIndexed { rowIndex, rowItems ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                if (rowIndex > 0) {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(8) }
                }
            }
            rowItems.forEachIndexed { index, item ->
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = rounded(Color.parseColor("#101215"), 16, Color.parseColor("#1E2126"))
                    setPadding(dp(4), dp(8), dp(4), dp(7))
                    isClickable = true
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { if (index > 0) marginStart = dp(8) }
                    setOnClickListener { launchIntentOnThisDisplay(item.intent(), item.name) }
                }
                val iconFrame = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
                }
                iconFrame.addView(LineIconView(this, item.kind), FrameLayout.LayoutParams(-1, -1))
                val realIcon = ImageView(this).apply {
                    visibility = View.GONE
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                iconFrame.addView(realIcon, FrameLayout.LayoutParams(-1, -1))
                quickIconViews[item.key] = realIcon
                cell.addView(iconFrame)
                cell.addView(label(item.name, 11.5f, Color.parseColor("#E6E8EC")).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(6) }
                })
                row.addView(cell)
            }
            grid.addView(row)
        }
        return grid
    }

    private fun loadQuickIcons() {
        Thread {
            val sizePx = dp(40)
            val loaded = mutableMapOf<String, Bitmap>()
            for (item in quickItems()) {
                try {
                    val resolved = packageManager.queryIntentActivities(item.intent(), 0)
                        .firstOrNull { it.activityInfo.packageName != packageName } ?: continue
                    val key = resolved.activityInfo.packageName + "/" + resolved.activityInfo.name
                    val bitmap = iconBitmap(key, sizePx) {
                        resolved.loadIcon(packageManager)
                    } ?: continue
                    loaded[item.key] = bitmap
                    loaded["dock-" + item.key] = bitmap
                } catch (e: Throwable) {
                    // Ikon garis tetap tampil sebagai fallback.
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loaded.forEach { (key, bitmap) ->
                    quickIconViews[key]?.apply {
                        setImageBitmap(bitmap)
                        visibility = View.VISIBLE
                    }
                }
            }
        }.start()
    }

    /** Decode+scale ikon sekali ke ukuran tampil, lalu cache bitmap-nya. */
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

    // ------------------------------------------------------------- Drawer

    private fun buildDrawer(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#050607"))
            setPadding(dp(22), dp(18), dp(22), dp(14))
            visibility = View.GONE
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("Semua Aplikasi", 23f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(label("Tutup ✕", 13.5f, Color.parseColor("#E5484D"), bold = true).apply {
            isClickable = true
            setPadding(dp(10), dp(6), dp(4), dp(6))
            setOnClickListener { closeDrawer() }
        })
        panel.addView(header)

        // Pill pencarian kustom: TextView, bukan EditText. Tidak fokus,
        // tidak memunculkan IME; query datang dari keyboard BlackBerry.
        drawerSearch = label("", 14.5f, Color.WHITE).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = rounded(Color.parseColor("#14161A"), 999, Color.parseColor("#2A2E35"))
            setPadding(dp(18), dp(12), dp(18), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        panel.addView(drawerSearch)
        panel.addView(label(
            "Ketik pakai keyboard BlackBerry di bawah · Enter membuka hasil pertama",
            11f, DIM,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        })

        drawerLoading = label("Memuat aplikasi…", 14f, DIM).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, dp(28))
        }
        panel.addView(drawerLoading)

        drawerGrid = GridView(this).apply {
            numColumns = 4
            horizontalSpacing = dp(8)
            verticalSpacing = dp(8)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            ).apply { topMargin = dp(12) }
            setOnItemClickListener { _, _, position, _ ->
                val app = drawerAdapter?.getItem(position) ?: return@setOnItemClickListener
                closeDrawer()
                launchComponentFullscreen(
                    ComponentName(app.packageName, app.activityName), app.label,
                )
            }
        }
        panel.addView(drawerGrid)
        applyQuery(DrawerBridge.query)
        return panel
    }

    private fun applyQuery(query: String) {
        if (!::drawerSearch.isInitialized) return
        drawerSearch.text = if (query.isEmpty()) {
            "⌕  Cari aplikasi…"
        } else {
            "⌕  $query▌"
        }
        drawerSearch.setTextColor(if (query.isEmpty()) DIM else Color.WHITE)
        drawerAdapter?.filter(query)
    }

    private fun launchFirstResult() {
        val app = drawerAdapter?.firstItem() ?: return
        closeDrawer()
        launchComponentFullscreen(ComponentName(app.packageName, app.activityName), app.label)
    }

    private fun openDrawer() {
        if (!::drawerPanel.isInitialized) return
        hideSystemIme()
        drawerPanel.visibility = View.VISIBLE
        DrawerBridge.updateDrawerOpen(true)
        applyQuery(DrawerBridge.query)
        if (!drawerLoaded) {
            drawerLoaded = true
            Thread {
                val apps = loadLaunchableApps()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val adapter = AppAdapter(apps)
                    drawerAdapter = adapter
                    drawerGrid.adapter = adapter
                    drawerLoading.visibility = View.GONE
                    drawerGrid.visibility = View.VISIBLE
                    adapter.filter(DrawerBridge.query)
                }
            }.start()
        }
    }

    private fun closeDrawer() {
        DrawerBridge.updateDrawerOpen(false)
        if (::drawerPanel.isInitialized) drawerPanel.visibility = View.GONE
    }

    private data class AppEntry(
        val label: String,
        val packageName: String,
        val activityName: String,
        val icon: Bitmap?,
    )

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

    private inner class AppAdapter(private val all: List<AppEntry>) : BaseAdapter() {
        private var shown: List<AppEntry> = all

        fun filter(query: String) {
            val q = query.trim().lowercase()
            shown = if (q.isEmpty()) all else all.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
            notifyDataSetChanged()
        }

        fun firstItem(): AppEntry? = shown.firstOrNull()
        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): AppEntry = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val app = shown[position]
            val cell: LinearLayout
            val holder: Holder
            if (convertView == null) {
                val icon = ImageView(this@SecondaryHomeActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                val text = label("", 11.5f, Color.parseColor("#E6E8EC")).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(6) }
                }
                cell = LinearLayout(this@SecondaryHomeActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = rounded(Color.parseColor("#101215"), 16, Color.parseColor("#1E2126"))
                    setPadding(dp(4), dp(11), dp(4), dp(9))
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

    private fun launchComponentFullscreen(component: ComponentName, label: String) {
        if (DrawerBridge.safeMode) {
            toast(
                "Mode aman aktif bro: aplikasi pihak ketiga tidak dibuka agar " +
                    "SystemUI tidak crash. Matikan mode aman di menu Atur bila mau mencoba.",
            )
            return
        }
        val displayId = ownDisplayId
        if (!ShizukuShell.isReady()) {
            ShizukuShell.ensureBound(this) { ok ->
                runOnUiThread {
                    if (ok) launchComponentFullscreen(component, label)
                    else launchDirectFullscreen(component, label)
                }
            }
            return
        }
        ShizukuShell.run(
            arrayOf(
                "am", "start",
                "--display", displayId.toString(),
                "--windowingMode", "1",
                "--activityType", "1",
                "-a", Intent.ACTION_MAIN,
                "-c", Intent.CATEGORY_LAUNCHER,
                "-f", "0x10200000",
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
            val method = ActivityOptions::class.java
                .getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
            method.invoke(options, 1)
        } catch (e: Throwable) {
            // Jalur Shizuku adalah jalur utama fullscreen.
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

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private class DottedDivider(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3A3F47")
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cy = height / 2f
            val step = 13f * resources.displayMetrics.density
            var x = step / 2
            while (x < width) {
                canvas.drawCircle(x, cy, 1.8f * resources.displayMetrics.density, paint)
                x += step
            }
        }
    }

    /** Ikon garis fallback yang benar-benar berbeda per fungsi. */
    private class LineIconView(context: Context, private val kind: Kind) : View(context) {
        enum class Kind { NOTE, CALENDAR, CLOCK, TASKS, PHONE, MESSAGE, CAMERA, MEMO }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val u = width / 30f
            fun x(v: Float) = v * u
            fun y(v: Float) = v * (height / 30f)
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

private val DIM = Color.parseColor("#8E949E")

private class Holder(val icon: ImageView, val label: TextView)
