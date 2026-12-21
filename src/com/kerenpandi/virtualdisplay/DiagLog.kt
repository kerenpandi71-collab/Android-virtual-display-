package com.kerenpandi.virtualdisplay

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Log diagnosis persisten sederhana (file internal aplikasi).
 *
 * Mencatat peristiwa penting sesi bertimestamp agar bisa disalin dari
 * Pengaturan > Diagnostik dan dikirim ke pengembang saat ada masalah.
 * Dibatasi ±200 baris / 64KB (rotasi: baris tertua dibuang).
 *
 * Privasi: hanya peristiwa teknis (sesi, display, home, IME, guard,
 * error). TIDAK mencatat ketikan, isi layar, atau data pribadi pengguna.
 */
object DiagLog {

    private const val FILE_NAME = "diag_log.txt"
    private const val MAX_LINES = 200
    private const val MAX_BYTES = 64 * 1024

    @Volatile
    private var appContext: Context? = null

    /** Naik tiap log berubah; UI cukup membaca file bila versi berubah. */
    @Volatile
    var version: Long = 0L
        private set

    // Penulisan file di thread latar: append() di jalur sesi/UI tidak
    // pernah menyentuh disk, jadi log tidak bisa menyebabkan jank.
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "diag-log").apply { isDaemon = true }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun file(): File? = appContext?.let { File(it.filesDir, FILE_NAME) }

    fun append(message: String) {
        val f = file() ?: return
        writer.execute { appendNow(f, message) }
    }

    @Synchronized
    private fun appendNow(f: File, message: String) {
        try {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(Date())
            // Satu peristiwa = satu baris agar rotasi/salin rapi.
            val line = "[$stamp] " + message.replace('\n', ' ').trim() + "\n"
            f.appendText(line)
            version++
            if (f.length() > MAX_BYTES / 2) rotate(f)
        } catch (e: Throwable) {
            // Log diagnosis tidak boleh menjatuhkan sesi.
        }
    }

    private fun rotate(f: File) {
        val lines = f.readLines()
        if (lines.size > MAX_LINES) {
            f.writeText(lines.takeLast(MAX_LINES).joinToString("\n") + "\n")
        } else if (f.length() > MAX_BYTES) {
            // Baris sangat panjang: potong dari depan sampai muat.
            var text = f.readText()
            while (text.length > MAX_BYTES) {
                val cut = text.indexOf('\n')
                if (cut < 0) break
                text = text.substring(cut + 1)
            }
            f.writeText(text)
        }
    }

    fun read(): String {
        flush()
        return readNow()
    }

    /** Tunggu antrean tulis selesai (untuk Salin Log). */
    private fun flush() {
        val latch = CountDownLatch(1)
        writer.execute { latch.countDown() }
        try {
            latch.await(2, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    @Synchronized
    private fun readNow(): String {
        val f = file() ?: return ""
        return try {
            if (f.exists()) f.readText().trimEnd() else ""
        } catch (e: Throwable) {
            ""
        }
    }

    fun clear() {
        flush()
        clearNow()
    }

    @Synchronized
    private fun clearNow() {
        try {
            file()?.writeText("")
            version++
        } catch (e: Throwable) {
            // Abaikan: tombol Hapus tetap memberi umpan balik ke pengguna.
        }
    }
}
