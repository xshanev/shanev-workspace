package id.web.shanev.space

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import id.web.shanev.space.notification.NotificationPoster
import id.web.shanev.space.ui.AppRoot
import id.web.shanev.space.ui.DeepLink
import id.web.shanev.space.ui.SpaceViewModel

class MainActivity : FragmentActivity() {

    private var deepLink by mutableStateOf<DeepLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        deepLink = intent.toDeepLink()
        setContent {
            val viewModel: SpaceViewModel = viewModel()
            AppRoot(
                viewModel = viewModel,
                deepLink = deepLink,
                onDeepLinkConsumed = { deepLink = null }
            )
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val pip = id.web.shanev.space.browser.PipState
        if (pip.autoPipEnabled && pip.viewerOpen && !pip.inPip.value &&
            !pip.suppressAutoPip) {
            pip.enter(this)
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onPictureInPictureModeChanged(
            isInPictureInPictureMode, newConfig
        )
        id.web.shanev.space.browser.PipState.inPip.value =
            isInPictureInPictureMode
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLink = intent.toDeepLink()
    }

    private fun Intent?.toDeepLink(): DeepLink? {
        if (this == null) return null
        val accountId = getLongExtra(NotificationPoster.EXTRA_ACCOUNT_ID, -1L)
        if (accountId <= 0) return null
        return DeepLink(
            accountId = accountId,
            sourceUrl = getStringExtra(NotificationPoster.EXTRA_SOURCE_URL),
            notificationId = getLongExtra(NotificationPoster.EXTRA_NOTIFICATION_ID, -1L)
        )
    }
}
