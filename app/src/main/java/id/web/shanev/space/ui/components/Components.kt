package id.web.shanev.space.ui.components

import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.remember
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import id.web.shanev.space.R
import id.web.shanev.space.data.database.AccountEntity
import id.web.shanev.space.data.database.NotificationEntity
import id.web.shanev.space.data.database.WebsiteEntity
import id.web.shanev.space.ui.theme.LocalShanevPalette
import id.web.shanev.space.ui.spotlightTarget
import id.web.shanev.space.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Consistent Lucide icon rendering: 24dp grid, 2px stroke, tinted. */
@Composable
fun ShanevIcon(
    @DrawableRes resId: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalShanevPalette.current.textPrimary,
    size: Dp = 22.dp
) {
    Icon(
        painter = painterResource(resId),
        contentDescription = contentDescription,
        modifier = modifier.size(size),
        tint = tint
    )
}


/** Smooth press scale (0.96) for tappable surfaces. */
@Composable
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(stiffness = 600f),
        label = "pressScale"
    )
    return this.graphicsLayer { scaleX = scale; scaleY = scale }
}

@Composable
fun IconCircleButton(
    @DrawableRes resId: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color? = null,
    background: Color? = null
) {
    val palette = LocalShanevPalette.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .pressScale(interaction)
            .size(40.dp)
            .clip(CircleShape)
            .background(background ?: palette.surfaceRaised)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        ShanevIcon(
            resId = resId,
            contentDescription = contentDescription,
            tint = (tint ?: palette.textPrimary).copy(alpha = if (enabled) 1f else 0.35f),
            size = 20.dp
        )
    }
}

/** Website identity tile: real favicon when available, elegant fallback. */
@Composable
fun WebsiteAvatar(
    website: WebsiteEntity,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    cornerRadius: Dp = 14.dp
) {
    val palette = LocalShanevPalette.current
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null,
        key1 = website.faviconPath
    ) {
        value = withContext(Dispatchers.IO) {
            website.faviconPath
                ?.takeIf { File(it).exists() }
                ?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() }
        }
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(
                Brush.linearGradient(
                    listOf(palette.accent.copy(alpha = 0.85f), palette.accent.copy(alpha = 0.45f))
                )
            )
            .border(1.dp, palette.border, RoundedCornerShape(cornerRadius)),
        contentAlignment = Alignment.Center
    ) {
        when {
            website.customIcon != null -> Text(
                text = website.customIcon.take(2),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            bitmap != null -> Image(
                bitmap = bitmap!!,
                contentDescription = null,
                modifier = Modifier
                    .size(size * 0.72f)
                    .clip(RoundedCornerShape(cornerRadius * 0.6f)),
                contentScale = ContentScale.Fit
            )
            else -> Text(
                text = Format.initials(website.name),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/** Account identity tile with optional custom symbol. */
@Composable
fun AccountAvatar(
    account: AccountEntity,
    website: WebsiteEntity?,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp
) {
    val palette = LocalShanevPalette.current
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(palette.surfaceRaised)
            .border(1.dp, palette.border, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (account.customIcon != null) {
            Text(
                text = account.customIcon.take(2),
                style = MaterialTheme.typography.titleSmall,
                color = palette.textPrimary,
                fontWeight = FontWeight.Bold
            )
        } else if (website != null) {
            WebsiteAvatar(website = website, size = size * 0.62f, cornerRadius = 8.dp)
        } else {
            ShanevIcon(R.drawable.ic_user, null, tint = palette.textSecondary, size = 20.dp)
        }
    }
}

@Composable
fun GroupCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val palette = LocalShanevPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(20.dp))
    ) { content() }
}

@Composable
fun CardDivider() {
    val palette = LocalShanevPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 68.dp)
            .height(1.dp)
            .background(palette.border.copy(alpha = 0.7f))
    )
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    val palette = LocalShanevPalette.current
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = palette.textSecondary,
        modifier = modifier.padding(start = 4.dp, bottom = 8.dp, top = 20.dp)
    )
}

