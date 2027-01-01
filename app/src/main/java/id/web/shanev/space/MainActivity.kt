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
    // Document pickers are QUEUED like runtime permissions: SAF
    // download location, backup export/import, error-report export
    // and showSaveFilePicker all share REQUEST_DOCUMENT, and the old
    // single callback slot let a second launch silently replace the
    // first caller's result. One picker at a time, every caller
    // still gets exactly one callback.
    private data class PendingDocument(
        val intent: Intent,
        val onResult: (android.net.Uri?) -> Unit
    )

    private val documentQueue = ArrayDeque<PendingDocument>()
    private var documentInFlight: PendingDocument? = null

    private fun pumpDocumentQueue() {
        if (documentInFlight != null) return
        val next = documentQueue.removeFirstOrNull() ?: return
        documentInFlight = next
        id.web.shanev.space.browser.PipState.suppressAutoPip = true
        val launched = runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(next.intent, REQUEST_DOCUMENT)
            true
        }.getOrDefault(false)
        if (!launched) {
            documentInFlight = null
            id.web.shanev.space.browser.PipState.suppressAutoPip = false
            next.onResult(null)
            pumpDocumentQueue()
        }
    }

    private fun queueDocument(
        intent: Intent,
        onResult: (android.net.Uri?) -> Unit
    ): Boolean {
        documentQueue.addLast(PendingDocument(intent, onResult))
        pumpDocumentQueue()
        return true
    }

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
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        return queueDocument(intent, onResult)
    }

    /**
     * SAF directory picker for showDirectoryPicker. The old shim used
     * <input webkitdirectory>, which Android WebView's file chooser
     * cannot honour, so permission.site reported a DOMException.
     * ACTION_OPEN_DOCUMENT_TREE is the real native route; the grant
     * is persisted so the page can read the chosen tree afterwards.
     */
    fun launchOpenDocumentTree(onResult: (android.net.Uri?) -> Unit): Boolean {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        return queueDocument(intent, onResult)
    }

    fun launchOpenDocument(
        types: Array<String>,
        onResult: (android.net.Uri?) -> Unit
    ): Boolean {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, types)
        }
        return queueDocument(intent, onResult)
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
                val pending = documentInFlight
                documentInFlight = null
                id.web.shanev.space.browser.PipState.suppressAutoPip = false
                val uri = if (resultCode == RESULT_OK) data?.data else null
                if (uri != null && data != null) {
                    // Persist SAF grants (directory tree / create
                    // document) so reads after the picker closes do
                    // not lose access mid-operation.
                    val flags = data.flags and
                        (Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    if (flags != 0) {
                        runCatching {
                            contentResolver
                                .takePersistableUriPermission(uri, flags)
                        }
                    }
                }
                pending?.onResult(uri)
                pumpDocumentQueue()
            }
        }
    }

    // Runtime permissions also go through the Activity with fixed
    // request codes, for the same 16-bit reason as the pickers above.
    // A Compose RequestPermission launcher here crashed the app when
    // the user turned notifications on.
    private val pendingNotificationResults =
        mutableListOf<(Boolean) -> Unit>()

    // Runtime permission requests are QUEUED, never overwritten. The
    // old single pending callback meant a second request (viewer
    // auto-allow racing a Browser dialog, geolocation racing mic, ...)
    // silently replaced the first, whose WebView PermissionRequest then
    // was never granted or denied -- the site just reported the
    // microphone as blocked. One system dialog at a time; every queued
    // caller still gets its own result.
    private data class PendingPermissions(
        val permissions: Array<String>,
        val onResult: (Map<String, Boolean>) -> Unit
    )

    private val permissionQueue = ArrayDeque<PendingPermissions>()
    private var permissionInFlight: PendingPermissions? = null

    private fun pumpPermissionQueue() {
        if (permissionInFlight != null) return
        while (permissionQueue.isNotEmpty()) {
            val next = permissionQueue.removeFirst()
            // Fresh check every time: an Android "Allow once" grant is
            // temporary and must not be treated as permanent, and an
            // already-granted permission must not re-show the dialog.
            val missing = next.permissions.filter {
                checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isEmpty()) {
                next.onResult(next.permissions.associateWith { true })
                continue
            }
            permissionInFlight = next
            NotificationPoster.postPermissionRequest(
                this,
                "runtime:" + missing.joinToString(","),
                "A website is asking for " +
                    missing.joinToString(", ") {
                        it.substringAfterLast('.').lowercase()
                    }
            )
            requestPermissions(missing.toTypedArray(), REQUEST_RUNTIME_PERMISSIONS)
            return
        }
    }

    fun requestNotificationPermission(onResult: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            onResult(true)
            return
        }
        pendingNotificationResults.add(onResult)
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
        if (permissions.isEmpty()) {
            onResult(emptyMap())
            return
        }
        permissionQueue.addLast(PendingPermissions(permissions, onResult))
        pumpPermissionQueue()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_NOTIFICATIONS -> {
                NotificationPoster.cancelPermissionRequest(
                    this, "notifications"
                )
                val callbacks = pendingNotificationResults.toList()
                pendingNotificationResults.clear()
                val granted = grantResults.firstOrNull() ==
                    PackageManager.PERMISSION_GRANTED
                callbacks.forEach { it(granted) }
            }
            REQUEST_RUNTIME_PERMISSIONS -> {
                val pending = permissionInFlight
                permissionInFlight = null
                if (pending != null) {
                    NotificationPoster.cancelPermissionRequest(
                        this,
                        "runtime:" + pending.permissions
                            .filter {
                                it in permissions.toList()
                            }.joinToString(",")
                    )
                    // Also clear by full requested set, in case the
                    // missing subset differed from what was asked.
                    NotificationPoster.cancelPermissionRequest(
                        this,
                        "runtime:" + permissions.joinToString(",")
                    )
                }
                if (pending != null) {
                    // Re-check instead of trusting grantResults alone:
                    // "Allow once" shows as granted now and denied
                    // later, and a permission granted in Settings
                    // while the dialog was open counts too.
                    pending.onResult(
                        pending.permissions.associateWith {
                            checkSelfPermission(it) ==
                                PackageManager.PERMISSION_GRANTED
                        }
                    )
                }
                pumpPermissionQueue()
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
        saveSharedFiles(intent)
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
        saveSharedFiles(intent)
        deepLink = intent.toDeepLink()
    }

    /**
     * Files shared into Shanev Space from other apps are saved to
     * Downloads (MediaStore, scoped-storage safe) with a toast.
     */
    private fun saveSharedFiles(intent: Intent?) {
        if (intent == null) return
        val uris = mutableListOf<android.net.Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                (intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    as? android.net.Uri)?.let { uris.add(it) }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<android.net.Uri>(
                    Intent.EXTRA_STREAM
                )?.let { uris.addAll(it) }
            }
            else -> return
        }
        if (uris.isEmpty()) return
        Thread {
            var saved = 0
            uris.forEach { uri ->
                runCatching {
                    var name = "shared-file"
                    contentResolver.query(
                        uri,
                        arrayOf(
                            android.provider.OpenableColumns.DISPLAY_NAME
                        ),
                        null, null, null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            name = cursor.getString(0) ?: name
                        }
                    }
                    val mime = contentResolver.getType(uri)
                        ?: "application/octet-stream"
                    val safe = id.web.shanev.space.browser
                        .DownloadLogic.sanitiseFileName(name, mime)
                    // Same layered destinations as downloads:
                    // MediaStore Downloads, then app-external.
                    val pending = runCatching {
                        id.web.shanev.space.browser
                            .FileDownloads.openDownloadsTarget(
                                this, safe, mime
                            )
                    }.getOrElse {
                        id.web.shanev.space.browser
                            .FileDownloads.openAppExternalTarget(
                                this, safe
                            )
                    }
                    try {
                        val input = contentResolver.openInputStream(uri)
                            ?: error("no stream")
                        input.use { stream ->
                            stream.copyTo(pending.out)
                        }
                        id.web.shanev.space.browser.FileDownloads
                            .finishTarget(this, pending)
                    } catch (e: Exception) {
                        id.web.shanev.space.browser.FileDownloads
                            .discardTarget(this, pending)
                        throw e
                    }
                    saved++
                }
            }
            runOnUiThread {
                android.widget.Toast.makeText(
                    this,
                    if (saved > 0) {
                        "Saved $saved file(s) to Downloads"
                    } else {
                        "Could not save the shared file"
                    },
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    private fun Intent?.toDeepLink(): DeepLink? {
        if (this == null) return null
        // Notification taps keep priority and their exact behaviour.
        val accountId = getLongExtra(NotificationPoster.EXTRA_ACCOUNT_ID, -1L)
        if (accountId > 0) {
            // Opened from the status bar: remove that notification
            // (autoCancel covers the tap; this covers OEMs that
            // keep grouped summaries behind).
            val nid = getLongExtra(
                NotificationPoster.EXTRA_NOTIFICATION_ID, -1L
            )
            if (nid > 0) {
                NotificationPoster.cancelSite(this@MainActivity, nid)
                // Content-tag twin (dedupe identity).
                val wid = getLongExtra(
                    NotificationPoster.EXTRA_WEBSITE_ID, -1L
                )
                if (wid > 0) {
                    runCatching {
                        getSystemService(
                            android.app.NotificationManager::class.java
                        ).cancel(
                            id.web.shanev.space.notification
                                .NotificationIds.siteContentTag(
                                    wid, accountId,
                                    getStringExtra(
                                        NotificationPoster.EXTRA_TITLE
                                    ) ?: "",
                                    getStringExtra(
                                        NotificationPoster.EXTRA_BODY
                                    ) ?: ""
                                ),
                            id.web.shanev.space.notification
                                .NotificationIds.ID_SITE
                        )
                    }
                }
            }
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
                if (hasExtra(Intent.EXTRA_STREAM)) return null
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
