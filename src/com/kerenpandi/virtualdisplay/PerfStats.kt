package com.kerenpandi.virtualdisplay

/**
 * Statistik performa ringan dan jujur untuk diagnostik Pengaturan/log.
 *
 * Yang diukur persis:
 * - durasi submit injeksi input lewat AIDL oneway dari proses aplikasi
 *   (waktu memarshal + mengirim transaksi binder; BUKAN latensi ujung
 *   ke ujung sampai aplikasi di VD bereaksi, itu tidak bisa diukur
 *   dari sini dan tidak diklaim);
 * - jumlah event input yang disubmit + laju event/detik jendela terakhir;
 * - FPS frame UI aplikasi sendiri dari sampling Choreographer berkala
 *   (bukan FPS buffer virtual display; panel Redmi 12C maks 60Hz),
 *   frame jank (>2x interval 60Hz) dan frame terburuk selama sampling.
 *
 * Pencatatan dibuat semurah mungkin agar tidak menjadi beban sendiri:
 * hanya aritmetika primitif di jalur panas, tanpa alokasi/string.
 */
object PerfStats {

    @Volatile private var injectCount = 0L
    @Volatile private var injectEmaNanos = 0.0
    @Volatile private var injectMaxNanos = 0L
    @Volatile private var windowStartNanos = 0L
    @Volatile private var windowCount = 0L
    @Volatile private var eventsPerSecond = 0L

    @Volatile var uiFps = 0
    @Volatile private var jankFrames = 0L
    @Volatile private var worstFrameMs = 0L
    @Volatile private var sampledFrames = 0L

    fun reset() {
        injectCount = 0
        injectEmaNanos = 0.0
        injectMaxNanos = 0
        windowStartNanos = 0
        windowCount = 0
        eventsPerSecond = 0
        jankFrames = 0
        worstFrameMs = 0
        sampledFrames = 0
    }

    /** Catat satu submit injeksi input. Dipanggil di jalur panas. */
    fun recordInject(durationNanos: Long, endNanos: Long) {
        injectCount++
        injectEmaNanos = if (injectEmaNanos == 0.0) {
            durationNanos.toDouble()
        } else {
            injectEmaNanos + (durationNanos - injectEmaNanos) * 0.05
        }
        if (durationNanos > injectMaxNanos) injectMaxNanos = durationNanos
        if (windowStartNanos == 0L) windowStartNanos = endNanos
        windowCount++
        val elapsed = endNanos - windowStartNanos
        if (elapsed >= 1_000_000_000L) {
            eventsPerSecond = windowCount * 1_000_000_000L / elapsed
            windowStartNanos = endNanos
            windowCount = 0
        }
    }

    /** Catat interval antar frame UI selama jendela sampling. */
    fun recordFrame(deltaMs: Long) {
        sampledFrames++
        if (deltaMs > worstFrameMs) worstFrameMs = deltaMs
        // >2 interval vsync 60Hz = minimal satu frame terlewat.
        if (deltaMs > 34L) jankFrames++
    }

    fun summary(): String {
        val avgMs = injectEmaNanos / 1_000_000.0
        val maxMs = injectMaxNanos / 1_000_000.0
        return "input $injectCount event" +
            (if (eventsPerSecond > 0) " (~$eventsPerSecond/detik)" else "") +
            ", submit AIDL rata-rata ${"%.2f".format(avgMs)} ms" +
            " maks ${"%.2f".format(maxMs)} ms" +
            "; frame UI ~$uiFps fps (sampling, panel maks 60Hz)" +
            ", jank $jankFrames/$sampledFrames frame" +
            ", frame terburuk ${worstFrameMs} ms"
    }
}