@Composable
fun WebsiteCard(
    website: WebsiteEntity,
    accountCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        WebsiteAvatar(website)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                website.name,
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = buildString {
                    append(website.url.removePrefix("https://").removePrefix("http://").trimEnd('/'))
                    append("  ·  ")
                    append(
                        when (accountCount) {
                            0 -> "No accounts"
                            1 -> "1 account"
                            else -> "$accountCount accounts"
                        }
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (trailing != null) {
            trailing()
        } else {
            ShanevIcon(
                R.drawable.ic_chevron_right, null,
                tint = palette.textSecondary, size = 18.dp
            )
        }
    }
}

@Composable
fun AccountCard(
    account: AccountEntity,
    website: WebsiteEntity?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: @Composable (() -> Unit)? = null
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AccountAvatar(account, website)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                account.accountName,
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle ?: buildString {
                    if (website != null) append(website.name).append("  ·  ")
                    append(Format.relativeTime(account.lastAccessedAt))
                },
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        val ringContext = LocalContext.current
        val usagePct: Float? = remember(account.id, website?.url) {
            if (website?.url?.contains("muse.ai") == true) {
                id.web.shanev.space.domain.UsageCache.percent(
                    ringContext, account.id)
            } else null
        }
        if (usagePct != null) {
            val pct: Float = usagePct
            Box(contentAlignment = Alignment.Center,
                modifier = Modifier.size(34.dp)) {
                Canvas(Modifier.size(34.dp)) {
                    drawArc(color = palette.surfaceRaised,
                        startAngle = -90f, sweepAngle = 360f,
                        useCenter = false,
                        style = Stroke(width = 3.5.dp.toPx(),
                            cap = StrokeCap.Round))
                    drawArc(color = palette.accent,
                        startAngle = -90f,
                        sweepAngle = 360f *
                            (pct / 100f).coerceIn(0f, 1f),
                        useCenter = false,
                        style = Stroke(width = 3.5.dp.toPx(),
                            cap = StrokeCap.Round))
                }
                Text("${pct.toInt()}%",
                    fontSize = 9.sp, color = palette.textPrimary,
                    fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(8.dp))
        }
        if (!account.notificationEnabled) {
            ShanevIcon(
                R.drawable.ic_bell_off, "Notifications off",
                tint = palette.textSecondary, size = 16.dp
            )
            Spacer(Modifier.width(8.dp))
        }
        if (trailing != null) {
            trailing()
        } else {
            ShanevIcon(
                R.drawable.ic_chevron_right, null,
                tint = palette.textSecondary, size = 18.dp
            )
        }
    }
}

@Composable
fun NotificationCard(
    notification: NotificationEntity,
    website: WebsiteEntity?,
    accountName: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top
    ) {
        if (website != null) {
            WebsiteAvatar(website, size = 42.dp, cornerRadius = 12.dp)
        } else {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceRaised),
                contentAlignment = Alignment.Center
            ) {
                ShanevIcon(R.drawable.ic_bell, null, tint = palette.textSecondary, size = 20.dp)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${website?.name ?: "Website"} · $accountName",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    Format.relativeTime(notification.receivedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary
                )
            }
            Text(
                notification.title,
                style = MaterialTheme.typography.titleSmall,
                color = palette.textPrimary,
                fontWeight = if (notification.isRead) FontWeight.Medium else FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (notification.body.isNotBlank()) {
                Text(
                    notification.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!notification.isRead) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(palette.accent)
            )
        }
    }
}

@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surfaceRaised)
            .border(1.dp, palette.border, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ShanevIcon(R.drawable.ic_search, null, tint = palette.textSecondary, size = 18.dp)
        Spacer(Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (value.isNotEmpty()) {
            ShanevIcon(
                R.drawable.ic_x, "Clear search",
                tint = palette.textSecondary, size = 18.dp,
                modifier = Modifier.clickable { onValueChange("") }
            )
        }
    }
}

@Composable
fun EmptyState(
    @DrawableRes iconRes: Int,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val palette = LocalShanevPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(palette.accent.copy(alpha = 0.14f))
                .border(1.dp, palette.accent.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            ShanevIcon(iconRes, null, tint = palette.accent, size = 32.dp)
        }
        Spacer(Modifier.height(18.dp))
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            color = palette.textPrimary
        )
        Spacer(Modifier.height(6.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            PrimaryButton(text = actionLabel, onClick = onAction)
        }
    }
}

