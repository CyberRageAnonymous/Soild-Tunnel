package com.soildtunnel.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.soildtunnel.app.R
import com.soildtunnel.app.core.IpEndpoint
import com.soildtunnel.app.core.NetProbe
import com.soildtunnel.app.core.OnboardingFlags
import com.soildtunnel.app.core.ServerCatalog
import com.soildtunnel.app.core.ServerPinger
import com.soildtunnel.app.core.TorManager
import com.soildtunnel.app.core.TunnelConfig
import com.soildtunnel.app.core.UpdateChecker
import com.soildtunnel.app.core.UpdateInstaller
import com.soildtunnel.app.core.XrayManager
import com.soildtunnel.app.model.ConnectionProfile
import com.soildtunnel.app.model.ConnectionState
import com.soildtunnel.app.model.GoolMode
import com.soildtunnel.app.model.Protocol
import com.soildtunnel.app.model.isBusy
import com.soildtunnel.app.model.isConnected
import com.soildtunnel.app.ui.components.AmbientBackground
import com.soildtunnel.app.ui.components.LedDot
import com.soildtunnel.app.ui.components.ButtonMode
import com.soildtunnel.app.ui.components.ConnectButton
import com.soildtunnel.app.ui.components.ConnectionCard
import com.soildtunnel.app.ui.components.DiagnosticsPanel
import com.soildtunnel.app.ui.components.DpiProbePanel
import com.soildtunnel.app.ui.components.LanguagePanel
import com.soildtunnel.app.ui.components.LeakLabPanel
import com.soildtunnel.app.ui.components.ScenePanel
import com.soildtunnel.app.ui.components.ThemePanel
import com.soildtunnel.app.ui.components.TorExitSheet
import com.soildtunnel.app.ui.components.TrafficMapCard
import com.soildtunnel.app.ui.components.UsagePanel
import com.soildtunnel.app.ui.components.ServerPickerSheet
import com.soildtunnel.app.ui.components.SpeedTestPanel
import com.soildtunnel.app.ui.components.glassChip
import com.soildtunnel.app.ui.components.glassPane
import com.soildtunnel.app.ui.theme.CardSubSurface
import com.soildtunnel.app.ui.theme.ChipRadius
import com.soildtunnel.app.ui.theme.CardTextDim
import com.soildtunnel.app.ui.theme.CardTextMuted
import com.soildtunnel.app.ui.theme.CardTextPrimary
import com.soildtunnel.app.ui.theme.EdgeNeon
import com.soildtunnel.app.ui.theme.NeonAmber
import com.soildtunnel.app.ui.theme.NeonCyan
import com.soildtunnel.app.ui.theme.NeonMint
import com.soildtunnel.app.ui.theme.NeonRed
import com.soildtunnel.app.ui.theme.DrawerGlass
import com.soildtunnel.app.ui.theme.Palette
import com.soildtunnel.app.ui.theme.SheetGlass
import com.soildtunnel.app.ui.theme.Skin
import com.soildtunnel.app.ui.theme.Void
import com.soildtunnel.app.ui.theme.latencyColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: ConnectionState,
    profile: ConnectionProfile,
    connectedSince: Long?,
    ipInfo: IpEndpoint?,
    ipLoading: Boolean,
    onProfileChange: (ConnectionProfile) -> Unit,
    onToggleConnection: () -> Unit,
    onTorExitSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val mode = when {
        state.isConnected -> ButtonMode.CONNECTED
        state.isBusy -> ButtonMode.BUSY
        state is ConnectionState.Error -> ButtonMode.ERROR
        else -> ButtonMode.IDLE
    }

    val accent = when (mode) {
        ButtonMode.CONNECTED -> NeonMint
        ButtonMode.ERROR -> Color(0xFFFF4D6F)
        else -> NeonCyan
    }

    val context = LocalContext.current

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    val drawerVisible = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open

    // Advanced settings, reachable directly from the home screen (top-right).
    var showAdvancedSheet by remember { mutableStateOf(false) }

    // Which box of the lab shelf is open — one at a time, like the hub.
    var labPanel by remember { mutableStateOf<String?>(null) }

    // The server console.
    var showServerSheet by remember { mutableStateOf(false) }
    // Tor exit picker (replaces the server console in Tor mode).
    var showTorSheet by remember { mutableStateOf(false) }
    var updateResult by remember { mutableStateOf(UpdateChecker.getCachedResult()) }
    // In-app install progress for that banner: idle until the user taps it.
    var updatePhase by remember { mutableStateOf(UpdatePhase.IDLE) }
    var updateProgress by remember { mutableStateOf(0) }
    var updateError by remember { mutableStateOf("") }
    val updateScope = rememberCoroutineScope()
    // One-shot Telegram channel banner (once per install, then never again).
    var telegramBannerSeen by remember {
        mutableStateOf(OnboardingFlags.telegramBannerSeen(context))
    }
    val settingsEnabled = state is ConnectionState.Idle || state is ConnectionState.Error

    // The Neon skin docks the control at the bottom of the screen instead of
    // letting it ride in the scrolling column with the cards.
    val dockedButton = Palette.skin == Skin.VOLT

    // Kick off a background sweep when the screen first appears; TTL keeps
    // it from hammering the network if data is still fresh.
    LaunchedEffect(Unit) { ServerPinger.maybeAutoRefresh() }
    LaunchedEffect(Unit) { updateResult = UpdateChecker.checkIfNeeded() }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            // CONTROL ROOM: the drawer is a near-black console pane with a
            // neon hairline, floating over the blueprint backdrop.
            ModalDrawerSheet(
                drawerContainerColor = DrawerGlass,
                modifier = Modifier.fillMaxWidth(0.9f),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                ) {
                    // Brand header: logo + name + console tagline.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(52.dp)
                            .background(
                                brush = Brush.radialGradient(
                                    listOf(
                                        NeonCyan.copy(alpha = 0.16f),
                                        Color.Transparent,
                                    ),
                                ),
                                shape = CircleShape,
                            )
                            .border(
                                1.dp,
                                NeonCyan.copy(alpha = 0.35f),
                                CircleShape,
                            ),
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_logo),
                                contentDescription = null,
                                modifier = Modifier.size(38.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            Text(
                                text = stringResource(R.string.tagline),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    letterSpacing = 0.4.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(
                                brush = Brush.horizontalGradient(
                                    0f to Color.Transparent,
                                    0.5f to NeonCyan.copy(alpha = 0.45f),
                                    1f to Color.Transparent,
                                ),
                            ),
                    )
                    Spacer(Modifier.height(18.dp))

                    if (drawerVisible) {
                        DrawerStatusCard(
                            state = state,
                            isTor = isTorPath(profile),
                        )

                        Spacer(Modifier.height(18.dp))

                        DrawerSectionHeader(
                            text = stringResource(R.string.drawer_section_network),
                            icon = Icons.Rounded.Wifi,
                        )
                        Spacer(Modifier.height(10.dp))
                        DiagnosticsPanel()

                        Spacer(Modifier.height(16.dp))

                        SpeedTestPanel(state = state)

                        Spacer(Modifier.height(16.dp))

                        DrawerSectionHeader(
                            text = stringResource(R.string.drawer_section_usage),
                            icon = Icons.Rounded.PieChart,
                        )
                        Spacer(Modifier.height(10.dp))
                        UsagePanel()

                        Spacer(Modifier.height(16.dp))

                        SharePanel(
                            state = state,
                            profile = profile,
                            onProfileChange = onProfileChange,
                        )

                        DrawerDivider()

                        DrawerSectionHeader(
                            text = stringResource(R.string.drawer_section_lab),
                            icon = Icons.Rounded.Science,
                        )
                        Spacer(Modifier.height(10.dp))
                        ScenePanel(
                            profile = profile,
                            onProfileChange = onProfileChange,
                            expanded = labPanel == "scenes",
                            onToggle = {
                                labPanel = if (labPanel == "scenes") null else "scenes"
                            },
                            enabled = settingsEnabled,
                        )
                        Spacer(Modifier.height(16.dp))
                        LeakLabPanel(
                            state = state,
                            profile = profile,
                            expanded = labPanel == "leak",
                            onToggle = { labPanel = if (labPanel == "leak") null else "leak" },
                        )
                        Spacer(Modifier.height(16.dp))
                        DpiProbePanel(
                            expanded = labPanel == "dpi",
                            onToggle = { labPanel = if (labPanel == "dpi") null else "dpi" },
                        )
                        Spacer(Modifier.height(16.dp))

                        DrawerDivider()

                        DrawerSectionHeader(
                            text = stringResource(R.string.drawer_section_settings),
                            icon = Icons.Rounded.Settings,
                        )
                        Spacer(Modifier.height(10.dp))
                        LanguagePanel()

                        Spacer(Modifier.height(16.dp))

                        ThemePanel()

                        DrawerDivider()

                        DrawerSectionHeader(
                            text = stringResource(R.string.drawer_section_about),
                            icon = Icons.Rounded.Info,
                        )
                        Spacer(Modifier.height(10.dp))
                        AboutPanel()
                    }
                }
            }
        },
    ) {
        Box(modifier = modifier.fillMaxSize()) {
            AmbientBackground(accent = accent, active = state.isConnected)

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top,
            ) {
                Spacer(Modifier.height(52.dp))

                // Update available banner
                if (updateResult.hasUpdate) {
                    Spacer(Modifier.height(14.dp))
                    UpdateBanner(
                        version = updateResult.latestVersion,
                        phase = updatePhase,
                        progress = updateProgress,
                        error = updateError,
                        onClick = updateClick@{
                            if (updatePhase == UpdatePhase.DOWNLOADING) return@updateClick

                            val apkUrl = updateResult.apkUrl
                            if (apkUrl.isBlank()) {
                                // No direct asset for this device: the release
                                // page in a browser is the fallback.
                                context.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(updateResult.downloadUrl),
                                    )
                                )
                                return@updateClick
                            }
                            if (!UpdateInstaller.canInstall(context)) {
                                // Android needs this granted before any APK can
                                // be handed to the installer; ask, don't assume.
                                updateError =
                                    context.getString(R.string.update_permission_needed)
                                updatePhase = UpdatePhase.ERROR
                                UpdateInstaller.requestInstallPermission(context)
                                return@updateClick
                            }

                            updatePhase = UpdatePhase.DOWNLOADING
                            updateProgress = 0
                            updateError = ""
                            updateScope.launch {
                                val outcome = UpdateInstaller.download(context, apkUrl) {
                                    updateProgress = it
                                }
                                when (outcome) {
                                    is UpdateInstaller.Outcome.Ready -> {
                                        // Verified against our own signer;
                                        // the system installer takes it from here.
                                        updatePhase = UpdatePhase.IDLE
                                        updateResult = UpdateChecker.Result()
                                        UpdateInstaller.install(context, outcome.apk)
                                    }
                                    is UpdateInstaller.Outcome.Failed -> {
                                        updatePhase = UpdatePhase.ERROR
                                        // A signer mismatch gets its own wording:
                                        // it means the file was not ours to install.
                                        updateError =
                                            if (outcome.reason == "signature mismatch") {
                                                context.getString(R.string.update_error_signer)
                                            } else {
                                                outcome.reason
                                            }
                                    }
                                }
                            }
                        },
                        onDismiss = {
                            updateResult = UpdateChecker.Result()
                            updatePhase = UpdatePhase.IDLE
                            updateError = ""
                        },
                    )
                }

                // One-shot Telegram channel banner.
                if (!telegramBannerSeen) {
                    Spacer(Modifier.height(14.dp))
                    TelegramBanner(
                        onJoin = {
                            OnboardingFlags.markTelegramBannerSeen(context)
                            telegramBannerSeen = true
                            context.startActivity(
                                android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(URL_TELEGRAM_CHANNEL),
                                )
                            )
                        },
                        onDismiss = {
                            OnboardingFlags.markTelegramBannerSeen(context)
                            telegramBannerSeen = true
                        },
                    )
                }

                Spacer(Modifier.height(22.dp))

                // Server pill — only WARP×2 has a real node console. Smart picks its
                // own gateway, MASQUE and WireGuard dial the same Cloudflare anycast
                // edge, and Tor shows its exit pill above.
                if (isTorPath(profile)) {
                    TorExitPill(
                        exitCountry = profile.torExitCountry,
                        enabled = state.isConnected,
                        onClick = { if (state.isConnected) showTorSheet = true },
                    )
                } else if (profile.protocol == Protocol.GOOL &&
                    profile.goolMode == GoolMode.CLASSIC
                ) {
                    ServerSelectorPill(
                        profile = profile,
                        enabled = settingsEnabled,
                        onClick = { if (settingsEnabled) showServerSheet = true },
                    )
                }

                Spacer(modifier = Modifier.height(26.dp))

                if (!dockedButton) {
                    ConnectButton(mode = mode, onClick = onToggleConnection)

                    Spacer(Modifier.height(26.dp))
                }

                // Status, timer, IP, speeds and the protocol row: one unified
                // telemetry console - see ConnectionCard.
                ConnectionCard(
                    connected = state.isConnected,
                    statusTitle = stateTitle(state, isTorPath(profile)),
                    statusCaption = stateSubtitle(state),
                    connectedSince = connectedSince,
                    ipInfo = ipInfo,
                    ipLoading = ipLoading,
                    error = state is ConnectionState.Error,
                    socksPort = when {
                        isTorPath(profile) -> TorManager.socksPort
                        profile.protocol == Protocol.CONFIG -> XrayManager.SOCKS_PORT
                        else -> TunnelConfig.SOCKS_PORT
                    },
                )

                Spacer(Modifier.height(20.dp))

                TrafficMapCard(connected = state.isConnected)

                Spacer(Modifier.height(if (dockedButton) 140.dp else 16.dp))
            }

            // Docked control for the Neon skin: a lit capsule on a glass tray
            // above the gesture bar, with its own scrim so the cards scroll
            // out behind it.
            if (dockedButton) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            brush = Brush.verticalGradient(
                                listOf(Color.Transparent, Void.copy(alpha = 0.94f)),
                            ),
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassPane(RoundedCornerShape(34.dp), brightRim = true)
                            .padding(10.dp),
                    ) {
                        ConnectButton(mode = mode, onClick = onToggleConnection)
                    }
                }
            }

            IconButton(
                onClick = { drawerScope.launch { drawerState.open() } },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(42.dp)
                        .glassChip(),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Menu,
                        contentDescription = stringResource(R.string.menu_open),
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }

            // Advanced settings straight from the home screen.
            IconButton(
                onClick = { showAdvancedSheet = true },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(42.dp)
                        .glassChip(),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = stringResource(R.string.advanced_open),
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }
    }

    if (showServerSheet) {
        ServerPickerSheet(
            profile = profile,
            onSelect = { node ->
                onProfileChange(ServerCatalog.applyTo(profile, node))
            },
            onDismiss = { showServerSheet = false },
        )
    }

    if (showTorSheet) {
        TorExitSheet(
            selected = profile.torExitCountry,
            connected = state.isConnected,
            onSelect = { onTorExitSelected(it) },
            onDismiss = { showTorSheet = false },
        )
    }

    BackHandler(enabled = showAdvancedSheet) { showAdvancedSheet = false }
    AnimatedVisibility(
        visible = showAdvancedSheet,
        enter = fadeIn(animationSpec = tween(220)),
        exit = fadeOut(animationSpec = tween(220)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable { showAdvancedSheet = false },
        )
    }
    AnimatedVisibility(
        visible = showAdvancedSheet,
        enter = slideInHorizontally(animationSpec = tween(280)) { it } + fadeIn(tween(280)),
        exit = slideOutHorizontally(animationSpec = tween(240)) { it } + fadeOut(tween(240)),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.88f)
                    .background(SheetGlass)
                    .clip(RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp))
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                    ) { }
                    .verticalScroll(rememberScrollState())
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 32.dp),
            ) {
                var sheetReady by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { sheetReady = true }
                if (sheetReady) {
                    AdvancedPanel(
                        profile = profile,
                        onProfileChange = onProfileChange,
                        enabled = settingsEnabled,
                        startExpanded = true,
                    )
                } else {
                    Spacer(Modifier.height(320.dp))
                }
            }
        }
    }
}

