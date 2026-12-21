package com.kerenpandi.virtualdisplay

/**
 * Nama lama sebelum v2.1.0. Home di layar virtual sekarang adalah
 * [SecondaryHomeActivity] (secondary home launcher); alias ini hanya
 * menjaga kompatibilitas nama dan tidak dipakai di manifest.
 */
@Deprecated("Gunakan SecondaryHomeActivity", ReplaceWith("SecondaryHomeActivity"))
typealias DemoActivity = SecondaryHomeActivity