@Composable
fun ErrorState(
    title: String,
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    EmptyState(
        iconRes = R.drawable.ic_wifi_off,
        title = title,
        message = message,
        modifier = modifier,
        actionLabel = "Try again",
        onAction = onRetry
    )
}

@Composable
fun LoadingIndicator(modifier: Modifier = Modifier, label: String? = null) {
    val palette = LocalShanevPalette.current
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(color = palette.accent, strokeWidth = 3.dp)
        if (label != null) {
            Spacer(Modifier.height(12.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
        }
    }
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null
) {
    val palette = LocalShanevPalette.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .pressScale(interaction)
            .liquidGlass(
                shape = RoundedCornerShape(16.dp),
                tint = if (enabled) palette.accent else palette.surfaceRaised,
                tintAlpha = if (enabled) 0.62f else 0.8f
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled
            ) { onClick() }
            .padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (iconRes != null) {
            ShanevIcon(iconRes, null, tint = Color.White, size = 18.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) Color.White else palette.textSecondary
        )
    }
}

@Composable
fun ConfirmationDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false
) {
    val palette = LocalShanevPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        titleContentColor = palette.textPrimary,
        textContentColor = palette.textSecondary,
        shape = RoundedCornerShape(24.dp),
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    confirmLabel,
                    color = if (destructive) palette.danger else palette.accent,
                    style = MaterialTheme.typography.labelLarge
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    "Cancel",
                    color = palette.textSecondary,
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    )
}

@Composable
fun SettingsSwitchRow(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            ShanevIcon(iconRes, null, tint = palette.accent, size = 19.dp)
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.surfaceRaised,
                uncheckedBorderColor = palette.border
            )
        )
    }
}

@Composable
fun SettingsNavRow(
    @DrawableRes iconRes: Int,
    title: String,
    value: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (destructive) palette.danger.copy(alpha = 0.14f)
                    else palette.accent.copy(alpha = 0.14f)
                ),
            contentAlignment = Alignment.Center
        ) {
            ShanevIcon(
                iconRes, null,
                tint = if (destructive) palette.danger else palette.accent,
                size = 19.dp
            )
        }
        Spacer(Modifier.width(14.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = if (destructive) palette.danger else palette.textPrimary,
            modifier = Modifier.weight(1f)
        )
        if (value != null) {
            Text(value, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
            Spacer(Modifier.width(6.dp))
        }
        ShanevIcon(R.drawable.ic_chevron_right, null, tint = palette.textSecondary, size = 17.dp)
    }
}

/** Backdrop of the main content, for liquid-glass components above it. */
val LocalGlassBackdrop =
    androidx.compose.runtime.compositionLocalOf<LayerBackdrop?> { null }

/**
 * Light liquid glass: small blur + lens, tinted surface. Falls back to a
 * plain tinted surface below API 31 or when no backdrop is available
 * (for example inside sheets and dialogs).
 */
@Composable
fun Modifier.liquidGlass(
    shape: androidx.compose.ui.graphics.Shape,
    tint: Color,
    tintAlpha: Float = 0.55f
): Modifier {
    val backdrop = LocalGlassBackdrop.current
    return if (backdrop != null && android.os.Build.VERSION.SDK_INT >= 31) {
        this.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(2f.dp.toPx())
                lens(10f.dp.toPx(), 20f.dp.toPx())
            },
            onDrawSurface = { drawRect(tint.copy(alpha = tintAlpha)) }
        )
    } else {
        this.clip(shape).background(tint.copy(alpha = tintAlpha + 0.35f))
    }
}

data class BottomNavItem(
    val label: String,
    @DrawableRes val iconRes: Int,
    val badgeCount: Int = 0,
    /** SpotlightKeys entry if the onboarding tour highlights this tab. */
    val spotlightKey: String? = null
)

