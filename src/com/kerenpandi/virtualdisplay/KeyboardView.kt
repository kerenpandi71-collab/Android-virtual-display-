package com.kerenpandi.virtualdisplay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * Keyboard QWERTY gaya BlackBerry buatan sendiri. Dipakai panel bawah
 * MainActivity DAN IME sistem (BlackBerryInputMethodService) agar
 * tampilannya satu keyboard yang sama. Empat baris tombol "sculpted" dipisahkan garis fret
 * horizontal, huruf putih di tombol hitam, label alt kecil di atas huruf.
 *
 * Fitur: shift sekali / caps lock (tekan dua kali), lapisan alt
 * (angka & simbol tercetak di tombol), panel sym, tekan lama untuk
 * karakter alt, haptic feedback, dan animasi tekan yang halus.
 *
 * Ketikan diteruskan lewat [Listener]; pengirimnya (MainActivity) yang
 * memutuskan apakah dikirim ke virtual display via Shizuku atau ke
 * kolom uji lokal.
 */
class KeyboardView(context: Context) : View(context) {

    interface Listener {
        fun onChar(c: Char)
        fun onBackspace()
        fun onEnter()
        fun onSpace()
    }

    var listener: Listener? = null

    /** Lapisan alt terkunci (angka/simbol) untuk kolom number/phone. */
    fun setAltLockMode(enabled: Boolean) {
        altLock = enabled
        altOnce = false
        symMode = false
        invalidate()
    }

    private enum class KeyType { CHAR, BACKSPACE, ENTER, SHIFT, ALT, SYM, NUM, SPACE, ABC }

    private data class Key(
        val label: String,
        val altLabel: String? = null,
        val char: Char? = null,
        val altChar: Char? = null,
        val type: KeyType = KeyType.CHAR,
        val units: Float = 1f,
    )

    private val letterRows: List<List<Key>> = listOf(
        listOf(
            Key("Q", "#", 'q', '#'), Key("W", "1", 'w', '1'), Key("E", "2", 'e', '2'),
            Key("R", "3", 'r', '3'), Key("T", "(", 't', '('), Key("Y", ")", 'y', ')'),
            Key("U", "_", 'u', '_'), Key("I", "-", 'i', '-'), Key("O", "+", 'o', '+'),
            Key("P", "@", 'p', '@'),
        ),
        listOf(
            Key("A", "*", 'a', '*'), Key("S", "4", 's', '4'), Key("D", "5", 'd', '5'),
            Key("F", "6", 'f', '6'), Key("G", "/", 'g', '/'), Key("H", ":", 'h', ':'),
            Key("J", ";", 'j', ';'), Key("K", "'", 'k', '\''), Key("L", "\"", 'l', '"'),
            Key("⌫", type = KeyType.BACKSPACE),
        ),
        listOf(
            Key("alt", type = KeyType.ALT),
            Key("Z", "7", 'z', '7'), Key("X", "8", 'x', '8'), Key("C", "9", 'c', '9'),
            Key("V", "?", 'v', '?'), Key("B", "!", 'b', '!'), Key("N", ",", 'n', ','),
            Key("M", ".", 'm', '.'), Key("$", "€", '$', '€'),
            Key("↵", type = KeyType.ENTER),
        ),
        listOf(
            Key("aA", type = KeyType.SHIFT, units = 1.5f),
            Key("123", type = KeyType.NUM, units = 1.5f),
            Key("", type = KeyType.SPACE, units = 4f),
            Key("sym", type = KeyType.SYM, units = 1.5f),
            Key("aA", type = KeyType.SHIFT, units = 1.5f),
        ),
    )

