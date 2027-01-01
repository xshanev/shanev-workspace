package id.web.shanev.space.ui.components

import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import id.web.shanev.space.R

/**
 * Find-in-page bar backed by the native WebView find APIs
 * (findAllAsync/findNext/clearMatches + FindListener), the same
 * mechanism Chrome's find bar uses. Shared by viewer and Browser.
 */
@Composable
fun FindInPageBar(
    webView: WebView?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var query by remember { mutableStateOf("") }
    var active by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    val focusRequester = remember { FocusRequester() }

    DisposableEffect(webView) {
        webView?.setFindListener { activeOrdinal, numberOfMatches, _ ->
            active = if (numberOfMatches == 0) 0 else activeOrdinal + 1
            total = numberOfMatches
        }
        onDispose {
            runCatching {
                webView?.setFindListener(null)
                webView?.clearMatches()
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    LaunchedEffect(query, webView) {
        if (query.isEmpty()) {
            webView?.clearMatches()
            active = 0
            total = 0
        } else {
            webView?.findAllAsync(query)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
            .border(
                1.dp,
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                RoundedCornerShape(16.dp)
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_search),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
        )
        BasicTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp)
                .focusRequester(focusRequester),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onSurface
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { webView?.findNext(true) }
            ),
            decorationBox = { inner ->
                if (query.isEmpty()) {
                    Text(
                        "Find in page",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.45f)
                    )
                }
                inner()
            }
        )
        Text(
            text = if (query.isEmpty()) "" else "$active/$total",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
        )
        Icon(
            painter = painterResource(R.drawable.ic_chevron_left),
            contentDescription = "Previous match",
            modifier = Modifier
                .size(28.dp)
                .clickable { webView?.findNext(false) }
                .padding(4.dp),
            tint = MaterialTheme.colorScheme.onSurface
        )
        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = "Next match",
            modifier = Modifier
                .size(28.dp)
                .clickable { webView?.findNext(true) }
                .padding(4.dp),
            tint = MaterialTheme.colorScheme.onSurface
        )
        Icon(
            painter = painterResource(R.drawable.ic_x),
            contentDescription = "Close find",
            modifier = Modifier
                .size(28.dp)
                .clickable {
                    webView?.clearMatches()
                    onClose()
                }
                .padding(4.dp),
            tint = MaterialTheme.colorScheme.onSurface
        )
    }
}
