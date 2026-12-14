package com.soildtunnel.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.soildtunnel.app.BuildConfig
import com.soildtunnel.app.R
import com.soildtunnel.app.ui.components.PanelCard

private const val URL_PROJECT_GITHUB = "https://github.com/CyberRageAnonymous/Soild-Tunnel"
private const val URL_TELEGRAM = "https://t.me/cyberrageofficial"
private const val URL_WEBSITE = "https://soildtunnelvpn.netlify.app"
private const val URL_X = "https://x.com/CyberRageAnon"
private const val URL_XRAY = "https://github.com/XTLS/Xray-core"



/**
 * Collapsible "About" card: app and engine version plus licensing info.
 */
@Composable
fun AboutPanel(modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "1.0.0"
    }

    PanelCard(
        icon = Icons.Rounded.Info,
        title = stringResource(R.string.about_title),
        subtitle = stringResource(R.string.about_subtitle),
        expanded = expanded,
        onToggle = { expanded = !expanded },
        modifier = modifier,
    ) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Spacer(Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.about_version, versionName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Engine (core) version from native/engine/CORE_VERSION.
            Text(
                text = stringResource(R.string.about_core_version, BuildConfig.CORE_VERSION),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))

            // ---- Open source ----
            SectionHeader(
                title = stringResource(R.string.about_license_title),
                note = stringResource(R.string.about_license_note),
            )
            LinkRow(R.drawable.ic_github, "CyberRageAnonymous/Soild-Tunnel", URL_PROJECT_GITHUB)
            LinkRow(R.drawable.ic_telegram, "t.me/cyberrageofficial", URL_TELEGRAM)
            LinkVectorRow(Icons.Rounded.Public, "soildtunnelvpn.netlify.app", URL_WEBSITE)
            LinkRow(R.drawable.ic_x, "x.com/CyberRageAnon", URL_X)
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Released under the GNU AGPL v3. Built on open-source components.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.about_xray_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinkVectorRow(Icons.Rounded.Public, "github.com/XTLS/Xray-core", URL_XRAY)

            Spacer(Modifier.height(14.dp))

            // ---- Credits ----
            SectionHeader(
                title = stringResource(R.string.about_credits_title),
                note = stringResource(R.string.about_credits_note),
            )
            Text(
                text = stringResource(R.string.about_credits_projects),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.about_credits_dm),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinkRow(R.drawable.ic_telegram, "t.me/cyberrageofficial", URL_TELEGRAM)
        }
    }
}

@Composable
private fun LinkVectorRow(icon: ImageVector, label: String, url: String) {
    val uriHandler = LocalUriHandler.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { runCatching { uriHandler.openUri(url) } }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun SectionHeader(title: String, note: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Text(
        text = note,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun LinkRow(iconRes: Int, label: String, url: String) {
    val uriHandler = LocalUriHandler.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { runCatching { uriHandler.openUri(url) } }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

