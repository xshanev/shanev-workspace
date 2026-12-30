package id.web.shanev.space.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.web.shanev.space.R
import id.web.shanev.space.browser.proxy.MihomoProcessManager
import id.web.shanev.space.browser.proxy.ProxyCoreController
import id.web.shanev.space.browser.proxy.ProxyFetcher
import id.web.shanev.space.browser.proxy.ProxyLocation
import id.web.shanev.space.ui.SpaceViewModel
import id.web.shanev.space.ui.components.CardDivider
import id.web.shanev.space.ui.components.CustomTopBar
import id.web.shanev.space.ui.components.GroupCard
import id.web.shanev.space.ui.components.PrimaryButton
import id.web.shanev.space.ui.components.SectionHeader
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.theme.LocalShanevPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

private val DownColor = Color(0xFF2DD4BF)
private val UpColor = Color(0xFFF472B6)

/**
 * VPN status, modelled on a classic VPN detail screen: exit IP /
 * country from Cloudflare trace, city best-effort, fastest node from
 * Mihomo's external-controller, live speeds from its /traffic stream.
 * Free public nodes are untrusted; server load is not exposed by
 * them, so it is not shown.
 */
@Composable
fun VpnStatusScreen(viewModel: SpaceViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val settings by viewModel.settings.collectAsState()
    val state by ProxyCoreController.state.collectAsState()
    val exit by ProxyCoreController.exitDetails.collectAsState()
    val realIp by ProxyCoreController.realIp.collectAsState()
    val connectedSince by ProxyCoreController.connectedSince.collectAsState()
    val error by ProxyCoreController.error.collectAsState()
    val statusText by ProxyCoreController.statusText.collectAsState()
    val location = runCatching {
        ProxyLocation.valueOf(settings.proxyLocation)
    }.getOrDefault(ProxyLocation.SINGAPORE)

    var showRealIp by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // (downBytesPerSec, upBytesPerSec), last 60 samples.
    val samples = remember { mutableStateListOf<Pair<Long, Long>>() }

    BackHandler { onBack() }

    LaunchedEffect(Unit) {
        ProxyCoreController.refreshRealIp()
        if (state == ProxyCoreController.State.ON) {
            ProxyCoreController.refreshExitInfo(context)
        }
    }
    LaunchedEffect(connectedSince) {
        while (isActive && connectedSince != null) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }

    // Poll Mihomo /traffic only while this screen is visible and proxy on.
    val trafficCall = remember { arrayOfNulls<okhttp3.Call>(1) }
    DisposableEffect(Unit) {
        onDispose { trafficCall[0]?.cancel() }
    }
    LaunchedEffect(state) {
        if (state != ProxyCoreController.State.ON) {
            samples.clear()
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            runCatching {
                val client = OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.SECONDS)
                    .build()
                val request = Request.Builder()
                    .url(
                        "http://127.0.0.1:" +
                            "${ProxyFetcher.CONTROLLER_PORT}/traffic"
                    )
                    .header(
                        "Authorization",
                        "Bearer ${MihomoProcessManager.controllerSecret(context)}"
                    )
                    .build()
                val call = client.newCall(request)
                trafficCall[0] = call
                call.execute().use { response ->
                    val source = response.body?.source() ?: return@use
                    while (isActive && !source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        val json = runCatching { JSONObject(line) }.getOrNull()
                            ?: continue
                        val down = json.optLong("down")
                        val up = json.optLong("up")
                        withContext(Dispatchers.Main) {
                            samples.add(down to up)
                            while (samples.size > 60) samples.removeAt(0)
                        }
                    }
                }
            }
        }
    }

    val lastDown = samples.lastOrNull()?.first ?: 0L
    val lastUp = samples.lastOrNull()?.second ?: 0L
    val serverName = exit?.nodeName ?: location.label

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
    ) {
        CustomTopBar(title = "VPN status", onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 40.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.accent.copy(alpha = 0.16f))
                        .border(
                            1.dp, palette.accent.copy(alpha = 0.4f),
                            RoundedCornerShape(14.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    ShanevIcon(
                        R.drawable.ic_shield_check, null,
                        tint = palette.accent, size = 24.dp
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        serverName,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        when (state) {
                            ProxyCoreController.State.ON ->
                                "Connected · ${location.label}"
                            ProxyCoreController.State.STARTING ->
                                statusText ?: "Connecting…"
                            ProxyCoreController.State.ERROR ->
                                error ?: "Could not connect"
                            ProxyCoreController.State.OFF -> "Disconnected"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }

            SectionHeader("IP address")
            GroupCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Your IP",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { showRealIp = !showRealIp }
                                    .padding(4.dp)
                            ) {
                                ShanevIcon(
                                    R.drawable.ic_eye,
                                    if (showRealIp) "Hide your IP"
                                    else "Show your IP",
                                    tint = palette.textSecondary, size = 17.dp
                                )
                            }
                        }
                        Text(
                            when {
                                realIp == null -> "—"
                                showRealIp -> realIp!!
                                else -> maskIp(realIp!!)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    ShanevIcon(
                        R.drawable.ic_arrow_right, null,
                        tint = palette.textSecondary, size = 20.dp
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.End
                    ) {
                        Text(
                            "VPN IP",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.surfaceRaised)
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        ) {
                            Text(
                                exit?.ip ?: "—",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            SectionHeader("VPN speed")
            GroupCard {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Download ↓",
                                style = MaterialTheme.typography.bodyMedium,
                                color = DownColor
                            )
                            Text(
                                formatSpeed(lastDown),
                                style = MaterialTheme.typography.headlineSmall,
                                color = palette.textPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.End
                        ) {
                            Text(
                                "Upload ↑",
                                style = MaterialTheme.typography.bodyMedium,
                                color = UpColor
                            )
                            Text(
                                formatSpeed(lastUp),
                                style = MaterialTheme.typography.headlineSmall,
                                color = palette.textPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    SpeedGraph(
                        samples = samples.toList(),
                        gridColor = palette.border,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                    )
                    Text(
                        "Speed per second, last 60 seconds",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
            }

            SectionHeader("Connection details")
            GroupCard {
                DetailRow(
                    "Connected for",
                    connectedSince?.let { formatDuration(now - it) } ?: "—"
                )
                CardDivider()
                DetailRow(
                    "Country",
                    exit?.countryCode?.let { code ->
                        Locale("", code).displayCountry
                            .takeIf { it.isNotBlank() } ?: code
                    } ?: "—"
                )
                exit?.city?.let { city ->
                    CardDivider()
                    DetailRow("City", city)
                }
                CardDivider()
                DetailRow("Server", serverName)
                CardDivider()
                DetailRow(
                    "Protocol",
                    exit?.nodeType?.uppercase()?.let { "$it (Mihomo)" }
                        ?: "Mihomo"
                )
            }

            Spacer(Modifier.height(24.dp))
            PrimaryButton(
                text = when (state) {
                    ProxyCoreController.State.ON -> "Turn off proxy"
                    ProxyCoreController.State.STARTING -> "Connecting…"
                    else -> "Turn on proxy"
                },
                enabled = state != ProxyCoreController.State.STARTING,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (state == ProxyCoreController.State.ON) {
                        viewModel.updateSettings {
                            it.copy(proxyEnabled = false)
                        }
                        ProxyCoreController.disable()
                    } else {
                        viewModel.updateSettings {
                            it.copy(proxyEnabled = true)
                        }
                        ProxyCoreController.enable(
                            context, location, settings.proxyCustomConfig
                        ) { ok ->
                            if (!ok) {
                                viewModel.updateSettings {
                                    it.copy(proxyEnabled = false)
                                }
                                Toast.makeText(
                                    context,
                                    ProxyCoreController.error.value
                                        ?: "Could not start proxy",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for (option in ProxyLocation.entries) {
                    val selected = option == location
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (selected) {
                                    palette.accent.copy(alpha = 0.22f)
                                } else palette.surfaceRaised
                            )
                            .border(
                                1.dp,
                                if (selected) palette.accent
                                else palette.border,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable {
                                if (option == ProxyLocation.CUSTOM &&
                                    settings.proxyCustomConfig.isBlank()
                                ) {
                                    Toast.makeText(
                                        context,
                                        "Import your proxy in Settings first",
                                        Toast.LENGTH_LONG
                                    ).show()
                                } else if (option != location) {
                                    viewModel.updateSettings {
                                        it.copy(proxyLocation = option.name)
                                    }
                                    if (settings.proxyEnabled) {
                                        ProxyCoreController.disable {
                                            ProxyCoreController.enable(
                                                context, option,
                                                settings.proxyCustomConfig
                                            ) { ok ->
                                                if (!ok) {
                                                    viewModel.updateSettings {
                                                        it.copy(
                                                            proxyEnabled = false
                                                        )
                                                    }
                                                    Toast.makeText(
                                                        context,
                                                        ProxyCoreController
                                                            .error.value
                                                            ?: "Could not " +
                                                            "start proxy",
                                                        Toast.LENGTH_LONG
                                                    ).show()
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            option.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (selected) palette.accent
                            else palette.textSecondary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "Free public servers are untrusted third parties. " +
                    "HTTPS content stays encrypted, but the server " +
                    "operator can see which sites you connect to.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
            if (!settings.proxyEnabled &&
                state == ProxyCoreController.State.OFF
            ) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Routes web traffic in Shanev Space through a " +
                        "free ${location.label} server. The Mihomo " +
                        "core downloads once (~24 MB). No system VPN " +
                        "permission needed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 15.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textSecondary
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textPrimary,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun SpeedGraph(
    samples: List<Pair<Long, Long>>,
    gridColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        // Grid lines at 0 / 50% / 100%.
        for (fraction in listOf(0f, 0.5f, 1f)) {
            val y = size.height * (1f - fraction)
            drawLine(
                color = gridColor.copy(alpha = 0.55f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1f
            )
        }
        if (samples.size < 2) return@Canvas
        val maxValue = samples.maxOf { maxOf(it.first, it.second) }
            .coerceAtLeast(1024L).toFloat()
        fun pathFor(selector: (Pair<Long, Long>) -> Long): Path {
            val path = Path()
            samples.forEachIndexed { index, sample ->
                val x = size.width * index / 59f
                val y = size.height -
                    (selector(sample) / maxValue) * (size.height - 8f) - 4f
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            return path
        }
        fun fillFor(selector: (Pair<Long, Long>) -> Long): Path {
            val path = pathFor(selector)
            val lastX = size.width * (samples.size - 1) / 59f
            path.lineTo(lastX, size.height)
            path.lineTo(0f, size.height)
            path.close()
            return path
        }
        drawPath(fillFor { it.first }, DownColor.copy(alpha = 0.22f))
        drawPath(
            pathFor { it.first }, DownColor,
            style = Stroke(width = 2.5f)
        )
        drawPath(fillFor { it.second }, UpColor.copy(alpha = 0.16f))
        drawPath(
            pathFor { it.second }, UpColor,
            style = Stroke(width = 2.5f)
        )
    }
}

private fun maskIp(ip: String): String =
    if (ip.contains(":")) "****:****:****:****"
    else "*.***.***.**"

private fun formatSpeed(bytesPerSec: Long): String = when {
    bytesPerSec >= 1024 * 1024 ->
        String.format(Locale.US, "%.2f MB/s", bytesPerSec / 1048576.0)
    bytesPerSec >= 1024 ->
        String.format(Locale.US, "%.2f KB/s", bytesPerSec / 1024.0)
    else -> "$bytesPerSec B/s"
}

private fun formatDuration(millis: Long): String {
    val totalSeconds = (millis / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return when {
        hours > 0 -> "${hours}h ${minutes}m ${seconds}s"
        minutes > 0 -> "${minutes}m ${seconds}s"
        else -> "${seconds}s"
    }
}
