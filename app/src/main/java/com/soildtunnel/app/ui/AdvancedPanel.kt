package com.soildtunnel.app.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.soildtunnel.app.R
import com.soildtunnel.app.core.ConfigStore
import com.soildtunnel.app.core.ShareBridge
import com.soildtunnel.app.core.XrayConfig
import com.soildtunnel.app.model.ConnectionProfile
import com.soildtunnel.app.model.ChainMode
import com.soildtunnel.app.model.CoreLogLevel
import com.soildtunnel.app.model.EndpointMode
import com.soildtunnel.app.model.GoolMode
import com.soildtunnel.app.model.IpVersion
import com.soildtunnel.app.model.Noize
import com.soildtunnel.app.model.Protocol
import com.soildtunnel.app.model.ScanMode
import com.soildtunnel.app.model.SniSpoof
import com.soildtunnel.app.model.SoildMode
import com.soildtunnel.app.model.TorTransport
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.soildtunnel.app.model.SplitMode
import com.soildtunnel.app.model.TeamAuth
import com.soildtunnel.app.model.TlsFp
import com.soildtunnel.app.ui.components.AppPickerDialog
import com.soildtunnel.app.ui.components.DropdownSelector
import com.soildtunnel.app.ui.components.LtrOutlinedTextField
import com.soildtunnel.app.ui.components.SegmentedSelector
import com.soildtunnel.app.ui.components.PanelCard
import com.soildtunnel.app.model.DnsMode
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/**
 * Advanced settings as a hub of boxes: tapping a box enters it, tapping
 * again leaves. One box open at a time keeps the sheet tidy.
 */
@Composable
fun AdvancedPanel(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    // True when hosted in the home-screen bottom sheet, where the first
    // box opens already expanded instead of requiring an extra tap.
    startExpanded: Boolean = false,
) {
    var entered by remember { mutableStateOf<String?>(if (startExpanded) "core" else null) }
    var showAppPicker by remember { mutableStateOf(false) }
    var showBlockedPicker by remember { mutableStateOf(false) }
    fun toggle(key: String) {
        entered = if (entered == key) null else key
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PanelCard(
            icon = Icons.Rounded.Tune,
            title = stringResource(R.string.section_connection),
            subtitle = "",
            expanded = entered == "core",
            onToggle = { toggle("core") },
        ) {
            CoreSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
        }
        if (profile.protocol == Protocol.TOR) {
            PanelCard(
                icon = Icons.Rounded.Shield,
                title = stringResource(R.string.tor_section),
                subtitle = "",
                expanded = entered == "tor",
                onToggle = { toggle("tor") },
            ) {
                TorSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
            }
        }
        if (profile.protocol == Protocol.CONFIG) {
            // Opening a card is what puts its list in use, so the subtitle
            // keeps the choice visible while both cards are collapsed.
            val panelContext = LocalContext.current
            val activeList by remember(panelContext) { ConfigStore.listFlow(panelContext) }.collectAsState()

            PanelCard(
                icon = Icons.Rounded.List,
                title = stringResource(R.string.config_section),
                subtitle = stringResource(
                    if (activeList == ConfigStore.ListId.PUBLIC) {
                        R.string.config_list_active
                    } else {
                        R.string.config_list_inactive
                    },
                ),
                expanded = entered == "config",
                onToggle = { toggle("config") },
            ) {
                ConfigSection(list = ConfigStore.ListId.PUBLIC)
            }
            PanelCard(
                icon = Icons.Rounded.FactCheck,
                title = stringResource(R.string.config_soild_section),
                subtitle = stringResource(
                    if (activeList == ConfigStore.ListId.SOILD) {
                        R.string.config_list_active
                    } else {
                        R.string.config_list_inactive
                    },
                ),
                expanded = entered == "soild",
                onToggle = { toggle("soild") },
            ) {
                ConfigSection(list = ConfigStore.ListId.SOILD)
            }
        }
        if (profile.protocol == Protocol.TUIC) {
            PanelCard(
                icon = Icons.Rounded.Speed,
                title = stringResource(R.string.tuic_section),
                subtitle = "",
                expanded = entered == "tuic",
                onToggle = { toggle("tuic") },
            ) {
                TuicSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
            }
        }
        if (!isEngineless(profile.protocol) && profile.protocol != Protocol.TUIC) {
            PanelCard(
                icon = Icons.Rounded.Bolt,
                title = stringResource(R.string.section_transport),
                subtitle = "",
                expanded = entered == "transport",
                onToggle = { toggle("transport") },
            ) {
                TransportSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
            }
        }
        PanelCard(
            icon = Icons.Rounded.Layers,
            title = stringResource(R.string.section_chain),
            subtitle = "",
            expanded = entered == "chain",
            onToggle = { toggle("chain") },
        ) {
            ChainSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
        }
        if (!isEngineless(profile.protocol)) {
            PanelCard(
                icon = Icons.Rounded.Wifi,
                title = stringResource(R.string.section_network),
                subtitle = "",
                expanded = entered == "network",
                onToggle = { toggle("network") },
            ) {
                NetworkSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
            }
        }
        PanelCard(
            icon = Icons.Rounded.Public,
            title = stringResource(R.string.section_routes),
            subtitle = "",
            expanded = entered == "routes",
            onToggle = { toggle("routes") },
        ) {
            RoutesSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
        }
        if (!isEngineless(profile.protocol)) {
            PanelCard(
                icon = Icons.Rounded.Send,
                title = stringResource(R.string.section_upstream),
                subtitle = "",
                expanded = entered == "upstream",
                onToggle = { toggle("upstream") },
            ) {
                UpstreamSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
            }
        }
        if (!isEngineless(profile.protocol) && profile.protocol != Protocol.TUIC) {
            PanelCard(
                icon = Icons.Rounded.Check,
                title = stringResource(R.string.section_zerotrust),
                subtitle = "",
                expanded = entered == "zerotrust",
                onToggle = { toggle("zerotrust") },
            ) {
                ZeroTrustSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
            }
        }
        PanelCard(
            icon = Icons.Rounded.Apps,
            title = stringResource(R.string.section_routing),
            subtitle = "",
            expanded = entered == "routing",
            onToggle = { toggle("routing") },
        ) {
            RoutingSection(
                profile = profile,
                onProfileChange = onProfileChange,
                enabled = enabled,
                onPickApps = { showAppPicker = true },
                onPickBlocked = { showBlockedPicker = true },
            )
        }
        PanelCard(
            icon = Icons.Rounded.PowerSettingsNew,
            title = stringResource(R.string.section_security),
            subtitle = "",
            expanded = entered == "security",
            onToggle = { toggle("security") },
        ) {
            SecuritySection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
        }
        PanelCard(
            icon = Icons.Rounded.VisibilityOff,
            title = stringResource(R.string.section_stealth),
            subtitle = "",
            expanded = entered == "stealth",
            onToggle = { toggle("stealth") },
        ) {
            StealthSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
        }
        if (!isEngineless(profile.protocol)) {
            PanelCard(
                icon = Icons.Rounded.Settings,
                title = stringResource(R.string.section_engine_tuning),
                subtitle = "",
                expanded = entered == "tuning",
                onToggle = { toggle("tuning") },
            ) {
                TuningSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
            }
        }
        PanelCard(
            icon = Icons.Rounded.RestartAlt,
            title = stringResource(R.string.section_reset),
            subtitle = "",
            expanded = entered == "reset",
            onToggle = { toggle("reset") },
        ) {
            ResetSection(profile = profile, onProfileChange = onProfileChange, enabled = enabled)
        }
    }

    if (showAppPicker) {
        AppPickerDialog(
            selected = profile.splitApps,
            onDismiss = { showAppPicker = false },
            onConfirm = {
                onProfileChange(profile.copy(splitApps = it))
                showAppPicker = false
            },
        )
    }

    if (showBlockedPicker) {
        AppPickerDialog(
            selected = profile.blockedApps,
            onDismiss = { showBlockedPicker = false },
            onConfirm = {
                onProfileChange(profile.copy(blockedApps = it))
                showBlockedPicker = false
            },
        )
    }
}

