package io.atlas.forwarder.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.atlas.forwarder.BuildConfig
import io.atlas.forwarder.R
import io.atlas.forwarder.data.CapturedEvent
import io.atlas.forwarder.data.ReaderMode
import io.atlas.forwarder.session.WalletProvider
import io.atlas.forwarder.ui.theme.AtlasRadius
import io.atlas.forwarder.ui.theme.AtlasSpacing
import io.atlas.forwarder.ui.theme.LocalAtlasTokens
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun ForwarderAppRoot(state: UiState, viewModel: MainViewModel) {
    val tokens = LocalAtlasTokens.current
    val snackbarHostState = remember { SnackbarHostState() }
    var currentTab by rememberSaveable { mutableStateOf(MainTab.Home) }
    var showSessionsOverlay by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.notice) {
        val msg = state.notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeNotice()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.bgBase)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        when {
            state.settings.updateRequired && state.settings.isPaired -> {
                UpdateRequiredScreen(state = state)
            }
            !state.settings.consentAccepted -> {
                ConsentScreen(onContinue = viewModel::acceptConsent)
            }
            !state.settings.setupCompleted -> {
                SetupWizardScreen(state = state, viewModel = viewModel)
            }
            showSessionsOverlay -> {
                WalletSessionsScreen(
                    state = state,
                    viewModel = viewModel,
                    onBack = { showSessionsOverlay = false },
                )
            }
            else -> {
                Scaffold(
                    containerColor = tokens.bgBase,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        NavigationBar(containerColor = tokens.bgSurface) {
                            MainTab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = currentTab == tab,
                                    onClick = { currentTab = tab },
                                    icon = {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(if (currentTab == tab) tokens.accent else tokens.textMuted)
                                        )
                                    },
                                    label = { Text(tab.name) },
                                )
                            }
                        }
                    },
                ) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                        when (currentTab) {
                            MainTab.Home -> HomeTab(state = state, viewModel = viewModel)
                            MainTab.Activity -> ActivityTab(state = state, viewModel = viewModel)
                            MainTab.Sources -> SourcesTab(
                                state = state,
                                viewModel = viewModel,
                                onOpenSettings = { currentTab = MainTab.Settings },
                            )
                            MainTab.Settings -> SettingsTab(
                                state = state,
                                viewModel = viewModel,
                                onOpenSessions = { showSessionsOverlay = true },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SurfaceCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val tokens = LocalAtlasTokens.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AtlasRadius.lg),
        colors = CardDefaults.cardColors(containerColor = tokens.bgSurface),
        border = BorderStroke(1.dp, tokens.border),
    ) {
        Column(modifier = Modifier.padding(AtlasSpacing.lg)) {
            content()
        }
    }
}

