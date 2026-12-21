package com.kerenpandi.virtualdisplay

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * UserService Shizuku: kelas ini diinstansiasi oleh server Shizuku di proses
 * terpisah dengan identitas shell (uid 2000, mode ADB/wireless debugging)
 * atau root. Di sinilah perintah privileged dijalankan:
 *
 * - `am start --display <id> -n <komponen>` untuk meluncurkan aplikasi
 *   pihak ketiga ke virtual display.
 * - `input -d <id> tap/swipe/keyevent ...` untuk meneruskan sentuhan dan
 *   tombol navigasi ke virtual display.
 *
 * Catatan latensi: setiap perintah `input`/`am` adalah proses baru, jadi ada
 * jeda puluhan–ratusan milidetik per perintah. Tap dan swipe diskrit terasa
 * cukup responsif; drag kontinu per-frame tidak cocok dengan pendekatan ini.
 */
class PrivilegedService : IPrivilegedService.Stub {

    /** Konstruktor wajib untuk Shizuku. */
    constructor() {
        Log.i(TAG, "PrivilegedService dibuat (uid=${android.os.Process.myUid()})")
    }

    /** Konstruktor dengan Context, tersedia sejak Shizuku API v13. */
    constructor(context: Context) {
        Log.i(TAG, "PrivilegedService dibuat dengan Context: $context")
    }

    override fun destroy() {
        Log.i(TAG, "destroy() dipanggil, proses privileged berhenti.")
        System.exit(0)
    }

    override fun runCommand(command: Array<String>): String {
        return try {
            val process = ProcessBuilder(*command)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    output.append(line).append('\n')
                }
            }
            val exit = process.waitFor()
            "exit=$exit\n${output.toString().trim()}"
        } catch (e: Exception) {
            "exit=-1\n${e.javaClass.simpleName}: ${e.message}"
        }
    }

    companion object {
        private const val TAG = "PrivilegedService"
    }
}
