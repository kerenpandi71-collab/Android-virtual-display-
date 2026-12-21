package com.kerenpandi.virtualdisplay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * Keyboard QWERTY gaya BlackBerry buatan sendiri (panel di dalam aplikasi,
 * bukan IME sistem). Empat baris tombol "sculpted" dipisahkan garis fret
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

    /** Hitung rect tiap tombol untuk ukuran view saat ini. */
    private fun layoutKeys(): List<Pair<Key, RectF>> {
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
        return result
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.parseColor("#08090A"))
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
            val bubble = RectF(cx - bubbleW / 2, pr.top - bubbleH - dp(6f), cx + bubbleW / 2, pr.top - dp(6f))
            keyPaint.shader = null
            keyPaint.color = Color.parseColor("#1E2126")
            canvas.drawRoundRect(bubble, dp(14f), dp(14f), keyPaint)
            accentPaint.alpha = 255
            canvas.drawRoundRect(
                RectF(bubble.left, bubble.bottom - dp(3f), bubble.right, bubble.bottom),
                dp(2f), dp(2f), accentPaint,
            )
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
        if (isPressed && pressProgress < 1f) postInvalidateOnAnimation()

        val insetX = dp(2.2f) + pressProgress * dp(1.6f)
        val insetTop = dp(4f) + pressProgress * dp(2.4f)
        val insetBottom = dp(4f) - pressProgress * dp(0.8f)
        val body = RectF(rect.left + insetX, rect.top + insetTop, rect.right - insetX, rect.bottom - insetBottom)
        val radius = dp(9f)

        val topColor = if (isPressed) Color.parseColor("#3D434C") else Color.parseColor("#26292E")
        val bottomColor = if (isPressed) Color.parseColor("#22262C") else Color.parseColor("#121316")
        keyPaint.shader = LinearGradient(
            body.left, body.top, body.left, body.bottom,
            topColor, bottomColor, Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(body, radius, radius, keyPaint)
        keyPaint.shader = null

        // Highlight tipis di tepi atas (efek sculpted).
        keyPaint.color = Color.parseColor(if (isPressed) "#5A626E" else "#3E434B")
        canvas.drawRoundRect(
            RectF(body.left + dp(3f), body.top, body.right - dp(3f), body.top + dp(1.4f)),
            dp(1f), dp(1f), keyPaint,
        )

        // Aksen merah saat ditekan.
        if (isPressed) {
            accentPaint.alpha = (200 * pressProgress).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(
                RectF(body.left + dp(6f), body.bottom - dp(3f), body.right - dp(6f), body.bottom - dp(1f)),
                dp(1f), dp(1f), accentPaint,
            )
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
            altPaint.color = if (altOnce || altLock) {
                Color.parseColor("#E5484D")
            } else {
                Color.parseColor("#8E949E")
            }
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
                active -> Color.parseColor("#E5484D")
                isSpecial -> Color.parseColor("#C9CDD4")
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
            keyPaint.color = Color.parseColor("#3E434B")
            val pillW = body.width() * 0.34f
            canvas.drawRoundRect(
                RectF(
                    body.centerX() - pillW / 2, body.centerY() - dp(1.6f),
                    body.centerX() + pillW / 2, body.centerY() + dp(1.6f),
                ),
                dp(2f), dp(2f), keyPaint,
            )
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
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val hit = layoutKeys().firstOrNull { it.second.contains(event.x, event.y) }
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    pressedKey = hit?.first
                    pressedRect = hit?.second
                    pressedAt = System.currentTimeMillis()
                    longPressFired = false
                    if (pressedKey != null) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        handler.postDelayed(longPressRunnable, 380)
                    }
                    invalidate()
                } else if (hit?.first !== pressedKey && !longPressFired) {
                    // Geser ke tombol lain sebelum dilepas: pindah target.
                    pressedKey = hit?.first
                    pressedRect = hit?.second
                    pressedAt = System.currentTimeMillis()
                    handler.removeCallbacks(longPressRunnable)
                    if (pressedKey != null) handler.postDelayed(longPressRunnable, 380)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                val key = pressedKey
                pressedKey = null
                pressedRect = null
                invalidate()
                if (key != null && !longPressFired) onKeyReleased(key)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                pressedKey = null
                pressedRect = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun fireLongPress() {
        val key = pressedKey ?: return
        if (key.type != KeyType.CHAR) return
        longPressFired = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        // Tekan lama = karakter alt; kalau tidak ada, huruf besar.
        val c = key.altChar ?: key.char?.uppercaseChar() ?: return
        listener?.onChar(c)
        consumeOnceStates()
        invalidate()
    }

    private fun onKeyReleased(key: Key) {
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
        invalidate()
    }

    private fun consumeOnceStates() {
        if (shiftOnce) shiftOnce = false
        if (altOnce) altOnce = false
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }
}
