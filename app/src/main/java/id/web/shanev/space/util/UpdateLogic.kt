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

/** Parsed release notes for the What's New dialog. */
data class Changelog(
    val date: String?,
    val sections: List<ChangelogSection>
)

enum class ChangelogKind {
    NEW, IMPROVED, FIXED, PERFORMANCE, UI, SECURITY,
    BREAKING, REMOVED, OTHER
}

data class ChangelogSection(
    val kind: ChangelogKind,
    val items: List<String>
)

/**
 * Parses GitHub release notes into colour-coded sections
 * (new / improved / fixed / performance / UI / security /
 * breaking / removed / other). Accepts markdown headings
 * ("## Fixed"), plain headings
 * ("Fixed:"), and per-line prefixes ("[Fixed] ...", "Fix: ...").
 * Unclassified lines land in OTHER so nothing is silently dropped.
 * Template: docs/release-notes-template.md.
 */
fun parseChangelog(notes: String): Changelog {
    var date: String? = null
    var current = ChangelogKind.OTHER
    val buckets = linkedMapOf<ChangelogKind, MutableList<String>>()
    fun add(kind: ChangelogKind, item: String) {
        val clean = cleanMarkdown(item)
        if (clean.isNotBlank()) {
            buckets.getOrPut(kind) { mutableListOf() }.add(clean)
        }
    }
    for (raw in notes.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        val dateMatch = Regex(
            """(?i)^(date|released|tanggal)\s*[:\-]\s*(.+)$"""
        ).find(line.trimStart('#').trim())
        if (dateMatch != null && date == null) {
            date = dateMatch.groupValues[2].trim()
            continue
        }
        val heading = line.trimStart('#').trim()
            .removeSuffix(":").trim()
        val headingKind = kindFor(heading)
        if (line.startsWith("#") || headingKind != null &&
            heading.length <= 24 && !line.startsWith("-") &&
            !line.startsWith("*")
        ) {
            if (headingKind != null) {
                current = headingKind
                continue
            }
            if (line.startsWith("#")) continue
        }
        val item = line.removePrefix("-").removePrefix("*")
            .removePrefix("•").trim()
        // "[Fixed] text" or "Fixed: text" per-line prefixes.
        val prefixWords =
            "what'?s new|new|added|features?|improved|" +
            "improvements?|changed|fixed|fix|fixes|bug ?fix|" +
            "performance|perf|ui|design|security|breaking|" +
            "removed|remove|deleted"
        val prefix = Regex(
            "(?i)^\\[($prefixWords)\\]\\s*[:\\-]?\\s*(.+)$"
        ).find(item) ?: Regex(
            "(?i)^($prefixWords)\\s*[:\\-]\\s*(.+)$"
        ).find(item)
        val isBullet = line.startsWith("-") || line.startsWith("*") ||
            line.startsWith("•")
        if (prefix != null) {
            add(kindFor(prefix.groupValues[1]) ?: current,
                prefix.groupValues[2])
        } else if (isBullet) {
            add(current, item)
        } else {
            // Plain prose outside a bullet is unclassified; it must not
            // inherit the last heading (e.g. a stray line after a
            // "[Removed] ..." prefix is not a Fixed item).
            add(ChangelogKind.OTHER, item)
        }
    }
    val order = listOf(
        ChangelogKind.NEW, ChangelogKind.IMPROVED,
        ChangelogKind.FIXED, ChangelogKind.PERFORMANCE,
        ChangelogKind.UI, ChangelogKind.SECURITY,
        ChangelogKind.BREAKING, ChangelogKind.REMOVED,
        ChangelogKind.OTHER
    )
    return Changelog(
        date = date,
        sections = order.mapNotNull { kind ->
            buckets[kind]?.takeIf { it.isNotEmpty() }
                ?.let { ChangelogSection(kind, it) }
        }
    )
}

private fun kindFor(word: String): ChangelogKind? =
    when (word.lowercase().trim().replace(Regex("\\s+"), " ")) {
        "what's new", "whats new", "new", "added", "features",
        "feature", "baru", "fitur baru" -> ChangelogKind.NEW
        "improved", "improvement", "improvements", "changed",
        "changes", "enhanced", "enhancements", "ditingkatkan",
        "peningkatan" -> ChangelogKind.IMPROVED
        "fixed", "fix", "fixes", "bug fix", "bug fixes",
        "bugfix", "perbaikan", "diperbaiki" -> ChangelogKind.FIXED
        "performance", "perf", "speed", "optimisation",
        "optimization", "performa", "kecepatan" ->
            ChangelogKind.PERFORMANCE
        "ui", "design", "interface", "visual", "tampilan",
        "desain" -> ChangelogKind.UI
        "security", "privacy", "keamanan", "privasi" ->
            ChangelogKind.SECURITY
        "breaking", "breaking change", "breaking changes",
        "important", "penting" -> ChangelogKind.BREAKING
        "removed", "remove", "deleted", "dihapus" ->
            ChangelogKind.REMOVED
        else -> null
    }

