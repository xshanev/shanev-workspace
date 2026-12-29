package id.web.shanev.space.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.web.shanev.space.R
import id.web.shanev.space.data.database.WebsiteEntity
import id.web.shanev.space.domain.UrlResult
import id.web.shanev.space.domain.UrlValidator
import id.web.shanev.space.ui.SpaceViewModel
import id.web.shanev.space.ui.components.CardDivider
import id.web.shanev.space.ui.components.ConfirmationDialog
import id.web.shanev.space.ui.components.CustomTopBar
import id.web.shanev.space.ui.components.EmptyState
import id.web.shanev.space.ui.components.GroupCard
import id.web.shanev.space.ui.components.IconCircleButton
import id.web.shanev.space.ui.components.PrimaryButton
import id.web.shanev.space.ui.components.SearchField
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.components.WebsiteAvatar
import id.web.shanev.space.ui.components.WebsiteCard
import id.web.shanev.space.ui.theme.LocalShanevPalette

@Composable
fun WebsitesScreen(
    viewModel: SpaceViewModel,
    onOpenWebsite: (Long) -> Unit,
    onAddWebsite: () -> Unit
) {
    val palette = LocalShanevPalette.current
    val websites by viewModel.websites.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    var query by remember { mutableStateOf("") }
    val accountsByWebsite = remember(accounts) { accounts.groupBy { it.websiteId } }
    val filtered = websites.filter {
        query.isBlank() ||
            it.name.contains(query, ignoreCase = true) ||
            it.url.contains(query, ignoreCase = true)
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        CustomTopBar(
            title = "Websites",
            subtitle = "${websites.size} workspaces · ${accounts.size} accounts",
            actions = {
                IconCircleButton(
                    resId = R.drawable.ic_plus,
                    contentDescription = "Add website",
                    onClick = onAddWebsite,
                    background = palette.accent,
                    tint = Color.White
                )
            }
        )
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Search websites"
            )
        }
        if (websites.isEmpty()) {
            EmptyState(
                iconRes = R.drawable.ic_globe,
                title = "No websites yet",
                message = "Add any website to turn it into a workspace with " +
                    "its own independent account sessions.",
                actionLabel = "Add website",
                onAction = onAddWebsite,
                modifier = Modifier.weight(1f)
            )
        } else if (filtered.isEmpty()) {
            EmptyState(
                iconRes = R.drawable.ic_search,
                title = "No matches",
                message = "No website matches \"$query\".",
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 20.dp, end = 20.dp, top = 16.dp, bottom = 120.dp
                )
            ) {
                item {
                    GroupCard {
                        filtered.forEachIndexed { index, website ->
                            WebsiteCard(
                                website = website,
                                accountCount = accountsByWebsite[website.id]?.size ?: 0,
                                onClick = { onOpenWebsite(website.id) }
                            )
                            if (index < filtered.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
    }
}

/**
 * Add / edit website form as a bottom sheet. Validates the URL, prefers
 * HTTPS, warns on plain HTTP, and lets the user override the icon with a
 * short custom symbol. The favicon is fetched automatically after saving.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebsiteFormSheet(
    existing: WebsiteEntity?,
    onDismiss: () -> Unit,
    prefillName: String = "",
    prefillUrl: String = "",
    onSave: (name: String, url: String, description: String?, customIcon: String?) -> Unit
) {
    val palette = LocalShanevPalette.current
    val context = LocalContext.current
    var name by remember { mutableStateOf(existing?.name ?: prefillName) }
    var url by remember { mutableStateOf(existing?.url ?: prefillUrl) }
    var description by remember { mutableStateOf(existing?.description ?: "") }
    var customIcon by remember { mutableStateOf(existing?.customIcon ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    var httpWarning by remember { mutableStateOf<UrlResult.Valid?>(null) }

    fun attemptSave() {
        if (name.isBlank()) {
            error = "Give the website a name."
            return
        }
        when (val result = UrlValidator.normalize(url)) {
            is UrlResult.Invalid -> error = result.reason
            is UrlResult.Valid -> {
                if (!result.isHttps) {
                    httpWarning = result
                } else {
                    onSave(name.trim(), result.url, description, customIcon)
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 8.dp)
        ) {
            Text(
                if (existing == null) "Add website" else "Edit website",
                style = MaterialTheme.typography.headlineSmall,
                color = palette.textPrimary
            )
            Text(
                "The favicon is fetched from the website automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
            Spacer(Modifier.height(20.dp))

            FormField(
                value = name,
                onValueChange = { name = it; error = null },
                label = "Website name",
                placeholder = "GitHub"
            )
            Spacer(Modifier.height(14.dp))
            FormField(
                value = url,
                onValueChange = { url = it; error = null },
                label = "Website URL",
                placeholder = "github.com"
            )
            // Suggest a name from the host when the name is still empty.
            val suggestedName = remember(url) {
                (UrlValidator.normalize(url) as? UrlResult.Valid)?.host
                    ?.removePrefix("www.")
                    ?.substringBefore('.')
                    ?.replaceFirstChar { it.uppercaseChar() }
            }
            if (name.isBlank() && suggestedName != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Use \"$suggestedName\" as the name",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { name = suggestedName }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
            Spacer(Modifier.height(14.dp))
            FormField(
                value = description,
                onValueChange = { description = it },
                label = "Description (optional)",
                placeholder = "Work and personal accounts"
            )
            Spacer(Modifier.height(14.dp))
            FormField(
                value = customIcon,
                onValueChange = { customIcon = it.take(2) },
                label = "Custom icon symbol (optional)",
                placeholder = "Leave empty to use the favicon"
            )

            if (error != null) {
                Spacer(Modifier.height(14.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.danger.copy(alpha = 0.12f))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(
                        error ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.danger
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            PrimaryButton(
                text = if (existing == null) "Add website" else "Save changes",
                iconRes = R.drawable.ic_check,
                modifier = Modifier.fillMaxWidth(),
                onClick = { attemptSave() }
            )
            Spacer(Modifier.height(10.dp))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Cancel", color = palette.textSecondary)
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    httpWarning?.let { valid ->
        AlertDialog(
            onDismissRequest = { httpWarning = null },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Not a secure connection",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Text(
                    "${valid.host} will be opened over plain HTTP. Anything " +
                        "you type, including passwords, can be read on the " +
                        "network. Prefer the HTTPS version if one exists.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        httpWarning = null
                        onSave(name.trim(), valid.url, description, customIcon)
                    }
                ) { Text("Add anyway", color = palette.danger) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        // Offer the HTTPS upgrade instead.
                        url = valid.url.replaceFirst("http://", "https://")
                        httpWarning = null
                        Toast.makeText(
                            context,
                            "Switched to HTTPS. Tap save again.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                ) { Text("Use HTTPS", color = palette.accent) }
            }
        )
    }
}

@Composable
fun FormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalShanevPalette.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(placeholder, color = palette.textSecondary) },
        singleLine = true,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = palette.accent,
            unfocusedBorderColor = palette.border,
            focusedTextColor = palette.textPrimary,
            unfocusedTextColor = palette.textPrimary,
            focusedLabelColor = palette.accent,
            unfocusedLabelColor = palette.textSecondary,
            focusedContainerColor = palette.surfaceRaised,
            unfocusedContainerColor = palette.surfaceRaised
        )
    )
}
