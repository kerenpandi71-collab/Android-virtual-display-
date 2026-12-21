package com.kerenpandi.virtualdisplay

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo

/**
 * Keyboard BlackBerry sebagai IME sistem sungguhan.
 *
 * Kenapa perlu: panel keyboard di MainActivity saja tidak dikenal Android
 * sebagai keyboard. Begitu aplikasi di virtual display memfokuskan kolom
 * teks, sistem menampilkan IME default pengguna (Gboard/MIUI keyboard)
 * yang menimpa dan mengganggu. Dengan IME ini aktif sementara selama
 * virtual display hidup (diganti/dipulihkan otomatis oleh MainActivity
 * lewat Shizuku), yang muncul saat kolom teks fokus adalah keyboard
 * BlackBerry yang sama, di area bawah yang sama.
 *
 * Ketikan panel bawah overlay masuk lewat InputConnection editor tujuan
 * (commitText/deleteSurroundingText/performEditorAction), bukan injeksi,
 * satu jalur anti-dobel lewat [ImeBridge].
 *
 * Jendela IME ini SENGAJA kosong/tidak ditampilkan: yang terlihat dan
 * disentuh pengguna adalah panel keyboard BlackBerry + trackpad di
 * jendela overlay aksesibilitas. Bila IME menggambar KeyboardView lagi
 * di dalam virtual display, akan ada keyboard dobel menutupi konten
 * (persis masalah Gboard di bukti uji v2.8.1).
 */
class BlackBerryInputMethodService : InputMethodService() {

    private var editorInfo: EditorInfo? = null

    private val panelHandler = object : ImeBridge.PanelHandler {
        override fun onChar(c: Char): Boolean = commit(c.toString())
        override fun onSpace(): Boolean = commit(" ")
        override fun onBackspace(): Boolean = deleteBackward()
        override fun onEnter(): Boolean = enter()
    }

    /** View kosong 1px: panel overlay yang jadi keyboard terlihat. */
    override fun onCreateInputView(): View = View(this).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 1,
        )
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /** Jangan tampilkan jendela IME; panel BlackBerry overlay yang tampil. */
    override fun onEvaluateInputViewShown(): Boolean = false

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        editorInfo = info
        ImeBridge.imeConnected = true
        ImeBridge.handler = panelHandler
    }

    override fun onFinishInput() {
        ImeBridge.imeConnected = false
        if (ImeBridge.handler === panelHandler) ImeBridge.handler = null
        super.onFinishInput()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        editorInfo = info
        ImeBridge.imeConnected = true
        ImeBridge.handler = panelHandler
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        ImeBridge.imeConnected = false
        if (ImeBridge.handler === panelHandler) ImeBridge.handler = null
        super.onFinishInputView(finishingInput)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        ImeBridge.imeVisible = true
        ImeBridge.handler = panelHandler
    }

    override fun onWindowHidden() {
        ImeBridge.imeVisible = false
        super.onWindowHidden()
    }

    override fun onDestroy() {
        ImeBridge.imeVisible = false
        ImeBridge.imeConnected = false
        if (ImeBridge.handler === panelHandler) ImeBridge.handler = null
        super.onDestroy()
    }

    private fun commit(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        return try {
            ic.commitText(text, 1)
        } catch (e: Throwable) {
            false
        }
    }

    private fun deleteBackward(): Boolean {
        val ic = currentInputConnection ?: return false
        return try {
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) {
                ic.commitText("", 1)
            } else if (!ic.deleteSurroundingText(1, 0)) {
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
                true
            } else {
                true
            }
        } catch (e: Throwable) {
            false
        }
    }

    private fun enter(): Boolean {
        val ic = currentInputConnection ?: return false
        val info = editorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val multiline = ((info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        return try {
            if (!multiline && action != EditorInfo.IME_ACTION_NONE &&
                action != EditorInfo.IME_ACTION_UNSPECIFIED
            ) {
                ic.performEditorAction(action)
            } else {
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                true
            }
        } catch (e: Throwable) {
            false
        }
    }
}