@Composable
private fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAtlasTokens.current
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AtlasRadius.md),
        colors = ButtonDefaults.buttonColors(
            containerColor = tokens.accent,
            contentColor = tokens.bgBase,
        ),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun UpdateRequiredScreen(state: UiState) {
    val context = LocalContext.current
    val tokens = LocalAtlasTokens.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(AtlasSpacing.xl)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AtlasSpacing.lg),
    ) {
        Text(stringResource(R.string.update_required_title), style = MaterialTheme.typography.displaySmall, color = tokens.danger)
        Text(
            stringResource(
                R.string.update_required_body,
                BuildConfig.VERSION_NAME,
                state.settings.latestAppVersion ?: "latest",
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = tokens.textPrimary,
        )
        Text(stringResource(R.string.update_required_hint), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
        val url = state.settings.updateUrl
        if (!url.isNullOrBlank()) {
            PrimaryButton(
                text = stringResource(R.string.update_required_download),
                onClick = { openUrl(context, url) },
            )
        }
    }
}

@Composable
private fun ConsentScreen(onContinue: () -> Unit) {
    val tokens = LocalAtlasTokens.current
    var checked by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(AtlasSpacing.xl)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AtlasSpacing.lg),
    ) {
        Text(stringResource(R.string.consent_title), style = MaterialTheme.typography.displaySmall, color = tokens.textPrimary)
        Text(stringResource(R.string.consent_intro), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)

        SurfaceCard {
            Text(stringResource(R.string.consent_reads_title), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
            Spacer(Modifier.height(AtlasSpacing.sm))
            Text("• ${stringResource(R.string.consent_reads_push)}", style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
            Spacer(Modifier.height(AtlasSpacing.xs))
            Text("• ${stringResource(R.string.consent_reads_sms)}", style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
            Spacer(Modifier.height(AtlasSpacing.xs))
            Text("• ${stringResource(R.string.consent_reads_health)}", style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
        }

        SurfaceCard {
            Text(stringResource(R.string.consent_not_title), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
            Spacer(Modifier.height(AtlasSpacing.sm))
            Text("• ${stringResource(R.string.consent_not_personal)}", style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
            Spacer(Modifier.height(AtlasSpacing.xs))
            Text("• ${stringResource(R.string.consent_not_contacts)}", style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
            Spacer(Modifier.height(AtlasSpacing.xs))
            Text("• ${stringResource(R.string.consent_not_decisions)}", style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
        }

        Text(stringResource(R.string.consent_retention), style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable { checked = !checked },
        ) {
            Checkbox(checked = checked, onCheckedChange = { checked = it })
            Spacer(Modifier.width(AtlasSpacing.sm))
            Text(stringResource(R.string.consent_checkbox), style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
        }

        PrimaryButton(
            text = stringResource(R.string.consent_continue),
            enabled = checked,
            onClick = onContinue,
        )
    }
}

@Composable
private fun SetupWizardScreen(state: UiState, viewModel: MainViewModel) {
    val context = LocalContext.current
    val tokens = LocalAtlasTokens.current
    val signals = state.setupSignals()
    val step = SetupProgress.nextStep(signals)

    val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let(viewModel::onQrScanned)
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            qrLauncher.launch(qrScanOptions(context))
        }
    }
    val smsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.refresh()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(AtlasSpacing.xl)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AtlasSpacing.lg),
    ) {
        if (step == null) {
            Text(stringResource(R.string.setup_done_title), style = MaterialTheme.typography.displaySmall, color = tokens.success)
            Text(stringResource(R.string.setup_done_body), style = MaterialTheme.typography.bodyLarge, color = tokens.textSecondary)
            PrimaryButton(text = stringResource(R.string.setup_done_action), onClick = viewModel::completeSetup)
            return
        }

        val stepIndex = SetupStep.entries.indexOf(step) + 1
        Text(
            stringResource(R.string.setup_progress, stepIndex, SetupStep.entries.size),
            style = MaterialTheme.typography.labelMedium,
            color = tokens.accent,
        )

        when (step) {
            SetupStep.Connect -> {
                Text(stringResource(R.string.setup_step_connect), style = MaterialTheme.typography.displaySmall, color = tokens.textPrimary)
                Text(stringResource(R.string.setup_connect_body), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)

                if (!state.pairing.manual) {
                    PrimaryButton(
                        text = stringResource(R.string.pairing_scan_qr),
                        enabled = !state.pairing.busy,
                        onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                    )
                    TextButton(onClick = { viewModel.setManualPairing(true) }) {
                        Text(stringResource(R.string.setup_connect_manual), color = tokens.textSecondary)
                    }
                } else {
                    OutlinedTextField(
                        value = state.pairing.apiBaseUrl,
                        onValueChange = viewModel::onApiUrlChanged,
                        label = { Text(stringResource(R.string.pairing_api_url)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = viewModel::checkConnection,
                        enabled = !state.pairing.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.pairing_check_connection))
                    }
                    state.pairing.checkResult?.let { res ->
                        Text(
                            res,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.pairing.checkOk == true) tokens.success else tokens.warning,
                        )
                    }
                    OutlinedTextField(
                        value = state.pairing.code,
                        onValueChange = viewModel::onPairingCodeChanged,
                        label = { Text(stringResource(R.string.pairing_code)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    PrimaryButton(
                        text = stringResource(R.string.pairing_pair),
                        enabled = !state.pairing.busy,
                        onClick = viewModel::pair,
                    )
                }
                state.pairing.error?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = tokens.danger)
                }
            }

            SetupStep.Notifications -> {
                Text(stringResource(R.string.setup_step_notifications), style = MaterialTheme.typography.displaySmall, color = tokens.textPrimary)
                Text(stringResource(R.string.setup_notifications_body), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
                Text(stringResource(R.string.setup_notifications_before), style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
                PrimaryButton(
                    text = stringResource(R.string.setup_notifications_action),
                    onClick = { openNotificationListenerSettings(context) },
                )
            }

            SetupStep.Sms -> {
                Text(stringResource(R.string.setup_step_sms), style = MaterialTheme.typography.displaySmall, color = tokens.textPrimary)
                Text(stringResource(R.string.setup_sms_body), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
                Text(stringResource(R.string.setup_sms_before), style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
                PrimaryButton(
                    text = stringResource(R.string.setup_sms_action),
                    onClick = {
                        smsPermissionLauncher.launch(
                            arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                        )
                    },
                )
                OutlinedButton(
                    onClick = { context.startActivity(OemIntents.appDetailsIntent(context)) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.setup_open_app_settings))
                }
            }

            SetupStep.Background -> {
                Text(stringResource(R.string.setup_step_background), style = MaterialTheme.typography.displaySmall, color = tokens.textPrimary)
                Text(stringResource(R.string.setup_background_body), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
                Text(stringResource(R.string.setup_background_before_battery), style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
                PrimaryButton(
                    text = stringResource(R.string.setup_background_action_battery),
                    onClick = { requestBatteryExemption(context) },
                )
                val shortcuts = remember { OemIntents.availableShortcuts(context) }
                if (shortcuts.isNotEmpty()) {
                    Text(stringResource(R.string.setup_background_before_oem), style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
                    shortcuts.forEach { shortcut ->
                        OutlinedButton(
                            onClick = { runCatching { context.startActivity(shortcut.intent) } },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(shortcut.labelRes))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeTab(state: UiState, viewModel: MainViewModel) {
    val context = LocalContext.current
    val tokens = LocalAtlasTokens.current
    val homeState = state.homeState()
    val homeAction = state.homeAction()

    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            nowMillis = System.currentTimeMillis()
        }
    }

    val smsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.refresh()
    }

    val (dotColor, titleRes) = when (homeState) {
        HomeState.Working -> tokens.success to R.string.home_state_working
        HomeState.NotCapturing -> tokens.warning to R.string.home_state_not_capturing
        HomeState.Offline -> tokens.warning to R.string.home_state_offline
        HomeState.Disabled -> tokens.danger to R.string.home_state_disabled
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(AtlasSpacing.lg)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AtlasSpacing.lg),
    ) {
        SurfaceCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size(12.dp).clip(CircleShape).background(dotColor))
                Spacer(Modifier.width(AtlasSpacing.sm))
                Text(stringResource(titleRes), style = MaterialTheme.typography.headlineLarge, color = tokens.textPrimary)
            }
            Spacer(Modifier.height(AtlasSpacing.xs))
            val subtitle = when (homeState) {
                HomeState.Working -> formatLastEventLine(state.stats.lastEventAt, nowMillis)
                HomeState.Disabled -> stringResource(R.string.home_disabled_line)
                HomeState.NotCapturing -> if (!state.deviceStatus.notificationListenerEnabled) {
                    stringResource(R.string.home_not_capturing_line)
                } else {
                    stringResource(R.string.home_not_bound_line)
                }
                HomeState.Offline -> if (state.pendingCount > 0) {
                    stringResource(R.string.home_offline_line, state.pendingCount)
                } else {
                    stringResource(R.string.home_offline_line_idle)
                }
            }
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
        }

        if (homeAction != HomeAction.None) {
            SurfaceCard {
                Text(stringResource(R.string.home_todo_title), style = MaterialTheme.typography.headlineSmall, color = tokens.warning)
                Spacer(Modifier.height(AtlasSpacing.sm))
                when (homeAction) {
                    HomeAction.EnableNotificationAccess -> {
                        Text(stringResource(R.string.home_todo_notifications), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
                        Spacer(Modifier.height(AtlasSpacing.md))
                        PrimaryButton(stringResource(R.string.home_todo_open), onClick = { openNotificationListenerSettings(context) })
                    }
                    HomeAction.RestartRelay -> {
                        Text(stringResource(R.string.home_todo_rebind), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
                        Spacer(Modifier.height(AtlasSpacing.md))
                        PrimaryButton(stringResource(R.string.home_todo_restart), onClick = viewModel::restartRelay)
                    }
                    HomeAction.GrantSms -> {
                        Text(stringResource(R.string.home_todo_sms), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
                        Spacer(Modifier.height(AtlasSpacing.md))
                        PrimaryButton(stringResource(R.string.home_todo_grant), onClick = {
                            smsLauncher.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS))
                        })
                    }
                    HomeAction.CheckConnection -> {
                        Text(stringResource(R.string.home_todo_offline), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
                        Spacer(Modifier.height(AtlasSpacing.md))
                        PrimaryButton(stringResource(R.string.home_todo_check), onClick = viewModel::checkServerNow)
                    }
                    HomeAction.PairAgain -> {
                        Text(stringResource(R.string.home_todo_revoked), style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
                        Spacer(Modifier.height(AtlasSpacing.md))
                        PrimaryButton(stringResource(R.string.home_todo_repair), onClick = viewModel::unpair)
                    }
                    HomeAction.None -> Unit
                }
            }
        }

        SurfaceCard {
            Text(stringResource(R.string.home_today), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
            Spacer(Modifier.height(AtlasSpacing.md))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MetricCol(state.journal.todayCaptured.toString(), stringResource(R.string.home_today_captured), tokens.textPrimary)
                MetricCol(state.journal.todaySent.toString(), stringResource(R.string.home_today_sent), tokens.success)
                MetricCol(state.pendingCount.toString(), stringResource(R.string.home_today_waiting), tokens.warning)
            }
        }

        SurfaceCard {
            Text(stringResource(R.string.home_last_event), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
            Spacer(Modifier.height(AtlasSpacing.sm))
            val last = state.journal.captured.firstOrNull()
            if (last == null) {
                Text(stringResource(R.string.home_no_events), style = MaterialTheme.typography.bodyMedium, color = tokens.textMuted)
            } else {
                Text("${last.sourceKey} · ${last.status}", style = MaterialTheme.typography.titleLarge, color = tokens.accent)
                Spacer(Modifier.height(AtlasSpacing.xs))
                Text(last.text, style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun MetricCol(value: String, label: String, color: Color) {
    val tokens = LocalAtlasTokens.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.displaySmall, color = color)
        Text(label, style = MaterialTheme.typography.labelMedium, color = tokens.textSecondary)
    }
}

@Composable
private fun ActivityTab(state: UiState, viewModel: MainViewModel) {
    val tokens = LocalAtlasTokens.current
    val items = state.filteredJournal()
    val timeFmt = remember { DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()) }

    Column(modifier = Modifier.fillMaxSize().padding(AtlasSpacing.lg)) {
        Row(horizontalArrangement = Arrangement.spacedBy(AtlasSpacing.sm)) {
            FilterChip(
                selected = state.activityFilter == ActivityFilter.All,
                onClick = { viewModel.setActivityFilter(ActivityFilter.All) },
                label = { Text(stringResource(R.string.activity_filter_all)) },
            )
            FilterChip(
                selected = state.activityFilter == ActivityFilter.Sent,
                onClick = { viewModel.setActivityFilter(ActivityFilter.Sent) },
                label = { Text(stringResource(R.string.activity_filter_sent)) },
            )
            FilterChip(
                selected = state.activityFilter == ActivityFilter.Queued,
                onClick = { viewModel.setActivityFilter(ActivityFilter.Queued) },
                label = { Text(stringResource(R.string.activity_filter_queued)) },
            )
        }
        Spacer(Modifier.height(AtlasSpacing.md))

        if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.activity_empty), color = tokens.textMuted)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(AtlasSpacing.sm)) {
                items(items, key = { it.clientEventId }) { ev ->
                    var expanded by remember { mutableStateOf(false) }
                    val kindLabel = when (ev.kind) {
                        "sms" -> stringResource(R.string.activity_kind_sms)
                        "poll" -> stringResource(R.string.activity_kind_poll)
                        else -> stringResource(R.string.activity_kind_push)
                    }
                    val statusColor = when (ev.status) {
                        CapturedEvent.STATUS_SENT -> tokens.success
                        CapturedEvent.STATUS_REJECTED -> tokens.danger
                        else -> tokens.warning
                    }
                    SurfaceCard(modifier = Modifier.clickable { expanded = !expanded }) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("$kindLabel · ${ev.sourceKey}", style = MaterialTheme.typography.titleLarge, color = tokens.textPrimary)
                            Text(timeFmt.format(Instant.ofEpochMilli(ev.capturedAt)), style = MaterialTheme.typography.labelMedium, color = tokens.textMuted)
                        }
                        Spacer(Modifier.height(AtlasSpacing.xs))
                        Text(ev.status, style = MaterialTheme.typography.labelSmall, color = statusColor)
                        Spacer(Modifier.height(AtlasSpacing.xs))
                        Text(
                            ev.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.textSecondary,
                            maxLines = if (expanded) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourcesTab(state: UiState, viewModel: MainViewModel, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val tokens = LocalAtlasTokens.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(AtlasSpacing.lg)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AtlasSpacing.lg),
    ) {
        SurfaceCard {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.sources_sms_title), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
                    Text(stringResource(R.string.sources_sms_body), style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
                }
                Switch(checked = state.settings.smsCaptureEnabled, onCheckedChange = viewModel::setSmsCapture)
            }
            Spacer(Modifier.height(AtlasSpacing.xs))
            Text(stringResource(R.string.sources_senders), style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
        }

        SurfaceCard {
            Text(stringResource(R.string.sources_apps_title), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
            Text(stringResource(R.string.sources_apps_body), style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
            Spacer(Modifier.height(AtlasSpacing.sm))
            val options = state.sourceOptions()
            if (options.isEmpty()) {
                Text(stringResource(R.string.sources_apps_empty), style = MaterialTheme.typography.bodySmall, color = tokens.textMuted)
            } else {
                options.forEach { opt ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { viewModel.toggleSourceApp(opt.packageName) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = opt.selected, onCheckedChange = { viewModel.toggleSourceApp(opt.packageName) })
                        Column {
                            Text(opt.label, style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                            Text(opt.packageName, style = MaterialTheme.typography.labelSmall, color = tokens.textMuted)
                        }
                    }
                }
            }
        }

        when (val mode = state.readerCardMode()) {
            ReaderCardMode.Hidden -> Unit
            ReaderCardMode.ChooseMode -> {
                SurfaceCard {
                    Text(stringResource(R.string.sources_reader_title), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
                    Spacer(Modifier.height(AtlasSpacing.xs))
                    Text(stringResource(R.string.sources_reader_choose), style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
                    Spacer(Modifier.height(AtlasSpacing.sm))
                    OutlinedButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.sources_reader_choose_open))
                    }
                }
            }
            ReaderCardMode.Airtel, ReaderCardMode.GPay -> {
                val appName = if (mode == ReaderCardMode.Airtel) "Airtel Merchant" else "Google Pay for Business"
                val status = state.readerStatus()
                SurfaceCard {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.sources_reader_title), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
                            Text(stringResource(R.string.sources_reader_body, appName), style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
                        }
                        Switch(
                            checked = status != ReaderStatus.Off,
                            onCheckedChange = viewModel::setAccessibilityReaderEnabled,
                        )
                    }
                    Spacer(Modifier.height(AtlasSpacing.sm))
                    val statusText = when (status) {
                        ReaderStatus.Active -> stringResource(R.string.sources_reader_status_active, appName)
                        ReaderStatus.NeedsPermission -> stringResource(R.string.sources_reader_status_setup)
                        ReaderStatus.Off -> stringResource(R.string.sources_reader_status_off)
                    }
                    Text(statusText, style = MaterialTheme.typography.bodySmall, color = if (status == ReaderStatus.Active) tokens.success else tokens.warning)
                    Spacer(Modifier.height(AtlasSpacing.sm))
                    OutlinedButton(
                        onClick = { runCatching { context.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) } },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.sources_reader_open))
                    }
                }
            }
        }

        SurfaceCard {
            Text(stringResource(R.string.sources_cleanup), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
            Spacer(Modifier.height(AtlasSpacing.xs))
            Text(stringResource(R.string.sources_cleanup_body), style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
            Spacer(Modifier.height(AtlasSpacing.sm))
            OutlinedButton(onClick = viewModel::clearNotificationShade, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.sources_cleanup))
            }
        }
    }
}

@Composable
private fun SettingsTab(state: UiState, viewModel: MainViewModel, onOpenSessions: () -> Unit) {
    val context = LocalContext.current
    val tokens = LocalAtlasTokens.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(AtlasSpacing.lg)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AtlasSpacing.lg),
    ) {
        SurfaceCard {
            InfoRow("Device", state.settings.deviceName ?: state.settings.deviceId ?: "—")
            InfoRow("Geo", state.settings.geo ?: "—")
            InfoRow(stringResource(R.string.settings_server), state.settings.apiBaseUrl.ifBlank { "—" })
            InfoRow(stringResource(R.string.settings_version), BuildConfig.VERSION_NAME)
            InfoRow("Battery", if (state.deviceStatus.batteryPct >= 0) "${state.deviceStatus.batteryPct}%" else "—")
        }

        SurfaceCard {
            Text(stringResource(R.string.settings_update_title), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
            Spacer(Modifier.height(AtlasSpacing.xs))
            val latest = state.settings.latestAppVersion
            val hasUpdate = !latest.isNullOrBlank() && latest != BuildConfig.VERSION_NAME
            Text(
                if (hasUpdate) stringResource(R.string.settings_update_available, latest!!)
                else stringResource(R.string.settings_update_current),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.textSecondary,
            )
            val url = state.settings.updateUrl
            if (hasUpdate && !url.isNullOrBlank()) {
                Spacer(Modifier.height(AtlasSpacing.sm))
                PrimaryButton(stringResource(R.string.settings_update_download), onClick = { openUrl(context, url) })
            }
        }

        SurfaceCard {
            OutlinedButton(onClick = viewModel::recheckPermissions, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_recheck))
            }
            Spacer(Modifier.height(AtlasSpacing.sm))
            OutlinedButton(
                onClick = { context.startActivity(OemIntents.appDetailsIntent(context)) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.oem_app_settings))
            }
            if (state.sessions.isNotEmpty()) {
                Spacer(Modifier.height(AtlasSpacing.sm))
                OutlinedButton(onClick = onOpenSessions, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_sessions))
                }
            }
        }

        SurfaceCard {
            Text(stringResource(R.string.settings_reader_title), style = MaterialTheme.typography.headlineSmall, color = tokens.textPrimary)
            Text(stringResource(R.string.settings_reader_hint), style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
            Spacer(Modifier.height(AtlasSpacing.sm))
            ReaderModeOption(
                selected = state.settings.readerMode == ReaderMode.AIRTEL,
                title = "Airtel Merchant",
                description = "Reads Airtel Merchant receipts on screen.",
                onClick = { viewModel.setReaderMode(ReaderMode.AIRTEL) },
            )
            ReaderModeOption(
                selected = state.settings.readerMode == ReaderMode.GPAY,
                title = "Google Pay for Business",
                description = stringResource(R.string.settings_reader_gpay_desc),
                onClick = { viewModel.setReaderMode(ReaderMode.GPAY) },
            )
            ReaderModeOption(
                selected = state.settings.readerMode == ReaderMode.NOTIFICATIONS,
                title = stringResource(R.string.settings_reader_notifications),
                description = stringResource(R.string.settings_reader_notifications_desc),
                onClick = { viewModel.setReaderMode(ReaderMode.NOTIFICATIONS) },
            )
        }

        SurfaceCard {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Send screens to support", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                Switch(checked = state.settings.diagnosticsEnabled, onCheckedChange = viewModel::setDiagnostics)
            }
        }

        SurfaceCard {
            Text(stringResource(R.string.settings_unpair_hint), style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
            Spacer(Modifier.height(AtlasSpacing.sm))
            Button(
                onClick = viewModel::unpair,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = tokens.danger, contentColor = tokens.bgBase),
            ) {
                Text(stringResource(R.string.settings_unpair))
            }
        }
    }
}

@Composable
private fun WalletSessionsScreen(state: UiState, viewModel: MainViewModel, onBack: () -> Unit) {
    val tokens = LocalAtlasTokens.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(AtlasSpacing.lg)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AtlasSpacing.lg),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.settings_sessions), style = MaterialTheme.typography.headlineLarge, color = tokens.textPrimary)
            TextButton(onClick = onBack) { Text("Back") }
        }

        SurfaceCard {
            Row(horizontalArrangement = Arrangement.spacedBy(AtlasSpacing.sm)) {
                WalletProvider.entries.forEach { provider ->
                    FilterChip(
                        selected = state.sessionUi.provider == provider,
                        onClick = { viewModel.onSessionProviderChanged(provider) },
                        label = { Text(provider.displayName) },
                    )
                }
            }
            Spacer(Modifier.height(AtlasSpacing.sm))
            if (state.sessionUi.challenge == null) {
                OutlinedTextField(
                    value = state.sessionUi.phone,
                    onValueChange = viewModel::onSessionPhoneChanged,
                    label = { Text("Phone number") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(AtlasSpacing.sm))
                PrimaryButton("Request OTP", enabled = !state.sessionUi.busy, onClick = viewModel::requestSessionOtp)
            } else {
                Text(state.sessionUi.challenge.hint, style = MaterialTheme.typography.bodySmall, color = tokens.info)
                OutlinedTextField(
                    value = state.sessionUi.otp,
                    onValueChange = viewModel::onSessionOtpChanged,
                    label = { Text("OTP code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(AtlasSpacing.sm))
                Row(horizontalArrangement = Arrangement.spacedBy(AtlasSpacing.sm)) {
                    OutlinedButton(onClick = viewModel::cancelSessionLogin, modifier = Modifier.weight(1f)) { Text("Cancel") }
                    Button(onClick = viewModel::submitSessionOtp, enabled = !state.sessionUi.busy, modifier = Modifier.weight(1f)) { Text("Confirm") }
                }
            }
            state.sessionUi.error?.let {
                Spacer(Modifier.height(AtlasSpacing.xs))
                Text(it, style = MaterialTheme.typography.bodySmall, color = tokens.danger)
            }
        }

        OutlinedButton(onClick = viewModel::pollSessionsNow, modifier = Modifier.fillMaxWidth()) {
            Text("Poll now")
        }

        state.sessions.forEach { rec ->
            SurfaceCard {
                Text("${rec.provider.displayName} · ${rec.phone}", style = MaterialTheme.typography.titleLarge, color = tokens.textPrimary)
                Text("Status: ${rec.status.name}", style = MaterialTheme.typography.labelMedium, color = tokens.textSecondary)
                rec.lastError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = tokens.danger) }
                Spacer(Modifier.height(AtlasSpacing.sm))
                Row(horizontalArrangement = Arrangement.spacedBy(AtlasSpacing.sm)) {
                    OutlinedButton(onClick = { viewModel.reloginSession(rec.id) }) { Text("Relogin") }
                    TextButton(onClick = { viewModel.removeSession(rec.id) }) { Text("Remove", color = tokens.danger) }
                }
            }
        }
    }
}

