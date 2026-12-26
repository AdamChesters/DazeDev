package com.adamchesters.dazedev.mobile.ui

import com.adamchesters.dazedev.mobile.data.AuthMethod
import com.adamchesters.dazedev.mobile.data.ConnectionProfile
import com.adamchesters.dazedev.mobile.host.ConnectionPhase
import com.adamchesters.dazedev.mobile.host.HostEntry
import com.adamchesters.dazedev.mobile.host.HostRegistry
import com.adamchesters.dazedev.mobile.host.TerminalRow
import com.adamchesters.dazedev.mobile.ssh.AttachRequest
import com.adamchesters.dazedev.mobile.ssh.SshTerminalOpener
import com.adamchesters.dazedev.mobile.ssh.TerminalLink
import com.adamchesters.dazedev.mobile.ssh.TerminalOpener
import com.adamchesters.dazedev.mobile.tmux.ShellQuoter
import com.adamchesters.dazedev.mobile.tmux.TmuxSession
import com.adamchesters.dazedev.mobile.tmux.TmuxVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Attaches, measures, feeds and detaches the open terminal. Each attach has a generation; older ones are dropped. */
class TerminalController(
    private val ui: UiStore,
    private val registry: HostRegistry,
    private val scope: CoroutineScope,
    private val opener: TerminalOpener = SshTerminalOpener,
) {
    private var foreground = true
    private var backgroundDetach: Job? = null
    private var attachment: Job? = null
    private val terminalSize = MutableStateFlow<Pair<Int, Int>?>(null)
    private var attachmentGeneration = 0L
    private val openLink = MutableStateFlow<TerminalLink?>(null)

    /** The live terminal stream. The UI state only carries its epoch. */
    val link: StateFlow<TerminalLink?> = openLink.asStateFlow()

    /** The session to reopen once its host reconnects: host id to (session id, stamp, name). */
    var resumeAfterConnect: Pair<String, Triple<String, String, String>>? = null

    /** Connects a host without a typed secret (Tailscale SSH, or a stored key needing no typed passphrase). */
    var connect: (ConnectionProfile) -> Unit = {}

    /** The "Keep the other devices' size" setting. */
    var keepOtherSize: () -> Boolean = { false }

    /** Points the selected saved terminal at a replacement session. */
    var rebindPane: (String, TmuxSession) -> Unit = { _, _ -> }

    /** Wraps a newly attached stream, for example to read completion alerts from its output. */
    var wrapStream: (HostEntry, String, String, TerminalLink) -> TerminalLink = { _, _, _, stream -> stream }

    /** A terminal is being opened (host id, session id). */
    var opened: (String, String) -> Unit = { _, _ -> }

    /** True to keep the terminal attached for the whole background window, so its alerts keep arriving. */
    var keepAttachedInBackground: () -> Boolean = { false }

    val generation get() = attachmentGeneration

    private fun target(): HostEntry? = registry.entry(ui.value.selectedTargetHost)

    /** The open terminal's host while it is connected. */
    fun openHost(): HostEntry? = target()?.takeIf { it.phase == ConnectionPhase.Connected && ui.value.selectedSessionId != null }

    /** Names the open terminal (host, session and stamp), or null when none is open. */
    fun terminalKey(): String? {
        val s = ui.value
        return if (s.selectedTargetHost == null || s.selectedSessionId == null || s.selectedStamp == null) null else "${s.selectedTargetHost}:${s.selectedSessionId}:${s.selectedStamp}"
    }

    /** The open terminal's current folder on its host (tmux pane_current_path), or null when unknown. */
    suspend fun currentDirectory(): String? {
        val h = openHost() ?: return null
        val session = ui.value.selectedSessionId ?: return null
        if (session.isEmpty()) return shellDirectory?.takeIf { it.isNotEmpty() }
        val socket = h.profile.socket
        val command = "tmux ${if (socket.isBlank()) "" else "-L ${ShellQuoter.quote(socket)} "}display-message -p -t ${ShellQuoter.quote(session)} ${ShellQuoter.quote("#{pane_current_path}")}"
        return try {
            h.ssh
                .execute(command, 5_000)
                .stdout
                .trim()
                .takeIf { it.startsWith("/") && it.none { c -> c.code < 32 } }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private var shellDirectory: String? = null

    fun openRow(
        h: HostEntry,
        row: TerminalRow,
    ) {
        ui.update { it.copy(selectedPaneId = row.paneId) }
        if (row.plainShell) {
            openSession(
                h,
                "",
                java.util.UUID
                    .randomUUID()
                    .toString(),
                row.name,
                row.directory,
            )
        } else {
            openSession(h, row.sessionId, row.stamp, row.name)
        }
    }

    fun openSession(
        h: HostEntry,
        id: String,
        stamp: String,
        name: String,
        directory: String? = null,
    ) {
        closeTerminal()
        shellDirectory = directory
        ui.update {
            it.withTerminal(h.profile.id, id).copy(
                selectedSessionName = name,
                selectedSessionId = id,
                selectedStamp = stamp,
                selectedTargetHost = h.profile.id,
                selectedTargetLabel = h.label,
                tmuxSettings = null,
                windows = emptyList(),
                terminalEpoch = attachmentGeneration,
                terminalError = null,
                staleSession = null,
            )
        }
        opened(h.profile.id, id)
        if (!foreground) return
        val generation = attachmentGeneration
        attachment = scope.launch { attach(h, id, stamp, name, generation, directory) }
    }

    private suspend fun attach(
        h: HostEntry,
        id: String,
        stamp: String,
        name: String,
        generation: Long,
        directory: String?,
    ) {
        var stream: TerminalLink? = null
        try {
            if (directory == null) h.link.request("session_context", JSONObject().put("id", id).put("stamp", stamp), 15_000)
            if (generation != attachmentGeneration) return
            val browser =
                try {
                    // Naming the session lets the helper give it the link opener when it has none.
                    h.link.request("browser_prepare", JSONObject().apply { if (directory == null) put("session", id) }) as JSONObject
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ui.message("Browser forwarding is unavailable. You can still use this terminal and tap its web links.")
                    null
                }
            // Attach at the measured size so other clients do not reflow several times.
            val size =
                withTimeoutOrNull(10_000) {
                    terminalSize.filterNotNull().first()
                    delay(200)
                    terminalSize.value
                } ?: terminalSize.value ?: (80 to 24)
            val ignoreSize = directory == null && keepOtherSize() && ignoreSizeSupported(h)
            if (generation != attachmentGeneration) return
            stream = opener.open(h.ssh, scope, AttachRequest(h.profile.socket, id, stamp, size.first, size.second, browser, ignoreSize, directory))
            if (generation != attachmentGeneration) {
                stream.close()
                return
            }
            terminalSize.value?.let { stream.resize(it.first, it.second) }
            openLink.value = if (directory == null) wrapStream(h, id, name, stream) else stream
        } catch (e: TimeoutCancellationException) {
            stream?.close()
            if (generation == attachmentGeneration) ui.update { it.copy(terminalError = "The terminal did not connect in time. Try again.") }
        } catch (e: CancellationException) {
            stream?.close()
            throw e
        } catch (e: Exception) {
            stream?.close()
            if (generation == attachmentGeneration) openFailed(h, id, stamp, name, e)
        }
    }

    private suspend fun ignoreSizeSupported(h: HostEntry): Boolean {
        val supported =
            h.tmuxIgnoreSize ?: try {
                TmuxVersion.supportsIgnoreSize(h.ssh.execute("tmux -V").stdout).also { h.tmuxIgnoreSize = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        if (!supported) ui.message("This host's tmux is older than 3.2, so it cannot keep the other devices' size. The terminal follows this phone.")
        return supported
    }

    private suspend fun openFailed(
        h: HostEntry,
        id: String,
        stamp: String,
        name: String,
        e: Exception,
    ) {
        val message = e.message.orEmpty()
        if (!(message.contains("Session changed") || message.contains("no longer exists") || message.contains("ended or restarted"))) {
            ui.update { it.copy(terminalError = message.ifBlank { "Terminal connection failed." }) }
            return
        }
        runCatching { registry.loadSessions(h) }
        val replacement = h.sessions.firstOrNull { it.name == name && (it.id != id || it.stamp != stamp) }
        ui.update { it.copy(terminalError = "Session ended or restarted.", staleSession = StaleSession(h.profile.id, name, replacement)) }
    }

    /** Opens the running session with the saved name and points the saved terminal at it. */
    fun adoptStaleSession() {
        val stale = ui.value.staleSession ?: return
        val h = registry.entry(stale.hostId) ?: return
        val session = stale.replacement ?: return
        ui.update { it.copy(staleSession = null) }
        ui.value.selectedPaneId?.let { pane -> rebindPane(pane, session) }
        openSession(h, session.id, session.stamp, session.name)
    }

    fun dismissStaleSession() {
        ui.update { it.copy(staleSession = null) }
    }

    /** Called by the terminal view with its fitted size for the current attachment. */
    fun terminalMeasured(
        epoch: Long,
        cols: Int,
        rows: Int,
    ) {
        if (epoch == ui.value.terminalEpoch) terminalSize.value = cols.coerceIn(2, 500) to rows.coerceIn(2, 300)
    }

    fun closeTerminal() {
        attachmentGeneration++
        attachment?.cancel()
        attachment = null
        terminalSize.value = null
        openLink.value?.close()
        openLink.value = null
        ui.update { it.copy(terminalEpoch = attachmentGeneration, tmuxSettings = null, windows = emptyList(), draftReview = null) }
    }

    fun refreshTerminal() {
        val s = ui.value
        val h = target() ?: return
        val directory = shellDirectory
        if (directory != null) {
            openSession(
                h,
                "",
                java.util.UUID
                    .randomUUID()
                    .toString(),
                s.selectedSessionName.orEmpty(),
                directory,
            )
        } else {
            openSession(h, s.selectedSessionId ?: return, s.selectedStamp ?: return, s.selectedSessionName.orEmpty())
        }
    }

    /** Reattaches the terminal, reconnecting its host first when the link is gone. */
    fun reconnectTerminal() {
        val s = ui.value
        val h = target() ?: return
        if (h.phase == ConnectionPhase.Connected && h.link.isOpen) {
            refreshTerminal()
            return
        }
        if (h.phase == ConnectionPhase.Connecting) return
        if (s.selectedSessionId == "") {
            leaveTerminal()
            ui.message("The shell ended. Reconnect the host and open a new shell.")
            return
        }
        val session = Triple(s.selectedSessionId ?: return, s.selectedStamp ?: return, s.selectedSessionName.orEmpty())
        resumeAfterConnect = h.profile.id to session
        if (h.unattended || h.profile.authMethod == AuthMethod.TailscaleSsh) {
            ui.update { it.copy(terminalError = null) }
            connect(h.profile)
            return
        }
        // Password and key hosts need the secret again; the session reopens after connecting.
        closeTerminal()
        ui.update {
            it
                .withoutTerminal()
                .atHost(h.profile.id)
                .copy(
                    profile = h.profile,
                    selectedFolder = null,
                    selectedTargetHost = null,
                    terminalError = null,
                ).withHost(registry.snapshot(h.profile.id))
        }
    }

    /** Opens the session a reconnect was waiting for. */
    fun resume(h: HostEntry): Boolean {
        val resume = resumeAfterConnect?.takeIf { it.first == h.profile.id }?.second ?: return false
        resumeAfterConnect = null
        openSession(h, resume.first, resume.second, resume.third)
        return true
    }

    /** Opens the shown terminal again after its host reconnected by itself or answered the return check. */
    fun reattach(hostId: String) {
        val s = ui.value
        if (foreground && s.selectedTargetHost == hostId && !s.selectedSessionId.isNullOrEmpty() && openLink.value?.connected != true && attachment?.isActive != true && s.staleSession == null) refreshTerminal()
    }

    /** Closes the terminal when its host link is lost. */
    fun linkLost(
        hostId: String,
        error: String,
    ) {
        if (ui.value.selectedTargetHost != hostId) return
        closeTerminal()
        ui.update { it.copy(terminalError = error) }
    }

    suspend fun prepareInputTarget(): String {
        val state = ui.value
        val h = target() ?: error("Terminal host is disconnected.")
        require(openLink.value?.connected == true) { "Reconnect this terminal before preparing input." }
        if (state.selectedSessionId == "") return JSONObject().put("shell", state.selectedStamp).put("host", h.profile.id).toString()
        val args = JSONObject().put("id", state.selectedSessionId).put("stamp", state.selectedStamp)
        val context = h.link.request("session_context", args, 15_000) as String
        val pid = context.split(':').getOrNull(3)?.toIntOrNull() ?: error("Terminal process is unavailable.")
        val process = h.link.request("process_context", JSONObject().put("pid", pid), 15_000).toString()
        return JSONObject()
            .put("host", h.profile.id)
            .put("fingerprint", h.fingerprint)
            .put("session", state.selectedSessionId)
            .put("stamp", state.selectedStamp)
            .put("context", context)
            .put("process", process)
            .toString()
    }

    suspend fun validateInputTarget(token: String): Boolean =
        try {
            val old = JSONObject(token)
            val state = ui.value
            if (old.has("shell")) {
                state.selectedSessionId == "" && old.getString("shell") == state.selectedStamp && old.getString("host") == state.selectedTargetHost && openLink.value?.connected == true
            } else if (old.getString("host") != state.selectedTargetHost || old.getString("session") != state.selectedSessionId || old.getString("stamp") != state.selectedStamp) {
                false
            } else {
                val fresh = JSONObject(prepareInputTarget())
                listOf("fingerprint", "context", "process").all { fresh.getString(it) == old.getString(it) }
            }
        } catch (e: Exception) {
            false
        }

    /** Runs a tmux request for the open session; the result is dropped if another terminal opened meanwhile. */
    fun tmux(
        method: String,
        failure: String,
        args: (JSONObject) -> JSONObject = { it },
        onResult: (Any) -> Unit,
    ) {
        val state = ui.value
        if (state.selectedSessionId.isNullOrEmpty()) return
        val h = target() ?: return
        scope.launch {
            try {
                val result = h.link.request(method, args(JSONObject().put("session", state.selectedSessionId).put("stamp", state.selectedStamp)))
                if (ui.value.terminalEpoch == state.terminalEpoch) onResult(result)
            } catch (e: Exception) {
                ui.message(e.message ?: failure)
            }
        }
    }

    fun leaveTerminal() {
        closeTerminal()
        ui.update { it.withoutTerminal().copy(selectedTargetHost = null) }
    }

    fun sendInput(input: String) {
        if (openLink.value?.send(input.toByteArray()) != true) ui.message("Input was not sent. Reconnect the terminal; input is never replayed.")
    }

    /**
     * Keeps the terminal through rotation and short app switches; detaches after [BACKGROUND_GRACE_MS].
     * The host link itself follows the background window, so a later return reattaches over it quickly.
     */
    fun setForeground(value: Boolean) {
        foreground = value
        backgroundDetach?.cancel()
        backgroundDetach = null
        if (!value) {
            // With completion notifications on, the terminal stays attached while its host stays connected.
            if (keepAttachedInBackground() || ui.value.selectedSessionId == "") return
            backgroundDetach =
                scope.launch {
                    delay(BACKGROUND_GRACE_MS)
                    closeTerminal()
                }
            return
        }
        // A host being checked reattaches when it answers (HostEvent.Checked).
        val h = target()
        val s = ui.value
        if (!s.selectedSessionId.isNullOrEmpty() && s.staleSession == null && attachment?.isActive != true && openLink.value?.connected != true && h?.phase == ConnectionPhase.Connected && !h.checking) {
            refreshTerminal()
        }
    }

    private companion object {
        const val BACKGROUND_GRACE_MS = 120_000L
    }
}
