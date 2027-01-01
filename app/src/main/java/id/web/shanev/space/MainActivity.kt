package id.web.shanev.space

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
        mimeType: String = "application/json",
        onResult: (android.net.Uri?) -> Unit
    ): Boolean {
        pendingDocumentResult = onResult
        id.web.shanev.space.browser.PipState.suppressAutoPip = true
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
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
                    // Keep read access alive for large/slow uploads:
                    // some providers revoke the transient grant before
                    // Chromium finishes reading ("could not read file").
                    val flags = data.flags and
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    uris.forEach { uri ->
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                uri, flags
                            )
                        }
                        runCatching {
                            grantUriPermission(
                                packageName, uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                    }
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

    // Runtime permissions also go through the Activity with fixed
    // request codes, for the same 16-bit reason as the pickers above.
    // A Compose RequestPermission launcher here crashed the app when
    // the user turned notifications on.
    private var pendingNotificationResult: ((Boolean) -> Unit)? = null
    private var pendingPermissionResult: ((Map<String, Boolean>) -> Unit)? = null

    fun requestNotificationPermission(onResult: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            onResult(true)
            return
        }
        pendingNotificationResult = onResult
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_ASKED_NOTIFICATIONS, true).apply()
        requestPermissions(
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_NOTIFICATIONS
        )
    }

    /** True after a denial Android will not show the dialog for again. */
    fun notificationPermissionPermanentlyDenied(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return false
        val asked = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getBoolean(KEY_ASKED_NOTIFICATIONS, false)
        return asked && !shouldShowRequestPermissionRationale(
            Manifest.permission.POST_NOTIFICATIONS
        )
    }

    fun openNotificationSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        }
    }

    fun requestRuntimePermissions(
        permissions: Array<String>,
        onResult: (Map<String, Boolean>) -> Unit
    ) {
        pendingPermissionResult = onResult
        requestPermissions(permissions, REQUEST_RUNTIME_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_NOTIFICATIONS -> {
                val callback = pendingNotificationResult
                pendingNotificationResult = null
                callback?.invoke(
                    grantResults.firstOrNull() ==
                        PackageManager.PERMISSION_GRANTED
                )
            }
            REQUEST_RUNTIME_PERMISSIONS -> {
                val callback = pendingPermissionResult
                pendingPermissionResult = null
                callback?.invoke(
                    permissions.mapIndexed { index, permission ->
                        permission to (grantResults.getOrNull(index) ==
                            PackageManager.PERMISSION_GRANTED)
                    }.toMap()
                )
            }
        }
    }

    companion object {
        private const val REQUEST_FILE_CHOOSER = 0x5A01
        private const val REQUEST_DOCUMENT = 0x5A02
        private const val REQUEST_NOTIFICATIONS = 0x5A03
        private const val REQUEST_RUNTIME_PERMISSIONS = 0x5A04
        private const val PREFS = "shanev_activity"
        private const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"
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
        // Notification taps keep priority and their exact behaviour.
        val accountId = getLongExtra(NotificationPoster.EXTRA_ACCOUNT_ID, -1L)
        if (accountId > 0) {
            return DeepLink(
                accountId = accountId,
                sourceUrl = getStringExtra(
                    NotificationPoster.EXTRA_SOURCE_URL
                ),
                notificationId = getLongExtra(
                    NotificationPoster.EXTRA_NOTIFICATION_ID, -1L
                )
            )
        }
        return when (action) {
            Intent.ACTION_VIEW -> {
                val url = dataString
                if (url != null &&
                    (url.startsWith("http://", true) ||
                        url.startsWith("https://", true))
                ) {
                    DeepLink(-1L, null, -1L, browserUrl = url)
                } else null
            }
            Intent.ACTION_SEND -> {
                val text = getStringExtra(Intent.EXTRA_TEXT)
                val url = id.web.shanev.space.domain.AddressInput
                    .extractUrl(text)
                // No URL in the shared text: still open the Browser
                // tab (empty string = start page).
                DeepLink(-1L, null, -1L, browserUrl = url ?: "")
            }
            else -> null
        }
    }
}
