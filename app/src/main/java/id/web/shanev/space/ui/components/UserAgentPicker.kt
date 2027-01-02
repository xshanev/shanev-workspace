package id.web.shanev.space.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import id.web.shanev.space.R
import id.web.shanev.space.domain.UserAgentCatalog
import id.web.shanev.space.domain.UserAgentPreset
import id.web.shanev.space.ui.theme.LocalShanevPalette

/**
 * User-agent picker shared by Settings (global) and the viewer More
 * menu (per-website override, with a "Use global" row).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserAgentSheet(
    title: String,
    selectedPreset: UserAgentPreset?,
    customValue: String,
    includeUseGlobal: Boolean,
    globalLabel: String,
    onUseGlobal: () -> Unit,
    onSelectPreset: (UserAgentPreset) -> Unit,
    onSelectCustom: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalShanevPalette.current
    var showCustomEditor by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        UserAgentCatalog.refreshIfStale(context)
    }
    val updated = UserAgentCatalog.fetchedAt

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Latest presets from useragents.me" +
                    if (updated > 0L) {
                        " · updated " + java.text.SimpleDateFormat(
                            "d MMM yyyy", java.util.Locale.ENGLISH
                        ).format(java.util.Date(updated))
                    } else {
                        " · built-in list (offline)"
                    } + ". Sent instead of your real device model.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )
            Spacer(Modifier.height(14.dp))
            GroupCard {
                LazyColumn(
                    modifier = Modifier.height(420.dp)
                ) {
                    if (includeUseGlobal) {
                        item {
                            UaRow(
                                label = "Use global ($globalLabel)",
                                selected = selectedPreset == null
                            ) { onUseGlobal() }
                            CardDivider()
                        }
                    }
                    itemsIndexed(UserAgentPreset.entries) { index, preset ->
                        UaRow(
                            label = UserAgentCatalog.label(preset),
                            selected = preset == selectedPreset
                        ) {
                            if (preset == UserAgentPreset.CUSTOM) {
                                showCustomEditor = true
                            } else {
                                onSelectPreset(preset)
                            }
                        }
                        if (index < UserAgentPreset.entries.lastIndex) {
                            CardDivider()
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showCustomEditor) {
        var draft by remember(customValue) { mutableStateOf(customValue) }
        AlertDialog(
            onDismissRequest = { showCustomEditor = false },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Custom user agent",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Column {
                    Text(
                        "Any name/text works, e.g. your own app name. " +
                            "Some sites may break with unusual values.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp),
                        placeholder = { Text("Mozilla/5.0 …") }
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = draft.isNotBlank(),
                    onClick = {
                        showCustomEditor = false
                        onSelectCustom(draft.trim())
                    }
                ) { Text("Save", color = palette.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showCustomEditor = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun UaRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textPrimary,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            ShanevIcon(
                R.drawable.ic_check, "Selected",
                tint = palette.accent, size = 20.dp
            )
        }
    }
}
