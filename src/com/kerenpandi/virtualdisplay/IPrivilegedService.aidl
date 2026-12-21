package com.kerenpandi.virtualdisplay;

/**
 * Antarmuka proses privileged Shizuku (UserService).
 * Proses ini berjalan dengan identitas shell (uid 2000) atau root,
 * sehingga bisa menjalankan perintah seperti `am start --display ...`
 * dan `input -d ...` yang tidak bisa dijalankan aplikasi biasa.
 */
interface IPrivilegedService {

    // Metode destroy wajib dari server Shizuku (transaksi khusus).
    void destroy() = 16777114;

    /**
     * Jalankan satu perintah shell dan kembalikan gabungan stdout+stderr
     * beserta kode keluarnya, format: "exit=<kode>\n<output>".
     */
    String runCommand(in String[] command) = 1;
}
