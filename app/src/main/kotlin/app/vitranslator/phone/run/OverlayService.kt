package app.vitranslator.phone.run

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import app.vitranslator.phone.App
import app.vitranslator.phone.R

/**
 * The floating translation strip over another app (Microsoft's Xbox app): the newest translated
 * line at the bottom of the screen, a hide/show tap, and a close button that stops everything.
 */
class OverlayService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var root: LinearLayout? = null
    private lateinit var text: TextView
    private var lastId = -1L
    private var shown = true

    private val tick = object : Runnable {
        override fun run() {
            try {
                val lines = App.core.lines(3).filter { it.translated.isNotBlank() }
                val newest = lines.lastOrNull()
                if (newest != null && newest.id != lastId) {
                    lastId = newest.id
                    val before = lines.dropLast(1).lastOrNull()?.translated
                    text.text = if (before.isNullOrBlank()) newest.translated else before + "\n" + newest.translated
                }
            } catch (ignored: Throwable) {
                // (the core not ready yet)
            }
            main.postDelayed(this, 600)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val wm = getSystemService(WindowManager::class.java)
        text = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 19f
            gravity = Gravity.CENTER
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            setPadding(20, 10, 20, 10)
            text = getString(R.string.xbox_translation_waiting)
        }
        val toggle = Button(this).apply {
            this.text = getString(R.string.xbox_show_translation)
            setOnClickListener {
                shown = !shown
                text.visibility = if (shown) View.VISIBLE else View.GONE
            }
        }
        val close = Button(this).apply {
            this.text = "✕"
            setOnClickListener {
                TranslateService.stop(this@OverlayService)
                stopSelf()
            }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(toggle)
            addView(close)
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xD9120A1E.toInt())
            addView(text)
            addView(bar)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.BOTTOM }
        wm.addView(root, params)
        main.post(tick)
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        root?.let { getSystemService(WindowManager::class.java).removeView(it) }
        root = null
        super.onDestroy()
    }
}
