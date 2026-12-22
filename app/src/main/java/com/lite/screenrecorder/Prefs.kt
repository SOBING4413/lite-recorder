package com.lite.screenrecorder

import android.content.Context
import android.content.SharedPreferences

class Option(val value: String, val label: String, val short: String = label)

/** Daftar pilihan yang dipakai bersama oleh layar Pengaturan dan Beranda. */
object Options {
    val type = listOf(
        Option("screen", "Rekam layar (video)", "Layar"),
        Option("audio", "Hanya suara", "Suara")
    )
    val vcodec = listOf(
        Option("h264", "MP4 · H.264 (paling kompatibel)", "MP4 H.264"),
        Option("hevc", "MP4 · HEVC/H.265 (file lebih kecil)", "MP4 HEVC"),
        Option("vp8", "WebM · VP8 (terbuka, lebih berat)", "WebM VP8")
    )
    val res = listOf(
        Option("480", "480p (hemat)", "480p"),
        Option("720", "720p (seimbang)", "720p"),
        Option("1080", "1080p (tajam)", "1080p"),
        Option("0", "Asli sesuai layar", "Resolusi asli")
    )
    val fps = listOf(
        Option("24", "24 fps (sinematik)", "24 fps"),
        Option("30", "30 fps (standar)", "30 fps"),
        Option("60", "60 fps (halus, untuk game)", "60 fps")
    )
    val bitrate = listOf(
        Option("auto", "Otomatis"),
        Option("2", "2 Mbps (kecil)"),
        Option("4", "4 Mbps"),
        Option("6", "6 Mbps"),
        Option("8", "8 Mbps"),
        Option("12", "12 Mbps"),
        Option("20", "20 Mbps (kualitas tinggi)")
    )
    val orient = listOf(
        Option("auto", "Ikuti layar saat mulai"),
        Option("portrait", "Selalu potret"),
        Option("landscape", "Selalu lanskap")
    )
    val asrc = listOf(
        Option("internal", "Audio internal (suara dari aplikasi)", "Audio internal"),
        Option("mic", "Mikrofon", "Mikrofon"),
        Option("both", "Internal + mikrofon", "Internal + mic"),
        Option("none", "Tanpa suara (hanya mode layar)", "Tanpa suara")
    )
    val aformat = listOf(
        Option("m4a", "M4A · AAC (disarankan)", "M4A"),
        Option("ogg", "OGG · Opus (kecil, kualitas bagus)", "OGG Opus"),
        Option("wav", "WAV · tanpa kompresi (besar)", "WAV")
    )
    val abitrate = listOf(
        Option("64", "64 kbps (suara/ucapan)"),
        Option("96", "96 kbps"),
        Option("128", "128 kbps (standar)"),
        Option("192", "192 kbps"),
        Option("256", "256 kbps (musik)")
    )
    val srate = listOf(
        Option("44100", "44,1 kHz"),
        Option("48000", "48 kHz")
    )
    val countdown = listOf(
        Option("0", "Tanpa hitung mundur"),
        Option("3", "3 detik"),
        Option("5", "5 detik"),
        Option("10", "10 detik")
    )
    val autostop = listOf(
        Option("0", "Tidak dibatasi"),
        Option("5", "5 menit"),
        Option("15", "15 menit"),
        Option("30", "30 menit"),
        Option("60", "1 jam"),
        Option("120", "2 jam")
    )

    fun label(list: List<Option>, value: String): String =
        list.firstOrNull { it.value == value }?.label ?: value

    fun short(list: List<Option>, value: String): String =
        list.firstOrNull { it.value == value }?.short ?: value
}

class Prefs(ctx: Context) {
    private val sp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun s(k: String): String = sp.getString(k, DEF[k] as String) ?: (DEF[k] as String)
    fun i(k: String): Int = sp.getInt(k, DEF[k] as Int)
    fun b(k: String): Boolean = sp.getBoolean(k, DEF[k] as Boolean)

    fun putS(k: String, v: String) = sp.edit().putString(k, v).apply()
    fun putI(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    fun putB(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    fun clear() = sp.edit().clear().apply()

    companion object {
        const val TYPE = "type"
        const val VCODEC = "vcodec"
        const val RES = "res"
        const val FPS = "fps"
        const val BITRATE = "bitrate"
        const val ORIENT = "orient"
        const val ASRC = "asrc"
        const val AFORMAT = "aformat"
        const val ABITRATE = "abitrate"
        const val SRATE = "srate"
        const val GAIN_INT = "gain_int"
        const val GAIN_MIC = "gain_mic"
        const val COUNTDOWN = "countdown"
        const val AUTOSTOP = "autostop"
        const val OVERLAY = "overlay"
        const val SHAKE = "shake"
        const val VIBRATE = "vibrate"
        const val HIDEAPP = "hideapp"
        const val WAKELOCK = "wakelock"
        const val LOWSTORAGE = "lowstorage"
        const val PREFIX = "prefix"
        const val FOLDER = "folder"

        val DEF: Map<String, Any> = mapOf(
            TYPE to "screen",
            VCODEC to "h264",
            RES to "720",
            FPS to "30",
            BITRATE to "auto",
            ORIENT to "auto",
            ASRC to "internal",
            AFORMAT to "m4a",
            ABITRATE to "128",
            SRATE to "44100",
            GAIN_INT to 100,
            GAIN_MIC to 100,
            COUNTDOWN to "3",
            AUTOSTOP to "0",
            OVERLAY to false,
            SHAKE to false,
            VIBRATE to true,
            HIDEAPP to true,
            WAKELOCK to true,
            LOWSTORAGE to true,
            PREFIX to "Rec",
            FOLDER to "LiteRecorder"
        )
    }
}