@Composable
private fun BoxColumn(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        content = { content() },
    )
}

@Composable
private fun CoreSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    BoxColumn {
        SettingLabel(stringResource(R.string.protocol))
        DropdownSelector(
            options = Protocol.entries,
            selected = profile.protocol,
            onSelect = { onProfileChange(profile.copy(protocol = it)) },
            label = { protocolLabel(it) },
            enabled = enabled,
        )
        Spacer(Modifier.height(16.dp))

        if (profile.protocol == Protocol.GOOL) {
            SettingLabel(stringResource(R.string.gool_mode))
            SegmentedSelector(
                options = GoolMode.entries,
                selected = profile.goolMode,
                onSelect = {
                    var next = profile.copy(goolMode = it)
                    if (it == GoolMode.ON_MASQUE) {
                        next = next.copy(
                            endpointMode = EndpointMode.AUTO,
                            manualRange = "",
                        )
                    }
                    onProfileChange(next)
                },
                label = { goolModeLabel(it) },
                enabled = enabled,
            )
            Spacer(Modifier.height(16.dp))
        }

            if (profile.protocol == Protocol.SOILD) {
                SettingLabel(stringResource(R.string.soild_mode))
                SegmentedSelector(
                    options = SoildMode.entries,
                    selected = profile.soildMode,
                    onSelect = { onProfileChange(profile.copy(soildMode = it)) },
                    label = { soildModeLabel(it) },
                    enabled = enabled && profile.soildHunt,
                )
                Spacer(Modifier.height(16.dp))
                ToggleRow(
                    title = stringResource(R.string.soild_hunt_title),
                    description = stringResource(R.string.soild_hunt_desc),
                    checked = profile.soildHunt,
                    enabled = enabled,
                    onChange = { onProfileChange(profile.copy(soildHunt = it)) },
                )
                Spacer(Modifier.height(16.dp))
            }

        if (!isEngineless(profile.protocol) && profile.protocol != Protocol.TUIC) {
            SettingLabel(stringResource(R.string.scan_mode))
            DropdownSelector(
                options = ScanMode.entries,
                selected = profile.scanMode,
                onSelect = { onProfileChange(profile.copy(scanMode = it)) },
                label = { scanLabel(it) },
                enabled = enabled,
            )
            Spacer(Modifier.height(16.dp))

            SettingLabel(stringResource(R.string.ip_version))
            SegmentedSelector(
                options = IpVersion.entries,
                selected = profile.ipVersion,
                onSelect = { onProfileChange(profile.copy(ipVersion = it)) },
                label = { ipLabel(it) },
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun TorSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    BoxColumn {
        SettingLabel(stringResource(R.string.tor_transport_label))
        DropdownSelector(
            options = TorTransport.entries,
            selected = profile.torTransport,
            onSelect = { onProfileChange(profile.copy(torTransport = it)) },
            label = { torTransportLabel(it) },
            enabled = enabled,
        )
        HelperText(stringResource(R.string.tor_transport_desc))
        Spacer(Modifier.height(16.dp))

        if (profile.torTransport == TorTransport.CUSTOM) {
            LtrOutlinedTextField(
                value = profile.torBridges,
                onValueChange = { onProfileChange(profile.copy(torBridges = it)) },
                enabled = enabled,
                singleLine = false,
                label = { Text(stringResource(R.string.tor_bridges_label)) },
                placeholder = { Text(stringResource(R.string.tor_bridges_hint)) },
                supportingText = { Text(stringResource(R.string.tor_bridges_help)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
        }

        Spacer(Modifier.height(8.dp))
        HelperText(stringResource(R.string.tor_note))
    }
}

/**
 * The live config list behind Protocol.CONFIG: what was fetched, how fresh
 * it is, and a manual refresh. Opens with a fetch so the box is never empty
 * on first use; the connect path refetches on its own once the TTL is up.
 * [list] is the source this panel stands for, and the one it loads on entry —
 * opening a card is what puts its list in use. A link pasted at the bottom
 * is read on the spot and pinned, so it lands in this list like any row.
 */
@Composable
private fun ConfigSection(list: ConfigStore.ListId) {
    val configs by ConfigStore.configs.collectAsState()
    val updatedAt by ConfigStore.updatedAt.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(ConfigStore.selectedUri(context)) }
    var ownLink by remember { mutableStateOf("") }
    var ownBad by remember { mutableStateOf(false) }

    fun refresh() {
        if (refreshing) return
        refreshing = true
        scope.launch {
            runCatching { ConfigStore.refresh(context) }
            refreshing = false
        }
    }

    // The lists are fetched from other people's aggregators, so a link the
    // user brings with them needs somewhere to land: read it here, pin it,
    // and the session walks it exactly like a tapped row. A paste is often
    // a whole file, so the first line that reads wins when the block as a
    // whole does not.
    fun useOwn() {
        val cfg = XrayConfig.parse(ownLink)
            ?: ownLink.lineSequence().firstNotNullOfOrNull { XrayConfig.parse(it) }
        if (cfg == null) {
            ownBad = true
            return
        }
        ownBad = false
        ownLink = ""
        selected = cfg.uri
        ConfigStore.select(context, cfg.uri, list)
        Toast.makeText(
            context,
            context.getString(R.string.config_own_used, cfg.name),
            Toast.LENGTH_SHORT,
        ).show()
    }

    LaunchedEffect(list) {
        // A refresh left over from the other list must not block this one.
        refreshing = false
        runCatching { ConfigStore.selectList(context, list) }
        // The pin belongs to a list, so re-read it once this one is active.
        selected = ConfigStore.selectedUri(context)
        if (ConfigStore.configs.value.isEmpty()) refresh()
    }

    BoxColumn {
        // A pasted link is not part of the fetched list, so it needs its own
        // row: it shows what is pinned and gives the tap that unpins it.
        val ownPinned = selected?.takeIf { raw -> configs.none { it.uri == raw } }
        val rows = remember(configs, ownPinned) {
            val own = ownPinned?.let { XrayConfig.parse(it) }
            if (own != null) listOf(own) + configs else configs
        }
        if (rows.isEmpty()) {
            HelperText(
                stringResource(
                    when {
                        refreshing -> R.string.config_loading
                        list == ConfigStore.ListId.SOILD -> R.string.config_soild_empty
                        else -> R.string.config_empty
                    },
                ),
            )
        } else {
            SettingLabel(stringResource(R.string.config_count, rows.size))
            if (updatedAt > 0) {
                HelperText(
                    stringResource(
                        R.string.config_updated,
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(updatedAt)),
                    ),
                )
            }
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 340.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                rows.forEachIndexed { index, cfg ->
                    val pinned = selected == cfg.uri
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            // Tapping the pinned entry unpins it; any other
                            // entry becomes the only one the next connect
                            // uses, instead of a head start on the rest.
                            .clickable {
                                selected = if (pinned) null else cfg.uri
                                ConfigStore.select(context, selected, list)
                            }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = if (pinned) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
                            },
                        )
                        Text(
                            text = "${index + 1}. ${cfg.name}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 8.dp),
                        )
                        Text(
                            text = "${cfg.type.uppercase()} · ${cfg.host}:${cfg.port}",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 8.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            // The pin can live in the other list while this one is showing,
            // so the hint says what's actually on screen.
            val pinnedHere = selected != null && rows.any { it.uri == selected }
            HelperText(
                stringResource(
                    when {
                        selected == null -> R.string.config_pick_hint
                        pinnedHere -> R.string.config_unpin_hint
                        else -> R.string.config_pin_other_list
                    },
                ),
            )
        }

        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = { refresh() }, enabled = !refreshing) {
            Text(
                stringResource(
                    if (refreshing) R.string.config_loading else R.string.config_refresh,
                ),
            )
        }

        Spacer(Modifier.height(12.dp))
        Divider()
        SettingLabel(stringResource(R.string.config_own_label))
        LtrOutlinedTextField(
            value = ownLink,
            onValueChange = {
                ownLink = it
                ownBad = false
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("hy2://password@server:443") },
            supportingText = if (ownBad) {
                { Text(stringResource(R.string.config_own_bad)) }
            } else {
                null
            },
        )
        Spacer(Modifier.height(6.dp))
        OutlinedButton(
            onClick = { useOwn() },
            enabled = ownLink.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.config_own_use))
        }
        HelperText(stringResource(R.string.config_own_hint))
        Spacer(Modifier.height(8.dp))
        HelperText(
            stringResource(
                if (list == ConfigStore.ListId.PUBLIC) {
                    R.string.config_privacy_note
                } else {
                    R.string.config_soild_note
                },
            ),
        )
    }
}

