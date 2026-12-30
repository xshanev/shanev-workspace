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

    // System pickers use fixed request codes through the Activity itself.
    // Compose ActivityResult launchers allocate a new request code per
    // registration; with FragmentActivity those must fit in 16 bits and
    // overflowed ("Can only use lower 16 bits for requestCode"), which
    // corrupted picker results and crashed file uploads.
    private var pendingDocumentResult: ((android.net.Uri?) -> Unit)? = null

    fun launchFilePicker(intent: Intent): Boolean =
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_FILE_CHOOSER)
            true
        }.getOrDefault(false)

    fun launchCreateDocument(
        fileName: String,
        onResult: (android.net.Uri?) -> Unit
    ): Boolean {
        pendingDocumentResult = onResult
        id.web.shanev.space.browser.PipState.suppressAutoPip = true
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        return runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_DOCUMENT)
            true
        }.getOrElse {
            pendingDocumentResult = null
            id.web.shanev.space.browser.PipState.suppressAutoPip = false
            false
        }
    }

    fun launchOpenDocument(
        types: Array<String>,
        onResult: (android.net.Uri?) -> Unit
    ): Boolean {
        pendingDocumentResult = onResult
        id.web.shanev.space.browser.PipState.suppressAutoPip = true
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, types)
        }
        return runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_DOCUMENT)
            true
        }.getOrElse {
            pendingDocumentResult = null
            id.web.shanev.space.browser.PipState.suppressAutoPip = false
            false
        }
    }

    @Deprecated("Fixed request codes for system pickers, see above")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_FILE_CHOOSER -> {
                val uris = mutableListOf<android.net.Uri>()
                if (resultCode == RESULT_OK && data != null) {
                    data.clipData?.let { clip ->
                        for (i in 0 until clip.itemCount) {
                            clip.getItemAt(i).uri?.let { uris.add(it) }
                        }
                    }
                    if (uris.isEmpty()) data.data?.let { uris.add(it) }
                }
                id.web.shanev.space.browser.FileChooserController.complete(
                    if (uris.isEmpty()) null else uris.toTypedArray()
                )
            }
            REQUEST_DOCUMENT -> {
                val callback = pendingDocumentResult
                pendingDocumentResult = null
                id.web.shanev.space.browser.PipState.suppressAutoPip = false
                callback?.invoke(
                    if (resultCode == RESULT_OK) data?.data else null
                )
            }
        }
    }

    companion object {
        private const val REQUEST_FILE_CHOOSER = 0x5A01
        private const val REQUEST_DOCUMENT = 0x5A02
    }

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
