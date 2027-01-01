package id.web.shanev.space

import id.web.shanev.space.util.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateLogicTest {

    @Test
    fun firstInstallShowsNothing() {
        assertEquals(
            UpdateLogic.WhatsNewAction.RECORD_ONLY,
            UpdateLogic.whatsNewAction(0, 24, onboardingDone = false)
        )
    }

    @Test
    fun legacyUpgradeShowsOnce() {
        // Existing user, dialog never existed before: lastSeen = 0
        // but onboarding was finished on an older build.
        assertEquals(
            UpdateLogic.WhatsNewAction.SHOW,
            UpdateLogic.whatsNewAction(0, 24, onboardingDone = true)
        )
    }

    @Test
    fun upgradeShows() {
        assertEquals(
            UpdateLogic.WhatsNewAction.SHOW,
            UpdateLogic.whatsNewAction(23, 24, onboardingDone = true)
        )
    }

    @Test
    fun sameVersionShowsNothing() {
        assertEquals(
            UpdateLogic.WhatsNewAction.NONE,
            UpdateLogic.whatsNewAction(24, 24, onboardingDone = true)
        )
        assertEquals(
            UpdateLogic.WhatsNewAction.NONE,
            UpdateLogic.whatsNewAction(25, 24, onboardingDone = true)
        )
    }

    @Test
    fun notifyOncePerVersion() {
        assertTrue(
            UpdateLogic.shouldNotifyUpdate("1.0.24", "", "1.0.23")
        )
        assertFalse(
            UpdateLogic.shouldNotifyUpdate("1.0.24", "", "1.0.24")
        )
        assertFalse(
            UpdateLogic.shouldNotifyUpdate("1.0.24", "1.0.24", "")
        )
        assertFalse(UpdateLogic.shouldNotifyUpdate("", "", ""))
    }
}