// server selector

/**
 * The compact home-screen pill: SERVER label + current node codename + its
 * live ping badge + chevron. Tapping opens the full [ServerPickerSheet] flow.
 */
@Composable
private fun ServerSelectorPill(
    profile: ConnectionProfile,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val selected = ServerCatalog.selectedIn(profile)
    val isAuto = selected?.id == ServerCatalog.AUTO_ID

    // Show the country the live probe REALLY landed on (WARP ranges are
    // anycast). Fall back to the static catalog label while measuring.
    val results by ServerPinger.state.collectAsState()
    val result = selected?.let { results[it.id] } ?: ServerPinger.Result()
    val liveName = selected?.let { result.countryName }
    val name = when {
        selected == null -> stringResource(R.string.endpoint_range_custom_short)
        liveName != null -> liveName
        else -> selected.name
    }
    val flag = when {
        selected == null -> ""
        result.countryCode != null -> NetProbe.flagEmoji(result.countryCode)
        else -> NetProbe.flagEmoji(selected.countryCode)
    }

    val alpha = if (enabled) 1f else 0.55f
    val shape = RoundedCornerShape(ChipRadius)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(alpha)
            .background(color = CardSubSurface, shape = shape)
            .border(1.dp, EdgeNeon, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text(
            text = stringResource(R.string.server_title),
            style = MaterialTheme.typography.labelSmall,
            color = CardTextDim,
        )
        Spacer(Modifier.width(2.dp))
        if (flag.isNotEmpty()) {
            Text(text = flag, fontSize = 13.sp)
        }
        Text(
            text = name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (isAuto) CardTextPrimary else NeonCyan,
        )
        if (selected != null) {
            HomePingBadge(nodeId = selected.id)
        }
        Spacer(Modifier.weight(1f))
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = CardTextMuted,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * The Tor-mode pill: TOR label + picked exit country + chevron. Locked
 * until the session is up; once connected it opens the exit sheet, which
 * live-switches the session.
 */
@Composable
private fun TorExitPill(
    exitCountry: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(ChipRadius)
    val name = if (exitCountry.isBlank()) {
        stringResource(R.string.tor_exit_auto)
    } else {
        NetProbe.countryName(exitCountry).ifBlank { exitCountry }
    }
    val flag = if (exitCountry.isBlank()) "" else NetProbe.flagEmoji(exitCountry)
    val alpha = if (enabled) 1f else 0.55f

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(alpha)
            .background(color = CardSubSurface, shape = shape)
            .border(1.dp, EdgeNeon, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text(
            text = stringResource(R.string.protocol_tor),
            style = MaterialTheme.typography.labelSmall,
            color = CardTextDim,
        )
        Spacer(Modifier.width(2.dp))
        if (flag.isNotEmpty()) {
            Text(text = flag, fontSize = 13.sp)
        }
        Text(
            text = name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = NeonMint,
        )
        Spacer(Modifier.weight(1f))
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = CardTextMuted,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Lightweight copy of the picker badge for the home-screen pill. */
@Composable
private fun HomePingBadge(nodeId: String) {
    val results by ServerPinger.state.collectAsState()
    val result = results[nodeId] ?: ServerPinger.Result()

    val text = when {
        result.measuring -> stringResource(R.string.ping_measuring_short)
        result.ms >= 0 -> stringResource(R.string.server_ping_ms, result.ms)
        result.at > 0L -> stringResource(R.string.ping_unavailable)
        else -> "\u2014"
    }
    val color = when {
        result.measuring -> NeonCyan
        result.ms >= 0 -> latencyColor(result.ms)
        else -> CardTextDim
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .background(color = color.copy(alpha = 0.10f), shape = RoundedCornerShape(8.dp))
            .border(1.dp, color.copy(alpha = 0.30f), RoundedCornerShape(8.dp))
            .padding(horizontal = 7.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelSmall.copy(
                textDirection = TextDirection.Ltr,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

/**
 * Tor carries the traffic when TOR is picked, and whenever a HEAVY rung
 * has escalated onto one of tor's bridge transports.
 */
private fun isTorPath(profile: ConnectionProfile): Boolean =
    profile.protocol == Protocol.TOR ||
        (profile.protocol == Protocol.HEAVY && TorManager.isAlive())

@Composable
private fun stateTitle(state: ConnectionState, isTor: Boolean = false): String = when (state) {
    is ConnectionState.Idle -> stringResource(R.string.state_idle)
    // Tor mode never starts the engine — don't claim otherwise on screen.
    is ConnectionState.Launching ->
        stringResource(if (isTor) R.string.tor_starting else R.string.state_launching)
    is ConnectionState.Connecting ->
        stringResource(if (isTor) R.string.tor_starting else R.string.state_connecting)
    is ConnectionState.Verifying -> stringResource(R.string.state_verifying)
    is ConnectionState.Connected -> stringResource(R.string.state_connected)
    is ConnectionState.Reconnecting -> stringResource(R.string.state_reconnecting)
    is ConnectionState.Disconnecting -> stringResource(R.string.state_disconnecting)
    is ConnectionState.Error -> stringResource(R.string.state_error)
}

@Composable
private fun stateSubtitle(state: ConnectionState): String = when (state) {
    is ConnectionState.Idle -> stringResource(R.string.tap_to_connect)
    // The exit IP + flag is shown inside the card, so keep the subtitle generic
    // instead of leaking the internal 127.0.0.1:port address.
    is ConnectionState.Connected -> stringResource(R.string.tap_to_disconnect)
    is ConnectionState.Reconnecting ->
        stringResource(R.string.reconnect_attempt, state.attempt, state.maxAttempts)
    is ConnectionState.Error -> state.message
    else -> stringResource(R.string.tap_to_disconnect)
}

private const val URL_TELEGRAM_CHANNEL = "https://t.me/cyberrageofficial"

/** Where the in-app update banner is in its install flow. */
private enum class UpdatePhase { IDLE, DOWNLOADING, ERROR }

@Composable
private fun UpdateBanner(
    version: String,
    phase: UpdatePhase,
    progress: Int,
    error: String,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(NeonAmber.copy(alpha = 0.10f))
            .border(1.dp, NeonAmber.copy(alpha = 0.30f), RoundedCornerShape(14.dp))
            // A download in flight must not be restarted by a stray tap.
            .clickable(enabled = phase != UpdatePhase.DOWNLOADING) { onClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Update,
            contentDescription = null,
            tint = NeonAmber,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.update_available),
                style = MaterialTheme.typography.labelLarge,
                color = CardTextPrimary,
            )
            Text(
                text = when (phase) {
                    UpdatePhase.IDLE -> stringResource(R.string.update_version, version)
                    UpdatePhase.DOWNLOADING ->
                        stringResource(R.string.update_downloading, progress)
                    UpdatePhase.ERROR ->
                        stringResource(R.string.update_error, error)
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (phase == UpdatePhase.ERROR) MaterialTheme.colorScheme.error
                else NeonAmber,
            )
            if (phase == UpdatePhase.DOWNLOADING) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    color = NeonAmber,
                    trackColor = NeonAmber.copy(alpha = 0.20f),
                )
            }
        }
        Text(
            text = "×",
            color = CardTextMuted,
            modifier = Modifier
                .clickable { onDismiss() }
                .padding(4.dp),
        )
    }
}

@Composable
private fun TelegramBanner(
    onJoin: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(NeonCyan.copy(alpha = 0.10f))
            .border(1.dp, NeonCyan.copy(alpha = 0.30f), RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Send,
            contentDescription = null,
            tint = NeonCyan,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.banner_telegram_text),
            style = MaterialTheme.typography.labelLarge,
            color = CardTextPrimary,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.banner_telegram_join),
            style = MaterialTheme.typography.labelLarge,
            color = NeonCyan,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(NeonCyan.copy(alpha = 0.12f))
                .border(1.dp, NeonCyan.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                .clickable { onJoin() }
                .padding(horizontal = 14.dp, vertical = 7.dp),
        )
        Text(
            text = "×",
            color = CardTextMuted,
            modifier = Modifier
                .clickable { onDismiss() }
                .padding(4.dp),
        )
    }
}

@Composable
private fun DrawerSectionHeader(text: String, icon: ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.Canvas(modifier = Modifier.size(7.dp)) {
            drawCircle(NeonCyan.copy(alpha = 0.9f), radius = this.size.minDimension / 2f)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = NeonCyan.copy(alpha = 0.9f),
        )
    }
}

@Composable
private fun DrawerStatusCard(state: ConnectionState, isTor: Boolean) {
    val statusColor = when (state) {
        is ConnectionState.Connected -> NeonMint
        is ConnectionState.Reconnecting,
        is ConnectionState.Connecting,
        is ConnectionState.Launching,
        is ConnectionState.Verifying,
        is ConnectionState.Disconnecting -> NeonAmber
        is ConnectionState.Error -> NeonRed
        is ConnectionState.Idle -> NeonCyan
    }
    val title = stateTitle(state, isTor)
    val subtitle = stateSubtitle(state)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = statusColor.copy(alpha = 0.07f),
                shape = RoundedCornerShape(14.dp),
            )
            .border(
                1.dp,
                statusColor.copy(alpha = 0.35f),
                RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LedDot(color = statusColor, size = 9.dp, glowing = true)
                Spacer(Modifier.width(9.dp))
                Text(
                    text = stringResource(R.string.drawer_section_session),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(9.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = statusColor,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DrawerDivider() {
    Spacer(Modifier.height(14.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(
                brush = Brush.horizontalGradient(
                    0f to Color.Transparent,
                    0.5f to NeonCyan.copy(alpha = 0.30f),
                    1f to Color.Transparent,
                ),
            ),
    )
    Spacer(Modifier.height(14.dp))
}
