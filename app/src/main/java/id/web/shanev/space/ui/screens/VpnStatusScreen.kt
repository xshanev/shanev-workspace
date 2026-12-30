package id.web.shanev.space.ui.screens

import android.net.TrafficStats
import android.os.Process
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.web.shanev.space.R
import id.web.shanev.space.browser.proxy.ProxyCoreController
import id.web.shanev.space.browser.proxy.ProxyLocation
import id.web.shanev.space.browser.proxy.flagEmojiFor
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
import java.util.Locale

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
    val realIpDetails by ProxyCoreController.realIpDetails.collectAsState()
    val connectedSince by ProxyCoreController.connectedSince.collectAsState()
    val error by ProxyCoreController.error.collectAsState()
    val statusText by ProxyCoreController.statusText.collectAsState()
    val notice by ProxyCoreController.notice.collectAsState()
    val verifyingExit by ProxyCoreController.verifyingExit.collectAsState()
    val controllerReachable by ProxyCoreController
        .controllerReachable.collectAsState()
    val location = runCatching {
        ProxyLocation.valueOf(settings.proxyLocation)
    }.getOrDefault(ProxyLocation.SINGAPORE)

    var showRealIp by remember { mutableStateOf(false) }
    var showCountryPicker by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // (downBytesPerSec, upBytesPerSec), last 60 samples.
    val samples = remember { mutableStateListOf<Pair<Long, Long>>() }

    BackHandler { onBack() }

    LaunchedEffect(notice) {
        val message = notice ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        ProxyCoreController.consumeNotice()
    }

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

    // Live speeds. Primary source is app-UID TrafficStats diffed
    // every second: it counts every byte the app (WebView + Mihomo
    // child process traffic is attributed to the app UID) moves,
    // including speedtests. The Mihomo controller /connections
    // totals proved unreliable on device (reachable, but totals
    // stayed 0 because Mihomo only counts connections it still
    // tracks and resets them as connections close), and the old
    // code only fell back when the controller was unreachable, so
    // a reachable-but-zero controller pinned the graph at 0.
    var totalDown by remember { mutableLongStateOf(0L) }
    var totalUp by remember { mutableLongStateOf(0L) }
    var statsSource by remember { mutableStateOf("TrafficStats") }
    LaunchedEffect(state) {
        if (state != ProxyCoreController.State.ON) {
            samples.clear()
            totalDown = 0L
            totalUp = 0L
            return@LaunchedEffect
        }
        val uid = Process.myUid()
        var baseRx = TrafficStats.getUidRxBytes(uid)
        var baseTx = TrafficStats.getUidTxBytes(uid)
        if (baseRx < 0) baseRx = 0
        if (baseTx < 0) baseTx = 0
        var previousRx = baseRx
        var previousTx = baseTx
        var previousAt = System.currentTimeMillis()
        var tick = 0
        while (isActive) {
            delay(1000)
            tick++
            val nowMs = System.currentTimeMillis()
            val rx = TrafficStats.getUidRxBytes(uid)
            val tx = TrafficStats.getUidTxBytes(uid)
            if (rx >= 0 && tx >= 0) {
                // Counter reset (reboot/UID change): re-baseline.
                if (rx < previousRx || tx < previousTx) {
                    baseRx = rx; baseTx = tx
                    previousRx = rx; previousTx = tx
                    previousAt = nowMs
                    continue
                }
                val elapsedSec = ((nowMs - previousAt) / 1000.0)
                    .coerceAtLeast(0.001)
                val downRate = ((rx - previousRx) / elapsedSec).toLong()
                val upRate = ((tx - previousTx) / elapsedSec).toLong()
                samples.add(downRate to upRate)
                while (samples.size > 60) samples.removeAt(0)
                totalDown = (rx - baseRx).coerceAtLeast(0)
                totalUp = (tx - baseTx).coerceAtLeast(0)
                statsSource = "TrafficStats (app)"
                previousRx = rx
                previousTx = tx
                previousAt = nowMs
            }
            // Secondary: probe controller reachability for debug row.
            if (tick % 5 == 0) {
                withContext(Dispatchers.IO) {
                    ProxyCoreController.probeController(context)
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
                    val headerFlag = flagEmojiFor(
                        exit?.countryCode ?: location.code
                    ).ifEmpty { location.flag }
                    if (headerFlag.isNotEmpty()) {
                        Text(headerFlag, fontSize = 26.sp)
                    } else {
                        ShanevIcon(
                            R.drawable.ic_shield_check, null,
                            tint = palette.accent, size = 24.dp
                        )
                    }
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
                                if (verifyingExit && exit == null)
                                    "Connected, verifying exit IP…"
                                else "Connected · ${location.label}"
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

            Spacer(Modifier.height(16.dp))
            val viaVpn = state == ProxyCoreController.State.ON
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (viaVpn) {
                            DownColor.copy(alpha = 0.14f)
                        } else palette.surfaceRaised
                    )
                    .border(
                        1.dp,
                        if (viaVpn) DownColor.copy(alpha = 0.55f)
                        else palette.border,
                        RoundedCornerShape(14.dp)
                    )
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ShanevIcon(
                    R.drawable.ic_shield_check, null,
                    tint = if (viaVpn) DownColor
                    else palette.textSecondary,
                    size = 20.dp
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    when (state) {
                        ProxyCoreController.State.ON ->
                            if (verifyingExit && exit == null)
                                "Connected, verifying exit IP…"
                            else "Traffic via VPN" +
                                (exit?.ip?.let { " · exit $it" } ?: "")
                        ProxyCoreController.State.STARTING ->
                            statusText ?: "Connecting to VPN…"
                        ProxyCoreController.State.ERROR ->
                            "Direct connection · VPN failed to start"
                        ProxyCoreController.State.OFF ->
                            "Direct connection" +
                                (realIp?.let { " · your IP $it" } ?: "")
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (viaVpn) DownColor
                    else palette.textSecondary,
                    fontWeight = FontWeight.SemiBold
                )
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
                            flagEmojiFor(realIpDetails?.countryCode)
                                .takeIf { it.isNotEmpty() }?.let { flag ->
                                    Text(flag, fontSize = 15.sp)
                                    Spacer(Modifier.width(5.dp))
                                }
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
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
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
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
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
                        "Speed per second, last 60 seconds · " +
                            "total ↓ ${formatBytes(totalDown)} " +
                            "↑ ${formatBytes(totalUp)}",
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
                        val flag = flagEmojiFor(code)
                        val name = Locale("", code).displayCountry
                            .takeIf { it.isNotBlank() } ?: code
                        if (flag.isEmpty()) "$name ($code)"
                        else "$flag $name ($code)"
                    } ?: "—"
                )
                exit?.region?.let { region ->
                    CardDivider()
                    DetailRow("Region", region)
                }
                exit?.city?.let { city ->
                    CardDivider()
                    DetailRow("City", city)
                }
                (exit?.isp ?: exit?.org)?.let { isp ->
                    CardDivider()
                    DetailRow("ISP", isp)
                }
                val exitOrg = exit?.org
                if (exitOrg != null && exitOrg != exit?.isp) {
                    CardDivider()
                    DetailRow("Organization", exitOrg)
                }
                exit?.asn?.let { asn ->
                    CardDivider()
                    DetailRow("ASN", asn)
                }
                exit?.timezone?.let { timezone ->
                    CardDivider()
                    DetailRow("Timezone", timezone)
                }
                val exitType = when {
                    exit?.proxyDetected == true -> "Proxy detected"
                    exit?.hosting == true -> "Hosting / datacenter"
                    exit?.hosting == false -> "Residential"
                    else -> null
                }
                exitType?.let { type ->
                    CardDivider()
                    DetailRow("IP type", type)
                }
                CardDivider()
                DetailRow("Server", serverName)
                CardDivider()
                DetailRow(
                    "Controller API",
                    when (controllerReachable) {
                        true -> "Reachable"
                        false -> "Unreachable"
                        null -> "—"
                    }
                )
                CardDivider()
                DetailRow("Speed source", statsSource)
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
                for (option in ProxyLocation.quick) {
                    val selected = option == location
                    val chipBg by animateColorAsState(
                        targetValue = if (selected)
                            palette.accent.copy(alpha = 0.22f)
                        else palette.surfaceRaised,
                        animationSpec = tween(240),
                        label = "vpnChipBg"
                    )
                    val chipBorder by animateColorAsState(
                        targetValue = if (selected) palette.accent
                        else palette.border,
                        animationSpec = tween(240),
                        label = "vpnChipBorder"
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(chipBg)
                            .border(
                                1.dp, chipBorder,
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
                            option.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (selected) palette.accent
                            else palette.textSecondary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surfaceRaised)
                    .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                    .clickable { showCountryPicker = true }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "More countries · ${location.displayName}",
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (showCountryPicker) {
                CountryPickerSheet(
                    current = location,
                    onDismiss = { showCountryPicker = false },
                    onSelect = { option ->
                        showCountryPicker = false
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
                        }
                    }
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "Free public servers are run by unknown people " +
                    "(often Telegram communities) — not by Shanev. " +
                    "The operator can see your IP and which sites you " +
                    "connect to; HTTPS protects page content, not " +
                    "that metadata. Never sign in to banking or other " +
                    "sensitive accounts through a free node. For " +
                    "safety, import a config you trust.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
            if (!settings.proxyEnabled &&
                state == ProxyCoreController.State.OFF
            ) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Routes web traffic in Shanev Space through a " +
                        "free ${location.label} server. No system VPN " +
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
        Spacer(Modifier.width(16.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textPrimary,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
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
    if (ip.contains(":")) "****:****:****"
    else "*.***.***.**"

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 ->
        String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
    bytes >= 1024L * 1024 ->
        String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024L ->
        String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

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

/**
 * Flag emoji in a rounded badge; falls back to the country code
 * (or a globe for Custom) on fonts without flag glyphs.
 */
@Composable
fun FlagBadge(option: ProxyLocation, size: androidx.compose.ui.unit.Dp = 38.dp) {
    val palette = LocalShanevPalette.current
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(11.dp))
            .background(palette.surfaceRaised)
            .border(1.dp, palette.border, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center
    ) {
        val flag = option.flag.ifEmpty { flagEmojiFor(option.code) }
        if (flag.isNotEmpty()) {
            Text(flag, fontSize = 19.sp)
        } else {
            Text(
                option.code ?: "🌐",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CountryPickerSheet(
    current: ProxyLocation,
    onDismiss: () -> Unit,
    onSelect: (ProxyLocation) -> Unit
) {
    val palette = LocalShanevPalette.current
    var query by remember { mutableStateOf("") }
    val filtered = ProxyLocation.entries.filter {
        query.isBlank() ||
            it.label.contains(query, ignoreCase = true) ||
            (it.code?.contains(query, ignoreCase = true) == true)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                "Server country",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search country or code") },
                singleLine = true
            )
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                GroupCard {
                    filtered.forEachIndexed { index, option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(option) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FlagBadge(option)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                option.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            option.code?.let { code ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(palette.surfaceRaised)
                                        .border(
                                            1.dp, palette.border,
                                            RoundedCornerShape(7.dp)
                                        )
                                        .padding(
                                            horizontal = 7.dp,
                                            vertical = 2.dp
                                        )
                                ) {
                                    Text(
                                        code,
                                        style = MaterialTheme
                                            .typography.labelSmall,
                                        color = palette.textSecondary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                            }
                            if (option == current) {
                                ShanevIcon(
                                    R.drawable.ic_check, "Selected",
                                    tint = palette.accent, size = 20.dp
                                )
                            }
                        }
                        if (index < filtered.lastIndex) CardDivider()
                    }
                    if (filtered.isEmpty()) {
                        Text(
                            "No country matches",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