/** Custom iOS-inspired floating bottom navigation. */
@Composable
fun CustomBottomNavigation(
    items: List<BottomNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: LayerBackdrop? = null
) {
    val palette = LocalShanevPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (backdrop != null &&
                        android.os.Build.VERSION.SDK_INT >= 31
                    ) {
                        // Liquid glass (Kyant Backdrop), kept light: small blur +
                        // lens only on this bar, nothing else is glass.
                        // lens refraction over the content behind the bar.
                        Modifier.drawBackdrop(
                            backdrop = backdrop,
                            shape = { RoundedCornerShape(28.dp) },
                            effects = {
                                vibrancy()
                                blur(3f.dp.toPx())
                                lens(
                                    12f.dp.toPx(), 24f.dp.toPx()
                                )
                            },
                            onDrawSurface = {
                                drawRect(
                                    palette.surface.copy(alpha = 0.55f)
                                )
                            }
                        )
                    } else {
                        Modifier
                            .clip(RoundedCornerShape(28.dp))
                            .background(palette.surface.copy(alpha = 0.96f))
                    }
                )
                .border(1.dp, palette.border.copy(alpha = 0.55f), RoundedCornerShape(28.dp))
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { index, item ->
                val selected = index == selectedIndex
                val background by animateColorAsState(
                    targetValue = if (selected) palette.accent.copy(alpha = 0.18f)
                    else Color.Transparent,
                    label = "navBackground"
                )
                val indicatorWidth by animateDpAsState(
                    targetValue = if (selected) 18.dp else 0.dp,
                    label = "navIndicator"
                )
                val itemScale by animateFloatAsState(
                    targetValue = if (selected) 1.06f else 1f,
                    animationSpec = spring(stiffness = 500f),
                    label = "navScale"
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .graphicsLayer {
                            scaleX = itemScale; scaleY = itemScale
                        }
                        .then(
                            item.spotlightKey?.let {
                                Modifier.spotlightTarget(it)
                            } ?: Modifier
                        )
                        .clip(RoundedCornerShape(20.dp))
                        .background(background)
                        .clickable { onSelect(index) }
                        .padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        ShanevIcon(
                            item.iconRes,
                            item.label,
                            tint = if (selected) palette.accent else palette.textSecondary,
                            size = 23.dp
                        )
                        if (item.badgeCount > 0) {
                            Box(
                                modifier = Modifier
                                    .graphicsLayer {
                                        translationX = 10.dp.toPx()
                                        translationY = (-4).dp.toPx()
                                    }
                                    .clip(CircleShape)
                                    .background(palette.danger)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (item.badgeCount > 99) "99+" else item.badgeCount.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        item.label,
                        maxLines = 1,
                        softWrap = false,
                        fontSize = 10.sp,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) palette.accent else palette.textSecondary,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                    Spacer(Modifier.height(3.dp))
                    Box(
                        modifier = Modifier
                            .width(indicatorWidth)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(palette.accent)
                    )
                }
            }
        }
    }
}

@Composable
fun CustomTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {}
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconCircleButton(
                resId = R.drawable.ic_chevron_left,
                contentDescription = "Back",
                onClick = onBack
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        actions()
    }
}

/** Horizontal account switcher used inside the website viewer. */
@Composable
fun AccountSwitcher(
    accounts: List<AccountEntity>,
    websitesById: Map<Long, WebsiteEntity>,
    activeAccountId: Long,
    onSelect: (AccountEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalShanevPalette.current
    Column(modifier = modifier.fillMaxWidth()) {
        accounts.forEach { account ->
            val active = account.id == activeAccountId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (active) palette.accent.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable { onSelect(account) }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AccountAvatar(account, websitesById[account.websiteId], size = 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        account.accountName,
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.textPrimary
                    )
                    Text(
                        websitesById[account.websiteId]?.name ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
                if (active) {
                    ShanevIcon(R.drawable.ic_check, "Active", tint = palette.accent, size = 19.dp)
                }
            }
        }
    }
}

/**
 * App logo artwork (assets/logo.png, generated at build time from
 * site/logo.png by scripts/fetch-assets.py). Renders nothing if the
 * asset is missing, so a build without it still works.
 */
@Composable
fun AppLogoImage(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                context.assets.open("logo.png").use { input ->
                    BitmapFactory.decodeStream(input)
                        ?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    bitmap?.let {
        Image(
            bitmap = it,
            contentDescription = "Shanev Space logo",
            modifier = modifier,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop
        )
    }
}