private fun cleanMarkdown(text: String): String = text
    .replace(Regex("""\*\*(.+?)\*\*"""), "$1")
    .replace(Regex("""__(.+?)__"""), "$1")
    .replace(Regex("""`(.+?)`"""), "$1")
    .replace(Regex("""\[(.+?)]\(.+?\)"""), "$1")
    .trim()

/** Release metadata shown in update / What's New dialogs. */
data class UpdateMeta(
    val versionName: String,
    val fromVersion: String,
    val publishedAt: String,
    val apkSizeBytes: Long,
    val deltaSizeBytes: Long
) {
    val isDelta: Boolean get() = deltaSizeBytes > 0
    val downloadSizeBytes: Long
        get() = if (isDelta) deltaSizeBytes else apkSizeBytes
    val savedBytes: Long
        get() = if (isDelta) {
            (apkSizeBytes - deltaSizeBytes).coerceAtLeast(0)
        } else 0

    fun encode(): String = listOf(
        versionName, publishedAt, apkSizeBytes.toString(),
        deltaSizeBytes.toString(), fromVersion
    ).joinToString("|")

    companion object {
        fun decode(encoded: String): UpdateMeta? {
            val parts = encoded.split("|")
            if (parts.size < 5 || parts[0].isBlank()) return null
            return UpdateMeta(
                versionName = parts[0],
                publishedAt = parts[1],
                apkSizeBytes = parts[2].toLongOrNull() ?: 0,
                deltaSizeBytes = parts[3].toLongOrNull() ?: 0,
                fromVersion = parts[4]
            )
        }
    }
}

/**
 * Single source of truth for the byte total shown while an update
 * downloads. GitHub asset metadata is known before the dialog opens
 * (delta size when a patch exists, else full APK), so the first
 * frame already shows the final number; the HTTP Content-Length is
 * only a fallback when metadata was missing. This prevents the
 * full-APK size flashing before the delta size replaces it.
 */
object UpdateDownloadSize {
    /** Total for the initial state, before any HTTP response. */
    fun initial(apkSizeBytes: Long, deltaSizeBytes: Long): Long =
        if (deltaSizeBytes > 0) deltaSizeBytes
        else apkSizeBytes.coerceAtLeast(0)

    /**
     * Total once the response arrives. Known metadata wins so the
     * displayed number never changes mid-download; Content-Length
     * fills in only when metadata had no size at all.
     */
    fun confirmed(knownBytes: Long, contentLength: Long): Long =
        if (knownBytes > 0) knownBytes
        else contentLength.coerceAtLeast(0)

    /** False while no trustworthy size exists: show a skeleton. */
    fun isKnown(totalBytes: Long): Boolean = totalBytes > 0
}

object UpdateInfoFormat {
    fun mb(bytes: Long): String = when {
        bytes <= 0 -> "—"
        bytes >= 1024L * 1024 ->
            String.format(
                java.util.Locale.US, "%.1f MB", bytes / 1048576.0
            )
        bytes >= 1024 ->
            String.format(
                java.util.Locale.US, "%.0f KB", bytes / 1024.0
            )
        else -> "$bytes B"
    }

    /** ISO instant from GitHub -> "1 Jan 2027"; raw when unknown. */
    fun date(iso: String): String {
        if (iso.isBlank()) return "—"
        val parsed = runCatching {
            java.time.Instant.parse(iso)
        }.getOrNull() ?: return iso
        return java.time.format.DateTimeFormatter
            .ofPattern("d MMM yyyy", java.util.Locale.ENGLISH)
            .withZone(java.time.ZoneId.systemDefault())
            .format(parsed)
    }

    fun summaryLines(meta: UpdateMeta): List<Pair<String, String>> =
        buildList {
            add("Version" to
                "${meta.fromVersion} → ${meta.versionName}")
            add("Released" to date(meta.publishedAt))
            add("Download" to
                "${mb(meta.downloadSizeBytes)} " +
                if (meta.isDelta) "(delta patch)" else "(full APK)")
            if (meta.isDelta) {
                add("Full APK" to mb(meta.apkSizeBytes))
                add("You save" to mb(meta.savedBytes))
            }
        }
}