@Composable
private fun TuicSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    BoxColumn {
        LtrOutlinedTextField(
            value = profile.tuicServer,
            onValueChange = { onProfileChange(profile.copy(tuicServer = it)) },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.tuic_server_label)) },
            placeholder = { Text(stringResource(R.string.tuic_server_hint)) },
            supportingText = { Text(stringResource(R.string.tuic_server_help)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))

        LtrOutlinedTextField(
            value = profile.tuicUuid,
            onValueChange = { onProfileChange(profile.copy(tuicUuid = it)) },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.tuic_uuid_label)) },
            placeholder = { Text(stringResource(R.string.tuic_uuid_hint)) },
            supportingText = { Text(stringResource(R.string.tuic_uuid_help)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))

        LtrOutlinedTextField(
            value = profile.tuicPassword,
            onValueChange = { onProfileChange(profile.copy(tuicPassword = it)) },
            enabled = enabled,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            label = { Text(stringResource(R.string.tuic_password_label)) },
            placeholder = { Text(stringResource(R.string.tuic_password_hint)) },
            supportingText = { Text(stringResource(R.string.tuic_password_help)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))

        LtrOutlinedTextField(
            value = profile.tuicSni,
            onValueChange = { onProfileChange(profile.copy(tuicSni = it)) },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.tuic_sni_label)) },
            placeholder = { Text(stringResource(R.string.tuic_sni_hint)) },
            supportingText = { Text(stringResource(R.string.tuic_sni_help)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))

        LtrOutlinedTextField(
            value = profile.tuicCc,
            onValueChange = { onProfileChange(profile.copy(tuicCc = it)) },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.tuic_cc_label)) },
            placeholder = { Text(stringResource(R.string.tuic_cc_hint)) },
            supportingText = { Text(stringResource(R.string.tuic_cc_help)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))

        ToggleRow(
            title = stringResource(R.string.tuic_insecure_title),
            description = stringResource(R.string.tuic_insecure_desc),
            checked = profile.tuicInsecure,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(tuicInsecure = it)) },
        )
        Spacer(Modifier.height(8.dp))
        HelperText(stringResource(R.string.tuic_note))
    }
}

