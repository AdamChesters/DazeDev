package com.adamchesters.dazedev.mobile.ui

import android.database.Cursor
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adamchesters.dazedev.mobile.host.BrowserAnswer
import com.adamchesters.dazedev.mobile.host.ConnectionPhase
import kotlinx.coroutines.launch

@Composable
fun DazeDevMobileApp(viewModel: MainViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showSwitcher by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val terminalLink by viewModel.terminalLink.collectAsStateWithLifecycle()
    val upload by viewModel.uploads.state.collectAsStateWithLifecycle()
    val preview by viewModel.previews.state.collectAsStateWithLifecycle()
    val broadcast by viewModel.broadcasts.state.collectAsStateWithLifecycle()
    val repositories by viewModel.repositories.state.collectAsStateWithLifecycle()
    val dictionaryOpen by viewModel.dictionary.isOpen.collectAsStateWithLifecycle()
    val dictionaryView by viewModel.dictionary.store.view
        .collectAsStateWithLifecycle()
    val dictionaryBusy by viewModel.dictionary.busy.collectAsStateWithLifecycle()
    val dictionaryError by viewModel.dictionary.error.collectAsStateWithLifecycle()
    val terminalTools =
        remember(viewModel) {
            TerminalTools(
                uploadFiles = { uris -> viewModel.shared(uris) },
                clipboardFile = viewModel::clipboardFile,
                page = { viewModel.page.value = it },
                link = viewModel.previews::showLink,
                broadcast = viewModel.broadcasts::open,
                applyDictionary = viewModel.dictionary::apply,
                openDictionary = viewModel.dictionary::show,
            )
        }
    var showTmux by remember(uiState.terminalEpoch) { mutableStateOf(false) }
    var pendingClose by remember(uiState.terminalEpoch) { mutableStateOf<(() -> Unit)?>(null) }

    fun replaceView(action: () -> Unit) {
        if (uiState.selectedSessionId == "" && terminalLink?.connected == true) pendingClose = action else action()
    }

    BackHandler(enabled = uiState.screen != Screen.Hosts || uiState.groupConnectionHost != null) { replaceView(viewModel::back) }
    pendingClose?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingClose = null },
            title = { Text("Close this SSH shell?") },
            text = { Text("Programs running in this shell may stop. The saved terminal remains in your workspace.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingClose = null
                    action()
                }) { Text("Close shell") }
            },
            dismissButton = { TextButton(onClick = { pendingClose = null }) { Text("Cancel") } },
        )
    }

    val privateKeyPicker =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                viewModel.setPrivateKey(
                    uri = uri,
                    displayName =
                        queryDisplayName(
                            context.contentResolver.query(
                                uri,
                                arrayOf(OpenableColumns.DISPLAY_NAME),
                                null,
                                null,
                                null,
                            ),
                        ) ?: uri.lastPathSegment.orEmpty().ifBlank { "Private key" },
                )
            }
        }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> viewModel.setForeground(true)
                    Lifecycle.Event.ON_STOP -> viewModel.setForeground(false)
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(uiState.secureScreen) {
        val window = (context as? android.app.Activity)?.window ?: return@LaunchedEffect
        if (uiState.secureScreen) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    LaunchedEffect(uiState.message?.id) {
        val message = uiState.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message.text)
        viewModel.consumeMessage(message.id)
    }

    val hostActivity = uiState.terminalHostActivity()
    val terminalState =
        remember(
            uiState.selectedTargetHost,
            uiState.selectedSessionId,
            uiState.selectedStamp,
            uiState.selectedSessionName,
            uiState.selectedTargetLabel,
            uiState.selectedPaneId,
            terminalLink,
            uiState.terminalEpoch,
            uiState.terminalError,
            uiState.staleSession,
            uiState.isSending,
            uiState.localGroups,
            uiState.folders,
            uiState.selectedFolder,
            uiState.localGroupId,
            hostActivity,
            uiState.extraKeys,
            uiState.terminalFont,
        ) { uiState.terminalScreenState(terminalLink) }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { contentPadding ->
        val screen = uiState.screen
        when {
            screen == Screen.Hosts && uiState.groupConnectionHost == null -> {
                HostWorkspaceScreen(uiState, contentPadding, viewModel)
            }

            uiState.localGroupId != null && screen !is Screen.Terminal && uiState.groupConnectionHost == null && uiState.pendingTerminalConnection == null -> {
                LocalWorkspaceScreen(uiState, contentPadding, viewModel)
            }

            uiState.groupConnectionHost != null || uiState.pendingTerminalConnection != null || (uiState.localGroupId == null && uiState.connectionPhase != ConnectionPhase.Connected && screen !is Screen.Terminal) -> {
                ConnectionScreen(
                    uiState = uiState,
                    contentPadding = contentPadding,
                    onPickPrivateKey = { privateKeyPicker.launch(arrayOf("*/*")) },
                    onConnect = viewModel::connect,
                    onSkip = viewModel::skipHost,
                    onCancel = viewModel::cancelConnection,
                    onRemove = viewModel::removeHost,
                )
            }

            screen !is Screen.Terminal && uiState.selectedFolder != "__sessions" -> {
                HostWorkspaceScreen(uiState, contentPadding, viewModel)
            }

            screen !is Screen.Terminal -> {
                SessionListScreen(
                    uiState = uiState,
                    contentPadding = contentPadding,
                    onRefresh = viewModel::refreshSessions,
                    onDisconnect = viewModel::disconnect,
                    onSelectSession = viewModel::selectSession,
                    onCreateSession = viewModel::createSession,
                    onEndSession = viewModel::endSession,
                    onAdoptSession = viewModel::adoptSession,
                    onBack = { viewModel.selectFolder(null) },
                    onRenameSession = viewModel::renameSession,
                )
            }

            else -> {
                TerminalScreen(
                    uiState = terminalState,
                    contentPadding = contentPadding,
                    onBack = { replaceView(viewModel::leaveTerminal) },
                    onTmux = { showTmux = true },
                    onRefresh = { replaceView(viewModel::refreshTerminal) },
                    onSend = viewModel::sendInput,
                    onSettings = viewModel::readTmuxSettings,
                    onSwitchTerminal = { showSwitcher = true },
                    onSelectTab = { row -> if (row.paneId != uiState.selectedPaneId) replaceView { viewModel.selectPane(row) } },
                    onWindows = viewModel::readWindows,
                    onPrepareTarget = viewModel::prepareInputTarget,
                    onValidateTarget = viewModel::validateInputTarget,
                    onReconnect = { replaceView(viewModel::reconnectTerminal) },
                    onMeasured = viewModel::terminalMeasured,
                    tools = terminalTools,
                    onMessage = { text ->
                        coroutineScope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(text)
                        }
                    },
                )
            }
        }
    }

    if (showTmux && uiState.screen is Screen.Terminal) {
        val hosts by viewModel.terminalHosts.collectAsStateWithLifecycle()
        val target = hosts.firstOrNull { it.profile.id == uiState.selectedTargetHost }
        if (target != null) {
            TerminalSessions(
                target,
                uiState,
                viewModel.sessions,
                onDismiss = { showTmux = false },
                replace = { action ->
                    showTmux = false
                    replaceView(action)
                },
            )
        }
    }
    if (showSwitcher) {
        TerminalSwitcher(uiState, { showSwitcher = false }) { hostId, row ->
            val folder =
                uiState.hosts
                    .firstOrNull { it.profile.id == hostId }
                    ?.folders
                    ?.firstOrNull { it.rows.any { pane -> pane.paneId == row.paneId } }
            showSwitcher = false
            replaceView {
                viewModel.selectHost(hostId)
                viewModel.selectFolder(folder?.id)
                viewModel.selectPane(row)
            }
        }
    }
    if (uiState.groupConnectPrompt) {
        val needs = uiState.groupHosts()
        AlertDialog(
            onDismissRequest = viewModel::dismissGroupConnect,
            title = { Text("Connect to ${needs.size} hosts?") },
            text = { Text(needs.joinToString("\n") { it.label + if (it.host == null) " · add this host first" else "" } + "\n\nEach host keeps its own authentication. Already connected hosts stay connected.") },
            confirmButton = { TextButton(onClick = viewModel::connectGroupHosts, enabled = needs.any { it.host != null }) { Text("Connect hosts") } },
            dismissButton = { TextButton(onClick = viewModel::dismissGroupConnect) { Text("Keep disconnected") } },
        )
    }
    if (upload.open) UploadSheet(upload, uiState.hosts, viewModel)
    if (broadcast.open) BroadcastSheet(broadcast, viewModel.broadcasts)
    if (repositories.open) RepositoriesDialog(repositories, viewModel.repositories)
    if (dictionaryOpen) DictionaryDialog(dictionaryView, uiState.hosts, dictionaryBusy, dictionaryError, viewModel.dictionary)
    val showMessage: (String) -> Unit = { text -> coroutineScope.launch { snackbarHostState.showSnackbar(text) } }
    preview.link?.let { link -> LinkSheet(link, preview.linkHost, viewModel.previews::open, viewModel.previews::dismissLink, showMessage) }
    if (preview.path != null) PreviewDialog(preview, viewModel.previews::toggleSource, viewModel.previews::close, showMessage)
    uiState.mobileUpdate?.let { update -> UpdateDialog(update, uiState, viewModel) }
    if (uiState.windows.isNotEmpty()) TmuxWindowPicker(uiState.windows, viewModel::selectWindow, viewModel::dismissWindows)
    uiState.draftReview?.let { review -> DraftReview(review, viewModel::applyDraftReview, viewModel::dismissDraftReview) }
    uiState.tmuxSettings?.let { settings -> TmuxSettingsSheet(settings, viewModel::applyTmuxSetting, viewModel::dismissTmuxSettings) }
    uiState.staleSession?.let { stale ->
        val replacement = stale.replacement
        AlertDialog(
            onDismissRequest = viewModel::dismissStaleSession,
            title = { Text("Session ended or restarted") },
            text = {
                Text(
                    if (replacement != null) {
                        "“${stale.name}” was closed or its tmux server restarted. A session with the same name is running now. Open it and update this saved terminal?"
                    } else {
                        "No session named “${stale.name}” is running now. Choose another tmux session or create one here."
                    },
                )
            },
            confirmButton = {
                if (replacement != null) {
                    Button(onClick = viewModel::adoptStaleSession) { Text("Open current session") }
                } else {
                    TextButton(onClick = {
                        viewModel.dismissStaleSession()
                        showTmux = true
                    }) { Text("Choose tmux session") }
                }
            },
            dismissButton = { TextButton(onClick = viewModel::dismissStaleSession) { Text("Not now") } },
        )
    }
    HostDialogs(uiState, viewModel) { error -> coroutineScope.launch { snackbarHostState.showSnackbar(error) } }
}

private fun queryDisplayName(cursor: Cursor?): String? =
    cursor?.use {
        if (!it.moveToFirst()) return@use null
        val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index < 0) null else it.getString(index)
    }
