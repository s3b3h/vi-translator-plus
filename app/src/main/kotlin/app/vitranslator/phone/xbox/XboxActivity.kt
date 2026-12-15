package app.vitranslator.phone.xbox

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.window.OnBackInvokedDispatcher
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.vitranslator.phone.App
import app.vitranslator.phone.Lang
import app.vitranslator.phone.R
import app.vitranslator.phone.read.BitmapFrame
import app.vitranslator.phone.run.TranslateService
import app.vitranslator.phone.ui.clearOfSystemBars

/**
 * Xbox: Microsoft's own Remote Play web player, in the app, signed in by the user there. While it
 * plays, the app copies the page's picture about 4 times a second (PixelCopy of this window) for
 * text recognition. If the copies come out black (the video drawn where a copy of the window
 * can't see it), it offers to capture this app's screen instead (MediaProjection), which Android
 * asks the user to allow.
 */
class XboxActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var fallback: Button

    /** the live translation, under the player (never over it: the copies are of the player alone,
     *  so the app never reads its own translated words back) */
    private lateinit var translation: TextView
    private lateinit var translationBox: LinearLayout
    private lateinit var bar: LinearLayout
    private var stripOn = true

    /** only the buttons fade away while playing; the translation strip stays until the user
     *  hides it with the Translation button. A tap brings the buttons back. */
    private val hideControls = Runnable {
        if (!setupOnly) bar.visibility = View.GONE
    }

    private fun showControls() {
        bar.visibility = View.VISIBLE
        translationBox.visibility = if (stripOn && !setupOnly) View.VISIBLE else View.GONE
        if (stripOn) showLines()
        main.removeCallbacks(hideControls)
        if (!setupOnly) main.postDelayed(hideControls, 5000)
    }
    private var lastLineId = -1L

    /** when Back last showed the translation (a second Back soon after leaves the player) */
    private var backShownAt = 0L
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("xbox-capture").apply { start() }
    private val capture = Handler(thread.looper)
    private var bitmap: Bitmap? = null
    private var running = false
    private var black = 0
    private var askedProjection = false
    private var projecting = false
    private var setupOnly = false

    @Volatile
    private var loaded = false

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(Lang.wrap(base))
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // (the stream stops with the screen: it stays on while the player is open)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        web = WebView(this)
        web.setBackgroundColor(Color.BLACK)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            // Microsoft's player is made for desktop browsers: a phone's is sent to the Xbox app
            userAgentString = DESKTOP_UA
            useWideViewPort = true
            loadWithOverviewMode = true
            // Microsoft's player can cache its own "you're offline" shell in a fresh profile and
            // then show it for ever, VPN or not: always load the player fresh instead.
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        web.clearCache(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                loaded = true
            }

            // sign-in and the player stay in here; anything else is opened by the phone's browser
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host ?: return true
                if (ALLOWED.any { host == it || host.endsWith(".$it") }) return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))
                } catch (ignored: Exception) {
                    // (no browser)
                }
                return true
            }
        }

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0x99000000.toInt())
            setPadding(16, 8, 16, 8)
            textSize = 12f
        }
        // Always offered (not only after black copies): on some phones the video is black in the
        // copies while the page around it is bright, so the black check never fired and nothing
        // was ever translated, with no way for the user to switch.
        fallback = Button(this).apply {
            text = getString(R.string.xbox_capture_short)
            setOnClickListener {
                if (projecting) {
                    Toast.makeText(this@XboxActivity, R.string.xbox_capture_on, Toast.LENGTH_SHORT).show()
                    showControls()
                } else askProjection()
            }
        }
        val showTranslation = Button(this).apply {
            text = getString(R.string.xbox_show_translation)
            setOnClickListener {
                stripOn = !stripOn
                showControls()
            }
        }
        val home = Button(this).apply {
            text = getString(R.string.xbox_home)
            setOnClickListener { goHome() }
        }
        // Reload the player in place: after toggling a VPN (Microsoft's player can claim to be
        // offline on some networks until a VPN is on), this retries without leaving the player.
        val reload = Button(this).apply {
            text = getString(R.string.xbox_reload)
            setOnClickListener { web.reload() }
        }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(status, LinearLayout.LayoutParams(0, -2, 1f))
            addView(showTranslation)
            addView(reload)
            addView(home)
            addView(fallback)
        }
        translation = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = android.view.Gravity.CENTER
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            setPadding(20, 12, 20, 12)
            text = getString(R.string.xbox_translation_waiting)
        }
        translationBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xE6120A1E.toInt())
            addView(TextView(this@XboxActivity).apply {
                text = getString(R.string.xbox_translation_here)
                setTextColor(0xFFB9A8D9.toInt())
                textSize = 11f
                gravity = android.view.Gravity.CENTER
                setPadding(16, 6, 16, 0)
            })
            addView(translation)
        }
        // (the bar is under the player, not over it: the copies are of the player alone, so the app
        // never reads its own words)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(translationBox, LinearLayout.LayoutParams(-1, -2))
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        root.clearOfSystemBars()
        setContentView(root)
        // a tap on the game brings the strip and buttons back for a few seconds
        web.setOnTouchListener { _, _ ->
            if (!setupOnly && bar.visibility != View.VISIBLE) showControls()
            false
        }

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        }
        if (savedInstanceState == null) web.loadUrl(URL) else web.restoreState(savedInstanceState)
        // (opened from Setup only to sign in and choose the console: nothing is read or translated)
        setupOnly = intent.getBooleanExtra(EXTRA_SETUP, false)
        if (setupOnly) {
            status.text = getString(R.string.xbox_setup_status)
            translationBox.visibility = View.GONE
            fallback.visibility = View.GONE
        } else {
            TranslateService.start(this, TranslateService.Source.XBOX)
            main.post(linesTick)
            showControls()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        running = true
        if (!setupOnly) {
            capture.post(tick)
            main.removeCallbacks(linesTick)
            main.post(linesTick)
        }
    }

    override fun onPause() {
        running = false
        capture.removeCallbacks(tick)
        main.removeCallbacks(linesTick)
        web.onPause()
        super.onPause()
    }

    /** The newest translated lines, refreshed while the player is open. */
    private val linesTick = object : Runnable {
        override fun run() {
            if (!running || setupOnly) return
            showLines()
            main.postDelayed(this, 600)
        }
    }

    private fun showLines() {
        try {
            val lines = App.core.lines(3).filter { it.translated.isNotBlank() }
            val newest = lines.lastOrNull()
            if (newest == null) {
                if (lastLineId != -1L) {
                    lastLineId = -1L
                    translation.text = getString(R.string.xbox_translation_waiting)
                }
                return
            }
            if (newest.id == lastLineId) return
            lastLineId = newest.id
            // the newest line big, the one before it above in smaller type
            val before = lines.dropLast(1).lastOrNull()?.translated
            translation.text = if (before.isNullOrBlank()) newest.translated else before + "\n" + newest.translated
        } catch (e: Throwable) {
            // (the core not ready yet: the next tick tries again)
        }
    }

    /**
     * Home, without closing the player: the main screen comes to the front and this player stays
     * behind it, so returning (Back, or Start translating) resumes the same session instead of
     * signing in and choosing the console all over again. Reading pauses meanwhile, because the
     * copies are of this window: that is why the translation also lives inside the player.
     */
    private fun goHome() {
        // stop capturing first: left running, it captures the home screen's own preview in a loop
        if (projecting) {
            TranslateService.stopProjection(this)
            projecting = false
            askedProjection = false
        }
        Toast.makeText(this, R.string.xbox_home_hint, Toast.LENGTH_LONG).show()
        val i = Intent(this, app.vitranslator.phone.ui.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            .putExtra("tab", "home")
        startActivity(i)
    }

    override fun onDestroy() {
        running = false
        thread.quitSafely()
        web.destroy()
        super.onDestroy()
    }

    /**
     * Back, one step at a time. The player's page is a single-page app with almost no history,
     * so the old Back went straight out of Remote Play. Now: first Back shows the live
     * translation inside the player (and stays in the game); a second Back soon after leaves.
     * In Setup (signing in only) Back leaves at once, as before.
     */
    private fun back() {
        if (!setupOnly) {
            val now = System.currentTimeMillis()
            if (bar.visibility != View.VISIBLE || now - backShownAt > 3000) {
                stripOn = true
                showControls()
                backShownAt = now
                Toast.makeText(this, R.string.xbox_back_hint, Toast.LENGTH_SHORT).show()
                return
            }
        }
        if (web.canGoBack()) web.goBack() else finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && Build.VERSION.SDK_INT < 33) {
            back()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** One copy of the page's picture, then the next a quarter of a second later. */
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (TranslateService.projecting) {
                // (MediaProjection gives the frames now)
                capture.postDelayed(this, 1000)
                return
            }
            val loc = IntArray(2)
            web.getLocationInWindow(loc)
            val w = web.width
            val h = web.height
            if (w <= 0 || h <= 0) {
                capture.postDelayed(this, PERIOD_MS)
                return
            }
            val b = bitmap?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap = it }
            try {
                PixelCopy.request(window, Rect(loc[0], loc[1], loc[0] + w, loc[1] + h), b, { result ->
                    if (result == PixelCopy.SUCCESS) {
                        noteBlack(isBlack(b))
                        App.reader?.offer(BitmapFrame(b))
                        val r = App.reader
                        if (r != null) main.post { status.text = getString(R.string.xbox_status, r.read, r.frameSize) }
                    }
                    if (running) capture.postDelayed(this, PERIOD_MS)
                }, capture)
            } catch (e: IllegalArgumentException) {
                // (the window isn't drawn yet)
                capture.postDelayed(this, PERIOD_MS)
            }
        }
    }

    /**
     * After ~10 s of black copies of a loaded page, offer to capture the screen instead (the video
     * is drawn where PixelCopy can't see it); a picture again takes the offer back.
     */
    private fun noteBlack(isBlack: Boolean) {
        if (!loaded) return
        if (!isBlack) {
            black = 0
            return
        }
        if (++black == BLACK_FRAMES) main.post {
            // The copies have no video in them, so nothing can be read from them: switch to
            // capturing the screen (Android asks the user to allow it), once per visit, instead
            // of silently translating nothing while the game plays smoothly.
            status.text = getString(R.string.xbox_capture_screen)
            fallback.requestFocus()
            if (!askedProjection && !setupOnly) {
                askedProjection = true
                askProjection()
            }
        }
    }

    private fun askProjection() {
        val pm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(pm.createScreenCaptureIntent(), REQ_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PROJECTION && resultCode == RESULT_OK && data != null) {
            val loc = IntArray(2)
            web.getLocationOnScreen(loc)
            projecting = true
            TranslateService.project(this, resultCode, data, Rect(loc[0], loc[1], loc[0] + web.width, loc[1] + web.height))
        }
    }

    companion object {
        const val URL = "https://play.xbox.com/remoteplay"
        private const val PERIOD_MS = 250L
        private const val REQ_PROJECTION = 1
        private const val BLACK_FRAMES = 40
        private val ALLOWED = listOf(
            "xbox.com", "live.com", "microsoft.com", "microsoftonline.com", "msftauth.net", "msauth.net",
            "live.net", "xboxlive.com", "gssv-play-prod.xboxlive.com", "akamaized.net", "msecnd.net",
        )

        /** A current desktop Edge, which the player supports. */
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/142.0.0.0 Safari/537.36 Edg/142.0.0.0"

        /**
         * The middle of the copy all dark: no video in it. (The middle, not the whole copy:
         * on some phones the video is black in the copies while the page around it is bright,
         * so checking the whole copy never noticed and nothing was ever translated.)
         */
        fun isBlack(b: Bitmap): Boolean {
            val w = b.width
            val h = b.height
            var y = h / 4
            while (y < h * 3 / 4) {
                var x = w / 4
                while (x < w * 3 / 4) {
                    val p = b.getPixel(x, y)
                    if ((p shr 16 and 255) + (p shr 8 and 255) + (p and 255) > 48) return false
                    x += 32
                }
                y += 32
            }
            return true
        }

        private const val EXTRA_SETUP = "setup"

        /** The player, to play and translate. */
        fun open(c: Context) {
            // the same player again (same session), not a second copy of it
            c.startActivity(
                Intent(c, XboxActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }

        /** The player only to sign in and choose the console (Setup): nothing is read. */
        fun openForSetup(c: Context) {
            c.startActivity(Intent(c, XboxActivity::class.java).putExtra(EXTRA_SETUP, true))
        }

        /**
         * Signed in to Microsoft in the player, as far as the app can tell: Microsoft's sign-in keeps
         * its "stay signed in" cookies on login.live.com (the player itself keeps its session in its
         * own storage, which the app can't read).
         */
        fun signedIn(): Boolean {
            val c = android.webkit.CookieManager.getInstance().getCookie("https://login.live.com") ?: return false
            return listOf("MSPAuth", "WLSSC", "ESTSAUTHPERSISTENT").any { c.contains("$it=") }
        }

        /** Forget the Microsoft sign-in and the player's saved session (cookies and its storage). */
        fun signOut() {
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            android.webkit.CookieManager.getInstance().flush()
            android.webkit.WebStorage.getInstance().deleteAllData()
        }
    }
}
