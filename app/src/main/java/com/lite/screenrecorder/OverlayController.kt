package com.lite.screenrecorder

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Kontrol melayang (timer + jeda + stop) dan angka hitung mundur.
 * Butuh izin "Tampil di atas aplikasi lain". Catatan: jendela overlay ikut terekam.
 */
class OverlayController(
    private val ctx: Context,
    private val onTogglePause: () -> Unit,
    private val onStop: () -> Unit
) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var bar: View? = null
    private var dot: View? = null
    private var timerView: TextView? = null
    private var pauseIcon: ImageView? = null
    private var countView: TextView? = null

    private fun dp(v: Int) = Util.dp(ctx, v)

    fun showBar() {
        if (bar != null) return

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply {
                setColor(0xE61B1D23.toInt())
                cornerRadius = dp(24).toFloat()
            }
        }

        val d = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFF43F5E.toInt())
            }
        }
        root.addView(d, LinearLayout.LayoutParams(dp(8), dp(8)))

        val t = TextView(ctx).apply {
            text = "00:00"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), 0, dp(10), 0)
        }
        root.addView(t)

        val pause = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_pause)
            setColorFilter(Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { onTogglePause() }
        }
        root.addView(pause, LinearLayout.LayoutParams(dp(38), dp(38)))

        val stop = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_stop)
            setColorFilter(Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { onStop() }
        }
        root.addView(stop, LinearLayout.LayoutParams(dp(38), dp(38)))

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(120)
        }

        // Geser dengan menyeret area di luar tombol.
        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        root.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt()
                    lp.y = oy + (e.rawY - sy).toInt()
                    try { wm.updateViewLayout(root, lp) } catch (_: Exception) {}
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(root, lp)
            bar = root
            dot = d
            timerView = t
            pauseIcon = pause
        } catch (_: Exception) {
            // Izin dicabut atau jendela tidak bisa dibuat: abaikan, rekaman tetap jalan.
        }
    }

    fun update(elapsedMs: Long, paused: Boolean) {
        timerView?.text = Util.fmtTime(elapsedMs)
        pauseIcon?.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        dot?.alpha = if (paused) 0.3f else 1f
    }

    fun hideBar() {
        bar?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bar = null
        dot = null
        timerView = null
        pauseIcon = null
    }

    fun showCountdown(n: Int) {
        if (countView == null) {
            val tv = TextView(ctx).apply {
                setTextColor(Color.WHITE)
                textSize = 120f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setShadowLayer(16f, 0f, 0f, Color.BLACK)
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }
            try {
                wm.addView(tv, lp)
                countView = tv
            } catch (_: Exception) {
                return
            }
        }
        countView?.text = n.toString()
    }

    fun hideCountdown() {
        countView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        countView = null
    }

    fun destroy() {
        hideCountdown()
        hideBar()
    }
}
