package app.vitranslator.phone.xbox

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import app.vitranslator.phone.R
import app.vitranslator.phone.run.OverlayService
import app.vitranslator.phone.run.TranslateService

/**
 * "Translate over the Xbox app": ask for the two permissions Android requires (draw over other
 * apps, capture the screen), start reading + the floating translation strip, then get out of the
 * way so the user plays in Microsoft's own Xbox app, which streams smoothly.
 */
class OverlayActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.overlay_allow, Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
            )
            finish()
            return
        }
        val pm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(pm.createScreenCaptureIntent(), REQ)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ && resultCode == RESULT_OK && data != null) {
            TranslateService.start(this, TranslateService.Source.OVERLAY)
            val m = resources.displayMetrics
            // read everything above where the floating strip sits, so it never reads itself
            val rect = Rect(0, 0, m.widthPixels, (m.heightPixels * 0.82).toInt())
            TranslateService.project(this, resultCode, data, rect)
            startService(Intent(this, OverlayService::class.java))
            Toast.makeText(this, R.string.overlay_go, Toast.LENGTH_LONG).show()
        }
        finish()
    }

    companion object {
        private const val REQ = 7
        fun open(c: android.content.Context) {
            c.startActivity(Intent(c, OverlayActivity::class.java))
        }
    }
}