    private val symbolRows: List<List<Key>> = listOf(
        "!@#\$%^&*()".map { Key(it.toString(), char = it) },
        listOf('-', '_', '=', '+', '[', ']', '{', '}', '\\', '|').map { Key(it.toString(), char = it) },
        listOf(';', ':', '\'', '"', ',', '.', '?', '/', '<', '>').map { Key(it.toString(), char = it) },
        listOf(
            Key("ABC", type = KeyType.ABC, units = 1.5f),
            Key("~", char = '~'), Key("`", char = '`'),
            Key("€", char = '€'), Key("£", char = '£'), Key("¥", char = '¥'),
            Key("", type = KeyType.SPACE, units = 2f),
            Key("⌫", type = KeyType.BACKSPACE),
            Key("↵", type = KeyType.ENTER),
        ),
    )

    private var symMode = false
    private var shiftOnce = false
    private var capsLock = false
    private var altOnce = false
    private var altLock = false
    private var lastShiftTapAt = 0L
    private var lastAltTapAt = 0L

    private var pressedKey: Key? = null
    private var pressedRect: RectF? = null
    private var pressedAt = 0L
    private var longPressFired = false
    /** Hanya pointer pertama yang diakui; jempol kedua diabaikan total. */
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var emittedForPress = false
    // Cache layout: dihitung ulang hanya saat ukuran/mode berubah.
    private var cachedLetterLayout: List<Pair<Key, RectF>>? = null
    private var cachedSymbolLayout: List<Pair<Key, RectF>>? = null
    private val dirtyRect = RectF()
    private val bubbleRect = RectF()
    private val bodyRect = RectF()
    private val accentRect = RectF()
    private val handler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable { fireLongPress() }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fretPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3A3D42")
        strokeWidth = dp(1.2f)
    }
    private val letterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val altPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8E949E")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5484D")
    }

    private fun rows(): List<List<Key>> = if (symMode) symbolRows else letterRows

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedLetterLayout = null
        cachedSymbolLayout = null
    }

    /** Rect tiap tombol dari cache; layout hanya dihitung saat perlu. */
    private fun layoutKeys(): List<Pair<Key, RectF>> {
        val cached = if (symMode) cachedSymbolLayout else cachedLetterLayout
        if (cached != null) return cached
        val result = mutableListOf<Pair<Key, RectF>>()
        val rows = rows()
        val rowH = height.toFloat() / rows.size
        rows.forEachIndexed { rowIndex, row ->
            val totalUnits = row.sumOf { it.units.toDouble() }.toFloat()
            val unitW = width.toFloat() / totalUnits
            var x = 0f
            row.forEach { key ->
                val w = unitW * key.units
                result.add(
                    key to RectF(
                        x, rowIndex * rowH, x + w, (rowIndex + 1) * rowH,
                    ),
                )
                x += w
            }
        }
        if (symMode) cachedSymbolLayout = result else cachedLetterLayout = result
        return result
    }

    private fun invalidateKey(rect: RectF?) {
        if (rect == null) { invalidate(); return }
        // Sertakan area gelembung pratinjau di atas tombol.
        dirtyRect.set(rect.left, rect.top - dp(70f), rect.right, rect.bottom)
        invalidate(
            dirtyRect.left.toInt().coerceAtLeast(0), dirtyRect.top.toInt().coerceAtLeast(0),
            dirtyRect.right.toInt().coerceAtMost(width), dirtyRect.bottom.toInt().coerceAtMost(height),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(COLOR_BG)
        val rows = rows()
        val rowH = height.toFloat() / rows.size

        // Garis fret horizontal antar baris khas BlackBerry.
        for (i in 1 until rows.size) {
            val y = i * rowH
            canvas.drawLine(0f, y, width.toFloat(), y, fretPaint)
            fretPaint.color = Color.parseColor("#1C1E21")
            canvas.drawLine(0f, y + dp(1.2f), width.toFloat(), y + dp(1.2f), fretPaint)
            fretPaint.color = Color.parseColor("#3A3D42")
        }

        val now = System.currentTimeMillis()
        layoutKeys().forEach { (key, rect) ->
            drawKey(canvas, key, rect, now)
        }

        // Gelembung pratinjau karakter di atas tombol yang ditekan.
        val pk = pressedKey
        val pr = pressedRect
        if (pk != null && pr != null && pk.type == KeyType.CHAR) {
            val preview = outputChar(pk).toString()
            val bubbleW = dp(52f)
            val bubbleH = dp(56f)
            val cx = pr.centerX().coerceIn(bubbleW / 2, width - bubbleW / 2)
            val bubble = bubbleRect.apply {
                set(cx - bubbleW / 2, pr.top - bubbleH - dp(6f), cx + bubbleW / 2, pr.top - dp(6f))
            }
            keyPaint.color = COLOR_BUBBLE
            canvas.drawRoundRect(bubble, dp(14f), dp(14f), keyPaint)
            accentPaint.alpha = 255
            accentRect.set(bubble.left, bubble.bottom - dp(3f), bubble.right, bubble.bottom)
            canvas.drawRoundRect(accentRect, dp(2f), dp(2f), accentPaint)
            letterPaint.textSize = dp(26f)
            letterPaint.color = Color.WHITE
            canvas.drawText(
                preview, bubble.centerX(),
                bubble.centerY() - (letterPaint.descent() + letterPaint.ascent()) / 2,
                letterPaint,
            )
        }
    }

    private fun drawKey(canvas: Canvas, key: Key, rect: RectF, now: Long) {
        val isPressed = key === pressedKey
        // Animasi tekan: tombol sedikit masuk & mencerah, halus ~90 ms.
        val pressProgress = if (isPressed) {
            min(1f, (now - pressedAt) / 90f)
        } else 0f
        if (isPressed && pressProgress < 1f) {
            // Animasi tekan hanya menggambar ulang tombol ini + area
            // gelembungnya, bukan seluruh panel keyboard tiap frame.
            postInvalidateOnAnimation(
                rect.left.toInt().coerceAtLeast(0),
                (rect.top - dp(70f)).toInt().coerceAtLeast(0),
                rect.right.toInt().coerceAtMost(width),
                rect.bottom.toInt().coerceAtMost(height),
            )
        }

        val insetX = dp(2.2f) + pressProgress * dp(1.6f)
        val insetTop = dp(4f) + pressProgress * dp(2.4f)
        val insetBottom = dp(4f) - pressProgress * dp(0.8f)
        val body = bodyRect.apply {
            set(rect.left + insetX, rect.top + insetTop, rect.right - insetX, rect.bottom - insetBottom)
        }
        val radius = dp(9f)
        // Warna solid (tanpa alokasi shader per frame): badan + strip atas
        // lebih terang memberi kesan sculpted yang sama, jauh lebih murah.
        keyPaint.color = if (isPressed) COLOR_KEY_PRESSED else COLOR_KEY
        canvas.drawRoundRect(body, radius, radius, keyPaint)
        keyPaint.color = if (isPressed) COLOR_KEY_TOP_PRESSED else COLOR_KEY_TOP
        accentRect.set(body.left, body.top, body.right, body.top + dp(10f))
        canvas.drawRoundRect(accentRect, radius, radius, keyPaint)
        keyPaint.color = if (isPressed) COLOR_KEY_PRESSED else COLOR_KEY
        accentRect.set(body.left, body.top + dp(8f), body.right, body.bottom)
        canvas.drawRoundRect(accentRect, radius, radius, keyPaint)
        keyPaint.color = if (isPressed) COLOR_HIGHLIGHT_PRESSED else COLOR_HIGHLIGHT
        accentRect.set(body.left + dp(3f), body.top, body.right - dp(3f), body.top + dp(1.4f))
        canvas.drawRoundRect(accentRect, dp(1f), dp(1f), keyPaint)

        // Aksen merah saat ditekan.
        if (isPressed) {
            accentPaint.alpha = (200 * pressProgress).toInt().coerceIn(0, 255)
            accentRect.set(body.left + dp(6f), body.bottom - dp(3f), body.right - dp(6f), body.bottom - dp(1f))
            canvas.drawRoundRect(accentRect, dp(1f), dp(1f), accentPaint)
        }

        val active = when (key.type) {
            KeyType.SHIFT -> shiftOnce || capsLock
            KeyType.ALT -> altOnce || altLock
            KeyType.NUM -> altLock
            else -> false
        }

        // Label alt kecil di atas huruf.
        if (key.altLabel != null && !symMode) {
            altPaint.textSize = dp(10.5f)
            altPaint.color = if (altOnce || altLock) COLOR_ACCENT else COLOR_ALT
            canvas.drawText(key.altLabel, body.centerX(), body.top + dp(15f), altPaint)
        }

        // Label utama.
        val label = displayLabel(key)
        if (label.isNotEmpty()) {
            val isSpecial = key.type != KeyType.CHAR
            letterPaint.textSize = when {
                key.label.length > 2 -> dp(14f)
                isSpecial -> dp(16f)
                else -> dp(19f)
            }
            letterPaint.color = when {
                active -> COLOR_ACCENT
                isSpecial -> COLOR_SPECIAL
                else -> Color.WHITE
            }
            val yOffset = if (key.altLabel != null && !symMode) dp(9f) else 0f
            canvas.drawText(
                label, body.centerX(),
                body.centerY() + yOffset - (letterPaint.descent() + letterPaint.ascent()) / 2,
                letterPaint,
            )
        }

        // Indikator caps lock / alt lock: titik merah kecil.
        if ((key.type == KeyType.SHIFT && capsLock) || (key.type == KeyType.ALT && altLock)) {
            accentPaint.alpha = 255
            canvas.drawCircle(body.right - dp(9f), body.top + dp(9f), dp(2.6f), accentPaint)
        }

        // Spasi: garis pill di tengah.
        if (key.type == KeyType.SPACE) {
            keyPaint.color = COLOR_SPACE_PILL
            val pillW = body.width() * 0.34f
            accentRect.set(
                body.centerX() - pillW / 2, body.centerY() - dp(1.6f),
                body.centerX() + pillW / 2, body.centerY() + dp(1.6f),
            )
            canvas.drawRoundRect(accentRect, dp(2f), dp(2f), keyPaint)
        }
    }

    private fun displayLabel(key: Key): String {
        if (key.type == KeyType.CHAR && key.char != null && key.char.isLetter()) {
            return if (shiftOnce || capsLock) key.label.uppercase() else key.label
        }
        return key.label
    }

    private fun outputChar(key: Key): Char {
        val base = key.char ?: return ' '
        if ((altOnce || altLock) && key.altChar != null) return key.altChar
        if (base.isLetter() && (shiftOnce || capsLock)) return base.uppercaseChar()
        return base
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (activePointerId != MotionEvent.INVALID_POINTER_ID) return true
                activePointerId = event.getPointerId(0)
                val hit = layoutKeys().firstOrNull { it.second.contains(event.x, event.y) }
                pressedKey = hit?.first
                pressedRect = hit?.second
                pressedAt = System.currentTimeMillis()
                longPressFired = false
                emittedForPress = false
                if (pressedKey != null) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    handler.postDelayed(longPressRunnable, 380)
                }
                invalidateKey(pressedRect)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Jempol kedua tidak pernah mengubah target/emisi.
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                // Target dikunci sejak ACTION_DOWN (seperti tombol fisik):
                // geseran tidak memindahkan tombol, jadi tidak ada emisi
                // "mencet sendiri" saat jempol bergeser/pointer lain masuk.
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Pointer tambahan lepas: abaikan. Pointer aktif lepas
                // selagi pointer lain masih menempel: selesaikan emisi.
                if (event.getPointerId(event.actionIndex) == activePointerId) {
                    finishPress(event.getX(event.actionIndex), event.getY(event.actionIndex))
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (event.getPointerId(0) == activePointerId) {
                    finishPress(event.x, event.y)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                val rect = pressedRect
                pressedKey = null
                pressedRect = null
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidateKey(rect)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun finishPress(x: Float, y: Float) {
        handler.removeCallbacks(longPressRunnable)
        val key = pressedKey
        val rect = pressedRect
        pressedKey = null
        pressedRect = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        invalidateKey(rect)
        if (key == null || rect == null || longPressFired || emittedForPress) return
        // Lepas jauh di luar tombol = batal, bukan emisi ke tombol lain.
        val slop = dp(14f)
        val inside = x >= rect.left - slop && x <= rect.right + slop &&
            y >= rect.top - slop && y <= rect.bottom + slop
        if (!inside) return
        emittedForPress = true
        onKeyReleased(key, rect)
    }

    private fun fireLongPress() {
        val key = pressedKey ?: return
        if (key.type != KeyType.CHAR) return
        if (emittedForPress) return
        longPressFired = true
        emittedForPress = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        // Tekan lama = karakter alt; kalau tidak ada, huruf besar.
        val c = key.altChar ?: key.char?.uppercaseChar() ?: return
        listener?.onChar(c)
        consumeOnceStates()
        invalidateKey(pressedRect)
    }

    private fun onKeyReleased(key: Key, rect: RectF) {
        when (key.type) {
            KeyType.CHAR -> {
                listener?.onChar(outputChar(key))
                consumeOnceStates()
            }
            KeyType.BACKSPACE -> listener?.onBackspace()
            KeyType.ENTER -> listener?.onEnter()
            KeyType.SPACE -> listener?.onSpace()
            KeyType.SHIFT -> {
                val now = System.currentTimeMillis()
                when {
                    capsLock -> { capsLock = false; shiftOnce = false }
                    now - lastShiftTapAt < 350 -> { capsLock = true; shiftOnce = false }
                    else -> shiftOnce = !shiftOnce
                }
                lastShiftTapAt = now
            }
            KeyType.ALT -> {
                val now = System.currentTimeMillis()
                when {
                    altLock -> { altLock = false; altOnce = false }
                    now - lastAltTapAt < 350 -> { altLock = true; altOnce = false }
                    else -> altOnce = !altOnce
                }
                lastAltTapAt = now
            }
            KeyType.NUM -> {
                altLock = !altLock
                altOnce = false
            }
            KeyType.SYM -> symMode = true
            KeyType.ABC -> symMode = false
        }
        // Tombol karakter/spasi/hapus/enter: cukup gambar ulang tombol
        // itu. Shift/alt/sym mengubah label banyak tombol: full redraw
        // hanya untuk mereka.
        when (key.type) {
            KeyType.CHAR, KeyType.BACKSPACE, KeyType.ENTER,
            KeyType.SPACE -> invalidateKey(rect)
            else -> invalidate()
        }
    }

    private companion object {
        val COLOR_KEY = Color.parseColor("#1B1E23")
        val COLOR_KEY_PRESSED = Color.parseColor("#333943")
        val COLOR_KEY_TOP = Color.parseColor("#2A2E35")
        val COLOR_KEY_TOP_PRESSED = Color.parseColor("#454D59")
        val COLOR_HIGHLIGHT = Color.parseColor("#3E434B")
        val COLOR_HIGHLIGHT_PRESSED = Color.parseColor("#5A626E")
        // Warna di-cache: Color.parseColor per tombol per frame adalah
        // parsing string di jalur gambar keyboard.
        val COLOR_BG = Color.parseColor("#08090A")
        val COLOR_BUBBLE = Color.parseColor("#1E2126")
        val COLOR_ACCENT = Color.parseColor("#E5484D")
        val COLOR_ALT = Color.parseColor("#8E949E")
        val COLOR_SPECIAL = Color.parseColor("#C9CDD4")
        val COLOR_SPACE_PILL = Color.parseColor("#3E434B")
    }

    private fun consumeOnceStates() {
        if (shiftOnce) shiftOnce = false
        if (altOnce) altOnce = false
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(longPressRunnable)
        activePointerId = MotionEvent.INVALID_POINTER_ID
        pressedKey = null
        pressedRect = null
        super.onDetachedFromWindow()
    }
}
