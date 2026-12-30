package id.web.shanev.space.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import id.web.shanev.space.MainActivity
import id.web.shanev.space.util.ErrorReporter
import java.io.File

/**
 * Detail dialog for a crash or log: scrollable sanitized text with
 * Copy, Create GitHub issue (prefilled), Share, and Export-to-file.
 * Nothing is sent anywhere until the user taps one of those.
 */
@Composable
fun ErrorReportDialog(
    title: String,
    detail: String,
    fileName: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val report = remember(title, detail) {
        ErrorReporter.buildReport(context, title, detail)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(
                    "Sanitized: no cookies, tokens, or passwords. " +
                        "Nothing is sent until you choose an action.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    report,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                )
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    copyReport(context, report)
                }) { Text("Copy") }
                TextButton(onClick = {
                    val url = ErrorReporter.githubIssueUrl(
                        context, title, detail
                    )
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        )
                    }.onFailure {
                        copyReport(context, report)
                        Toast.makeText(
                            context,
                            "No browser found; report copied instead.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }) { Text("GitHub issue") }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { shareReport(context, fileName, report) }) {
                    Text("Share")
                }
                TextButton(onClick = {
                    exportReport(context, fileName, report)
                }) { Text("Export") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}

private fun copyReport(context: Context, report: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard?.setPrimaryClip(ClipData.newPlainText("Shanev report", report))
    Toast.makeText(context, "Report copied", Toast.LENGTH_SHORT).show()
}

private fun shareReport(context: Context, fileName: String, report: String) {
    runCatching {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, fileName).apply { writeText(report) }
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share report"))
    }.onFailure {
        copyReport(context, report)
    }
}

private fun exportReport(context: Context, fileName: String, report: String) {
    val activity = context as? MainActivity
    val launched = activity?.launchCreateDocument(
        fileName, "text/plain"
    ) { uri ->
        if (uri != null) {
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(report.toByteArray())
                } ?: error("no stream")
            }.isSuccess
            Toast.makeText(
                context,
                if (ok) "Report exported" else "Export failed",
                Toast.LENGTH_SHORT
            ).show()
        }
    } ?: false
    if (!launched) {
        Toast.makeText(
            context, "Could not open file picker", Toast.LENGTH_LONG
        ).show()
    }
}
