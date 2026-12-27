package com.kerenpandi.virtualdisplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Bungkus jendela ala Deskwizer (v3.2.0) — mekanisme ditiru, kode orisinal.
 *
 * Deskwizer (MIT, XploitWizer/deskwizer) tidak memakai caption sistem:
 * shell desktop-nya menggambar sendiri title bar + frame + bayangan +
 * sudut membulat untuk semua jendela dalam satu View di atas jendela
 * aplikasi, sementara helper hak shell mengendalikan task freeform di
 * bawahnya (resizeTask/setFocusedTask/removeTask/reorder ke belakang).
 * Sentuhan hanya diambil di title bar + tepi jendela; isi aplikasi
 * tetap menerima sentuhannya sendiri. Resize diterapkan sekali saat
 * lepas (preview selama geser) agar HP lambat tetap mulus, drag title
 * bar mengikuti jari, snap ke tepi = separuh layar, minimize menyusut
 * ke taskbar.
 *
 * Di kita chrome ini digambar di overlay host, tepat di atas mirror
 * VD (koordinat VD dipetakan ke rect konten), karena home desktop di
 * dalam VD berada DI BELAKANG jendela aplikasi dan tidak bisa
 * menggambar di atasnya. Display mode Desktop Windows dibuat tanpa
 * system decorations agar caption WMShell tidak dobel dengan bar ini.
 */
class WindowChromeView(context: Context) : View(context) {

    data class Win(
        val taskId: Int,
        val packageName: String,
        var bounds: Rect,
        var focused: Boolean,
    )

    interface Actions {
        fun onFocus(taskId: Int)
        /** commit=false selama drag (throttle di controller), true saat lepas/snap/max. */
        fun onBounds(taskId: Int, bounds: Rect, commit: Boolean)
        fun onMinimize(taskId: Int, packageName: String)
        fun onClose(taskId: Int, packageName: String)
    }

    var actions: Actions? = null

    // Geometri VD + pemetaan ke host (diisi controller tiap update).
    private var vdWidth = 432
    private var vdHeight = 559
    private var vdDensity = 1.2f // dpi/160
    private var contentLeft = 0f
    private var contentTop = 0f
    private var contentScale = 1f

    private val windows = mutableListOf<Win>() // depan -> belakang
    private val minimized = mutableSetOf<Int>()
    private val restoreBounds = mutableMapOf<Int, Rect>()
    private val labelCache = HashMap<String, String>()
    private val iconCache = HashMap<String, Bitmap?>()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val barVd: Float get() = 32f * vdDensity
    private val taskbarVd: Float get() = 46f * vdDensity
    private val gripVd: Float get() = 12f * vdDensity

    fun configure(
        vdWidth: Int, vdHeight: Int, vdDpi: Int,
        contentLeft: Float, contentTop: Float, contentWidth: Float,
    ) {
        this.vdWidth = vdWidth.coerceAtLeast(1)
        this.vdHeight = vdHeight.coerceAtLeast(1)
        this.vdDensity = vdDpi / 160f
        this.contentLeft = contentLeft
        this.contentTop = contentTop
        this.contentScale = contentWidth / this.vdWidth
        invalidate()
    }

    /** Daftar task freeform nyata dari polling privileged (depan -> belakang). */
    fun setWindows(list: List<Win>) {
        val gestureTask = gesture?.win?.taskId
        windows.clear()
        for (w in list) {
            if (w.taskId == gestureTask) {
                // Selama drag/resize posisi kita yang benar (ala Deskwizer).
                gesture?.let { w.bounds = Rect(it.current) }
            }
            if (w.focused) minimized.remove(w.taskId)
            windows += w
        }
        minimized.retainAll(windows.map { it.taskId }.toSet())
        restoreBounds.keys.retainAll(windows.map { it.taskId }.toSet())
        invalidate()
    }

    fun clear() {
        windows.clear()
        minimized.clear()
        gesture = null
        ghost = null
        invalidate()
    }

    private fun visible(): List<Win> = windows.filter { it.taskId !in minimized }

    // ------------------------------------------------------------ Gambar

    private fun hostX(vdX: Float): Float = contentLeft + vdX * contentScale
    private fun hostY(vdY: Float): Float = contentTop + vdY * contentScale
    private fun hostRect(vd: RectF): RectF = RectF(
        hostX(vd.left), hostY(vd.top), hostX(vd.right), hostY(vd.bottom),
    )

