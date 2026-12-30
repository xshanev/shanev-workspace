package id.web.shanev.space.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import id.web.shanev.space.MainActivity
import id.web.shanev.space.R
import id.web.shanev.space.notification.NotificationPoster
import id.web.shanev.space.ui.components.AppLogoImage
import id.web.shanev.space.ui.components.PrimaryButton
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.theme.LocalShanevPalette
import kotlin.math.min

/** Keys for UI elements the spotlight tour can highlight. */
object SpotlightKeys {
    const val HOME_ADD = "home_add"
    const val HOME_BANNER = "home_banner"
    const val TAB_WEBSITES = "tab_websites"
    const val TAB_BROWSER = "tab_browser"
    const val TAB_NOTIFICATIONS = "tab_notifications"
    const val TAB_SETTINGS = "tab_settings"
}

/**
 * Registry of spotlight target bounds (in root coordinates), filled by
 * [spotlightTarget] modifiers on the real UI elements. The tour overlay
 * reads it; if a target is missing or has zero size the step falls back
 * to a centered card with no cutout.
 */
object SpotlightTargets {
    val bounds = mutableStateMapOf<String, Rect>()
}

/**
 * Registers this element's bounds as a spotlight target. Writes are
 * skipped when the bounds barely moved, so scrolling does not churn
 * recomposition of the tour overlay.
 */
fun Modifier.spotlightTarget(key: String): Modifier =
    this.onGloballyPositioned { coordinates ->
        val rect = coordinates.boundsInRoot()
        val previous = SpotlightTargets.bounds[key]
        if (previous == null ||
            kotlin.math.abs(previous.left - rect.left) > 1f ||
            kotlin.math.abs(previous.top - rect.top) > 1f ||
            kotlin.math.abs(previous.right - rect.right) > 1f ||
            kotlin.math.abs(previous.bottom - rect.bottom) > 1f
        ) {
            SpotlightTargets.bounds[key] = rect
        }
    }

private data class SpotlightStep(
    val iconRes: Int,
    val title: String,
    val body: String,
    /** SpotlightKeys entry to cut out, or null for a centered card. */
    val targetKey: String?,
    /** Main tab to show behind this step (Home=0 … Settings=4). */
    val tabIndex: Int
)

private val spotlightSteps = listOf(
    SpotlightStep(
        R.drawable.ic_layers,
        "Welcome to Shanev Space",
        "One app for all your websites and accounts. " +
            "This short tour points at the real buttons — " +
            "skip it any time.",
        targetKey = null,
        tabIndex = 0
    ),
    SpotlightStep(
        R.drawable.ic_plus,
        "Add a website",
        "Tap + and enter any website. It becomes a workspace " +
            "with its own icon, ready for your accounts. Every " +
            "account keeps its own isolated session.",
        targetKey = SpotlightKeys.HOME_ADD,
        tabIndex = 0
    ),
    SpotlightStep(
        R.drawable.ic_globe,
        "Websites",
        "All your workspaces live here. Open one to switch " +
            "between its accounts in one tap, without signing " +
            "out anywhere.",
        targetKey = SpotlightKeys.TAB_WEBSITES,
        tabIndex = 1
    ),
    SpotlightStep(
        R.drawable.ic_compass,
        "Browser",
        "A built-in browser for quick visits. Anything you " +
            "open here can be saved as a website workspace.",
        targetKey = SpotlightKeys.TAB_BROWSER,
        tabIndex = 2
    ),
    SpotlightStep(
        R.drawable.ic_bell_ring,
        "Notifications",
        "Activity from every account collects in one place. " +
            "Allow system notifications so it can reach you " +
            "outside the app too.",
        targetKey = SpotlightKeys.TAB_NOTIFICATIONS,
        tabIndex = 3
    ),
    SpotlightStep(
        R.drawable.ic_settings,
        "Settings",
        "Theme, privacy, backup and app lock live here — " +
            "and you can replay this tour any time from " +
            "Settings. You're ready.",
        targetKey = SpotlightKeys.TAB_SETTINGS,
        tabIndex = 4
    )
)

/**
 * Onboarding spotlight tour: the screen dims, a rounded cutout is
 * punched around the actual UI element being explained (with a pulsing
 * amethyst ring), and a glass tooltip card points at it. Steps switch
 * the main tab so the real screen is visible behind the spotlight.
 * Shown once (settings.spotlightTourDone); replayable from
 * Settings > Application > Replay tour.
 */
