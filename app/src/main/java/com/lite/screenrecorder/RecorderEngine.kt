package com.lite.screenrecorder

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Inti perekam.
 *
 * Mode layar : layar -> MediaCodec (H.264 / HEVC / VP8) + audio -> MediaCodec (AAC / Opus) -> MediaMuxer
 * Mode suara : audio -> MediaCodec (AAC / Opus) -> MediaMuxer (M4A / OGG), atau PCM langsung ke WAV
 *
 * Audio internal diambil lewat AudioPlaybackCapture (Android 10+). Yang ditangkap adalah stream
 * audio aplikasi sebelum diarahkan ke speaker/headset, jadi headset tidak memengaruhi hasil.
 */
class RecorderEngine(
    private val ctx: Context,
    private val projection: MediaProjection?,
    private val cfg: RecorderConfig,
    private val onFinished: (Uri?, String?) -> Unit
) {
    private companion object {
        const val TAG = "RecorderEngine"
        const val CHANNELS = 2
        const val CHUNK_FRAMES = 1024
        const val DEQUEUE_TIMEOUT_US = 10_000L
    }

    private val sampleRate = cfg.sampleRate

    private val stopFlag = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    @Volatile private var failed = false
    @Volatile private var error: String? = null
    @Volatile private var samplesWritten = 0

    /** 0..100, puncak volume terakhir (untuk level meter). */
    @Volatile var level = 0
        private set

    @Volatile var isPaused = false
        private set
    @Volatile private var pauseStartUs = 0L
    @Volatile private var pausedTotalUs = 0L

    private var uri: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var muxer: MediaMuxer? = null
    private var wavOut: FileOutputStream? = null
    @Volatile private var wavBytes = 0L
    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var display: VirtualDisplay? = null
    private var inputSurface: Surface? = null
    private var internalRec: AudioRecord? = null
    private var micRec: AudioRecord? = null
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    private var startUs = 0L

    private var outW = cfg.width
    private var outH = cfg.height

    // Muxer baru dijalankan setelah semua track terdaftar.
    private val muxLock = ReentrantLock()
    private val muxCond = muxLock.newCondition()
    private var expectedTracks = 0
    private var addedTracks = 0
    private var muxerStarted = false
    private var audioTrack = -1

    private fun nowUs() = System.nanoTime() / 1000

    // ------------------------------------------------------------------ API

    fun start() {
        try {
            startUs = nowUs()
            openOutput()
            if (cfg.screen) setupVideo()
            if (cfg.hasAudio) setupAudio()
            expectedTracks = (if (cfg.screen) 1 else 0) + (if (cfg.hasAudio && !cfg.isWav) 1 else 0)

            if (cfg.screen) videoThread = thread(name = "rec-video") { videoLoop() }
            if (cfg.hasAudio) audioThread = thread(name = "rec-audio") { audioLoop() }
        } catch (e: Exception) {
            Log.e(TAG, "start gagal", e)
            failed = true
            error = e.message ?: e.javaClass.simpleName
            stopped.set(true)
            stopFlag.set(true)
            finish()
            throw e
        }
    }

    /** Aman dipanggil berkali-kali dan dari thread mana pun. */
    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        try { display?.release() } catch (_: Exception) {}
        display = null
        stopFlag.set(true)
        thread(name = "rec-finish") {
            try {
                videoThread?.join(6000)
                audioThread?.join(6000)
            } catch (_: InterruptedException) {
            }
            finish()
        }
    }

    fun pause() {
        if (isPaused || stopped.get()) return
        pauseStartUs = nowUs()
        isPaused = true
    }

    fun resume() {
        if (!isPaused) return
        pausedTotalUs += nowUs() - pauseStartUs
        isPaused = false
        // Minta keyframe baru supaya video langsung bisa diputar dari titik lanjut.
        try {
            videoCodec?.setParameters(Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            })
        } catch (_: Exception) {
        }
    }

    /** Lama rekaman bersih (tidak termasuk waktu jeda), dalam milidetik. */
    fun elapsedMs(): Long {
        val now = nowUs()
        val paused = pausedTotalUs + if (isPaused) now - pauseStartUs else 0L
        return ((now - startUs - paused) / 1000).coerceAtLeast(0)
    }

    // ---------------------------------------------------------------- output

    private fun openOutput() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "${cfg.prefix}_$stamp.${cfg.extension}"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, cfg.mimeType)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                (if (cfg.screen) "Movies/" else "Music/") + cfg.folder
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (cfg.screen) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

        val u = ctx.contentResolver.insert(collection, values)
            ?: throw IOException("Gagal membuat file di penyimpanan")
        uri = u
        val p = ctx.contentResolver.openFileDescriptor(u, "rw")
            ?: throw IOException("Gagal membuka file output")
        pfd = p

        if (cfg.isWav) {
            val out = FileOutputStream(p.fileDescriptor)
            out.write(wavHeader(0))
            wavOut = out
        } else {
            val fmt = when (cfg.container) {
                Container.WEBM -> MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                Container.OGG -> MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }
            muxer = MediaMuxer(p.fileDescriptor, fmt)
        }
    }

    private fun wavHeader(dataLen: Long): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray())
        b.putInt((36 + dataLen).toInt())
        b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray())
        b.putInt(16)
        b.putShort(1)
        b.putShort(CHANNELS.toShort())
        b.putInt(sampleRate)
        b.putInt(sampleRate * CHANNELS * 2)
        b.putShort((CHANNELS * 2).toShort())
        b.putShort(16)
        b.put("data".toByteArray())
        b.putInt(dataLen.toInt())
        return b.array()
    }

    // ----------------------------------------------------------------- setup

    private fun setupVideo() {
        val proj = projection ?: throw IllegalStateException("Izin rekam layar tidak tersedia")

        var mime = when (cfg.vcodec) {
            "hevc" -> MediaFormat.MIMETYPE_VIDEO_HEVC
            "vp8" -> MediaFormat.MIMETYPE_VIDEO_VP8
            else -> MediaFormat.MIMETYPE_VIDEO_AVC
        }
        val codec = try {
            MediaCodec.createEncoderByType(mime)
        } catch (e: Exception) {
            if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
                // Perangkat tanpa encoder HEVC: turun ke H.264 (tetap MP4).
                mime = MediaFormat.MIMETYPE_VIDEO_AVC
                MediaCodec.createEncoderByType(mime)
            } else {
                throw IOException("Perangkat tidak mendukung format video ini")
            }
        }

        // Sesuaikan ukuran/fps/bitrate dengan kemampuan encoder supaya tidak gagal di HP tertentu.
        var w = outW
        var h = outH
        var fps = cfg.fps
        var bitrate = cfg.videoBitrate
        try {
            val vc = codec.codecInfo.getCapabilitiesForType(mime).videoCapabilities
            val wa = max(vc.widthAlignment, 2)
            val ha = max(vc.heightAlignment, 2)
            fun align(v: Int, a: Int) = max(a, (v / a) * a)
            w = align(w, wa)
            h = align(h, ha)
            var guard = 0
            while (!vc.isSizeSupported(w, h) && guard < 20) {
                w = align((w * 0.85).toInt(), wa)
                h = align((h * 0.85).toInt(), ha)
                guard++
            }
            try {
                fps = minOf(fps, vc.getSupportedFrameRatesFor(w, h).upper.toInt())
            } catch (_: Exception) {
            }
            bitrate = vc.bitrateRange.clamp(bitrate)
        } catch (e: Exception) {
            Log.w(TAG, "Tidak bisa membaca kemampuan encoder", e)
        }
        outW = w
        outH = h

        val format = MediaFormat.createVideoFormat(mime, w, h).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            // Minta encoder bekerja real-time dan siap di laju fps penuh (mengurangi frame yang jatuh).
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
            // Layar diam tetap menghasilkan minimal 1 frame/detik supaya timeline tidak macet.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = codec.createInputSurface()
        codec.start()
        videoCodec = codec

        display = proj.createVirtualDisplay(
            "LiteRecorder",
            w, h, cfg.dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            inputSurface, null, null
        )
    }

    @SuppressLint("MissingPermission")
    private fun setupAudio() {
        val pcm = AudioFormat.ENCODING_PCM_16BIT

        if (cfg.internalAudio) {
            val proj = projection ?: throw IllegalStateException("Izin audio internal tidak tersedia")
            val capture = AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val fmt = AudioFormat.Builder()
                .setEncoding(pcm)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_STEREO, pcm)
            val rec = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(capture)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(max(minBuf, CHUNK_FRAMES * CHANNELS * 2 * 4))
                .build()
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "Audio internal tidak bisa diinisialisasi" }
            internalRec = rec
        }

        if (cfg.mic) {
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, pcm)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                pcm,
                max(minBuf, CHUNK_FRAMES * 2 * 4)
            )
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "Mikrofon tidak bisa diinisialisasi" }
            micRec = rec
        }

        if (!cfg.isWav) {
            val mime = if (cfg.isOpus) MediaFormat.MIMETYPE_AUDIO_OPUS else MediaFormat.MIMETYPE_AUDIO_AAC
            val format = MediaFormat.createAudioFormat(mime, sampleRate, CHANNELS).apply {
                if (!cfg.isOpus) {
                    setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC
                    )
                }
                setInteger(MediaFormat.KEY_BIT_RATE, cfg.audioBitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK_FRAMES * CHANNELS * 2 * 4)
            }
            val codec = try {
                MediaCodec.createEncoderByType(mime)
            } catch (e: Exception) {
                throw IOException("Perangkat tidak mendukung format audio ini")
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            audioCodec = codec
        }
    }

    // ----------------------------------------------------------------- muxer

    private fun addTrack(format: MediaFormat): Int = muxLock.withLock {
        val m = muxer ?: return@withLock -1
        val index = m.addTrack(format)
        addedTracks++
        if (addedTracks == expectedTracks) {
            m.start()
            muxerStarted = true
            muxCond.signalAll()
        } else {
            while (!muxerStarted && !failed) {
                muxCond.await(100, TimeUnit.MILLISECONDS)
            }
        }
        index
    }

    private fun writeSample(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        muxLock.withLock {
            if (muxerStarted) {
                muxer?.writeSampleData(track, buf, info)
                samplesWritten++
            }
        }
    }

    private fun fail(e: Throwable) {
        Log.e(TAG, "Perekaman gagal", e)
        if (error == null) error = e.message ?: e.javaClass.simpleName
        failed = true
        muxLock.withLock { muxCond.signalAll() }
        stop()
    }

    // ----------------------------------------------------------------- video

    private fun videoLoop() {
        val codec = videoCodec!!
        val info = MediaCodec.BufferInfo()
        var track = -1
        var eosSignaled = false
        var eosAt = 0L
        var firstPts = -1L
        var offsetUs = 0L
        var pausedAtFirst = 0L
        var lastPts = -1L

        try {
            while (true) {
                if (stopFlag.get() && !eosSignaled) {
                    codec.signalEndOfInputStream()
                    eosSignaled = true
                    eosAt = System.nanoTime()
                }
                if (eosSignaled && System.nanoTime() - eosAt > 3_000_000_000L) break

                val idx = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = addTrack(codec.outputFormat)
                    }
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        // Frame yang datang saat dijeda dibuang begitu saja.
                        if (info.size > 0 && buf != null && track >= 0 && !isPaused) {
                            if (firstPts < 0) {
                                firstPts = info.presentationTimeUs
                                pausedAtFirst = pausedTotalUs
                                offsetUs = (nowUs() - startUs - pausedAtFirst).coerceAtLeast(0)
                            }
                            var pts = info.presentationTimeUs - firstPts + offsetUs -
                                (pausedTotalUs - pausedAtFirst)
                            if (pts <= lastPts) pts = lastPts + 1
                            lastPts = pts
                            info.presentationTimeUs = pts
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            writeSample(track, buf, info)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } catch (e: Exception) {
            fail(e)
        }
    }

    // ----------------------------------------------------------------- audio

    private fun audioLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val codec = audioCodec
        val info = MediaCodec.BufferInfo()
        val stereo = ShortArray(CHUNK_FRAMES * CHANNELS)
        val monoMic = ShortArray(CHUNK_FRAMES)
        val bb = ByteBuffer.allocate(stereo.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        val bytes = bb.array()
        val shorts = bb.asShortBuffer()
        val chunkUs = CHUNK_FRAMES * 1_000_000L / sampleRate
        val gi = cfg.internalGain
        val gm = cfg.micGain
        var framesSent = 0L
        var offsetUs = -1L

        try {
            internalRec?.startRecording()
            micRec?.startRecording()

            while (!stopFlag.get()) {
                // 1. Audio internal (atau hening kalau hanya mikrofon)
                val internal = internalRec
                if (internal != null) {
                    if (!readFully(internal, stereo, stereo.size)) break
                } else {
                    stereo.fill(0)
                }
                // 2. Mikrofon (mono)
                val mic = micRec
                val gotMic = mic != null && readFully(mic, monoMic, CHUNK_FRAMES)

                // Saat dijeda, data tetap dibaca (supaya buffer tidak meluap) tapi dibuang.
                if (isPaused) {
                    level = 0
                    continue
                }

                // 3. Campur dengan pengaturan volume masing-masing
                var peak = 0
                for (i in 0 until CHUNK_FRAMES) {
                    var l = stereo[2 * i] * gi
                    var r = stereo[2 * i + 1] * gi
                    if (gotMic) {
                        val m = monoMic[i] * gm
                        l += m
                        r += m
                    }
                    val li = l.toInt().coerceIn(-32768, 32767)
                    val ri = r.toInt().coerceIn(-32768, 32767)
                    stereo[2 * i] = li.toShort()
                    stereo[2 * i + 1] = ri.toShort()
                    peak = max(peak, max(abs(li), abs(ri)))
                }
                val now = (sqrt(peak / 32768.0) * 100).toInt().coerceIn(0, 100)
                level = max(now, level - 8)

                if (offsetUs < 0) {
                    offsetUs = (nowUs() - startUs - pausedTotalUs - chunkUs).coerceAtLeast(0)
                }

                shorts.clear()
                shorts.put(stereo)

                if (cfg.isWav) {
                    wavOut?.write(bytes, 0, bytes.size)
                    wavBytes += bytes.size
                    samplesWritten++
                } else if (codec != null) {
                    val pts = offsetUs + framesSent * 1_000_000L / sampleRate
                    queueAudio(codec, info, bytes, bytes.size, pts, false)
                }
                framesSent += CHUNK_FRAMES
            }

            // Kirim penanda akhir stream, lalu kuras sisa output encoder.
            if (codec != null) {
                val endPts = max(offsetUs, 0L) + framesSent * 1_000_000L / sampleRate
                queueAudio(codec, info, bytes, 0, endPts, true)
                val deadline = System.nanoTime() + 3_000_000_000L
                while (System.nanoTime() < deadline) {
                    if (drainAudio(codec, info)) break
                }
            }
        } catch (e: Exception) {
            fail(e)
        } finally {
            level = 0
            try { internalRec?.stop() } catch (_: Exception) {}
            try { micRec?.stop() } catch (_: Exception) {}
            internalRec?.release()
            micRec?.release()
        }
    }

    private fun readFully(rec: AudioRecord, buf: ShortArray, size: Int): Boolean {
        var off = 0
        while (off < size) {
            if (stopFlag.get()) return false
            val r = rec.read(buf, off, size - off)
            if (r < 0) return false
            off += r
        }
        return true
    }

    private fun queueAudio(
        codec: MediaCodec,
        info: MediaCodec.BufferInfo,
        data: ByteArray,
        size: Int,
        ptsUs: Long,
        eos: Boolean
    ) {
        while (true) {
            val idx = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
            if (idx >= 0) {
                val inBuf = codec.getInputBuffer(idx)!!
                inBuf.clear()
                if (size > 0) inBuf.put(data, 0, size)
                codec.queueInputBuffer(
                    idx, 0, size, ptsUs,
                    if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                )
                drainAudio(codec, info)
                return
            }
            drainAudio(codec, info)
            if (failed) return
        }
    }

    /** @return true bila EOS sudah tercapai. */
    private fun drainAudio(codec: MediaCodec, info: MediaCodec.BufferInfo): Boolean {
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    audioTrack = addTrack(codec.outputFormat)
                }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && buf != null && audioTrack >= 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        writeSample(audioTrack, buf, info)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
            }
        }
    }

    // ---------------------------------------------------------------- finish

    private fun finish() {
        if (!finished.compareAndSet(false, true)) return

        try { display?.release() } catch (_: Exception) {}
        try { videoCodec?.stop() } catch (_: Exception) {}
        try { videoCodec?.release() } catch (_: Exception) {}
        try { audioCodec?.stop() } catch (_: Exception) {}
        try { audioCodec?.release() } catch (_: Exception) {}
        try { inputSurface?.release() } catch (_: Exception) {}

        var ok = !failed && samplesWritten > 0

        // Tutup file keluaran
        if (cfg.isWav) {
            try {
                wavOut?.let {
                    it.channel.position(0)
                    it.write(wavHeader(wavBytes))
                    it.flush()
                }
            } catch (_: Exception) {
                ok = false
            }
        } else {
            try {
                if (muxerStarted) muxer?.stop()
            } catch (_: Exception) {
                ok = false
            }
            try { muxer?.release() } catch (_: Exception) {}
        }
        try { wavOut?.close() } catch (_: Exception) {}
        try { pfd?.close() } catch (_: Exception) {}

        val u = uri
        if (u != null) {
            try {
                if (ok) {
                    val v = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    ctx.contentResolver.update(u, v, null, null)
                } else {
                    ctx.contentResolver.delete(u, null, null)
                }
            } catch (_: Exception) {
            }
        }
        val msg = if (ok) null else (error ?: "Rekaman kosong atau tidak tersimpan")
        onFinished(if (ok) u else null, msg)
    }
}
