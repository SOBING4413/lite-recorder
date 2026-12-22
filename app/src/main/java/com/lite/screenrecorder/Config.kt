package com.lite.screenrecorder

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import kotlin.math.min

enum class Container { MP4, WEBM, OGG, WAV }

class RecorderConfig(
    val screen: Boolean,
    val vcodec: String,
    val width: Int,
    val height: Int,
    val dpi: Int,
    val fps: Int,
    val videoBitrate: Int,
    val internalAudio: Boolean,
    val mic: Boolean,
    val container: Container,
    val audioBitrate: Int,
    val sampleRate: Int,
    val internalGain: Float,
    val micGain: Float,
    val prefix: String,
    val folder: String
) {
    val hasAudio: Boolean get() = internalAudio || mic

    /** Audio internal dan perekaman layar sama-sama butuh izin MediaProjection. */
    val needsProjection: Boolean get() = screen || internalAudio

    val isWav: Boolean get() = container == Container.WAV
    val isOpus: Boolean get() = container == Container.WEBM || container == Container.OGG

    val extension: String
        get() = when (container) {
            Container.MP4 -> if (screen) "mp4" else "m4a"
            Container.WEBM -> "webm"
            Container.OGG -> "ogg"
            Container.WAV -> "wav"
        }

    val mimeType: String
        get() = when (container) {
            Container.MP4 -> if (screen) "video/mp4" else "audio/mp4"
            Container.WEBM -> "video/webm"
            Container.OGG -> "audio/ogg"
            Container.WAV -> "audio/x-wav"
        }
}

object ConfigBuilder {

    fun build(ctx: Context): RecorderConfig {
        val p = Prefs(ctx)
        val screen = p.s(Prefs.TYPE) == "screen"
        val vcodec = p.s(Prefs.VCODEC)

        var src = p.s(Prefs.ASRC)
        if (!screen && src == "none") src = "internal"
        val internal = src == "internal" || src == "both"
        val mic = src == "mic" || src == "both"

        // Ukuran layar sebenarnya
        val dm = DisplayMetrics()
        val display = ctx.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(dm)
        } else {
            dm.setTo(ctx.resources.displayMetrics)
        }
        var w = dm.widthPixels
        var h = dm.heightPixels

        when (p.s(Prefs.ORIENT)) {
            "portrait" -> if (w > h) { val t = w; w = h; h = t }
            "landscape" -> if (h > w) { val t = w; w = h; h = t }
        }

        val target = p.s(Prefs.RES).toIntOrNull() ?: 720
        if (target > 0) {
            val shortSide = min(w, h)
            if (shortSide > target) {
                val scale = target.toFloat() / shortSide
                w = (w * scale).toInt()
                h = (h * scale).toInt()
            }
        }
        w = (w / 2) * 2
        h = (h / 2) * 2

        val fps = p.s(Prefs.FPS).toIntOrNull() ?: 30
        val bitrate = p.s(Prefs.BITRATE).let {
            if (it == "auto") (w.toLong() * h * fps / 10).toInt().coerceIn(1_500_000, 12_000_000)
            else (it.toIntOrNull() ?: 4) * 1_000_000
        }

        val container = if (screen) {
            if (vcodec == "vp8") Container.WEBM else Container.MP4
        } else {
            when (p.s(Prefs.AFORMAT)) {
                "ogg" -> Container.OGG
                "wav" -> Container.WAV
                else -> Container.MP4
            }
        }
        val opus = container == Container.WEBM || container == Container.OGG
        // Encoder Opus bawaan Android hanya menerima 48 kHz.
        val sampleRate = if (opus) 48000 else (p.s(Prefs.SRATE).toIntOrNull() ?: 44100)

        return RecorderConfig(
            screen = screen,
            vcodec = vcodec,
            width = w,
            height = h,
            dpi = dm.densityDpi,
            fps = fps,
            videoBitrate = bitrate,
            internalAudio = internal,
            mic = mic,
            container = container,
            audioBitrate = (p.s(Prefs.ABITRATE).toIntOrNull() ?: 128) * 1000,
            sampleRate = sampleRate,
            internalGain = p.i(Prefs.GAIN_INT) / 100f,
            micGain = p.i(Prefs.GAIN_MIC) / 100f,
            prefix = Util.cleanName(p.s(Prefs.PREFIX), "Rec"),
            folder = Util.cleanName(p.s(Prefs.FOLDER), "LiteRecorder")
        )
    }
}