    private fun frameOf(bounds: Rect): RectF = RectF(
        bounds.left.toFloat(), bounds.top - barVd,
        bounds.right.toFloat(), bounds.bottom.toFloat(),
    )

    override fun onDraw(canvas: Canvas) {
        if (windows.isEmpty() && ghost == null) return
        val shown = visible()
        // Belakang dulu, depan terakhir (chrome satu gambar, tidak pecah).
        for (win in shown.asReversed()) drawFrame(canvas, win)
        snapPreview?.let { preview ->
            val r = hostRect(RectF(preview))
            val inset = 5f * vdDensity * contentScale
            r.inset(inset, inset)
            fill.color = Color.argb(56, 76, 194, 255)
            val radius = 10f * vdDensity * contentScale
            canvas.drawRoundRect(r, radius, radius, fill)
            stroke.color = Color.argb(210, 76, 194, 255)
            stroke.strokeWidth = 2f * contentScale
            canvas.drawRoundRect(r, radius, radius, stroke)
        }
        resizePreview?.let { preview ->
            val r = hostRect(frameOf(preview))
            stroke.color = Color.argb(220, 76, 194, 255)
            stroke.strokeWidth = 2f * contentScale
            val radius = 10f * vdDensity * contentScale
            canvas.drawRoundRect(r, radius, radius, stroke)
        }
        ghost?.draw(canvas)
    }

    private fun drawFrame(canvas: Canvas, win: Win) {
        val frame = hostRect(frameOf(win.bounds))
        val radius = 10f * vdDensity * contentScale
        val barH = barVd * contentScale
        // Bayangan lembut berlapis (tanpa blur live mahal).
        for (i in 3 downTo 1) {
            fill.color = Color.argb(
                if (win.focused) 26 else 16, 0, 0, 0,
            )
            val spread = i * 5f * contentScale
            canvas.drawRoundRect(
                frame.left - spread, frame.top - spread * 0.4f,
                frame.right + spread, frame.bottom + spread,
                radius + spread, radius + spread, fill,
            )
        }
        // Title bar Windows: gelap, fokus lebih terang.
        fill.color = if (win.focused) Color.rgb(32, 35, 43)
            else Color.rgb(42, 46, 53)
        canvas.save()
        canvas.clipRect(frame.left, frame.top, frame.right, frame.top + barH)
        canvas.drawRoundRect(frame, radius, radius, fill)
        canvas.restore()
        // Garis frame tipis mengelilingi jendela.
        stroke.color = if (win.focused) Color.argb(120, 76, 194, 255)
            else Color.argb(70, 255, 255, 255)
        stroke.strokeWidth = 1f * contentScale
        canvas.drawRoundRect(frame, radius, radius, stroke)

        val middle = frame.top + barH / 2f
        val iconSize = 18f * vdDensity * contentScale
        val label = labelOf(win.packageName)
        text.textSize = 12.5f * vdDensity * contentScale
        text.color = Color.argb(if (win.focused) 242 else 170, 244, 245, 248)
        val room = (frame.width() - 3 * buttonWidthHost() -
            iconSize - 22f * vdDensity * contentScale).coerceAtLeast(0f)
        val title = TextUtils.ellipsize(label, text, room, TextUtils.TruncateAt.END)
        val iconX = frame.left + 10f * vdDensity * contentScale
        iconOf(win.packageName)?.let {
            image.alpha = if (win.focused) 255 else 180
            canvas.drawBitmap(
                it, null,
                RectF(iconX, middle - iconSize / 2, iconX + iconSize, middle + iconSize / 2),
                image,
            )
        }
        canvas.drawText(
            title, 0, title.length,
            iconX + iconSize + 7f * vdDensity * contentScale,
            middle - (text.ascent() + text.descent()) / 2f, text,
        )
        drawButtons(canvas, frame, middle, win)
    }

    private fun buttonWidthHost(): Float = 40f * vdDensity * contentScale

    private fun buttonCenterHost(frame: RectF, button: Int): Float =
        frame.right - (3 - button - 0.5f) * buttonWidthHost()