@Composable
private fun TransportSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    val context = LocalContext.current
    BoxColumn {
        OutlinedButton(
            onClick = {
                onProfileChange(
                    profile.copy(
                        noize = Noize.AGGRESSIVE,
                        fragment = true,
                        ech = true,
                        masqueHttp2 = true,
                        dnsMode = if (profile.dnsMode == DnsMode.PLAIN && profile.dnsServers.isBlank()) {
                            DnsMode.DOH
                        } else {
                            profile.dnsMode
                        },
                    ),
                )
                Toast.makeText(context, R.string.stealth_applied, Toast.LENGTH_SHORT).show()
            },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                Icons.Rounded.Shield,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.stealth_apply))
        }
        Spacer(Modifier.height(6.dp))
        HelperText(stringResource(R.string.stealth_desc))
        Spacer(Modifier.height(16.dp))

        SettingLabel(stringResource(R.string.noize_title))
        DropdownSelector(
            options = Noize.entries,
            selected = profile.noize,
            onSelect = { onProfileChange(profile.copy(noize = it)) },
            label = { noizeLabel(it) },
            enabled = enabled,
        )
        HelperText(stringResource(R.string.noize_desc))
        Spacer(Modifier.height(16.dp))

        SettingLabel(stringResource(R.string.endpoint_mode))
        SegmentedSelector(
            options = EndpointMode.entries,
            selected = profile.endpointMode,
            onSelect = { onProfileChange(profile.copy(endpointMode = it)) },
            label = { endpointLabel(it) },
            enabled = enabled,
        )
        if (profile.endpointMode == EndpointMode.MANUAL_PEER) {
            Spacer(Modifier.height(12.dp))
            LtrOutlinedTextField(
                value = profile.manualPeer,
                onValueChange = { onProfileChange(profile.copy(manualPeer = it)) },
                enabled = enabled,
                singleLine = true,
                label = { Text(stringResource(R.string.manual_peer_label)) },
                placeholder = { Text(stringResource(R.string.manual_peer_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (profile.endpointMode == EndpointMode.MANUAL_RANGE) {
            Spacer(Modifier.height(12.dp))
            LtrOutlinedTextField(
                value = profile.manualRange,
                onValueChange = { onProfileChange(profile.copy(manualRange = it)) },
                enabled = enabled,
                singleLine = false,
                label = { Text(stringResource(R.string.manual_range_label)) },
                placeholder = { Text(stringResource(R.string.manual_range_hint)) },
                supportingText = { Text(stringResource(R.string.manual_range_help)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(16.dp))

        SettingLabel(stringResource(R.string.keepalive_label))
        DropdownSelector(
            options = ConnectionProfile.KEEPALIVE_PRESETS,
            selected = profile.keepalive,
            onSelect = { onProfileChange(profile.copy(keepalive = it)) },
            label = { if (it == 0) stringResource(R.string.keepalive_default) else "$it" },
            enabled = enabled,
        )
        Spacer(Modifier.height(16.dp))

        Divider()

        // Config mode hands the traffic to Xray instead of the engine, so the
        // knobs this picker drives are dead there.
        if (profile.protocol != Protocol.CONFIG) {
            SettingLabel(stringResource(R.string.sni_spoof_label))
            SegmentedSelector(
                options = SniSpoof.entries,
                selected = profile.sniSpoof,
                onSelect = { onProfileChange(profile.withSniSpoof(it)) },
                label = { sniSpoofLabel(it) },
                enabled = enabled,
            )
            HelperText(stringResource(sniSpoofHint(profile.sniSpoof)))
            Spacer(Modifier.height(16.dp))
        }
        if (profile.protocol != Protocol.SOILD) {
            ToggleRow(
                title = stringResource(R.string.masque_http2),
                description = stringResource(R.string.masque_http2_desc),
                checked = profile.masqueHttp2,
                enabled = enabled,
                onChange = { onProfileChange(profile.copy(masqueHttp2 = it)) },
            )
        }
        ToggleRow(
            title = stringResource(R.string.quick_reconnect),
            description = stringResource(R.string.quick_reconnect_desc),
            checked = profile.quickReconnect,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(quickReconnect = it)) },
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun NetworkSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    BoxColumn {
        SettingLabel(stringResource(R.string.mtu_label))
        DropdownSelector(
            options = ConnectionProfile.MTU_PRESETS,
            selected = profile.mtu,
            onSelect = { onProfileChange(profile.copy(mtu = it)) },
            label = { "$it" },
            enabled = enabled,
        )
        HelperText(stringResource(R.string.mtu_desc))
        Spacer(Modifier.height(8.dp))

        if (!isEngineless(profile.protocol)) {
            SettingLabel(stringResource(R.string.dns_label))
            SegmentedSelector(
                options = DnsMode.entries,
                selected = profile.dnsMode,
                onSelect = { onProfileChange(profile.copy(dnsMode = it)) },
                label = { dnsModeLabel(it) },
                enabled = enabled,
            )
            if (profile.dnsMode != DnsMode.PLAIN) {
                Spacer(Modifier.height(8.dp))
                LtrOutlinedTextField(
                    value = profile.encryptedDnsEndpoint,
                    onValueChange = { onProfileChange(profile.copy(encryptedDnsEndpoint = it)) },
                    enabled = enabled,
                    singleLine = true,
                    label = { Text(stringResource(R.string.enc_dns_endpoint_label)) },
                    placeholder = { Text(stringResource(R.string.enc_dns_endpoint_hint)) },
                    supportingText = { Text(stringResource(R.string.enc_dns_endpoint_help)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (profile.dnsMode == DnsMode.PLAIN) {
                Spacer(Modifier.height(8.dp))
                LtrOutlinedTextField(
                    value = profile.dnsServers,
                    onValueChange = { onProfileChange(profile.copy(dnsServers = it)) },
                    enabled = enabled,
                    singleLine = true,
                    label = { Text(stringResource(R.string.dns_label)) },
                    placeholder = { Text(stringResource(R.string.dns_hint)) },
                    supportingText = { Text(stringResource(R.string.dns_help)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                HelperText(stringResource(R.string.dns_help))
            }

            Spacer(Modifier.height(8.dp))
            ToggleRow(
                title = stringResource(R.string.dns_ad_block_title),
                description = stringResource(R.string.dns_ad_block_desc),
                checked = profile.dnsAdBlock,
                enabled = enabled,
                onChange = { onProfileChange(profile.copy(dnsAdBlock = it)) },
            )
            ToggleRow(
                title = stringResource(R.string.dns_malware_block_title),
                description = stringResource(R.string.dns_malware_block_desc),
                checked = profile.dnsMalwareBlock,
                enabled = enabled,
                onChange = { onProfileChange(profile.copy(dnsMalwareBlock = it)) },
            )
        }
    }
}

@Composable
private fun RoutesSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    BoxColumn {
        LtrOutlinedTextField(
            value = profile.routeBlock,
            onValueChange = { onProfileChange(profile.copy(routeBlock = it)) },
            enabled = enabled,
            singleLine = false,
            label = { Text(stringResource(R.string.route_block_label)) },
            placeholder = { Text(stringResource(R.string.route_block_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        LtrOutlinedTextField(
            value = profile.routeDirect,
            onValueChange = { onProfileChange(profile.copy(routeDirect = it)) },
            enabled = enabled,
            singleLine = false,
            label = { Text(stringResource(R.string.route_direct_label)) },
            placeholder = { Text(stringResource(R.string.route_direct_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        HelperText(stringResource(R.string.routes_help))
        Spacer(Modifier.height(8.dp))

        ToggleRow(
            title = stringResource(R.string.route_sniff_title),
            description = stringResource(R.string.route_sniff_desc),
            checked = profile.routeSniff,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(routeSniff = it)) },
        )
        if (profile.routeSniff) {
            LtrOutlinedTextField(
                value = if (profile.routeSniffMs == 0) "" else profile.routeSniffMs.toString(),
                onValueChange = {
                    onProfileChange(
                        profile.copy(
                            routeSniffMs = it.filter(Char::isDigit).take(4).toIntOrNull() ?: 0,
                        ),
                    )
                },
                enabled = enabled,
                singleLine = true,
                label = { Text(stringResource(R.string.route_sniff_ms_label)) },
                placeholder = { Text(stringResource(R.string.route_sniff_ms_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun UpstreamSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    BoxColumn {
        LtrOutlinedTextField(
            value = profile.upstreamProxy,
            onValueChange = { onProfileChange(profile.copy(upstreamProxy = it)) },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.upstream_label)) },
            placeholder = { Text(stringResource(R.string.upstream_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        HelperText(stringResource(R.string.upstream_help))
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ZeroTrustSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    BoxColumn {
        SettingLabel(stringResource(R.string.team_auth_label))
        DropdownSelector(
            options = TeamAuth.entries,
            selected = profile.teamAuth,
            onSelect = { onProfileChange(profile.copy(teamAuth = it)) },
            label = { teamAuthLabel(it) },
            enabled = enabled,
        )
        HelperText(stringResource(R.string.team_auth_desc))

        if (profile.teamAuth != TeamAuth.OFF) {
            Spacer(Modifier.height(12.dp))
            LtrOutlinedTextField(
                value = profile.team,
                onValueChange = { onProfileChange(profile.copy(team = it)) },
                enabled = enabled,
                singleLine = true,
                label = { Text(stringResource(R.string.team_label)) },
                placeholder = { Text(stringResource(R.string.team_hint)) },
                supportingText = { Text(stringResource(R.string.team_help)) },
                modifier = Modifier.fillMaxWidth(),
            )

            when (profile.teamAuth) {
                TeamAuth.SERVICE_TOKEN -> {
                    Spacer(Modifier.height(12.dp))
                    LtrOutlinedTextField(
                        value = profile.accessClientId,
                        onValueChange = {
                            onProfileChange(profile.copy(accessClientId = it))
                        },
                        enabled = enabled,
                        singleLine = true,
                        label = { Text(stringResource(R.string.access_id_label)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    LtrOutlinedTextField(
                        value = profile.accessClientSecret,
                        onValueChange = {
                            onProfileChange(profile.copy(accessClientSecret = it))
                        },
                        enabled = enabled,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.access_secret_label)) },
                        supportingText = {
                            Text(stringResource(R.string.access_secret_help))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                TeamAuth.EMAIL -> {
                    Spacer(Modifier.height(12.dp))
                    LtrOutlinedTextField(
                        value = profile.accessEmail,
                        onValueChange = {
                            onProfileChange(profile.copy(accessEmail = it))
                        },
                        enabled = enabled,
                        singleLine = true,
                        label = { Text(stringResource(R.string.access_email_label)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                TeamAuth.TOKEN -> {
                    Spacer(Modifier.height(12.dp))
                    LtrOutlinedTextField(
                        value = profile.accessToken,
                        onValueChange = {
                            onProfileChange(profile.copy(accessToken = it))
                        },
                        enabled = enabled,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.access_token_label)) },
                        supportingText = {
                            Text(stringResource(R.string.access_secret_help))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                TeamAuth.OFF -> Unit
            }

            Spacer(Modifier.height(4.dp))
            ToggleRow(
                title = stringResource(R.string.gateway_title),
                description = stringResource(R.string.gateway_desc),
                checked = profile.gateway,
                enabled = enabled,
                onChange = { onProfileChange(profile.copy(gateway = it)) },
            )
        }
    }
}

@Composable
private fun RoutingSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
    onPickApps: () -> Unit,
    onPickBlocked: () -> Unit,
) {
    BoxColumn {
        ToggleRow(
            title = stringResource(R.string.proxy_mode_title),
            description = stringResource(
                when {
                    profile.protocol == Protocol.TOR -> R.string.proxy_mode_tor_note
                    profile.protocol == Protocol.CONFIG -> R.string.proxy_mode_config_note
                    else -> R.string.proxy_mode_desc
                },
            ),
            checked = profile.proxyMode && !isEngineless(profile.protocol),
            enabled = enabled && !isEngineless(profile.protocol),
            onChange = { onProfileChange(profile.copy(proxyMode = it)) },
        )
        AnimatedVisibility(visible = profile.proxyMode) {
            Column {
                Spacer(Modifier.height(4.dp))
                HelperText(stringResource(R.string.proxy_endpoints_hint))
                ProxyEndpointRow(
                    label = stringResource(R.string.proxy_socks_label),
                    value = "127.0.0.1:${ShareBridge.SOCKS_SHARE_PORT}",
                )
                ProxyEndpointRow(
                    label = stringResource(R.string.proxy_http_label),
                    value = "127.0.0.1:${ShareBridge.HTTP_SHARE_PORT}",
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        SettingLabel(stringResource(R.string.split_mode))
        SegmentedSelector(
            options = SplitMode.entries,
            selected = profile.splitMode,
            onSelect = { onProfileChange(profile.copy(splitMode = it)) },
            label = { splitLabel(it) },
            enabled = enabled,
        )
        if (profile.splitMode != SplitMode.OFF) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = onPickApps,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Apps, contentDescription = null)
                Text(
                    text = "  " + stringResource(
                        R.string.split_select_apps,
                        profile.splitApps.size,
                    ),
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onPickBlocked,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.Apps, contentDescription = null)
            Text(
                text = "  " + stringResource(
                    R.string.blocked_select_apps,
                    profile.blockedApps.size,
                ),
            )
        }
        HelperText(stringResource(R.string.blocked_apps_desc))
    }
}

@Composable
private fun SecuritySection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    BoxColumn {
        ToggleRow(
            title = stringResource(R.string.kill_switch_title),
            description = stringResource(R.string.kill_switch_desc),
            checked = profile.killSwitch,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(killSwitch = it)) },
        )
        if (profile.killSwitch) {
            ToggleRow(
                title = stringResource(R.string.strict_kill_switch_title),
                description = stringResource(R.string.strict_kill_switch_desc),
                checked = profile.strictKillSwitch,
                enabled = enabled,
                onChange = { onProfileChange(profile.copy(strictKillSwitch = it)) },
            )
        }
        ToggleRow(
            title = stringResource(R.string.ipv6_leak_title),
            description = stringResource(R.string.ipv6_leak_desc),
            checked = profile.ipv6LeakProtection,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(ipv6LeakProtection = it)) },
        )
        ToggleRow(
            title = stringResource(R.string.reprovision_title),
            description = stringResource(R.string.reprovision_desc),
            checked = profile.autoReprovision,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(autoReprovision = it)) },
        )
        ToggleRow(
            title = stringResource(R.string.smart_reconnect_title),
            description = stringResource(R.string.smart_reconnect_desc),
            checked = profile.smartReconnect,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(smartReconnect = it)) },
        )
        if (profile.smartReconnect) {
            SettingLabel(stringResource(R.string.reconnect_limit_label))
            DropdownSelector(
                options = listOf(3, 5, 10, 15, 20),
                selected = profile.reconnectRetryLimit,
                onSelect = { onProfileChange(profile.copy(reconnectRetryLimit = it)) },
                label = { "$it" },
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun TuningSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    BoxColumn {
        if (profile.fragment) {
            LtrOutlinedTextField(
                value = profile.fragmentSize,
                onValueChange = { onProfileChange(profile.copy(fragmentSize = it)) },
                enabled = enabled,
                singleLine = true,
                label = { Text(stringResource(R.string.fragment_size_label)) },
                placeholder = { Text(stringResource(R.string.fragment_size_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            LtrOutlinedTextField(
                value = profile.fragmentDelay,
                onValueChange = { onProfileChange(profile.copy(fragmentDelay = it)) },
                enabled = enabled,
                singleLine = true,
                label = { Text(stringResource(R.string.fragment_delay_label)) },
                placeholder = { Text(stringResource(R.string.fragment_delay_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
        }
        ToggleRow(
            title = stringResource(R.string.no_data_check_title),
            description = stringResource(R.string.no_data_check_desc),
            checked = profile.noDataCheck,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(noDataCheck = it)) },
        )
        LtrOutlinedTextField(
            value = profile.tlsGroups,
            onValueChange = { onProfileChange(profile.copy(tlsGroups = it)) },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.tls_groups_label)) },
            placeholder = { Text(stringResource(R.string.tls_groups_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        LtrOutlinedTextField(
            value = profile.customSni,
            onValueChange = { onProfileChange(profile.copy(customSni = it)) },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.custom_sni_label)) },
            placeholder = { Text(stringResource(R.string.custom_sni_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        HelperText(stringResource(R.string.custom_sni_desc))
        Spacer(Modifier.height(12.dp))
        LtrOutlinedTextField(
            value = if (profile.validateSecs == 0) "" else profile.validateSecs.toString(),
            onValueChange = { onProfileChange(profile.copy(validateSecs = it.filter(Char::isDigit).take(4).toIntOrNull() ?: 0)) },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.validate_secs_label)) },
            placeholder = { Text(stringResource(R.string.secs_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        LtrOutlinedTextField(
            value = if (profile.reconnectSecs == 0) "" else profile.reconnectSecs.toString(),
            onValueChange = { onProfileChange(profile.copy(reconnectSecs = it.filter(Char::isDigit).take(4).toIntOrNull() ?: 0)) },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.reconnect_secs_label)) },
            placeholder = { Text(stringResource(R.string.secs_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        ToggleRow(
            title = stringResource(R.string.no_profile_retry_title),
            description = stringResource(R.string.no_profile_retry_desc),
            checked = profile.noProfileRetry,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(noProfileRetry = it)) },
        )
        SettingLabel(stringResource(R.string.core_log_level_label))
        DropdownSelector(
            options = CoreLogLevel.entries,
            selected = profile.coreLogLevel,
            onSelect = { onProfileChange(profile.copy(coreLogLevel = it)) },
            label = { it.name },
            enabled = enabled,
        )
    }
}

@Composable
private fun ResetSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    val context = LocalContext.current
    BoxColumn {
        OutlinedButton(
            onClick = {
                onProfileChange(ConnectionProfile())
                Toast.makeText(context, R.string.reset_done, Toast.LENGTH_SHORT).show()
            },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.RestartAlt, contentDescription = null)
            Text(text = "  " + stringResource(R.string.reset_settings))
        }
    }
}

/**
 * Two hops in one connection, plus the shape the handshake presents. Both
 * default to off, so nobody who leaves this box alone sends a single byte
 * differently than before.
 */
@Composable
private fun ChainSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    // Tor is an endpoint in its own right; stacking it inside a chain would
    // just make one of the two hops pointless. Config mode dials its own
    // public nodes for the same reason.
    val usable = enabled && !isEngineless(profile.protocol)
    BoxColumn {
        SettingLabel(stringResource(R.string.chain_label))
        DropdownSelector(
            options = ChainMode.entries,
            selected = profile.chainMode,
            onSelect = { onProfileChange(profile.copy(chainMode = it)) },
            label = { chainLabel(it) },
            enabled = usable,
        )
        HelperText(stringResource(chainHint(profile.chainMode)))

        if (profile.chainMode != ChainMode.OFF) {
            Divider()
            HelperText(stringResource(R.string.chain_restart_note))
        }

        Divider()
        SettingLabel(stringResource(R.string.tls_fp_label))
        DropdownSelector(
            options = TlsFp.entries,
            selected = profile.tlsFp,
            onSelect = { onProfileChange(profile.copy(tlsFp = it)) },
            label = { tlsFpLabel(it) },
            enabled = usable,
        )
        HelperText(stringResource(R.string.tls_fp_desc))
    }
}

/** Which list the per-network firewall should show. */
private enum class NetList { WIFI, MOBILE, ROAMING }

/**
 * Background noise, a listener that looks like a plain web server, and the
 * app lists that go dark per uplink. Everything here is off out of the box.
 */
@Composable
private fun StealthSection(
    profile: ConnectionProfile,
    onProfileChange: (ConnectionProfile) -> Unit,
    enabled: Boolean,
) {
    var picking by remember { mutableStateOf<NetList?>(null) }
    var portText by remember(profile.coverPort) {
        mutableStateOf(if (profile.coverPort == 0) "" else profile.coverPort.toString())
    }

    BoxColumn {
        ToggleRow(
            title = stringResource(R.string.decoy_title),
            description = stringResource(R.string.decoy_desc),
            checked = profile.decoyTraffic,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(decoyTraffic = it)) },
        )
        ToggleRow(
            title = stringResource(R.string.net_policy_title),
            description = stringResource(R.string.net_policy_desc),
            checked = profile.netPolicy,
            enabled = enabled,
            onChange = { onProfileChange(profile.copy(netPolicy = it)) },
        )
        if (profile.netPolicy) {
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NetList.entries.forEach { list ->
                    val count = when (list) {
                        NetList.WIFI -> profile.netWifiBlock.size
                        NetList.MOBILE -> profile.netMobileBlock.size
                        NetList.ROAMING -> profile.netRoamingBlock.size
                    }
                    OutlinedButton(
                        onClick = { picking = list },
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = stringResource(netListLabel(list)) + " " + count,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            HelperText(stringResource(R.string.net_policy_helper))
        }

        Divider()
        SettingLabel(stringResource(R.string.cover_port_label))
        LtrOutlinedTextField(
            value = portText,
            onValueChange = { raw ->
                val digits = raw.filter { it.isDigit() }.take(5)
                portText = digits
                onProfileChange(
                    profile.copy(coverPort = digits.toIntOrNull()?.coerceIn(0, 65535) ?: 0),
                )
            },
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.cover_port_label)) },
            placeholder = { Text(stringResource(R.string.cover_port_hint)) },
            supportingText = { Text(stringResource(R.string.cover_port_desc)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }

    val chosen = picking
    if (chosen != null) {
        AppPickerDialog(
            selected = when (chosen) {
                NetList.WIFI -> profile.netWifiBlock
                NetList.MOBILE -> profile.netMobileBlock
                NetList.ROAMING -> profile.netRoamingBlock
            },
            onDismiss = { picking = null },
            onConfirm = { apps ->
                onProfileChange(
                    when (chosen) {
                        NetList.WIFI -> profile.copy(netWifiBlock = apps)
                        NetList.MOBILE -> profile.copy(netMobileBlock = apps)
                        NetList.ROAMING -> profile.copy(netRoamingBlock = apps)
                    },
                )
                picking = null
            },
        )
    }
}

@Composable
private fun Divider() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 8.dp),
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
    )
}

@Composable
private fun SettingLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun HelperText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun ToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/**
 * Protocols that never reach the WARP engine: their daemon runs behind the
 * TUN instead, so every engine-only knob (scan, transport, tuning, chains)
 * is hidden while one of them is selected — same treatment Tor already gets.
 */
private fun isEngineless(protocol: Protocol): Boolean =
    protocol == Protocol.TOR || protocol == Protocol.CONFIG

@Composable
private fun protocolLabel(protocol: Protocol): String = when (protocol) {
    Protocol.AUTO -> stringResource(R.string.protocol_auto)
    Protocol.HEAVY -> stringResource(R.string.protocol_heavy)
    Protocol.MASQUE -> stringResource(R.string.protocol_masque)
    Protocol.SOILD -> stringResource(R.string.protocol_soild)
    Protocol.WIREGUARD -> stringResource(R.string.protocol_wireguard)
    Protocol.GOOL -> stringResource(R.string.protocol_gool)
    Protocol.TOR -> stringResource(R.string.protocol_tor)
    Protocol.TUIC -> stringResource(R.string.protocol_tuic)
    Protocol.CONFIG -> stringResource(R.string.protocol_config)
}

@Composable
private fun goolModeLabel(mode: GoolMode): String = when (mode) {
    GoolMode.ON_MASQUE -> stringResource(R.string.gool_mode_masque)
    GoolMode.CLASSIC -> stringResource(R.string.gool_mode_classic)
}

@Composable
private fun soildModeLabel(mode: SoildMode): String = when (mode) {
    SoildMode.H2 -> stringResource(R.string.soild_mode_h2)
    SoildMode.QUIC -> stringResource(R.string.soild_mode_quic)
}

@Composable
private fun torTransportLabel(t: TorTransport): String = when (t) {
    TorTransport.DIRECT -> stringResource(R.string.tor_transport_direct)
    TorTransport.OBFS4 -> stringResource(R.string.tor_transport_obfs4)
    TorTransport.SNOWFLAKE -> stringResource(R.string.tor_transport_snowflake)
    TorTransport.MEEK -> stringResource(R.string.tor_transport_meek)
    TorTransport.CUSTOM -> stringResource(R.string.tor_transport_custom)
}

@Composable
private fun scanLabel(mode: ScanMode): String = when (mode) {
    ScanMode.TURBO -> stringResource(R.string.scan_turbo)
    ScanMode.BALANCED -> stringResource(R.string.scan_balanced)
    ScanMode.THOROUGH -> stringResource(R.string.scan_thorough)
    ScanMode.STEALTH -> stringResource(R.string.scan_stealth)
    ScanMode.IRONCLAD -> stringResource(R.string.scan_ironclad)
}

@Composable
private fun ipLabel(ip: IpVersion): String = when (ip) {
    IpVersion.V4 -> stringResource(R.string.ip_v4)
    IpVersion.V6 -> stringResource(R.string.ip_v6)
    IpVersion.BOTH -> stringResource(R.string.ip_both)
}

@Composable
private fun noizeLabel(n: Noize): String = when (n) {
    Noize.OFF -> stringResource(R.string.noize_off)
    Noize.LIGHT -> stringResource(R.string.noize_light)
    Noize.FIREWALL -> stringResource(R.string.noize_firewall)
    Noize.BALANCED -> stringResource(R.string.noize_balanced)
    Noize.GFW -> stringResource(R.string.noize_gfw)
    Noize.AGGRESSIVE -> stringResource(R.string.noize_aggressive)
}

@Composable
private fun endpointLabel(m: EndpointMode): String = when (m) {
    EndpointMode.AUTO -> stringResource(R.string.endpoint_auto)
    EndpointMode.MANUAL_PEER -> stringResource(R.string.endpoint_peer)
    EndpointMode.MANUAL_RANGE -> stringResource(R.string.endpoint_range)
}

@Composable
private fun dnsModeLabel(m: DnsMode): String = when (m) {
    DnsMode.PLAIN -> stringResource(R.string.enc_dns_plain)
    DnsMode.DOH -> stringResource(R.string.enc_dns_doh)
    DnsMode.DOT -> stringResource(R.string.enc_dns_dot)
}

@Composable
private fun teamAuthLabel(a: TeamAuth): String = when (a) {
    TeamAuth.OFF -> stringResource(R.string.team_auth_off)
    TeamAuth.SERVICE_TOKEN -> stringResource(R.string.team_auth_service)
    TeamAuth.EMAIL -> stringResource(R.string.team_auth_email)
    TeamAuth.TOKEN -> stringResource(R.string.team_auth_token)
}

@Composable
private fun splitLabel(m: SplitMode): String = when (m) {
    SplitMode.OFF -> stringResource(R.string.split_off)
    SplitMode.INCLUDE -> stringResource(R.string.split_include)
    SplitMode.EXCLUDE -> stringResource(R.string.split_exclude)
}

/**
 * One fixed proxy endpoint (e.g. "127.0.0.1:10808") with a copy button.
 * The value is a compile-time constant address: it is the SAME every session,
 * so what the user copies into Telegram/etc. keeps working forever.
 */
@Composable
private fun ProxyEndpointRow(label: String, value: String) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge.copy(
                    textDirection = TextDirection.Ltr,
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        IconButton(onClick = {
            clipboard.setText(AnnotatedString(value))
            Toast.makeText(context, R.string.share_copied, Toast.LENGTH_SHORT).show()
        }) {
            Icon(
                Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.share_copy),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun chainLabel(mode: ChainMode): String = when (mode) {
    ChainMode.OFF -> stringResource(R.string.chain_off)
    ChainMode.TOR_OVER_WARP -> stringResource(R.string.chain_tor_over_warp)
    ChainMode.WARP_OVER_TOR -> stringResource(R.string.chain_warp_over_tor)
}

@Composable
private fun sniSpoofLabel(level: SniSpoof): String = when (level) {
    SniSpoof.OFF -> stringResource(R.string.sni_spoof_off)
    SniSpoof.MEDIUM -> stringResource(R.string.sni_spoof_medium)
    SniSpoof.STRONG -> stringResource(R.string.sni_spoof_strong)
}

private fun sniSpoofHint(level: SniSpoof): Int = when (level) {
    SniSpoof.OFF -> R.string.sni_spoof_off_hint
    SniSpoof.MEDIUM -> R.string.sni_spoof_medium_hint
    SniSpoof.STRONG -> R.string.sni_spoof_strong_hint
}

@Composable
private fun tlsFpLabel(fp: TlsFp): String = when (fp) {
    TlsFp.OFF -> stringResource(R.string.tls_fp_off)
    TlsFp.CHROME -> stringResource(R.string.tls_fp_chrome)
    TlsFp.FIREFOX -> stringResource(R.string.tls_fp_firefox)
    TlsFp.SAFARI -> stringResource(R.string.tls_fp_safari)
    TlsFp.RANDOM -> stringResource(R.string.tls_fp_random)
}

private fun chainHint(mode: ChainMode): Int = when (mode) {
    ChainMode.OFF -> R.string.chain_hint_off
    ChainMode.TOR_OVER_WARP -> R.string.chain_hint_tor_over_warp
    ChainMode.WARP_OVER_TOR -> R.string.chain_hint_warp_over_tor
}

private fun netListLabel(list: NetList): Int = when (list) {
    NetList.WIFI -> R.string.net_list_wifi
    NetList.MOBILE -> R.string.net_list_mobile
    NetList.ROAMING -> R.string.net_list_roaming
}
