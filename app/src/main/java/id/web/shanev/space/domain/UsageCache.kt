package id.web.shanev.space.domain

import android.content.Context

/** Last known usage percent per account, for the account-card ring.
 *  Written only when the user opens Usage (no background network). */
object UsageCache {
    private const val PREFS = "usage_cache"
    fun save(context: Context, accountId: Long, percent: Double) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("pct_$accountId", percent.toFloat())
            .putLong("at_$accountId", System.currentTimeMillis())
            .apply()
    }
    fun percent(context: Context, accountId: Long): Float? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.contains("pct_$accountId")) return null
        return p.getFloat("pct_$accountId", -1f).takeIf { it >= 0f }
    }
}
