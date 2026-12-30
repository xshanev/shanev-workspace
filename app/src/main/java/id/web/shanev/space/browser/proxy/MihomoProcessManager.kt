package id.web.shanev.space.browser.proxy

import android.content.Context
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * Runs the bundled Mihomo core as a child process.
 *
 * The binary ships in the APK as jniLibs/arm64-v8a/libmihomo.so
 * (fetched in CI by scripts/fetch-mihomo.py) and Android extracts it
 * to nativeLibraryDir at install time (useLegacyPackaging +
 * extractNativeLibs). nativeLibraryDir is executable under SELinux
 * on targetSdk 36; filesDir is not — running a downloaded binary
 * from app storage fails with error=13 Permission denied (W^X).
 * Only the config/log live in filesDir/mihomo.
 */
object MihomoProcessManager {

    @Volatile
    private var process: Process? = null

    @Volatile
    private var cachedSecret: String? = null

    val isRunning: Boolean
        get() = process?.isAlive == true

    fun workDir(context: Context): File =
        File(context.filesDir, "mihomo").apply { mkdirs() }

    fun configFile(context: Context): File =
        File(workDir(context), "config.yaml")

    /**
     * Random external-controller secret, persisted in private
     * storage. Synchronized + cached: config writing and controller
     * clients racing to generate it could otherwise produce two
     * different secrets (config vs client), silently breaking
     * /connections stats and node selection with 401s.
     */
    @Synchronized
    fun controllerSecret(context: Context): String {
        cachedSecret?.let { return it }
        val file = File(workDir(context), "controller-secret")
        val existing = runCatching { file.readText().trim() }.getOrNull()
        if (!existing.isNullOrBlank()) {
            cachedSecret = existing
            return existing
        }
        val alphabet =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val random = SecureRandom()
        val secret = buildString {
            repeat(32) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
        runCatching {
            val tmp = File(workDir(context), "controller-secret.tmp")
            tmp.writeText(secret)
            if (!tmp.renameTo(file)) file.writeText(secret)
        }
        cachedSecret = secret
        return secret
    }

    fun writeConfig(context: Context, nodes: List<ProxyNode>) {
        configFile(context).writeText(
            ProxyFetcher.buildConfigYaml(nodes, controllerSecret(context))
        )
    }

    fun logFile(context: Context): File =
        File(workDir(context), "mihomo.log")

    /** Last lines of the Mihomo log, for honest UI errors. */
    fun logTail(context: Context, maxLines: Int = 6): String =
        runCatching {
            val file = logFile(context)
            if (!file.exists()) return@runCatching ""
            val text = file.readText()
            text.lineSequence()
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .toList()
                .takeLast(maxLines)
                .joinToString("\n")
                .takeLast(700)
        }.getOrDefault("")

    private fun binaryFile(context: Context): File =
        File(context.applicationInfo.nativeLibraryDir, "libmihomo.so")

    /**
     * Validates the written config with `mihomo -t`. Returns null
     * when valid, otherwise the tail of the test output.
     */
    fun testConfig(context: Context): String? {
        val binary = binaryFile(context)
        if (!binary.exists()) return "Mihomo core is missing from this build"
        val dir = workDir(context)
        val outFile = File(dir, "config-test.log")
        return runCatching {
            val test = ProcessBuilder(
                binary.absolutePath,
                "-t",
                "-d", dir.absolutePath,
                "-f", configFile(context).absolutePath
            )
                .directory(dir)
                .redirectErrorStream(true)
                .redirectOutput(
                    ProcessBuilder.Redirect.to(outFile)
                )
                .start()
            if (!test.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) {
                test.destroyForcibly()
                return@runCatching "config test timed out"
            }
            if (test.exitValue() == 0) {
                null
            } else {
                outFile.readText().lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .toList()
                    .takeLast(6)
                    .joinToString("\n")
                    .takeLast(700)
                    .ifBlank { "config rejected (exit ${test.exitValue()})" }
            }
        }.getOrElse { "config test failed: ${it.message}" }
    }

    /**
     * Starts Mihomo with [nodes]; if the core rejects the config or
     * exits immediately (one bad converted node can poison the whole
     * file), retries with progressively fewer nodes (halving) until
     * it starts. Returns the node subset actually running.
     */
    fun startWithFallback(
        context: Context,
        nodes: List<ProxyNode>
    ): List<ProxyNode> {
        check(binaryFile(context).exists()) {
            "Mihomo core is missing from this build " +
                "(nativeLibraryDir/libmihomo.so not found)"
        }
        var attempt = ProxyFetcher.uniqueNames(nodes)
        var lastError = "unknown error"
        while (attempt.isNotEmpty()) {
            writeConfig(context, attempt)
            val testError = testConfig(context)
            if (testError == null) {
                val started = runCatching {
                    stop()
                    start(context)
                }
                if (started.isSuccess) return attempt
                lastError = started.exceptionOrNull()?.message
                    ?: lastError
            } else {
                lastError = testError
            }
            if (attempt.size == 1) break
            attempt = attempt.take(
                maxOf(1, attempt.size / 2)
            )
        }
        stop()
        val tail = logTail(context)
        throw IllegalStateException(
            "Mihomo could not start with these servers. " +
                lastError +
                if (tail.isNotBlank() && !lastError.contains(tail)) {
                    "\n" + tail
                } else ""
        )
    }

    /**
     * Starts Mihomo and blocks until the mixed port accepts
     * connections or [timeoutMs] elapses. Call from a background
     * thread. Throws with a user-readable message on failure.
     */
    fun start(context: Context, timeoutMs: Long = 20_000) {
        if (isRunning && healthCheck()) return
        stop()
        val binary = binaryFile(context)
        check(binary.exists()) {
            "Mihomo core is missing from this build " +
                "(nativeLibraryDir/libmihomo.so not found)"
        }
        val dir = workDir(context)
        val logFile = logFile(context)
        if (logFile.exists() && logFile.length() > 512 * 1024) {
            logFile.delete()
        }
        process = try {
            ProcessBuilder(
                binary.absolutePath,
                "-d", dir.absolutePath,
                "-f", configFile(context).absolutePath
            )
                .directory(dir)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
                .start()
        } catch (failure: Exception) {
            throw IllegalStateException(
                "Could not execute the bundled Mihomo core. " +
                    "(${failure.message})"
            )
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (process?.isAlive != true) {
                val tail = logTail(context)
                throw IllegalStateException(
                    "Mihomo core exited immediately; the proxy " +
                        "config may have been rejected." +
                        if (tail.isNotBlank()) "\n" + tail else ""
                )
            }
            if (healthCheck()) return
            Thread.sleep(250)
        }
        check(healthCheck()) {
            "Mihomo core did not open port ${ProxyFetcher.MIXED_PORT} in time"
        }
    }

    fun healthCheck(): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(
                InetSocketAddress("127.0.0.1", ProxyFetcher.MIXED_PORT),
                800
            )
            true
        }
    }.getOrDefault(false)

    fun stop() {
        process?.let { running ->
            runCatching { running.destroy() }
            runCatching {
                if (!running.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                    running.destroyForcibly()
                }
            }
        }
        process = null
    }
}
