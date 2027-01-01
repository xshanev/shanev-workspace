package id.web.shanev.space

import android.Manifest
import android.webkit.PermissionRequest
import id.web.shanev.space.browser.PermissionLogic
import id.web.shanev.space.domain.SiteAutoAllow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Decision-logic harness for the 12 permission scenarios. Runtime
 * permission state is modelled as the freshly-checked granted set the
 * surfaces pass in; Android dialog behaviour itself is device-only.
 */
class PermissionLogicTest {

    private val mic = PermissionRequest.RESOURCE_AUDIO_CAPTURE
    private val cam = PermissionRequest.RESOURCE_VIDEO_CAPTURE
    private val midi = PermissionRequest.RESOURCE_MIDI_SYSEX
    private val drm = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID

    // 1. Mic not yet granted by Android: nothing grantable.
    @Test
    fun micNotGrantedByAndroid() {
        assertEquals(
            emptyList<String>(),
            PermissionLogic.grantableResources(
                listOf(mic), emptySet(), userApproved = true
            )
        )
        assertEquals(
            listOf(Manifest.permission.RECORD_AUDIO),
            PermissionLogic.runtimePermissionsFor(listOf(mic))
        )
    }

    // 2. Mic already granted by Android: grantable immediately.
    @Test
    fun micAlreadyGranted() {
        assertEquals(
            listOf(mic),
            PermissionLogic.grantableResources(
                listOf(mic),
                setOf(Manifest.permission.RECORD_AUDIO),
                userApproved = true
            )
        )
    }

    // 3. Allow once: granted while Android says granted, and the same
    // request after expiry (empty granted set) grants nothing. No
    // caching in the logic turns the temporary grant permanent.
    @Test
    fun allowOnceExpires() {
        val during = PermissionLogic.grantableResources(
            listOf(mic),
            setOf(Manifest.permission.RECORD_AUDIO),
            userApproved = true
        )
        val afterExpiry = PermissionLogic.grantableResources(
            listOf(mic), emptySet(), userApproved = true
        )
        assertEquals(listOf(mic), during)
        assertEquals(emptyList<String>(), afterExpiry)
    }

    // 4. Denied: user did not approve and Android did not grant.
    @Test
    fun deniedGrantsNothing() {
        assertEquals(
            emptyList<String>(),
            PermissionLogic.grantableResources(
                listOf(mic, cam, midi, drm),
                emptySet(),
                userApproved = false
            )
        )
    }

    // 5. Revoked in Settings: identical to expired -- fresh check wins
    // even if auto-allow toggle is on.
    @Test
    fun revokedAfterAutoAllow() {
        val auto = SiteAutoAllow(microphone = true)
        assertTrue(
            PermissionLogic.autoAllowCovers(
                listOf(mic), auto, "claude.ai", "claude.ai"
            )
        )
        assertEquals(
            emptyList<String>(),
            PermissionLogic.grantableResources(
                listOf(mic), emptySet(), userApproved = true
            )
        )
    }

    // 6. Repeated requests: decision is stateless, same input same
    // output, no dialog-avoidance state to go stale.
    @Test
    fun repeatedRequestsStable() {
        repeat(5) {
            assertEquals(
                listOf(mic),
                PermissionLogic.grantableResources(
                    listOf(mic),
                    setOf(Manifest.permission.RECORD_AUDIO),
                    userApproved = true
                )
            )
        }
    }

    // 7. Camera + mic together, only mic granted by Android (Allow
    // once on one): partial grant, not all-or-nothing denial.
    @Test
    fun cameraAndMicPartialGrant() {
        assertEquals(
            listOf(mic),
            PermissionLogic.grantableResources(
                listOf(cam, mic),
                setOf(Manifest.permission.RECORD_AUDIO),
                userApproved = true
            )
        )
        assertEquals(
            listOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO
            ),
            PermissionLogic.runtimePermissionsFor(listOf(cam, mic))
        )
    }

    // 8. Ordinary website: no auto-allow toggle, and a cross-origin
    // frame on an auto-allow website does not inherit it.
    @Test
    fun ordinarySiteNoAutoAccept() {
        assertFalse(
            PermissionLogic.autoAllowCovers(
                listOf(mic), SiteAutoAllow(), "example.com", "example.com"
            )
        )
        assertFalse(
            PermissionLogic.autoAllowCovers(
                listOf(mic),
                SiteAutoAllow(microphone = true),
                "tracker.example.net",
                "claude.ai"
            )
        )
    }

    // 9. AI website with auto-allow: same-site and subdomain origins
    // covered; protected media / MIDI still prompt.
    @Test
    fun aiSiteAutoAccept() {
        val auto = SiteAutoAllow(microphone = true, camera = true)
        assertTrue(
            PermissionLogic.autoAllowCovers(
                listOf(mic, cam), auto, "claude.ai", "claude.ai"
            )
        )
        assertTrue(
            PermissionLogic.autoAllowCovers(
                listOf(mic), auto, "www.claude.ai", "claude.ai"
            )
        )
        assertFalse(
            PermissionLogic.autoAllowCovers(
                listOf(mic, drm), auto, "claude.ai", "claude.ai"
            )
        )
        assertFalse(
            PermissionLogic.autoAllowCovers(
                listOf(midi), auto, "claude.ai", "claude.ai"
            )
        )
    }

    // 10. Auto-accept + Android Allow once: covered by toggle, granted
    // only while runtime permission lasts (see allowOnceExpires), and
    // location auto-allow is same-site only.
    @Test
    fun autoAcceptLocationSameSiteOnly() {
        val auto = SiteAutoAllow(location = true)
        assertTrue(
            PermissionLogic.autoAllowLocation(auto, "grok.com", "grok.com")
        )
        assertFalse(
            PermissionLogic.autoAllowLocation(
                auto, "ads.example.com", "grok.com"
            )
        )
        assertFalse(
            PermissionLogic.autoAllowLocation(
                SiteAutoAllow(), "grok.com", "grok.com"
            )
        )
    }

    // 11. Surface consistency: the same pure logic backs viewer,
    // Browser and preview; unknown resources never grant anywhere.
    @Test
    fun unknownResourceNeverGranted() {
        assertEquals(
            emptyList<String>(),
            PermissionLogic.grantableResources(
                listOf("android.webkit.resource.UNKNOWN"),
                setOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO
                ),
                userApproved = true
            )
        )
        assertFalse(
            PermissionLogic.autoAllowCovers(
                emptyList(),
                SiteAutoAllow(microphone = true),
                "claude.ai",
                "claude.ai"
            )
        )
    }

    // 12. Cancelled request: surfaces guard with a cancelled set before
    // granting; the logic side is that a cancelled/expired runtime
    // result (nothing granted) can never produce a grant.
    @Test
    fun cancelledOrExpiredResultGrantsNothing() {
        assertEquals(
            emptyList<String>(),
            PermissionLogic.grantableResources(
                listOf(mic, cam), emptySet(), userApproved = true
            )
        )
    }

    // Notification.requestPermission state comes from Android truth,
    // never a hard-coded denied stub.
    @Test
    fun notificationStateFromAndroidTruth() {
        assertEquals(
            "granted",
            PermissionLogic.notificationState(
                canPost = true, permanentlyDenied = false
            )
        )
        assertEquals(
            "default",
            PermissionLogic.notificationState(
                canPost = false, permanentlyDenied = false
            )
        )
        assertEquals(
            "denied",
            PermissionLogic.notificationState(
                canPost = false, permanentlyDenied = true
            )
        )
    }
}
