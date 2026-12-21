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
 * - frame aplikasi home di VD dari dumpsys gfxinfo framestats
 *   (reset saat sesi mulai, dibaca sekali saat berhenti; tidak ada
 *   polling selama sesi).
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

    @Volatile private var touchAgeCount = 0L
    @Volatile private var touchAgeEmaMs = 0.0
    @Volatile private var touchAgeMaxMs = 0L
    @Volatile private var predictedMoves = 0L

    @Volatile var uiFps = 0
    @Volatile private var jankFrames = 0L
    @Volatile private var worstFrameMs = 0L
    @Volatile private var sampledFrames = 0L

    /**
     * Ringkasan frame aplikasi home di VD dari dumpsys gfxinfo
     * framestats (di-reset saat sesi mulai, dibaca saat berhenti).
     * Ini frame yang benar-benar dirender aplikasi di VD, bukan
     * frame UI overlay kita; idle lama tidak dihitung sebagai fps.
     */
    @Volatile var vdFrameSummary: String = "belum diukur sesi ini"
        private set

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
        vdFrameSummary = "belum diukur sesi ini"
        touchAgeCount = 0
        touchAgeEmaMs = 0.0
        touchAgeMaxMs = 0
        predictedMoves = 0
    }

    /** Satu MOVE geseran langsung yang diprediksi satu frame. */
    fun recordPredictedMove() {
        predictedMoves++
    }

    /** Umur event sentuh saat disubmit (ms); bukan latensi tampil. */
    fun recordTouchAge(ageMs: Long) {
        if (ageMs < 0L || ageMs > 1000L) return
        touchAgeCount++
        touchAgeEmaMs = if (touchAgeEmaMs == 0.0) ageMs.toDouble()
            else touchAgeEmaMs + (ageMs - touchAgeEmaMs) * 0.05
        if (ageMs > touchAgeMaxMs) touchAgeMaxMs = ageMs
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

    /**
     * Parse output `dumpsys gfxinfo <pkg> framestats`. Baris CSV
     * framestats: kolom ke-13 (0-based) = FrameCompleted (ns).
     * Interval antar FrameCompleted = irama frame aplikasi di VD.
     * fps aktif dihitung dari interval <=50ms saja (diam/idle bukan
     * frame drop); drop dihitung dari semua interval <1 detik.
     * Bila framestats kosong, fallback ringkasan gfxinfo biasa
     * (total/janky/persentil) dan dinyatakan apa adanya.
     */
    fun recordVdGfxInfo(output: String, label: String, wasReset: Boolean = true) {
        val completed = ArrayList<Long>()
        for (line in output.lineSequence()) {
            val parts = line.trim().split(',')
            if (parts.size < 14) continue
            val value = parts[13].trim().toLongOrNull() ?: continue
            if (value > 0L) completed.add(value)
        }
        if (completed.size >= 3) {
            var intervals = 0
            var activeIntervals = 0
            var activeSumMs = 0.0
            var over25 = 0
            var over50 = 0
            var worstMs = 0.0
            for (i in 1 until completed.size) {
                val deltaMs = (completed[i] - completed[i - 1]) / 1_000_000.0
                if (deltaMs <= 0.0 || deltaMs >= 1000.0) continue
                intervals++
                if (deltaMs > worstMs) worstMs = deltaMs
                if (deltaMs > 25.0) over25++
                if (deltaMs > 50.0) over50++
                if (deltaMs <= 50.0) {
                    activeIntervals++
                    activeSumMs += deltaMs
                }
            }
            if (intervals > 0 && activeIntervals > 0) {
                val activeFps = 1000.0 / (activeSumMs / activeIntervals)
                vdFrameSummary =
                    "$label ${completed.size} frame, " +
                    "fps aktif ${"%.0f".format(activeFps)}, " +
                    "interval >25ms $over25, >50ms $over50 " +
                    "dari $intervals, terburuk ${"%.0f".format(worstMs)} ms " +
                    "(gfxinfo framestats" +
                    (if (wasReset) ")" else ", tidak di-reset di awal sesi)")
                return
            }
        }
        // Fallback: ringkasan gfxinfo (tanpa framestats terbaca).
        fun grab(label: String): String? =
            Regex("$label:\\s*([0-9]+)").find(output)?.groupValues?.get(1)
        val total = grab("Total frames rendered")
        val janky = grab("Janky frames")
        val p90 = grab("90th percentile")
        vdFrameSummary = if (total != null) {
            "$label total $total frame, janky ${janky ?: "-"}, " +
                "p90 ${p90 ?: "-"}ms (gfxinfo ringkasan; framestats kosong)"
        } else {
            "tidak terukur (gfxinfo $label kosong/ditolak)"
        }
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
            ", frame terburuk ${worstFrameMs} ms" +
            (if (touchAgeCount > 0) {
                "; sentuh->submit rata-rata " +
                    "${"%.1f".format(touchAgeEmaMs)} ms maks " +
                    "$touchAgeMaxMs ms (umur event: batching sistem, " +
                    "unbuffered dispatch aktif; bukan latensi tampil)"
            } else {
                ""
            }) +
            (if (predictedMoves > 0) {
                "; prediksi sentuh $predictedMoves event"
            } else {
                ""
            }) +
            "; frame VD: $vdFrameSummary"
    }
}
