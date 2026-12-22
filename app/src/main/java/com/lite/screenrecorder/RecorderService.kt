package com.lite.screenrecorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlin.math.sqrt

/**
 * Foreground service yang memegang siklus hidup perekaman:
 * hitung mundur -> merekam <-> dijeda -> menyimpan.
 */
class RecorderService : Service() {

    companion object {
        const val ACTION_START = "com.lite.screenrecorder.START"
        const val ACTION_STOP = "com.lite.screenrecorder.STOP"
        const val ACTION_PAUSE = "com.lite.screenrecorder.PAUSE"
        const val ACTION_RESUME = "com.lite.screenrecorder.RESUME"
        const val ACTION_TOGGLE = "com.lite.screenrecorder.TOGGLE"

        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"

        const val IDLE = 0
        const val COUNTDOWN = 1
        const val RECORDING = 2
        const val PAUSED = 3

        private const val CH_REC = "recording"
        private const val CH_SAVED = "saved"
        private const val NOTIF_REC = 1
        private const val NOTIF_SAVED = 2

        @Volatile var state = IDLE
            private set
        @Volatile private var engineRef: RecorderEngine? = null

        val active: Boolean get() = state != IDLE
        val recording: Boolean get() = state == RECORDING || state == PAUSED
        val level: Int get() = engineRef?.level ?: 0
        fun elapsedMs(): Long = engineRef?.elapsedMs() ?: 0L
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private var cfg: RecorderConfig? = null
    private var projection: MediaProjection? = null
    private var engine: RecorderEngine? = null
    private var overlay: OverlayController? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var stopping = false
    private var startedAt = 0L
    private var tickCount = 0

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startSession(intent)
            ACTION_STOP -> stopSession()
            ACTION_PAUSE -> pauseSession()
            ACTION_RESUME -> resumeSession()
            ACTION_TOGGLE -> if (state == PAUSED) resumeSession() else pauseSession()
            else -> if (state == IDLE) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Dihentikan paksa oleh sistem: rapikan sebisanya.
        if (state != IDLE) {
            try { engine?.stop() } catch (_: Exception) {}
        }
        handler.removeCallbacksAndMessages(null)
        overlay?.destroy()
        stopShake()
        releaseWakeLock()
        state = IDLE
        engineRef = null
        refreshTile()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- mulai

    private fun startSession(intent: Intent) {
        if (state != IDLE) return
        val c = ConfigBuilder.build(this)
        cfg = c

        val code = intent.getIntExtra(EXTRA_CODE, 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)

        createChannels()
        var type = 0
        if (data != null) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (c.hasAudio && Build.VERSION.SDK_INT >= 30) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }

        // Wajib dipanggil segera setelah startForegroundService().
        try {
            if (type != 0) startForeground(NOTIF_REC, buildNotification("Bersiap…"), type)
            else startForeground(NOTIF_REC, buildNotification("Bersiap…"))
        } catch (e: Exception) {
            Toast.makeText(this, "Tidak bisa memulai: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        if (c.needsProjection && data == null) {
            Toast.makeText(this, "Izin rekam layar tidak ditemukan", Toast.LENGTH_LONG).show()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        state = COUNTDOWN
        stopping = false
        refreshTile()

        try {
            if (data != null) {
                val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val p = mpm.getMediaProjection(code, data)
                // Android 14+: callback wajib didaftarkan sebelum membuat VirtualDisplay.
                p.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        handler.post { if (state != IDLE) stopSession() }
                    }
                }, handler)
                projection = p
            }
        } catch (e: Exception) {
            finishSession(null, e.message)
            return
        }

        if (prefs.b(Prefs.OVERLAY) && Settings.canDrawOverlays(this)) {
            overlay = OverlayController(this, { toggleFromOverlay() }, { stopSession() })
        }

