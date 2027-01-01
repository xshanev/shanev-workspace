package id.web.shanev.space.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.web.shanev.space.R
import id.web.shanev.space.browser.PageErrorInfo
import id.web.shanev.space.browser.PageErrorKind
import id.web.shanev.space.ui.theme.LocalShanevPalette

/**
 * Shanev-styled native error page replacing Chromium's generic
 * "Webpage not available" screen. Shows the real response: HTTP status +
 * reason phrase, Chromium description, URL, likely cause, and actions.
 */
@Composable
fun PageErrorView(
    error: PageErrorInfo,
    onRetry: () -> Unit,
    onBack: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalShanevPalette.current
    val context = LocalContext.current
    val accent = when (error.kind) {
        PageErrorKind.HTTP ->
            if ((error.httpStatus ?: 0) >= 500) palette.danger else palette.accent
        PageErrorKind.SSL, PageErrorKind.SAFE_BROWSING -> palette.danger
        PageErrorKind.NETWORK -> palette.accent
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        ShanevIcon(
            when (error.kind) {
                PageErrorKind.NETWORK -> R.drawable.ic_wifi_off
                PageErrorKind.SSL, PageErrorKind.SAFE_BROWSING ->
                    R.drawable.ic_triangle_alert
                PageErrorKind.HTTP -> R.drawable.ic_globe
            },
            null, tint = accent, size = 46.dp
        )
        Spacer(Modifier.height(16.dp))
        Text(
            error.title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )
        Spacer(Modifier.height(8.dp))
        Text(
            error.likelyCause,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary
        )
        Spacer(Modifier.height(18.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surface, RoundedCornerShape(16.dp))
                .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                .padding(16.dp)
        ) {
            DetailRow("URL", error.url)
            if (error.httpStatus != null) {
                DetailRow(
                    "HTTP status",
                    "${error.httpStatus} ${error.reasonPhrase.orEmpty()}".trim()
                )
            }
            if (!error.chromiumDescription.isNullOrBlank()) {
                DetailRow("Chromium", error.chromiumDescription)
            }
            if (error.chromiumCode != null) {
                DetailRow("Error code", error.chromiumCode.toString())
            }
        }
        Spacer(Modifier.height(20.dp))
        PrimaryButton(
            text = "Retry",
            iconRes = R.drawable.ic_rotate_cw,
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (onBack != null) {
                ErrorActionButton(
                    "Back", R.drawable.ic_arrow_left,
                    Modifier.weight(1f)
                ) { onBack() }
            }
            ErrorActionButton(
                "Copy details", R.drawable.ic_copy,
                Modifier.weight(1f)
            ) {
                copyDetails(context, error)
            }
            ErrorActionButton(
                "Open external", R.drawable.ic_external_link,
                Modifier.weight(1f)
            ) {
                openExternal(context, error.url)
            }
        }
        if (onDismiss != null && error.kind == PageErrorKind.HTTP) {
            Spacer(Modifier.height(10.dp))
            Text(
                "View server response",
                style = MaterialTheme.typography.labelLarge,
                color = palette.accent,
                modifier = Modifier
                    .clickable { onDismiss() }
                    .padding(10.dp)
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    val palette = LocalShanevPalette.current
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textSecondary
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textPrimary
        )
    }
}

@Composable
private fun ErrorActionButton(
    text: String,
    iconRes: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = modifier
            .background(palette.surfaceRaised, RoundedCornerShape(14.dp))
            .border(1.dp, palette.border, RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        ShanevIcon(iconRes, null, tint = palette.textPrimary, size = 16.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = palette.textPrimary,
            maxLines = 1
        )
    }
}

private fun copyDetails(context: Context, error: PageErrorInfo) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard?.setPrimaryClip(
        ClipData.newPlainText("Shanev page error", error.detailsText())
    )
    Toast.makeText(context, "Error details copied", Toast.LENGTH_SHORT).show()
}

private fun openExternal(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure {
        Toast.makeText(
            context, "No app can open this link", Toast.LENGTH_SHORT
        ).show()
    }
}
