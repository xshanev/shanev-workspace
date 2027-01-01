package id.web.shanev.space.util

/**
 * Pure decision logic for What's New and update notifications,
 * separated so it can be unit-tested without Android.
 */
object UpdateLogic {

    enum class WhatsNewAction {
        /** Upgraded: show the changelog dialog once. */
        SHOW,

        /** First install: record the version, show nothing. */
        RECORD_ONLY,

        /** Already seen this version (or a newer one). */
        NONE
    }

    /**
     * [lastSeenVersionCode] is 0 when the dialog has never run.
     * Existing users upgrading into the first build that has this
     * dialog also have 0, but they finished onboarding on an older
     * build, so they still get the changelog once; a fresh install
     * has not finished onboarding and gets nothing.
     */
    fun whatsNewAction(
        lastSeenVersionCode: Int,
        currentVersionCode: Int,
        onboardingDone: Boolean
    ): WhatsNewAction = when {
        lastSeenVersionCode >= currentVersionCode -> WhatsNewAction.NONE
        lastSeenVersionCode == 0 && !onboardingDone ->
            WhatsNewAction.RECORD_ONLY
        else -> WhatsNewAction.SHOW
    }

    /** One system notification per version, never for a dismissed one. */
    fun shouldNotifyUpdate(
        foundVersion: String,
        dismissedVersion: String,
        lastNotifiedVersion: String
    ): Boolean =
        foundVersion.isNotBlank() &&
            foundVersion != dismissedVersion &&
            foundVersion != lastNotifiedVersion

    /** Local fallback when release notes cannot be fetched. */
    fun fallbackWhatsNew(versionName: String): String =
        "Shanev Space $versionName is installed.\n\n" +
            "This update includes fixes and improvements. " +
            "Full release notes are on GitHub: " +
            "github.com/xshanev/shanev-workspace/releases"
}