    private fun drawButtons(canvas: Canvas, frame: RectF, middle: Float, win: Win) {
        val pressed = gesture?.takeIf { it.win.taskId == win.taskId }?.button ?: -1
        for (button in 0..2) {
            val cx = buttonCenterHost(frame, button)
            if (button == pressed) {
                fill.color = if (button == 2) Color.rgb(196, 43, 28)
                    else Color.argb(70, 255, 255, 255)
                canvas.drawRect(
                    cx - buttonWidthHost() / 2f, frame.top,
                    cx + buttonWidthHost() / 2f, frame.top + barVd * contentScale,
                    fill,
                )
            }
            glyph.color = Color.argb(if (win.focused) 235 else 160, 244, 245, 248)
            glyph.strokeWidth = 1.5f * vdDensity * contentScale
            val r = 5f * vdDensity * contentScale
            when (button) {
                0 -> canvas.drawLine(cx - r, middle, cx + r, middle, glyph)
                1 -> if (isMaximized(win.bounds)) {
                    val s = r * 0.72f
                    canvas.drawRect(cx - r, middle - r + (r - s), cx - r + 2 * s, middle + r, glyph)
                    canvas.drawLine(cx - r + 2 * (r - s), middle - r, cx + r, middle - r, glyph)
                    canvas.drawLine(cx + r, middle - r, cx + r, middle + s - 2 * (r - s), glyph)
                } else {
                    canvas.drawRect(cx - r, middle - r, cx + r, middle + r, glyph)
                }
                else -> {
                    canvas.drawLine(cx - r, middle - r, cx + r, middle + r, glyph)
                    canvas.drawLine(cx - r, middle + r, cx + r, middle - r, glyph)
                }
            }
        }
    }

    private fun labelOf(packageName: String): String =
        labelCache.getOrPut(packageName) {
            try {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
            } catch (e: Throwable) {
                packageName.substringAfterLast('.')
            }
        }

