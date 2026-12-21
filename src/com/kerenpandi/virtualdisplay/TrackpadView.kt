package com.kerenpandi.virtualdisplay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Area trackpad ala laptop di bawah keyboard BlackBerry.
 *
 * Gestur:
 * - Geser satu jari: gerakkan kursor virtual mouse (relatif).
 * - Ketuk: klik kiri di posisi kursor.
 * - Ketuk dua jari: klik kanan.
 * - Geser dua jari: scroll di posisi kursor.
 * - Tekan lama lalu geser: drag (tombol mouse kiri ditahan).
 *
 * View ini hanya mengenali gestur dan menggambar permukaan trackpad;
 * kursor dan injeksi mouse ke virtual display milik SessionController.
 */
class TrackpadView(context: Context) : View(context) {

    interface Listener {
        fun onMove(dx: Float, dy: Float)
        fun onTap()
        fun onRightTap()
        fun onScroll(dx: Float, dy: Float)
        fun onDragStart()
        fun onDragMove(dx: Float, dy: Float)
        fun onDragEnd()
    }

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#101216")
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E333B")
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5B6270")
        textAlign = Paint.Align.CENTER
        textSize = dp(11f)
        letterSpacing = 0.35f
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5484D")
    }
    private val padRect = RectF()

    // Keadaan gestur: array primitif tetap (tanpa HashMap/FloatArray/
    // Pair baru per MotionEvent di jalur gerakan trackpad).
    private val pointerIds = IntArray(10) { -1 }
    private val pointerXs = FloatArray(10)
    private val pointerYs = FloatArray(10)
    private var pointerCount = 0

    private fun pointerIndex(id: Int): Int {
        for (i in 0 until pointerCount) if (pointerIds[i] == id) return i
        return -1
    }

    private fun putPointer(id: Int, x: Float, y: Float) {
        val existing = pointerIndex(id)
        if (existing >= 0) {
            pointerXs[existing] = x
            pointerYs[existing] = y
        } else if (pointerCount < pointerIds.size) {
            pointerIds[pointerCount] = id
            pointerXs[pointerCount] = x
            pointerYs[pointerCount] = y
            pointerCount++
        }
    }

    private fun removePointer(id: Int) {
        val index = pointerIndex(id)
        if (index < 0) return
        pointerCount--
        if (index != pointerCount) {
            pointerIds[index] = pointerIds[pointerCount]
            pointerXs[index] = pointerXs[pointerCount]
            pointerYs[index] = pointerYs[pointerCount]
        }
    }

    private fun updateCentroid() {
        if (pointerCount == 0) {
            centroidX = 0f
            centroidY = 0f
            return
        }
        var sx = 0f
        var sy = 0f
        for (i in 0 until pointerCount) {
            sx += pointerXs[i]
            sy += pointerYs[i]
        }
        centroidX = sx / pointerCount
        centroidY = sy / pointerCount
    }

    private var centroidX = 0f
    private var centroidY = 0f
    private var downAt = 0L
    private var totalMove = 0f
    private var pendingDx = 0f
    private var pendingDy = 0f
    private var cursorMoving = false
    private var dragging = false
    private var twoFinger = false
    private var twoFingerMoved = 0f
    private var rightTapFired = false
    private var lastCentroidX = 0f
    private var lastCentroidY = 0f

    private val handler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable {
        if (pointerCount == 1 && !cursorMoving && !dragging) {
            dragging = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener?.onDragStart()
            invalidate()
        }
    }

    init {
        isClickable = true
        isFocusable = false
        contentDescription = "Trackpad virtual mouse"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = dp(10f)
        padRect.set(inset, dp(6f), width - inset, height - dp(6f))
        val radius = dp(18f)
        canvas.drawRoundRect(padRect, radius, radius, bgPaint)
        canvas.drawRoundRect(padRect, radius, radius, borderPaint)
        if (dragging) {
            borderPaint.color = COLOR_ACCENT
            canvas.drawRoundRect(padRect, radius, radius, borderPaint)
            borderPaint.color = COLOR_BORDER
        }
        canvas.drawText(
            if (dragging) "DRAG" else "TRACKPAD",
            width / 2f,
            height / 2f + dp(4f),
            labelPaint,
        )
        canvas.drawCircle(width / 2f, dp(16f), dp(2.5f), dotPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                pointerCount = 0
                putPointer(event.getPointerId(0), event.x, event.y)
                downAt = event.eventTime
                totalMove = 0f
                pendingDx = 0f
                pendingDy = 0f
                cursorMoving = false
                dragging = false
                twoFinger = false
                twoFingerMoved = 0f
                rightTapFired = false
                updateCentroid()
                lastCentroidX = centroidX
                lastCentroidY = centroidY
                handler.postDelayed(longPressRunnable, 380)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                putPointer(
                    event.getPointerId(index),
                    event.getX(index), event.getY(index),
                )
                if (pointerCount == 2) {
                    twoFinger = true
                    handler.removeCallbacks(longPressRunnable)
                    updateCentroid()
                    lastCentroidX = centroidX
                    lastCentroidY = centroidY
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    putPointer(
                        event.getPointerId(i), event.getX(i), event.getY(i),
                    )
                }
                updateCentroid()
                val dx = centroidX - lastCentroidX
                val dy = centroidY - lastCentroidY
                lastCentroidX = centroidX
                lastCentroidY = centroidY
                if (pointerCount >= 2) {
                    twoFingerMoved += hypot(dx, dy)
                    if (twoFingerMoved > dp(6f)) {
                        listener?.onScroll(dx, dy)
                    }
                } else if (pointerCount == 1) {
                    totalMove += hypot(dx, dy)
                    if (dragging) {
                        listener?.onDragMove(dx, dy)
                    } else if (cursorMoving) {
                        listener?.onMove(dx, dy)
                    } else {
                        pendingDx += dx
                        pendingDy += dy
                        if (totalMove > dp(4f)) {
                            cursorMoving = true
                            handler.removeCallbacks(longPressRunnable)
                            listener?.onMove(pendingDx, pendingDy)
                            pendingDx = 0f
                            pendingDy = 0f
                        }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                // Ketuk dua jari cepat tanpa geser = klik kanan.
                if (twoFinger && !rightTapFired &&
                    event.eventTime - downAt < 350 &&
                    twoFingerMoved < dp(10f)
                ) {
                    rightTapFired = true
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    listener?.onRightTap()
                }
                removePointer(event.getPointerId(index))
                updateCentroid()
                lastCentroidX = centroidX
                lastCentroidY = centroidY
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                parent?.requestDisallowInterceptTouchEvent(false)
                when {
                    dragging -> {
                        dragging = false
                        listener?.onDragEnd()
                        invalidate()
                    }
                    twoFinger -> Unit // klik kanan sudah ditangani / scroll
                    event.eventTime - downAt < 300 && totalMove < dp(10f) -> {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        listener?.onTap()
                    }
                }
                pointerCount = 0
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                parent?.requestDisallowInterceptTouchEvent(false)
                if (dragging) {
                    dragging = false
                    listener?.onDragEnd()
                    invalidate()
                }
                pointerCount = 0
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }
}

/**
 * Kursor virtual mouse yang digambar overlay di atas area virtual
 * display. Transparan dan tidak menerima sentuhan (sentuhan langsung
 * tetap sampai ke SurfaceView di bawahnya); gambar ulang hanya
 * persegi kecil di sekitar kursor lama/baru.
 */
class CursorOverlayView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    var cursorX: Float = -1f
        private set
    var cursorY: Float = -1f
        private set
    var cursorVisible: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            visibility = if (value) VISIBLE else GONE
            invalidate()
        }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(160, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5484D")
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
        // Hardware layer (default): bayangan kursor digambar manual
        // sebagai path gelap bergeser. Software layer + shadowLayer
        // sebelumnya memaksa render CPU untuk view sepenuh area VD.
    }

    fun moveTo(x: Float, y: Float) {
        val size = dp(30f).toInt()
        if (cursorX >= 0f) {
            invalidate(
                (cursorX - 4).toInt().coerceAtLeast(0),
                (cursorY - 4).toInt().coerceAtLeast(0),
                (cursorX + size).toInt().coerceAtMost(width),
                (cursorY + size).toInt().coerceAtMost(height),
            )
        }
        cursorX = x
        cursorY = y
        invalidate(
            (x - 4).toInt().coerceAtLeast(0),
            (y - 4).toInt().coerceAtLeast(0),
            (x + size).toInt().coerceAtMost(width),
            (y + size).toInt().coerceAtMost(height),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!cursorVisible || cursorX < 0f) return
        val s = dp(1f)
        path.reset()
        // Panah kursor klasik: ujung di (cursorX, cursorY).
        path.moveTo(cursorX, cursorY)
        path.lineTo(cursorX, cursorY + 22f * s)
        path.lineTo(cursorX + 6f * s, cursorY + 16.5f * s)
        path.lineTo(cursorX + 9.5f * s, cursorY + 24f * s)
        path.lineTo(cursorX + 13f * s, cursorY + 22.5f * s)
        path.lineTo(cursorX + 9.5f * s, cursorY + 15f * s)
        path.lineTo(cursorX + 16f * s, cursorY + 15f * s)
        path.close()
        canvas.save()
        canvas.translate(dp(1f), dp(2f))
        canvas.drawPath(path, shadowPaint)
        canvas.restore()
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
    }
}


private val COLOR_ACCENT = Color.parseColor("#E5484D")
private val COLOR_BORDER = Color.parseColor("#2E333B")