@Composable
fun SpotlightTour(
    viewModel: SpaceViewModel,
    onStepTab: (Int) -> Unit
) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val density = LocalDensity.current
    val settings by viewModel.settings.collectAsState()
    if (settings.spotlightTourDone) return

    var step by remember { mutableIntStateOf(0) }
    var notificationsGranted by remember {
        mutableStateOf(NotificationPoster.canPost(context))
    }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var cardHeightPx by remember {
        mutableFloatStateOf(with(density) { 300.dp.toPx() })
    }
    val current = spotlightSteps[step]
    val lastStep = step == spotlightSteps.lastIndex
    val notificationsStep = step == 4

    fun finish() {
        onStepTab(0)
        viewModel.updateSettings {
            it.copy(onboardingDone = true, spotlightTourDone = true)
        }
    }

    // Show the real screen behind each step.
    LaunchedEffect(step) { onStepTab(current.tabIndex) }

    BackHandler {
        if (step > 0) step -= 1 else finish()
    }

    val rootW = rootSize.width.toFloat()
    val rootH = rootSize.height.toFloat()
    val marginPx = with(density) { 16.dp.toPx() }
    val gapPx = with(density) { 18.dp.toPx() }
    val holePadPx = with(density) { 8.dp.toPx() }

    val targetRect = current.targetKey
        ?.let { SpotlightTargets.bounds[it] }
        ?.takeIf { it.width > 0f && it.height > 0f }
    val holeRect = targetRect?.inflate(holePadPx)

    // Animated cutout; a step without a target shrinks the hole to the
    // screen centre so the scrim becomes a plain dim.
    val holeSpec = spring<Float>(
        dampingRatio = 0.9f,
        stiffness = Spring.StiffnessMediumLow
    )
    val holeLeft by animateFloatAsState(
        holeRect?.left ?: rootW / 2f, holeSpec, label = "holeLeft"
    )
    val holeTop by animateFloatAsState(
        holeRect?.top ?: rootH / 2f, holeSpec, label = "holeTop"
    )
    val holeRight by animateFloatAsState(
        holeRect?.right ?: rootW / 2f, holeSpec, label = "holeRight"
    )
    val holeBottom by animateFloatAsState(
        holeRect?.bottom ?: rootH / 2f, holeSpec, label = "holeBottom"
    )

    val pulseTransition = rememberInfiniteTransition(label = "spotlightPulse")
    val pulse by pulseTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500),
            repeatMode = RepeatMode.Restart
        ),
        label = "spotlightPulseValue"
    )

    // Tooltip placement: below the target when it sits in the top half
    // of the screen, above it otherwise; centered without a target.
    val cardWidthPx = min(rootW - marginPx * 2f, with(density) { 360.dp.toPx() })
        .coerceAtLeast(0f)
    val cardBelow = holeRect == null || holeRect.center.y < rootH / 2f
    val desiredCardX = if (holeRect == null) {
        (rootW - cardWidthPx) / 2f
    } else {
        (holeRect.center.x - cardWidthPx / 2f)
            .coerceIn(marginPx, (rootW - cardWidthPx - marginPx).coerceAtLeast(marginPx))
    }
    val desiredCardY = when {
        holeRect == null -> (rootH - cardHeightPx) / 2f
        cardBelow -> holeRect.bottom + gapPx
        else -> holeRect.top - gapPx - cardHeightPx
    }.coerceIn(
        with(density) { 40.dp.toPx() },
        (rootH - cardHeightPx - with(density) { 24.dp.toPx() })
            .coerceAtLeast(with(density) { 40.dp.toPx() })
    )
    val cardSpec = spring<Float>(
        dampingRatio = 0.9f,
        stiffness = Spring.StiffnessMediumLow
    )
    val cardX by animateFloatAsState(desiredCardX, cardSpec, label = "cardX")
    val cardY by animateFloatAsState(desiredCardY, cardSpec, label = "cardY")

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { rootSize = it }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { }
    ) {
        // Scrim with an even-odd cutout around the target.
        Canvas(modifier = Modifier.fillMaxSize()) {
            val holeW = (holeRight - holeLeft).coerceAtLeast(0f)
            val holeH = (holeBottom - holeTop).coerceAtLeast(0f)
            val radius = min(
                with(density) { 20.dp.toPx() },
                min(holeW, holeH) / 2f
            )
            val path = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(0f, 0f, size.width, size.height))
                if (holeW > 0f && holeH > 0f) {
                    addRoundRect(
                        RoundRect(
                            left = holeLeft,
                            top = holeTop,
                            right = holeRight,
                            bottom = holeBottom,
                            cornerRadius = CornerRadius(radius, radius)
                        )
                    )
                }
            }
            drawPath(path, Color.Black.copy(alpha = 0.72f))
            if (holeRect != null && holeW > 0f && holeH > 0f) {
                // Pulsing ring expanding out of the cutout.
                val pulsePad = pulse * with(density) { 12.dp.toPx() }
                drawRoundRect(
                    color = palette.accent.copy(alpha = (1f - pulse) * 0.65f),
                    topLeft = androidx.compose.ui.geometry.Offset(
                        holeLeft - pulsePad, holeTop - pulsePad
                    ),
                    size = Size(holeW + pulsePad * 2f, holeH + pulsePad * 2f),
                    cornerRadius = CornerRadius(radius + pulsePad, radius + pulsePad),
                    style = Stroke(width = with(density) { 2.dp.toPx() })
                )
                drawRoundRect(
                    color = palette.accent,
                    topLeft = androidx.compose.ui.geometry.Offset(holeLeft, holeTop),
                    size = Size(holeW, holeH),
                    cornerRadius = CornerRadius(radius, radius),
                    style = Stroke(width = with(density) { 2.dp.toPx() })
                )
            }
        }

        // Pointer tip between card and target (behind the card, so only
        // the diamond tip shows).
        if (holeRect != null) {
            val pointerSizePx = with(density) { 14.dp.toPx() }
            val pointerCenterX = holeRect.center.x.coerceIn(
                cardX + with(density) { 30.dp.toPx() },
                cardX + cardWidthPx - with(density) { 30.dp.toPx() }
            )
            val pointerY = if (cardBelow) {
                cardY - pointerSizePx / 2f
            } else {
                cardY + cardHeightPx - pointerSizePx / 2f
            }
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (pointerCenterX - pointerSizePx / 2f).toInt(),
                            pointerY.toInt()
                        )
                    }
                    .size(14.dp)
                    .graphicsLayer { rotationZ = 45f }
                    .background(palette.surfaceRaised)
                    .border(1.dp, palette.border)
            )
        }

        // Tooltip card.
        Column(
            modifier = Modifier
                .offset { IntOffset(cardX.toInt(), cardY.toInt()) }
                .width(with(density) { cardWidthPx.toDp() })
                .onSizeChanged { cardHeightPx = it.height.toFloat() }
                .clip(RoundedCornerShape(24.dp))
                .background(palette.surfaceRaised.copy(alpha = 0.97f))
                .border(1.dp, palette.border, RoundedCornerShape(24.dp))
                .padding(22.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Step ${step + 1} of ${spotlightSteps.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary
                )
                Text(
                    "Skip",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { finish() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
            Spacer(Modifier.height(16.dp))

            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val forward = targetState > initialState
                    (slideInHorizontally(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    ) { width -> if (forward) width / 3 else -width / 3 } +
                        fadeIn()) togetherWith
                        (slideOutHorizontally { width ->
                            if (forward) -width / 3 else width / 3
                        } + fadeOut())
                },
                label = "spotlightStep"
            ) { currentStep ->
                val tourStep = spotlightSteps[currentStep]
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        palette.accent,
                                        palette.accent.copy(alpha = 0.5f)
                                    )
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (currentStep == 0) {
                            AppLogoImage(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(18.dp))
                            )
                        } else {
                            ShanevIcon(
                                tourStep.iconRes, null,
                                tint = Color.White, size = 28.dp
                            )
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            tourStep.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = palette.textPrimary
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            tourStep.body,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                }
            }

            if ((notificationsStep || lastStep) &&
                Build.VERSION.SDK_INT >= 33 && !notificationsGranted
            ) {
                Spacer(Modifier.height(16.dp))
                PrimaryButton(
                    text = "Enable notifications",
                    iconRes = R.drawable.ic_bell,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val activity = context as? MainActivity
                        if (activity != null) {
                            if (activity
                                    .notificationPermissionPermanentlyDenied()
                            ) {
                                activity.openNotificationSettings()
                            } else {
                                activity.requestNotificationPermission { granted ->
                                    notificationsGranted = granted
                                }
                            }
                        }
                    }
                )
            }

            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    spotlightSteps.indices.forEach { index ->
                        val dotWidth by animateDpAsState(
                            targetValue = if (index == step) 22.dp else 8.dp,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium
                            ),
                            label = "spotlightDot"
                        )
                        Box(
                            modifier = Modifier
                                .height(8.dp)
                                .width(dotWidth)
                                .clip(CircleShape)
                                .background(
                                    if (index == step) palette.accent
                                    else palette.border
                                )
                        )
                        if (index != spotlightSteps.lastIndex) {
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                if (step > 0) {
                    Text(
                        "Back",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.textSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { step -= 1 }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                }
                PrimaryButton(
                    text = if (lastStep) "Start" else "Next",
                    onClick = {
                        if (lastStep) finish() else step += 1
                    }
                )
            }
        }
    }
}
