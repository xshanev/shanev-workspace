package id.web.shanev.space.ui

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.web.shanev.space.MainActivity
import id.web.shanev.space.R
import id.web.shanev.space.notification.NotificationPoster
import id.web.shanev.space.ui.components.PrimaryButton
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.theme.LocalShanevPalette

private data class TourStep(
    val iconRes: Int,
    val title: String,
    val body: String
)

private val tourSteps = listOf(
    TourStep(
        R.drawable.ic_layers,
        "Welcome to Shanev Space",
        "One app for all your websites and accounts. " +
            "This short tour shows how it works — skip it any time."
    ),
    TourStep(
        R.drawable.ic_globe,
        "Add a website",
        "Tap + and enter any website. It becomes a workspace " +
            "with its own icon, ready for your accounts."
    ),
    TourStep(
        R.drawable.ic_shield_check,
        "Accounts stay isolated",
        "Every account gets its own session — separate cookies, " +
            "storage and cache. Logins never mix between accounts."
    ),
    TourStep(
        R.drawable.ic_users,
        "Switch in one tap",
        "Open a workspace and switch between its accounts " +
            "instantly, without signing out anywhere."
    ),
    TourStep(
        R.drawable.ic_bell_ring,
        "Notifications in one place",
        "Activity from every account collects in the Notifications " +
            "tab. Allow system notifications so it can reach you " +
            "outside the app too."
    ),
    TourStep(
        R.drawable.ic_picture_in_picture_2,
        "Fullscreen and PiP",
        "Hide the app chrome for a fullscreen view, or shrink a " +
            "space into a floating picture-in-picture window. " +
            "You're ready — enjoy your space."
    )
)

/**
 * First-run guided tour: dimmed backdrop, animated spotlight card,
 * step dots, Back/Next, Skip. Shown once (settings.onboardingDone);
 * replayable from Settings > Application > Replay tour.
 */
@Composable
fun GuidedTour(viewModel: SpaceViewModel) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val settings by viewModel.settings.collectAsState()
    if (settings.onboardingDone) return

    var step by remember { mutableIntStateOf(0) }
    var notificationsGranted by remember {
        mutableStateOf(NotificationPoster.canPost(context))
    }
    val lastStep = step == tourSteps.lastIndex
    val notificationsStep = step == 4

    fun finish() {
        viewModel.updateSettings { it.copy(onboardingDone = true) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(28.dp))
                .padding(26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Step ${step + 1} of ${tourSteps.size}",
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
            Spacer(Modifier.height(22.dp))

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
                label = "tourStep"
            ) { current ->
                val tourStep = tourSteps[current]
                val iconScale by animateFloatAsState(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessLow
                    ),
                    label = "tourIconScale"
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .scale(iconScale)
                            .clip(RoundedCornerShape(26.dp))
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
                        ShanevIcon(
                            tourStep.iconRes, null,
                            tint = Color.White, size = 40.dp
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    Text(
                        tourStep.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = palette.textPrimary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        tourStep.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }

            if (notificationsStep && Build.VERSION.SDK_INT >= 33 &&
                !notificationsGranted
            ) {
                Spacer(Modifier.height(18.dp))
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

            Spacer(Modifier.height(24.dp))
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                tourSteps.indices.forEach { index ->
                    val dotWidth by animateDpAsState(
                        targetValue = if (index == step) 22.dp else 8.dp,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium
                        ),
                        label = "tourDot"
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
                    if (index != tourSteps.lastIndex) {
                        Spacer(Modifier.width(6.dp))
                    }
                }
            }
            Spacer(Modifier.height(22.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (lastStep) finish() else step += 1
                    }
                )
            }
        }
    }
}
