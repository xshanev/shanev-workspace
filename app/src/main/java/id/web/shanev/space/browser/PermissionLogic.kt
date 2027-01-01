package id.web.shanev.space.browser

import android.Manifest
import android.webkit.PermissionRequest
import id.web.shanev.space.domain.SiteAutoAllow

/**
 * Pure decision logic for WebView permission requests, shared by the
 * account viewer, Browser tab and link preview so every surface grants
 * exactly the same way. Kept Android-free apart from constant strings so
 * it can be unit tested on the JVM.
 *
 * Rules that matter for the "microphone blocked" class of bugs:
 * - grant only the resources that were both requested AND backed by a
 *   granted Android runtime permission (partial grants are real grants,
 *   not all-or-nothing denials);
 * - unknown resources are never granted;
 * - protected-media / MIDI have no runtime permission behind them, so
 *   they are only granted after an explicit user dialog, never silently
 *   by auto-allow;
 * - auto-allow (the per-website toggle aimed at AI sites) only applies
 *   when the requesting origin is the website itself (same host or a
 *   subdomain of it). A cross-origin iframe or a navigated-away page
 *   falls back to the normal prompt, so an ordinary embedded origin
 *   never inherits the website's auto-allow;
 * - nothing here caches a grant. Android "Allow once" is a temporary
 *   runtime permission: callers must re-check checkSelfPermission on
 *   every request, which all surfaces do through this logic.
 */
object PermissionLogic {

    /** Android runtime permissions backing the requested resources. */
    fun runtimePermissionsFor(resources: Collection<String>): List<String> =
        buildList {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in resources) {
                add(Manifest.permission.CAMERA)
            }
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in resources) {
                add(Manifest.permission.RECORD_AUDIO)
            }
        }

    /**
     * Subset of [resources] that may be granted now.
     *
     * [runtimeGranted] is the set of Android permissions currently
     * granted (freshly checked, so an expired Allow-once is absent).
     * [userApproved] is true when the user tapped Allow in Shanev's
     * dialog, or when auto-allow covered the request; it is what allows
     * protected-media/MIDI through.
     */
    fun grantableResources(
        resources: Collection<String>,
        runtimeGranted: Set<String>,
        userApproved: Boolean
    ): List<String> = resources.filter { resource ->
        when (resource) {
            PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                Manifest.permission.CAMERA in runtimeGranted
            PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                Manifest.permission.RECORD_AUDIO in runtimeGranted
            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID,
            PermissionRequest.RESOURCE_MIDI_SYSEX -> userApproved
            else -> false
        }
    }

    /** True when [originHost] is [websiteHost] or a subdomain of it. */
    fun isSameSiteOrigin(originHost: String?, websiteHost: String?): Boolean {
        val origin = originHost?.lowercase()?.removePrefix("www.")
            ?: return false
        val site = websiteHost?.lowercase()?.removePrefix("www.")
            ?: return false
        return origin == site || origin.endsWith(".$site")
    }

    /**
     * Whether the per-website auto-allow toggle covers this request
     * without showing Shanev's dialog. Camera/microphone only, same-site
     * origin only; protected-media/MIDI always prompt.
     */
    fun autoAllowCovers(
        resources: Collection<String>,
        autoAllow: SiteAutoAllow,
        originHost: String?,
        websiteHost: String?
    ): Boolean {
        if (resources.isEmpty()) return false
        if (!isSameSiteOrigin(originHost, websiteHost)) return false
        return resources.all { resource ->
            when (resource) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> autoAllow.camera
                PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                    autoAllow.microphone
                else -> false
            }
        }
    }

    /** Auto-allow location: same-site origin only, never retained. */
    fun autoAllowLocation(
        autoAllow: SiteAutoAllow,
        originHost: String?,
        websiteHost: String?
    ): Boolean = autoAllow.location &&
        isSameSiteOrigin(originHost, websiteHost)
}