        runCountdown(prefs.s(Prefs.COUNTDOWN).toIntOrNull() ?: 0)
    }

    private fun runCountdown(n: Int) {
        if (state != COUNTDOWN) return
        if (n <= 0) {
            overlay?.hideCountdown()
            // Beri jeda singkat supaya angka hitung mundur tidak ikut terekam.
            handler.postDelayed({ startEngine() }, 300)
            return
        }
        overlay?.showCountdown(n)
        buzz(30)
        updateNotification("Mulai dalam $n…")
        handler.postDelayed({ runCountdown(n - 1) }, 1000)
    }

    private fun startEngine() {
        if (state != COUNTDOWN) return
        val c = cfg ?: return
        val e = RecorderEngine(applicationContext, projection, c) { uri, err ->
            handler.post { finishSession(uri, err) }
        }
        engine = e
        engineRef = e
        try {
            e.start()
        } catch (_: Exception) {
            // Engine sudah memanggil onFinished sendiri (dengan pesan galat).
            return
        }
        state = RECORDING
        startedAt = SystemClock.elapsedRealtime()
        buzz(80)
        acquireWakeLock()
        if (prefs.b(Prefs.SHAKE)) startShake()
        overlay?.showBar()
        updateNotification()
        refreshTile()
        tickCount = 0
        handler.postDelayed(tick, 1000)
    }

    // ----------------------------------------------------------- kendali

    private fun pauseSession() {
        if (state != RECORDING) return
        engine?.pause()
        state = PAUSED
        buzz(40)
        updateNotification()
        overlay?.update(RecorderService.elapsedMs(), true)
    }

    private fun resumeSession() {
        if (state != PAUSED) return
        engine?.resume()
        state = RECORDING
        buzz(40)
        updateNotification()
        overlay?.update(RecorderService.elapsedMs(), false)
    }

    private fun toggleFromOverlay() {
        if (state == PAUSED) resumeSession() else pauseSession()
    }

    private fun stopSession() {
        when (state) {
            COUNTDOWN -> {
                handler.removeCallbacksAndMessages(null)
                finishSession(null, null)
            }
            RECORDING, PAUSED -> {
                if (stopping) return
                stopping = true
                handler.removeCallbacks(tick)
                overlay?.hideBar()
                updateNotification("Menyimpan rekaman…", forceStatic = true)
                engine?.stop()
            }
            else -> stopSelf()
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!recording || stopping) return
            val e = engine ?: return
            val elapsed = e.elapsedMs()
            overlay?.update(elapsed, state == PAUSED)

            val limitMin = prefs.s(Prefs.AUTOSTOP).toIntOrNull() ?: 0
            if (limitMin > 0 && elapsed >= limitMin * 60_000L) {
                Toast.makeText(this@RecorderService, "Batas waktu tercapai, rekaman dihentikan", Toast.LENGTH_LONG).show()
                stopSession()
                return
            }
            tickCount++
            if (prefs.b(Prefs.LOWSTORAGE) && tickCount % 5 == 0 && freeBytes() < 100L * 1024 * 1024) {
                Toast.makeText(this@RecorderService, "Penyimpanan hampir penuh, rekaman dihentikan", Toast.LENGTH_LONG).show()
                stopSession()
                return
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun freeBytes(): Long = try {
        StatFs(Environment.getExternalStorageDirectory().absolutePath).availableBytes
    } catch (_: Exception) {
        Long.MAX_VALUE
    }

    // --------------------------------------------------------------- selesai

    private fun finishSession(uri: Uri?, err: String?) {
        handler.removeCallbacksAndMessages(null)
        overlay?.destroy()
        overlay = null
        stopShake()
        releaseWakeLock()

        // State dikembalikan dulu supaya callback MediaProjection.onStop tidak memicu stop lagi.
        state = IDLE
        stopping = false
        engine = null
        engineRef = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null

        if (uri != null) {
            buzz(80)
            notifySaved(uri)
        } else if (err != null) {
            Toast.makeText(this, "Gagal merekam: $err", Toast.LENGTH_LONG).show()
        }
        refreshTile()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ----------------------------------------------------------- notifikasi

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_REC, "Sedang merekam", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_SAVED, "Rekaman tersimpan", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun action(icon: Int, label: String, act: String, req: Int): Notification.Action {
        val pi = PendingIntent.getService(
            this, req,
            Intent(this, RecorderService::class.java).setAction(act),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Action.Builder(Icon.createWithResource(this, icon), label, pi).build()
    }

    private fun buildNotification(text: String? = null, forceStatic: Boolean = false): Notification {
        val openPi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = Notification.Builder(this, CH_REC)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setColor(getColor(R.color.accent))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)

        val title = when (state) {
            PAUSED -> "Rekaman dijeda"
            RECORDING -> if (cfg?.screen == false) "Sedang merekam suara" else "Sedang merekam layar"
            else -> "Lite Recorder"
        }
        b.setContentTitle(title)
        b.setContentText(text ?: if (state == PAUSED) "Ketuk Lanjut untuk meneruskan" else "Ketuk Stop untuk menyimpan")

        if (!forceStatic && state == RECORDING) {
            b.setUsesChronometer(true)
            b.setShowWhen(true)
            b.setWhen(System.currentTimeMillis() - elapsedMs())
        }
        if (!forceStatic && (state == RECORDING || state == PAUSED)) {
            if (state == PAUSED) b.addAction(action(R.drawable.ic_play, "Lanjut", ACTION_RESUME, 11))
            else b.addAction(action(R.drawable.ic_pause, "Jeda", ACTION_PAUSE, 12))
            b.addAction(action(R.drawable.ic_stop, "Stop", ACTION_STOP, 13))
        } else if (state == COUNTDOWN) {
            b.addAction(action(R.drawable.ic_stop, "Batal", ACTION_STOP, 13))
        }
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return b.build()
    }

    private fun updateNotification(text: String? = null, forceStatic: Boolean = false) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_REC, buildNotification(text, forceStatic))
    }

    private fun notifySaved(uri: Uri) {
        val mime = contentResolver.getType(uri) ?: "*/*"
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val viewPi = PendingIntent.getActivity(
            this, 2, view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val send = Intent(Intent.ACTION_SEND)
            .setType(mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val sharePi = PendingIntent.getActivity(
            this, 3,
            Intent.createChooser(send, "Bagikan rekaman").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CH_SAVED)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setColor(getColor(R.color.accent))
            .setContentTitle("Rekaman tersimpan")
            .setContentText("Ketuk untuk membuka")
            .setContentIntent(viewPi)
            .setAutoCancel(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_share), "Bagikan", sharePi
                ).build()
            )
            .build()
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_SAVED, n)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------- pendukung

    private fun buzz(ms: Long) {
        if (!prefs.b(Prefs.VIBRATE)) return
        try {
            getSystemService(Vibrator::class.java)
                ?.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun acquireWakeLock() {
        if (!prefs.b(Prefs.WAKELOCK)) return
        try {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LiteRecorder:rec").apply {
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun refreshTile() {
        try {
            TileService.requestListeningState(this, ComponentName(this, RecordTileService::class.java))
        } catch (_: Exception) {
        }
    }

    // Goyang 3x dalam 1 detik untuk menghentikan rekaman.
    private val shakeListener = object : SensorEventListener {
        private var last = 0L
        private var count = 0
        override fun onSensorChanged(e: SensorEvent) {
            val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) /
                SensorManager.GRAVITY_EARTH
            if (g < 2.8f) return
            val now = SystemClock.elapsedRealtime()
            if (now - startedAt < 2000) return
            if (now - last < 200) return
            count = if (now - last > 1000) 1 else count + 1
            last = now
            if (count >= 3) {
                count = 0
                handler.post { stopSession() }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    private var shaking = false

    private fun startShake() {
        try {
            val sm = getSystemService(SensorManager::class.java)
            val s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            sm.registerListener(shakeListener, s, SensorManager.SENSOR_DELAY_UI)
            shaking = true
        } catch (_: Exception) {
        }
    }

    private fun stopShake() {
        if (!shaking) return
        try {
            getSystemService(SensorManager::class.java).unregisterListener(shakeListener)
        } catch (_: Exception) {
        }
        shaking = false
    }
}
