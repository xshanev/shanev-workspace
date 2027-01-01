package id.web.shanev.space.util

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Entry-level delta updates produced by scripts/make-delta.py in CI.
 *
 * The patch reconstructs the byte-identical new APK from the
 * installed APK plus changed zip entries only (the 23 MB Mihomo core
 * is identical between most releases), so the APK v2 signature stays
 * valid and a typical update downloads ~2-3 MB instead of 27 MB.
 * Both ends are pinned by SHA-256; any mismatch throws and the
 * caller falls back to the full APK.
 */
object DeltaUpdate {

    private val MAGIC = "SHNVDLT1".toByteArray(Charsets.US_ASCII)

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Assemble [output] from [installedApk] + [patch].
     * Throws IllegalStateException on any mismatch; [output] may be
     * left partial and must be discarded by the caller on failure.
     */
    fun assemble(installedApk: File, patch: File, output: File) {
        RandomAccessFile(patch, "r").use { patchRaf ->
            val magic = ByteArray(8)
            patchRaf.readFully(magic)
            check(magic.contentEquals(MAGIC)) { "Not a delta patch" }
            val headerLength = patchRaf.readInt()
            check(headerLength in 1..1_000_000) { "Bad delta header" }
            val headerBytes = ByteArray(headerLength)
            patchRaf.readFully(headerBytes)
            val header = JSONObject(String(headerBytes, Charsets.UTF_8))
            check(header.optInt("format") == 1) { "Unknown delta format" }
            check(sha256(installedApk) == header.getString("fromSha256")) {
                "Installed APK does not match delta base"
            }
            val payloadStart = 12L + headerLength
            val segments = header.getJSONArray("segments")
            RandomAccessFile(installedApk, "r").use { oldRaf ->
                output.outputStream().buffered().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    for (i in 0 until segments.length()) {
                        val segment = segments.getJSONObject(i)
                        val offset = segment.getLong("off")
                        var remaining = segment.getLong("len")
                        val source = if (segment.getString("src") == "old") {
                            oldRaf.apply { seek(offset) }
                        } else {
                            patchRaf.apply { seek(payloadStart + offset) }
                        }
                        while (remaining > 0) {
                            val read = source.read(
                                buffer, 0,
                                minOf(buffer.size.toLong(), remaining).toInt()
                            )
                            check(read > 0) { "Delta segment truncated" }
                            out.write(buffer, 0, read)
                            remaining -= read
                        }
                    }
                }
            }
            check(output.length() == header.getLong("toSize")) {
                "Delta result size mismatch"
            }
            check(sha256(output) == header.getString("toSha256")) {
                "Delta result hash mismatch"
            }
        }
    }
}
