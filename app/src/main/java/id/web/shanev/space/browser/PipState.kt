package id.web.shanev.space.browser

import android.app.Activity
import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import androidx.compose.runtime.mutableStateOf

/**
 * Shared picture-in-picture state between the viewer and MainActivity.
 * The viewer registers itself while open; MainActivity uses it for
 * auto-PiP when the user leaves the app.
 */
object PipState {
    val inPip = mutableStateOf(false)
    var viewerOpen: Boolean = false
    var autoPipEnabled: Boolean = false
    /** True while a system picker (file upload, export) is open, so
     *  leaving for the picker does not trigger auto-PiP. */
    var suppressAutoPip: Boolean = false

    fun enter(activity: Activity?): Boolean {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return false
        }
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(3, 4))
            .build()
        return runCatching {
            activity.enterPictureInPictureMode(params)
        }.getOrDefault(false)
    }
}
