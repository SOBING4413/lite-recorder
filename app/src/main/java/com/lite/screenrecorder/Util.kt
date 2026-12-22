package com.lite.screenrecorder

import android.content.Context
import java.util.Locale

object Util {
    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun fmtTime(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    fun fmtSize(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        else -> String.format(Locale.US, "%d KB", bytes / 1024)
    }

    /** Hanya huruf, angka, spasi, "_" dan "-" supaya aman dipakai sebagai nama file/folder. */
    fun cleanName(s: String, fallback: String): String {
        val c = s.filter { it.isLetterOrDigit() || it == ' ' || it == '_' || it == '-' }.trim()
        return if (c.isEmpty()) fallback else c.take(40)
    }
}