    private fun iconOf(packageName: String): Bitmap? {
        if (iconCache.containsKey(packageName)) return iconCache[packageName]
        val size = (36 * vdDensity).toInt().coerceAtLeast(24)
        val bitmap = try {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
                val c = Canvas(it)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(c)
            }
        } catch (e: Throwable) {
            null
        }
        if (iconCache.size > 80) iconCache.clear()
        iconCache[packageName] = bitmap
        return bitmap
    }

    // ------------------------------------------------------------ Geometri

    private fun desktopArea(): Rect = Rect(
        0, barVd.toInt(), vdWidth, (vdHeight - taskbarVd).toInt(),
    )

    private fun isMaximized(bounds: Rect): Boolean = bounds == desktopArea()

    private fun snapTarget(x: Float, y: Float): Rect? {
        val area = desktopArea()
        val edge = 10f * vdDensity
        return when {
            y <= edge -> Rect(area)
            x <= edge -> Rect(area.left, area.top, area.right / 2, area.bottom)
            x >= vdWidth - edge -> Rect(area.right / 2, area.top, area.right, area.bottom)
            else -> null
        }
    }

    private fun clampMoved(start: Rect, dx: Int, dy: Int): Rect {
        val area = desktopArea()
        val grab = (64f * vdDensity).toInt()
        val left = (start.left + dx).coerceIn(grab - start.width(), vdWidth - grab)
        val top = (start.top + dy).coerceIn(area.top, vdHeight - (barVd / 2).toInt())
        return Rect(left, top, left + start.width(), top + start.height())
    }

    private fun resized(start: Rect, edges: Int, dx: Int, dy: Int): Rect {
        val minW = (180f * vdDensity).toInt()
        val minH = (160f * vdDensity).toInt()
        val area = desktopArea()
        return Rect(
            if (edges and EDGE_LEFT != 0)
                (start.left + dx).coerceIn(0, start.right - minW) else start.left,
            if (edges and EDGE_TOP != 0)
                (start.top + dy).coerceIn(area.top, start.bottom - minH) else start.top,
            if (edges and EDGE_RIGHT != 0)
                (start.right + dx).coerceIn(start.left + minW, vdWidth) else start.right,
            if (edges and EDGE_BOTTOM != 0)
                (start.bottom + dy).coerceIn(start.top + minH, area.bottom) else start.bottom,
        )
    }

    // ------------------------------------------------------------ Sentuh

    private class Gesture(
        val win: Win,
        val button: Int,
        val edges: Int,
        val startBounds: Rect,
        val downX: Float,
        val downY: Float,
    ) {
        var current: Rect = Rect(startBounds)
        var moving = false
    }

    private var gesture: Gesture? = null
    private var snapPreview: Rect? = null
    private var resizePreview: Rect? = null
    private var lastBarTapTask = -1
    private var lastBarTapAt = 0L

    /** Hit test chrome di koordinat VD; null = sentuhan milik aplikasi. */
    private fun targetAt(x: Float, y: Float): Gesture? {
        for (win in visible()) {
            val frame = frameOf(win.bounds)
            val inFrame = x >= frame.left && x < frame.right &&
                y >= frame.top && y < frame.bottom
            if (inFrame) {
                if (y >= win.bounds.top) return null // isi aplikasi
                val buttonWidthVd = 40f * vdDensity
                val fromRight = frame.right - x
                val button = when {
                    fromRight < buttonWidthVd -> 2
                    fromRight < buttonWidthVd * 2 -> 1
                    fromRight < buttonWidthVd * 3 -> 0
                    else -> -1
                }
                return Gesture(win, button, 0, Rect(win.bounds), x, y)
            }
            // Tepi resize di luar frame (grip), sudut = dua sisi.
            val grip = gripVd
            if (x < frame.left - grip || x >= frame.right + grip ||
                y < frame.top - grip || y >= frame.bottom + grip
            ) continue
            var edges = 0
            if (x < frame.left + grip) edges = edges or EDGE_LEFT
            if (x >= frame.right - grip) edges = edges or EDGE_RIGHT
            if (y < frame.top + grip) edges = edges or EDGE_TOP
            if (y >= frame.bottom - grip) edges = edges or EDGE_BOTTOM
            if (edges != 0) return Gesture(win, -1, edges, Rect(win.bounds), x, y)
        }
        return null
    }

    fun isChromeTouch(x: Float, y: Float): Boolean =
        gesture != null || targetAt(x, y) != null

    /**
     * Tangani sentuhan chrome (koordinat VD). true = dikonsumsi chrome,
     * jangan injeksi ke aplikasi. Dipakai sentuh langsung + trackpad.
     */
    fun onTouchVd(action: Int, x: Float, y: Float): Boolean {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val target = targetAt(x, y) ?: return false
                gesture = target
                if (!target.win.focused) actions?.onFocus(target.win.taskId)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val g = gesture ?: return false
                val dx = (x - g.downX).toInt()
                val dy = (y - g.downY).toInt()
                if (g.button >= 0) return true
                if (!g.moving && abs(dx) + abs(dy) < 4 * vdDensity) return true
                g.moving = true
                if (g.edges != 0) {
                    // Resize diterapkan sekali saat lepas (ala Deskwizer).
                    resizePreview = resized(g.startBounds, g.edges, dx, dy)
                } else {
                    var start = g.startBounds
                    val restore = restoreBounds[g.win.taskId]
                    if (isMaximized(start) && restore != null) {
                        // Ditarik lepas dari maximize: balik ukuran lama,
                        // kursor tetap di titik relatif title bar yang sama.
                        val share = (g.downX - start.left) / start.width().coerceAtLeast(1)
                        val left = (x - share * restore.width()).toInt()
                        start = Rect(
                            left, restore.top,
                            left + restore.width(), restore.top + restore.height(),
                        )
                        restoreBounds.remove(g.win.taskId)
                    }
                    g.current = clampMoved(start, if (start == g.startBounds) dx else 0, dy)
                    g.win.bounds = Rect(g.current)
                    actions?.onBounds(g.win.taskId, Rect(g.current), commit = false)
                    snapPreview = snapTarget(x, y)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                val g = gesture ?: return false
                gesture = null
                val dx = (x - g.downX).toInt()
                val dy = (y - g.downY).toInt()
                when {
                    g.button >= 0 -> {
                        val hit = targetAt(x, y)
                        if (hit != null && hit.win.taskId == g.win.taskId &&
                            hit.button == g.button
                        ) {
                            when (g.button) {
                                0 -> minimize(g.win)
                                1 -> toggleMaximize(g.win)
                                else -> actions?.onClose(g.win.taskId, g.win.packageName)
                            }
                        }
                    }
                    g.edges != 0 -> {
                        val target = resizePreview ?: resized(g.startBounds, g.edges, dx, dy)
                        resizePreview = null
                        if (g.moving) {
                            g.win.bounds = Rect(target)
                            actions?.onBounds(g.win.taskId, target, commit = true)
                        }
                    }
                    g.moving -> {
                        val snap = snapPreview
                        snapPreview = null
                        if (snap != null) {
                            if (!isMaximized(g.startBounds)) {
                                restoreBounds[g.win.taskId] = Rect(g.startBounds)
                            }
                            g.win.bounds = Rect(snap)
                            actions?.onBounds(g.win.taskId, snap, commit = true)
                        } else {
                            actions?.onBounds(g.win.taskId, Rect(g.current), commit = true)
                        }
                    }
                    else -> {
                        // Ketuk title bar: fokus; ketuk dua kali = maximize.
                        actions?.onFocus(g.win.taskId)
                        val now = System.currentTimeMillis()
                        if (lastBarTapTask == g.win.taskId && now - lastBarTapAt < 350) {
                            toggleMaximize(g.win)
                            lastBarTapTask = -1
                        } else {
                            lastBarTapTask = g.win.taskId
                            lastBarTapAt = now
                        }
                    }
                }
                snapPreview = null
                resizePreview = null
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                val g = gesture ?: return false
                gesture = null
                snapPreview = null
                resizePreview = null
                if (g.moving && g.edges == 0) {
                    actions?.onBounds(g.win.taskId, Rect(g.current), commit = true)
                }
                invalidate()
                return true
            }
        }
        return gesture != null
    }

    private fun toggleMaximize(win: Win) {
        val area = desktopArea()
        val target = if (isMaximized(win.bounds)) {
            restoreBounds.remove(win.taskId) ?: Rect(
                (vdWidth * 0.06f).toInt(), area.top + (18f * vdDensity).toInt(),
                (vdWidth * 0.94f).toInt(), (vdHeight * 0.72f).toInt(),
            )
        } else {
            restoreBounds[win.taskId] = Rect(win.bounds)
            area
        }
        animateBounds(win, target)
    }

    /** Glide bounds 160ms transform saja; task dipindah sekali di awal. */
    private fun animateBounds(win: Win, target: Rect) {
        val from = Rect(win.bounds)
        actions?.onBounds(win.taskId, Rect(target), commit = true)
        val startAt = System.currentTimeMillis()
        fun step() {
            val t = ((System.currentTimeMillis() - startAt) / 160f).coerceIn(0f, 1f)
            val eased = 1f - (1f - t) * (1f - t)
            win.bounds = Rect(
                (from.left + (target.left - from.left) * eased).toInt(),
                (from.top + (target.top - from.top) * eased).toInt(),
                (from.right + (target.right - from.right) * eased).toInt(),
                (from.bottom + (target.bottom - from.bottom) * eased).toInt(),
            )
            invalidate()
            if (t < 1f) postOnAnimation { step() }
        }
        step()
    }

    /** Minimize ala Deskwizer: frame menyusut ke taskbar, lalu task ke belakang. */
    private fun minimize(win: Win) {
        val from = frameOf(win.bounds)
        ghost = Ghost(win, from)
        minimized += win.taskId
        invalidate()
        val startAt = System.currentTimeMillis()
        fun step() {
            val t = ((System.currentTimeMillis() - startAt) / 240f).coerceIn(0f, 1f)
            ghost?.progress = t
            invalidate()
            if (t < 1f) {
                postOnAnimation { step() }
            } else {
                ghost = null
                actions?.onMinimize(win.taskId, win.packageName)
                invalidate()
            }
        }
        step()
    }

    private inner class Ghost(val win: Win, val from: RectF) {
        var progress = 0f
        fun draw(canvas: Canvas) {
            val t = progress
            val eased = t * t * (3 - 2 * t)
            // Tujuan: tengah taskbar di bawah desktop.
            val target = RectF(
                vdWidth / 2f - 24f * vdDensity,
                vdHeight - taskbarVd,
                vdWidth / 2f + 24f * vdDensity,
                vdHeight.toFloat(),
            )
            val rect = hostRect(
                RectF(
                    from.left + (target.left - from.left) * eased,
                    from.top + (target.top - from.top) * eased,
                    from.right + (target.right - from.right) * eased,
                    from.bottom + (target.bottom - from.bottom) * eased,
                ),
            )
            fill.color = Color.argb((200 * (1 - t * 0.6f)).toInt(), 32, 35, 43)
            val radius = 10f * vdDensity * contentScale
            canvas.drawRoundRect(rect, radius, radius, fill)
            stroke.color = Color.argb((160 * (1 - t)).toInt(), 76, 194, 255)
            stroke.strokeWidth = 1.5f * contentScale
            canvas.drawRoundRect(rect, radius, radius, stroke)
        }
    }

    private var ghost: Ghost? = null

    companion object {
        private const val EDGE_LEFT = 1
        private const val EDGE_TOP = 2
        private const val EDGE_RIGHT = 4
        private const val EDGE_BOTTOM = 8
    }
}