@Composable
private fun ReaderModeOption(selected: Boolean, title: String, description: String, onClick: () -> Unit) {
    val tokens = LocalAtlasTokens.current
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = AtlasSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            Text(description, style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val tokens = LocalAtlasTokens.current
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = tokens.textSecondary)
        Text(value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = tokens.textPrimary)
    }
    HorizontalDivider(color = tokens.border)
}

@Composable
private fun formatLastEventLine(lastEventAt: Long, nowMillis: Long): String {
    if (lastEventAt <= 0L) return stringResource(R.string.home_working_none)
    val diffSec = ((nowMillis - lastEventAt) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> stringResource(R.string.home_working_now)
        diffSec < 3600L -> stringResource(R.string.home_working_minutes, (diffSec / 60L).toInt())
        diffSec < 86_400L -> stringResource(R.string.home_working_hours, (diffSec / 3600L).toInt())
        else -> stringResource(R.string.home_working_days, (diffSec / 86_400L).toInt())
    }
}

private fun qrScanOptions(context: Context): ScanOptions =
    ScanOptions().apply {
        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
        setPrompt(context.getString(R.string.pairing_scan_prompt))
        setBeepEnabled(false)
        setOrientationLocked(false)
    }

private fun openNotificationListenerSettings(context: Context) {
    runCatching {
        context.startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }.onFailure {
        context.startActivity(OemIntents.appDetailsIntent(context))
    }
}

private fun requestBatteryExemption(context: Context) {
    val intent = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    runCatching { context.startActivity(intent) }
        .onFailure { context.startActivity(OemIntents.appDetailsIntent(context)) }
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
