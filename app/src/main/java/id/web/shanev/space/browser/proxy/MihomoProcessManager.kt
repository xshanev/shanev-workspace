package id.web.shanev.space.browser.proxy

import android.content.Context
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * Runs the on-demand Mihomo core (downloaded to filesDir by
 * [CoreDownloader]) as a child process.
 *
 * Note: Android 10+ W^X policy can block executing binaries from
 * app-private storage on some devices/OEMs for targetSdk 29+ apps.
 * When that happens ProcessBuilder.start() throws or the process
 * dies instantly; [start] surfaces that as an honest error instead
 * of pretending the proxy is on.
 */
object MihomoProcessManager {

    @Volatile
    private var process: Process? = null

    val isRunning: Boolean
        get() = process?.isAlive == true

    fun workDir(context: Context): File =
        File(context.filesDir, "mihomo").apply { mkdirs() }

    fun configFile(context: Context): File =
        File(workDir(context), "config.yaml")

    /** Random external-controller secret, persisted in private storage. */
    fun controllerSecret(context: Context): String {
        val file = File(workDir(context), "controller-secret")
        val existing = runCatching { file.readText().trim() }.getOrNull()
        if (!existing.isNullOrBlank()) return existing
        val alphabet =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val random = SecureRandom()
        val secret = buildString {
            repeat(32) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
        runCatching { file.writeText(secret) }
        return secret
    }

    fun writeConfig(context: Context, nodes: List<ProxyNode>) {
        configFile(context).writeText(
            ProxyFetcher.buildConfigYaml(nodes, controllerSecret(context))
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
        val binary = CoreDownloader.binaryFile(context)
        check(binary.exists()) { "Mihomo core is not downloaded yet" }
        binary.setExecutable(true, false)
        val dir = workDir(context)
        val logFile = File(dir, "mihomo.log")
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
                "Could not execute the downloaded Mihomo core. " +
                    "Some Android versions block running binaries from " +
                    "app storage (W^X). (${failure.message})"
            )
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (process?.isAlive != true) {
                throw IllegalStateException(
                    "Mihomo core exited immediately. This device may " +
                        "block executing downloaded binaries, or the " +
                        "proxy config was rejected."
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
