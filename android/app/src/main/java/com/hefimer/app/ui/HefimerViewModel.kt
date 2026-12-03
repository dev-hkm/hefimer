package com.hefimer.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hefimer.app.data.local.HefimerStorage
import com.hefimer.app.data.model.BoardPoint
import com.hefimer.app.data.model.BoardStroke
import com.hefimer.app.data.model.ChatMessage
import com.hefimer.app.data.model.CustomS3Provider
import com.hefimer.app.data.model.ConfirmDialogRequest
import com.hefimer.app.data.model.DeviceSync
import com.hefimer.app.data.model.DeviceTransfer
import com.hefimer.app.data.model.DownloadedFileRecord
import com.hefimer.app.data.model.DropCreatedOffer
import com.hefimer.app.data.model.DropFileEntry
import com.hefimer.app.data.model.DropItem
import com.hefimer.app.data.model.GlobalBroadcast
import com.hefimer.app.data.model.GlobalStatsState
import com.hefimer.app.data.model.HistoryItem
import com.hefimer.app.data.model.InviteResponse
import com.hefimer.app.data.model.PendingRedownloadPrompt
import com.hefimer.app.data.model.RecentSpaceEntry
import com.hefimer.app.data.model.SavedFilePrompt
import com.hefimer.app.data.model.SpaceCursor
import com.hefimer.app.data.model.SpaceItem
import com.hefimer.app.data.model.SpaceMember
import com.hefimer.app.data.model.SpaceUploadTask
import com.hefimer.app.data.model.ToastMessage
import com.hefimer.app.data.model.ToastType
import com.hefimer.app.data.model.UploadStats
import com.hefimer.app.data.model.parseExpireDurationMs
import com.hefimer.app.data.network.AdminApiClient
import com.hefimer.app.data.network.AdminR2ConfigDto
import com.hefimer.app.data.network.AdminStatsDto
import com.hefimer.app.data.network.DeviceApiClient
import com.hefimer.app.data.network.DownloadCancellationToken
import com.hefimer.app.data.network.DownloadHelper
import com.hefimer.app.data.network.DownloadOutcome
import com.hefimer.app.data.network.FileUploadEngine
import com.hefimer.app.data.network.FirebaseRtdbClient
import com.hefimer.app.data.network.HefimerApiConfig
import com.hefimer.app.data.network.LocalPickedFile
import com.hefimer.app.data.network.NetworkMonitor
import com.hefimer.app.data.network.R2Service
import com.hefimer.app.data.network.UploadCancellationToken
import com.hefimer.app.data.network.UploadProviders
import com.hefimer.app.ui.components.CodeHighlighter
import com.hefimer.app.ui.components.MainTab
import com.hefimer.app.ui.theme.HefimerHaptics
import com.hefimer.app.ui.theme.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.UUID
import kotlin.random.Random

sealed interface AppOverlay {
    data object History : AppOverlay
    data object Settings : AppOverlay
    data object SpaceHub : AppOverlay
    data object RoomsHub : AppOverlay
    data class QrScanner(val target: ScanTarget = ScanTarget.AUTO) : AppOverlay
    data class SpaceCanvas(val spaceId: String, val spaceName: String) : AppOverlay
    data class ChatRoom(val roomId: String, val roomName: String) : AppOverlay
    data class Whiteboard(val boardId: String, val boardName: String) : AppOverlay
}

enum class ScanTarget { AUTO, RECEIVE, PAIR_TOKEN }

enum class SendSubMode { FILE, TEXT }

data class DownloadProgressState(
    val fileName: String,
    val loadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val percent: Int = 0,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) {
            (loadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            (percent / 100f).coerceIn(0f, 1f)
        }
}

data class SendUiState(
    val subMode: SendSubMode = SendSubMode.FILE,
    val showProviderPicker: Boolean = false,
    // File state
    val pickedFiles: List<LocalPickedFile> = emptyList(),
    val isFolderMode: Boolean = false,
    val selectedProviderId: String = "storageto",
    val fileExpire: String = "72h",
    val filePassword: String = "",
    val fileOneTime: Boolean = false,
    val fileMaxDownloads: Int = 0, // 0 = unlimited, 1/3/5/10 = max views/downloads
    val fileNote: String = "",
    val fileAttachedText: String = "",
    val fileE2ee: Boolean = false,
    val fileCompressImages: Boolean = false,
    val r2CustomName: String = "",
    val r2Description: String = "",
    val fileUploading: Boolean = false,
    val fileProgress: Int = 0,
    val fileProgressFraction: Float = 0f,
    val fileUploadedBytes: Long = 0L,
    val fileTotalBytes: Long = 0L,
    val fileStatus: String = "",
    val fileResultCode: String = "",
    val fileResultName: String = "",
    val fileResultExpiresAt: Long? = null,
    val fileResultIsR2: Boolean = false,
    // Text state
    val textContent: String = "",
    val manualLangId: String? = null,
    val textExpire: String = "1h",
    val textPassword: String = "",
    val textOneTime: Boolean = false,
    val textMaxDownloads: Int = 0,
    val textNote: String = "",
    val textSpoilerMode: Boolean = false,
    val textLoading: Boolean = false,
    val textResultCode: String = "",
    val textResultExpiresAt: Long? = null,
)

data class ReceiveUiState(
    val code: String = "",
    val loading: Boolean = false,
    val result: DropItem? = null,
    val passwordPromptOpen: Boolean = false,
    val pendingDrop: DropItem? = null,
)

data class SpaceUiState(
    val userName: String = "",
    val lobbyMode: String = "join", // "join" or "create"
    val joinCode: String = "",
    val joinPassword: String = "",
    val joinRequiresPassword: Boolean = false,
    val createTitle: String = "",
    val createCode: String = random5Digit(),
    val createCodeStatus: String = "idle", // "idle", "checking", "available", "taken"
    val createExpire: String = "1h",
    val createPassword: String = "",
    val createdCode: String = "",
    val createdName: String = "",
    val createdExpiresAt: Long? = null,
    val loading: Boolean = false,
    val recentSpaces: List<RecentSpaceEntry> = emptyList(),
    val selectedProviderId: String = "storageto",
    // Active canvas state
    val activeSpaceId: String = "",
    val activeSpaceName: String = "",
    val activeExpiresAt: Long = 0L,
    val items: List<SpaceItem> = emptyList(),
    val members: List<SpaceMember> = emptyList(),
    val cursors: List<SpaceCursor> = emptyList(),
    val uploadTasks: List<SpaceUploadTask> = emptyList(),
)

data class RoomsUiState(
    val section: String = "chat", // "chat" or "board"
    val userName: String = "",
    // Chat lobby
    val chatLobbyMode: String = "join",
    val chatJoinCode: String = "",
    val chatCreateName: String = "",
    val chatCreateCode: String = random5Digit(),
    val chatCreateCodeStatus: String = "idle",
    val chatCreateExpire: String = "1h",
    val chatCreatedCode: String = "",
    val chatCreatedName: String = "",
    val chatCreatedExpiresAt: Long? = null,
    val chatLoading: Boolean = false,
    // Active chat
    val activeChatId: String = "",
    val activeChatName: String = "",
    val activeChatExpiresAt: Long = 0L,
    val chatMessages: List<ChatMessage> = emptyList(),
    val chatMemberCount: Int = 1,
    // Board lobby
    val boardLobbyMode: String = "create",
    val boardJoinCode: String = "",
    val boardCreateName: String = "",
    val boardCreateExpire: String = "1h",
    val boardCreatedCode: String = "",
    val boardCreatedName: String = "",
    val boardCreatedExpiresAt: Long? = null,
    val boardLoading: Boolean = false,
    // Active board (synced 16:9 / 1280x720 virtual coordinates matching PC canvas)
    val activeBoardId: String = "",
    val activeBoardName: String = "",
    val activeBoardExpiresAt: Long = 0L,
    val boardWidth: Float = 1280f,
    val boardHeight: Float = 720f,
    val boardStrokes: List<BoardStroke> = emptyList(),
    val canUndoBoardStroke: Boolean = false,
)

data class ClipboardSuggestion(
    val rawValue: String,
    val displayLabel: String,
    val kindLabel: String,
)

data class LinkUiState(
    val loading: Boolean = false,
    val busyKey: String = "",
    val error: String = "",
    val sync: DeviceSync = DeviceSync(),
    val setupMode: String = "create", // "create" or "join"
    val groupName: String = tr("My Hefimer Group", "Nhóm Hefimer của tôi"),
    val duration: String = "7d",
    val pairToken: String = "",
    val invite: InviteResponse? = null,
    val inviteShortCode: String = "",
    val showPairModal: Boolean = false,
    val deviceNameInput: String = "",
    val section: String = "devices", // "devices" or "activity"
    val dismissedPromptIds: Set<String> = emptySet(),
)

private fun random5Digit(): String = Random.nextInt(10000, 100000).toString()

data class HistoryDropStatus(
    val active: Boolean,
    val views: Int,
    val expiresAt: Long,
    val maxDownloads: Int = 0,
)

data class NetworkHealthEntry(
    val name: String,
    val host: String,
    val providerId: String? = null,
    val latencyMs: Long = 0L,
    val ok: Boolean = false,
)

class HefimerViewModel(application: Application) : AndroidViewModel(application) {
    val storage = HefimerStorage(application)
    val rtdb = FirebaseRtdbClient()
    val uploader = FileUploadEngine(application, storage)
    val r2Service = R2Service(application)
    val deviceApi = DeviceApiClient(storage)
    private val adminApi = AdminApiClient()
    private val networkMonitor = NetworkMonitor(application)
    val isOnline: StateFlow<Boolean> = networkMonitor.isOnline

    private val clientId = storage.getOrCreateClientId()
    private val json = HefimerApiConfig.json

    private val _defaultStartTab = MutableStateFlow(
        MainTab.entries.firstOrNull { it.name == storage.getDefaultStartTab() } ?: MainTab.SEND,
    )
    val defaultStartTab: StateFlow<MainTab> = _defaultStartTab.asStateFlow()

    private val _selectedTab = MutableStateFlow(_defaultStartTab.value)
    val selectedTab: StateFlow<MainTab> = _selectedTab.asStateFlow()

    private val _activeOverlay = MutableStateFlow<AppOverlay?>(null)
    val activeOverlay: StateFlow<AppOverlay?> = _activeOverlay.asStateFlow()

    private val _activeHeroKey = MutableStateFlow<String?>(null)
    val activeHeroKey: StateFlow<String?> = _activeHeroKey.asStateFlow()

    private val _toast = MutableStateFlow<ToastMessage?>(null)
    val toast: StateFlow<ToastMessage?> = _toast.asStateFlow()

    private val _history = MutableStateFlow(storage.loadHistory())
    val history: StateFlow<List<HistoryItem>> = _history.asStateFlow()

    private val _standardStats = MutableStateFlow(storage.loadUploadStats(false))
    val standardStats: StateFlow<UploadStats> = _standardStats.asStateFlow()

    private val _r2Stats = MutableStateFlow(storage.loadUploadStats(true))
    val r2Stats: StateFlow<UploadStats> = _r2Stats.asStateFlow()

    private val _globalStats = MutableStateFlow(GlobalStatsState())
    val globalStats: StateFlow<GlobalStatsState> = _globalStats.asStateFlow()

    private val _noticeDismissed = MutableStateFlow(false)
    val noticeDismissed: StateFlow<Boolean> = _noticeDismissed.asStateFlow()

    private val _themeMode = MutableStateFlow(com.hefimer.app.data.model.ThemeMode.fromId(storage.getThemeMode()))
    val themeMode: StateFlow<com.hefimer.app.data.model.ThemeMode> = _themeMode.asStateFlow()

    private val _isLightMode = MutableStateFlow(storage.isLightMode())
    val isLightMode: StateFlow<Boolean> = _isLightMode.asStateFlow()

    private val _defaultProviderId = MutableStateFlow(storage.getDefaultUploadProvider())
    val defaultProviderId: StateFlow<String> = _defaultProviderId.asStateFlow()

    private val _storageToApiToken = MutableStateFlow(storage.getStorageToApiToken())
    val storageToApiToken: StateFlow<String> = _storageToApiToken.asStateFlow()

    private val _customS3Providers = MutableStateFlow(storage.loadCustomS3Providers())
    val customS3Providers: StateFlow<List<CustomS3Provider>> = _customS3Providers.asStateFlow()

    private val _showSettingsSheet = MutableStateFlow(false)
    val showSettingsSheet: StateFlow<Boolean> = _showSettingsSheet.asStateFlow()

    private val _showOnboarding = MutableStateFlow(!storage.hasCompletedOnboarding())
    val showOnboarding: StateFlow<Boolean> = _showOnboarding.asStateFlow()

    private val _promptOpenAfterDownload = MutableStateFlow(storage.isPromptOpenAfterDownload())
    val promptOpenAfterDownload: StateFlow<Boolean> = _promptOpenAfterDownload.asStateFlow()

    private val _confirmRedownload = MutableStateFlow(storage.isConfirmRedownloadEnabled())
    val confirmRedownload: StateFlow<Boolean> = _confirmRedownload.asStateFlow()

    private val _smartClipboardBanner = MutableStateFlow(storage.isSmartClipboardEnabled())
    val smartClipboardBanner: StateFlow<Boolean> = _smartClipboardBanner.asStateFlow()

    private val _hapticEnabled = MutableStateFlow(
        storage.isHapticEnabled().also { HefimerHaptics.enabled = it },
    )
    val hapticEnabled: StateFlow<Boolean> = _hapticEnabled.asStateFlow()

    private val _autoCopyCode = MutableStateFlow(storage.isAutoCopyCodeEnabled())
    val autoCopyCode: StateFlow<Boolean> = _autoCopyCode.asStateFlow()

    private val _confirmDialog = MutableStateFlow<ConfirmDialogRequest?>(null)
    val confirmDialog: StateFlow<ConfirmDialogRequest?> = _confirmDialog.asStateFlow()

    private val _pendingRedownload = MutableStateFlow<PendingRedownloadPrompt?>(null)
    val pendingRedownload: StateFlow<PendingRedownloadPrompt?> = _pendingRedownload.asStateFlow()

    private val _savedFilePrompt = MutableStateFlow<SavedFilePrompt?>(null)
    val savedFilePrompt: StateFlow<SavedFilePrompt?> = _savedFilePrompt.asStateFlow()

    data class AdminUiState(
        val showLogin: Boolean = false,
        val loginLoading: Boolean = false,
        val token: String = "",
        val showDashboard: Boolean = false,
        val busy: Boolean = false,
        val stats: AdminStatsDto = AdminStatsDto(),
        val r2Config: AdminR2ConfigDto = AdminR2ConfigDto(),
    )

    private val _adminState = MutableStateFlow(AdminUiState())
    val adminState: StateFlow<AdminUiState> = _adminState.asStateFlow()

    private val _clipboardSuggestion = MutableStateFlow<ClipboardSuggestion?>(null)
    val clipboardSuggestion: StateFlow<ClipboardSuggestion?> = _clipboardSuggestion.asStateFlow()

    private val _appLanguage = MutableStateFlow(
        com.hefimer.app.ui.theme.AppLanguage.fromCode(storage.getAppLanguageCode()).also {
            com.hefimer.app.ui.theme.HefimerLang.update(it)
        },
    )
    val appLanguage: StateFlow<com.hefimer.app.ui.theme.AppLanguage> = _appLanguage.asStateFlow()

    private val _sendState = MutableStateFlow(
        run {
            val defId = storage.getDefaultUploadProvider()
            SendUiState(
                selectedProviderId = defId,
                fileExpire = UploadProviders.getConfig(defId).defaultExpire,
            )
        },
    )
    val sendState: StateFlow<SendUiState> = _sendState.asStateFlow()

    private val _receiveState = MutableStateFlow(ReceiveUiState())
    val receiveState: StateFlow<ReceiveUiState> = _receiveState.asStateFlow()

    private val _spaceState = MutableStateFlow(
        SpaceUiState(
            userName = storage.getUserName(),
            recentSpaces = storage.loadRecentSpaces(),
            selectedProviderId = storage.getSpaceProvider(),
        ),
    )
    val spaceState: StateFlow<SpaceUiState> = _spaceState.asStateFlow()

    private val _roomsState = MutableStateFlow(
        RoomsUiState(userName = storage.getUserName()),
    )
    val roomsState: StateFlow<RoomsUiState> = _roomsState.asStateFlow()

    private val _linkState = MutableStateFlow(
        LinkUiState(deviceNameInput = storage.getDeviceName()),
    )
    val linkState: StateFlow<LinkUiState> = _linkState.asStateFlow()

    private val _downloadState = MutableStateFlow<DownloadProgressState?>(null)
    val downloadState: StateFlow<DownloadProgressState?> = _downloadState.asStateFlow()

    private val _networkDiagnostics = MutableStateFlow<List<NetworkHealthEntry>>(emptyList())
    val networkDiagnostics: StateFlow<List<NetworkHealthEntry>> = _networkDiagnostics.asStateFlow()

    private val _networkScanning = MutableStateFlow(false)
    val networkScanning: StateFlow<Boolean> = _networkScanning.asStateFlow()

    private val notifiedOfferIds = mutableSetOf<String>()

    private var fileCancelToken: UploadCancellationToken? = null
    private var spaceCancelToken: UploadCancellationToken? = null
    private var activeDownloadToken: DownloadCancellationToken? = null
    private var toastJob: Job? = null
    private var spaceObserverJob: Job? = null
    private var chatObserverJob: Job? = null
    private var boardObserverJob: Job? = null
    private var codeCheckJob: Job? = null
    private var chatCodeCheckJob: Job? = null
    private var linkSyncInFlight = false
    private var firstLinkSync = true
    private val observedIncomingIds = mutableSetOf<String>()
    private var fileTabTapCount = 0
    private var lastBroadcastId: String? = null
    private var activeChatMemberKey: String? = null
    private val myBoardStrokeIds = ArrayDeque<String>()
    private var lastClipSignature: String = ""
    private val tabBackStack = ArrayDeque<MainTab>()
    private var lastRootBackMs = 0L

    init {
        startGlobalObservers()
        startLinkPolling()
        viewModelScope.launch {
            com.hefimer.app.data.network.LinkOfferNotifier.syncEvents.collect {
                refreshLink(silent = true)
            }
        }
        viewModelScope.launch {
            var wasOnline = networkMonitor.isConnectedNow()
            networkMonitor.isOnline.collect { nowOnline ->
                if (!wasOnline && nowOnline) {
                    if (storage.isDeviceLinkEnabled() || _selectedTab.value == MainTab.LINK) {
                        refreshLink(silent = true)
                    }
                    checkSpaceCodeAvailability(_spaceState.value.createCode)
                    checkChatCodeAvailability(_roomsState.value.chatCreateCode)
                    showToast(tr("Connection restored", "Đã kết nối lại mạng"), ToastType.SUCCESS)
                }
                wasOnline = nowOnline
            }
        }
        if (_defaultStartTab.value == MainTab.LINK) {
            storage.setDeviceLinkEnabled(true)
            refreshLink(silent = false)
        }
        checkSpaceCodeAvailability(_spaceState.value.createCode)
        checkChatCodeAvailability(_roomsState.value.chatCreateCode)
    }

    fun setThemeMode(mode: com.hefimer.app.data.model.ThemeMode) {
        storage.setThemeMode(mode.id)
        _themeMode.value = mode
        if (mode != com.hefimer.app.data.model.ThemeMode.SYSTEM) {
            val light = (mode == com.hefimer.app.data.model.ThemeMode.LIGHT)
            storage.setLightMode(light)
            _isLightMode.value = light
        }
    }

    fun setLightMode(enabled: Boolean) {
        setThemeMode(if (enabled) com.hefimer.app.data.model.ThemeMode.LIGHT else com.hefimer.app.data.model.ThemeMode.DARK)
    }

    fun setDefaultUploadProvider(providerId: String) {
        storage.setDefaultUploadProvider(providerId)
        _defaultProviderId.value = providerId
        selectUploadProvider(providerId)
        val cfgName = UploadProviders.getConfig(providerId, _customS3Providers.value).name
        showToast(
            tr("Default provider set to $cfgName", "Đã đặt máy chủ mặc định: $cfgName"),
            ToastType.SUCCESS,
        )
    }

    suspend fun testCustomS3Connection(provider: CustomS3Provider): Result<CustomS3Provider> =
        uploader.testCustomS3Connection(provider)

    fun saveCustomS3Provider(provider: CustomS3Provider) {
        val normalized = com.hefimer.app.data.network.S3SigV4Signer.normalizeProvider(provider)
        val clean = normalized.copy(
            id = normalized.id.ifBlank { "custom_s3_${UUID.randomUUID().toString().take(8)}" },
        )
        val updated = _customS3Providers.value.filterNot { it.id == clean.id } + clean
        storage.saveCustomS3Providers(updated)
        _customS3Providers.value = updated
        showToast(
            tr("Saved custom bucket ${clean.name}", "Đã lưu máy chủ ${clean.name}"),
            ToastType.SUCCESS,
        )
    }

    fun deleteCustomS3Provider(id: String) {
        val updated = _customS3Providers.value.filterNot { it.id == id }
        storage.saveCustomS3Providers(updated)
        _customS3Providers.value = updated
        if (_defaultProviderId.value == id) {
            storage.setDefaultUploadProvider("storageto")
            _defaultProviderId.value = "storageto"
        }
        if (_sendState.value.selectedProviderId == id) {
            selectUploadProvider(_defaultProviderId.value)
        }
        showToast(tr("Removed custom bucket", "Đã xóa máy chủ tùy chỉnh"), ToastType.INFO)
    }

    fun setStorageToApiToken(token: String) {
        val clean = token.trim()
        storage.setStorageToApiToken(clean)
        _storageToApiToken.value = clean
        showToast(
            if (clean.isNotEmpty()) {
                tr("Saved storage.to API token", "Đã lưu API token storage.to")
            } else {
                tr("Cleared storage.to API token", "Đã xóa API token storage.to")
            },
            ToastType.SUCCESS,
        )
    }

    fun openSettings() {
        _showSettingsSheet.value = false
        _activeOverlay.value = AppOverlay.Settings
    }

    fun closeSettings() {
        _showSettingsSheet.value = false
        if (_activeOverlay.value == AppOverlay.Settings) {
            _activeOverlay.value = null
        }
    }

    fun completeOnboarding() {
        storage.setOnboardingCompleted(true)
        _showOnboarding.value = false
    }

    fun replayOnboarding() {
        _showSettingsSheet.value = false
        _showOnboarding.value = true
    }

    fun togglePromptOpenAfterDownload() {
        val next = !_promptOpenAfterDownload.value
        storage.setPromptOpenAfterDownload(next)
        _promptOpenAfterDownload.value = next
    }

    fun toggleConfirmRedownload() {
        val next = !_confirmRedownload.value
        storage.setConfirmRedownloadEnabled(next)
        _confirmRedownload.value = next
    }

    fun toggleSmartClipboardBanner() {
        val next = !_smartClipboardBanner.value
        storage.setSmartClipboardEnabled(next)
        _smartClipboardBanner.value = next
        if (!next) _clipboardSuggestion.value = null
    }

    fun toggleHapticEnabled() {
        val next = !_hapticEnabled.value
        storage.setHapticEnabled(next)
        _hapticEnabled.value = next
        HefimerHaptics.enabled = next
    }

    fun toggleAutoCopyCode() {
        val next = !_autoCopyCode.value
        storage.setAutoCopyCodeEnabled(next)
        _autoCopyCode.value = next
    }

    private fun autoCopyGeneratedCode(code: String) {
        if (!_autoCopyCode.value || code.isBlank()) return
        runCatching {
            val cm = getApplication<Application>().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Hefimer Code", code))
        }
    }

    fun getAppCacheSizeBytes(): Long {
        fun dirSize(f: java.io.File?): Long {
            if (f == null || !f.exists()) return 0L
            if (f.isFile) return f.length()
            return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
        }
        return dirSize(getApplication<Application>().cacheDir)
    }

    fun clearAppCache(): Long {
        fun deleteChildren(f: java.io.File?) {
            if (f == null || !f.exists()) return
            f.listFiles()?.forEach { child ->
                if (child.isDirectory) deleteChildren(child)
                runCatching { child.delete() }
            }
        }
        deleteChildren(getApplication<Application>().cacheDir)
        showToast(tr("Cleared temporary app cache", "Đã dọn sạch bộ nhớ tạm"), ToastType.SUCCESS)
        return getAppCacheSizeBytes()
    }

    fun setDefaultStartTab(tab: MainTab) {
        storage.setDefaultStartTab(tab.name)
        _defaultStartTab.value = tab
        showToast(
            tr("Launch screen set to ${tab.localizedLabel()}", "Màn hình mở đầu mặc định: ${tab.localizedLabel()}"),
            ToastType.SUCCESS,
        )
    }

    fun requestConfirm(
        title: String,
        message: String,
        confirmLabel: String = tr("Delete", "Xóa"),
        isDestructive: Boolean = true,
        onConfirm: () -> Unit,
    ) {
        _confirmDialog.value = ConfirmDialogRequest(
            title = title,
            message = message,
            confirmLabel = confirmLabel,
            isDestructive = isDestructive,
            onConfirm = onConfirm,
        )
    }

    fun dismissConfirm() {
        _confirmDialog.value = null
    }

    fun dismissPendingRedownload() {
        _pendingRedownload.value = null
    }

    fun confirmPendingRedownload() {
        val pending = _pendingRedownload.value ?: return
        _pendingRedownload.value = null
        viewModelScope.launch {
            if (pending.files.size == 1) {
                downloadSingleDropEntry(pending.files.first())
            } else {
                showToast(tr("Downloading ${pending.files.size} files...", "Đang tải ${pending.files.size} tệp..."), ToastType.INFO)
                pending.files.forEachIndexed { idx, entry ->
                    downloadSingleDropEntry(entry)
                    if (idx < pending.files.lastIndex) delay(250L)
                }
            }
        }
    }

    fun openExistingFromRedownload() {
        val pending = _pendingRedownload.value ?: return
        val rec = pending.matchedRecord
        _pendingRedownload.value = null
        val opened = DownloadHelper.openSavedFileWithChooser(
            context = getApplication(),
            uriString = rec.savedUri,
            mimeType = rec.mimeType,
            fileName = rec.fileName,
        )
        if (!opened) {
            showToast(tr("Saved file was moved or deleted", "Tệp đã lưu trước đó không còn tồn tại"), ToastType.ERROR)
        }
    }

    fun notifyFileSaved(outcome: DownloadOutcome) {
        if (outcome.mode == "download" && outcome.savedUri != null && _promptOpenAfterDownload.value) {
            _savedFilePrompt.value = SavedFilePrompt(
                fileName = outcome.fileName,
                mimeType = outcome.mimeType,
                sizeBytes = outcome.sizeBytes,
                uriString = outcome.savedUri.toString(),
            )
        }
    }

    fun dismissSavedFilePrompt() {
        _savedFilePrompt.value = null
    }

    fun checkClipboardForHefimer() {
        if (!_smartClipboardBanner.value) return
        val cm = getApplication<Application>().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
        val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
        if (clip.isBlank() || clip == lastClipSignature || clip.length > 240) return

        val pairMatch = Regex("""hfm-[A-Za-z0-9]{36}""").find(clip)
        if (pairMatch != null) {
            _clipboardSuggestion.value = ClipboardSuggestion(
                rawValue = pairMatch.value,
                displayLabel = tr("Pair device token detected", "Phát hiện mã ghép nối thiết bị"),
                kindLabel = "HEFIMER LINK",
            )
            return
        }
        val uri = runCatching { Uri.parse(clip) }.getOrNull()
        val isHefimerUrl = uri?.host?.contains("hefimer", ignoreCase = true) == true
        val urlCode = if (isHefimerUrl) uri?.getQueryParameter("code")?.filter { it.isDigit() }?.take(5) else null
        if (urlCode != null && urlCode.length == 5) {
            val path = uri?.path.orEmpty()
            val kind = when {
                path.contains("/space") -> "SPACE #$urlCode"
                path.contains("/chat-room") -> "CHAT #$urlCode"
                path.contains("/board") -> "BOARD #$urlCode"
                else -> "DROP #$urlCode"
            }
            _clipboardSuggestion.value = ClipboardSuggestion(
                rawValue = clip,
                displayLabel = tr("Open $kind from clipboard", "Mở $kind từ bộ nhớ tạm"),
                kindLabel = kind,
            )
            return
        }
        if (clip.length == 5 && clip.all { it.isDigit() }) {
            // Skip if user already just received this exact code
            if (_receiveState.value.result?.code == clip) return
            _clipboardSuggestion.value = ClipboardSuggestion(
                rawValue = clip,
                displayLabel = tr("Retrieve Drop #$clip from clipboard", "Mở nhanh Drop #$clip từ clipboard"),
                kindLabel = "DROP #$clip",
            )
        }
    }

    fun acceptClipboardSuggestion() {
        val sug = _clipboardSuggestion.value ?: return
        lastClipSignature = sug.rawValue
        _clipboardSuggestion.value = null
        _showSettingsSheet.value = false
        handleScannedOrDeepLink(sug.rawValue, ScanTarget.AUTO)
    }

    fun dismissClipboardSuggestion() {
        _clipboardSuggestion.value?.let { lastClipSignature = it.rawValue }
        _clipboardSuggestion.value = null
    }

    fun setAppLanguage(language: com.hefimer.app.ui.theme.AppLanguage) {
        storage.setAppLanguageCode(language.code)
        _appLanguage.value = language
        com.hefimer.app.ui.theme.HefimerLang.update(language)
        _linkState.update { st ->
            if (st.groupName == "My Hefimer Group" || st.groupName == "Nhóm Hefimer của tôi") {
                st.copy(groupName = tr("My Hefimer Group", "Nhóm Hefimer của tôi"))
            } else {
                st
            }
        }
    }

    fun selectTab(tab: MainTab, recordBackStack: Boolean = true) {
        val current = _selectedTab.value
        if (recordBackStack && tab != current) {
            if (tabBackStack.lastOrNull() != current) {
                tabBackStack.addLast(current)
                while (tabBackStack.size > 20) tabBackStack.removeFirst()
            }
        }
        _selectedTab.value = tab
        if (tab != MainTab.SEND) {
            _sendState.update { if (it.showProviderPicker) it.copy(showProviderPicker = false) else it }
        }
        if (tab == MainTab.LINK) {
            storage.setDeviceLinkEnabled(true)
            refreshLink(silent = false)
        }
    }

    fun openSendProviderPicker() {
        _sendState.update { it.copy(showProviderPicker = true) }
    }

    fun closeSendProviderPicker() {
        _sendState.update { it.copy(showProviderPicker = false) }
    }

    /**
     * Handles back navigation on Layer 0 (when no overlay/sheet is mounted).
     * Returns true if consumed inside the app, or false only on intentional double-back at root.
     */
    fun handleBackNavigation(): Boolean {
        // 1. Dismiss in-app modals/prompts first
        if (_confirmDialog.value != null) {
            dismissConfirm()
            return true
        }
        if (_pendingRedownload.value != null) {
            dismissPendingRedownload()
            return true
        }
        if (_savedFilePrompt.value != null) {
            dismissSavedFilePrompt()
            return true
        }
        if (_linkState.value.showPairModal) {
            closeLinkPairModal()
            return true
        }
        if (_showSettingsSheet.value) {
            closeSettings()
            return true
        }
        if (_sendState.value.showProviderPicker) {
            closeSendProviderPicker()
            return true
        }
        if (_receiveState.value.passwordPromptOpen) {
            dismissReceivePasswordPrompt()
            return true
        }
        if (_globalStats.value.broadcast != null) {
            dismissBroadcast()
            return true
        }

        // 2. Step back out of active results / sub-views within the current tab
        when (_selectedTab.value) {
            MainTab.SEND -> {
                val st = _sendState.value
                if (st.subMode == SendSubMode.FILE && st.fileResultCode.isNotBlank()) {
                    resetFileResult(clearSelection = false)
                    return true
                }
                if (st.subMode == SendSubMode.TEXT && st.textResultCode.isNotBlank()) {
                    resetTextResult(clearContent = false)
                    return true
                }
                if (st.subMode == SendSubMode.TEXT) {
                    setSendSubMode(SendSubMode.FILE)
                    return true
                }
            }
            MainTab.RECEIVE -> {
                if (_receiveState.value.result != null) {
                    resetReceive()
                    return true
                }
            }
            MainTab.EXPLORE -> Unit
            MainTab.LINK -> {
                if (_linkState.value.section == "activity") {
                    setLinkSection("devices")
                    return true
                }
            }
        }

        // 3. Pop previous tab from navigation history
        if (tabBackStack.isNotEmpty()) {
            val prevTab = tabBackStack.removeLast()
            selectTab(prevTab, recordBackStack = false)
            return true
        }

        // 4. Return to Send home tab if currently on another tab
        if (_selectedTab.value != MainTab.SEND) {
            selectTab(MainTab.SEND, recordBackStack = false)
            return true
        }

        // 5. At root home (Send -> File): require intentional double-back within 2.2s to exit
        val now = System.currentTimeMillis()
        if (now - lastRootBackMs > 2_200L) {
            lastRootBackMs = now
            showToast(tr("Back again to exit Hefimer", "Nhấn quay lại lần nữa để thoát Hefimer"), ToastType.INFO)
            return true
        }
        return false
    }

    fun openOverlay(overlay: AppOverlay, heroKey: String? = null) {
        _activeHeroKey.value = heroKey
        _activeOverlay.value = overlay
    }

    fun dismissOverlay() {
        when (_activeOverlay.value) {
            is AppOverlay.SpaceCanvas -> leaveSpace()
            is AppOverlay.ChatRoom -> leaveChatRoom()
            is AppOverlay.Whiteboard -> leaveBoard()
            else -> {}
        }
        _activeOverlay.value = null
        _activeHeroKey.value = null
    }

    fun showToast(message: String, type: ToastType = ToastType.INFO) {
        toastJob?.cancel()
        val msg = ToastMessage(message = message, type = type)
        _toast.value = msg
        if (type != ToastType.INFO) {
            toastJob = viewModelScope.launch {
                delay(3_000L)
                if (_toast.value?.id == msg.id) _toast.value = null
            }
        } else {
            toastJob = viewModelScope.launch {
                delay(4_500L)
                if (_toast.value?.id == msg.id) _toast.value = null
            }
        }
    }

    fun dismissNotice() {
        _noticeDismissed.value = true
    }

    fun dismissBroadcast() {
        _globalStats.update { it.copy(broadcast = null) }
    }

    private fun recordHistory(item: HistoryItem) {
        _history.value = storage.addHistory(item)
    }

    fun togglePinHistory(code: String, action: String) {
        _history.value = storage.togglePinHistory(code, action)
    }

    fun pruneExpiredHistory() {
        _history.value = storage.pruneExpiredHistory()
        showToast(tr("Removed expired history entries", "Đã dọn các mục hết hạn"), ToastType.SUCCESS)
    }

    suspend fun fetchSentDropStatus(code: String): HistoryDropStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { rtdb.get("drops/$code") as? JsonObject }.getOrNull() ?: return@withContext HistoryDropStatus(false, 0, 0L, 0)
        val exp = raw["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L
        if (exp in 1 until System.currentTimeMillis()) return@withContext HistoryDropStatus(false, 0, exp, 0)
        val views = raw["downloadCount"]?.jsonPrimitive?.intOrNull ?: 0
        val maxDl = raw["maxDownloads"]?.jsonPrimitive?.intOrNull ?: if (raw["isOneTime"]?.jsonPrimitive?.booleanOrNull == true) 1 else 0
        HistoryDropStatus(active = true, views = views, expiresAt = exp, maxDownloads = maxDl)
    }

    fun revokeSentDrop(code: String) {
        viewModelScope.launch {
            try {
                val raw = runCatching { rtdb.get("drops/$code") as? JsonObject }.getOrNull()
                if (raw != null) {
                    raw["objectKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { key ->
                        runCatching { r2Service.deleteObject(key) }
                    }
                    (raw["files"] as? JsonArray)?.forEach { elem ->
                        val k = (elem as? JsonObject)?.get("objectKey")?.jsonPrimitive?.contentOrNull
                        if (!k.isNullOrBlank()) runCatching { r2Service.deleteObject(k) }
                    }
                    rtdb.remove("drops/$code")
                }
                _history.value = storage.markHistoryRevoked(code)
                showToast(tr("Code #$code revoked immediately", "Đã thu hồi & xóa ngay mã #$code"), ToastType.SUCCESS)
            } catch (e: Throwable) {
                showToast(e.message ?: tr("Revoke failed", "Thu hồi mã thất bại"), ToastType.ERROR)
            }
        }
    }

    fun runNetworkDiagnostics() {
        if (_networkScanning.value) return
        _networkScanning.value = true
        viewModelScope.launch(Dispatchers.IO) {
            val targets = listOf(
                Triple("Firebase RTDB", "${HefimerApiConfig.RTDB_BASE_URL}/stats.json?shallow=true", null),
                Triple("Hefimer Web / R2", "${HefimerApiConfig.SITE_ORIGIN}/", null),
                Triple("Storage.to", "https://storage.to/", "storageto"),
                Triple("Pomf (Images/SVG)", "https://pomf.lain.la/", "pomf"),
                Triple("x0.at (Images/SVG)", "https://x0.at/", "x0at"),
                Triple("sto.care", "https://ul.sto.care/", "stocare"),
                Triple("tmpfiles.org", "https://tmpfiles.org/", "tmpfiles"),
                Triple("uguu.se", "https://uguu.se/", "uguu"),
                Triple("Catbox", "https://files.catbox.moe/", "catbox"),
            )
            val deferred = targets.map { (name, url, providerId) ->
                async {
                    val start = System.currentTimeMillis()
                    val ok = runCatching {
                        val req = okhttp3.Request.Builder().url(url).head().build()
                        HefimerApiConfig.apiClient.newCall(req).execute().use { resp ->
                            resp.code in 200..499
                        }
                    }.getOrDefault(false)
                    val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                    val host = runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault(url)
                    NetworkHealthEntry(
                        name = name,
                        host = host,
                        providerId = providerId,
                        latencyMs = elapsed,
                        ok = ok,
                    )
                }
            }
            val results = deferred.map { it.await() }
            _networkDiagnostics.value = results
            _networkScanning.value = false
        }
    }

    fun clearHistory() {
        storage.clearHistory()
        _history.value = emptyList()
        showToast(tr("History cleared", "Đã xóa lịch sử"), ToastType.SUCCESS)
    }

    // region Global Firebase observers & presence
    private fun startGlobalObservers() {
        viewModelScope.launch {
            rtdb.observe("stats").collect { elem ->
                val obj = elem as? JsonObject ?: return@collect
                val notice = obj["notice"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val prevNotice = _globalStats.value.notice
                if (notice != prevNotice) _noticeDismissed.value = false

                val passwords = obj["passwords"] as? JsonObject
                val bObj = obj["broadcast"] as? JsonObject
                val broadcast = if (bObj != null) {
                    val bId = bObj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val bExp = bObj["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L
                    val expired = bExp != 0L && System.currentTimeMillis() >= bExp
                    if (!expired && bId.isNotBlank() && bId != lastBroadcastId) {
                        lastBroadcastId = bId
                        GlobalBroadcast(
                            id = bId,
                            title = bObj["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            message = bObj["message"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            theme = bObj["theme"]?.jsonPrimitive?.contentOrNull ?: "dark",
                            icon = bObj["icon"]?.jsonPrimitive?.contentOrNull ?: "Zap",
                            expiresAt = bExp,
                        )
                    } else {
                        _globalStats.value.broadcast
                    }
                } else {
                    null
                }

                _globalStats.update { cur ->
                    cur.copy(
                        developer = obj["developer"]?.jsonPrimitive?.contentOrNull ?: cur.developer,
                        notice = notice,
                        noticeEnabled = obj["noticeEnabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                        noticeTheme = obj["noticeTheme"]?.jsonPrimitive?.contentOrNull ?: "blue",
                        noticeExpiresAt = obj["noticeExpiresAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                        isFrozen = obj["isFrozen"]?.jsonPrimitive?.booleanOrNull ?: false,
                        likes = obj["likes"]?.jsonPrimitive?.intOrNull ?: cur.likes,
                        broadcast = broadcast,
                    )
                }
            }
        }

        // Fetch public runtime stats from backend KV (works even with RTDB stats locked)
        viewModelScope.launch {
            adminApi.fetchPublicStats()?.let { pub ->
                _globalStats.update { cur ->
                    cur.copy(
                        developer = pub.developer,
                        isFrozen = pub.isFrozen,
                        likes = maxOf(cur.likes, pub.likes),
                        notice = pub.notice,
                    )
                }
                _adminState.update { it.copy(stats = pub) }
            }
        }

        // Presence heartbeat every 30s
        viewModelScope.launch(Dispatchers.IO) {
            val sessId = "and_${clientId}"
            while (isActive) {
                runCatching {
                    rtdb.set(
                        "presence/$sessId",
                        buildJsonObject {
                            put("lastSeen", JsonPrimitive(System.currentTimeMillis()))
                            put("id", JsonPrimitive(sessId))
                        },
                    )
                }
                delay(30_000L)
            }
        }
    }
    // endregion

    // region Deep links & Android Share Intent handling
    fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            "com.hefimer.app.ACTION_SCAN_QR" -> {
                closeSendProviderPicker()
                _showSettingsSheet.value = false
                _showOnboarding.value = false
                openOverlay(AppOverlay.QrScanner(ScanTarget.AUTO))
            }
            "com.hefimer.app.ACTION_OPEN_RECEIVE" -> {
                closeSendProviderPicker()
                _showSettingsSheet.value = false
                _activeOverlay.value = null
                _showOnboarding.value = false
                _selectedTab.value = MainTab.RECEIVE
            }
            "com.hefimer.app.ACTION_OPEN_SEND" -> {
                closeSendProviderPicker()
                _showSettingsSheet.value = false
                _activeOverlay.value = null
                _showOnboarding.value = false
                _selectedTab.value = MainTab.SEND
            }
            "com.hefimer.app.ACTION_OPEN_LINK",
            com.hefimer.app.data.network.LinkOfferNotifier.ACTION_OPEN_LINK -> {
                closeSendProviderPicker()
                _showSettingsSheet.value = false
                _activeOverlay.value = null
                _showOnboarding.value = false
                _selectedTab.value = MainTab.LINK
                refreshLink(silent = true)
            }
            "com.hefimer.app.ACTION_SEND_CLIPBOARD" -> {
                closeSendProviderPicker()
                _showSettingsSheet.value = false
                _activeOverlay.value = null
                _showOnboarding.value = false
                _selectedTab.value = MainTab.SEND
                val cm = getApplication<Application>().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                val clipText = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(getApplication())?.toString().orEmpty()
                _sendState.update {
                    it.copy(
                        subMode = SendSubMode.TEXT,
                        textContent = if (clipText.isNotBlank()) clipText else it.textContent,
                    )
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                closeSendProviderPicker()
                _showSettingsSheet.value = false
                _activeOverlay.value = null
                handleScannedOrDeepLink(uri.toString(), ScanTarget.AUTO)
            }
            Intent.ACTION_SEND -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                } ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri

                closeSendProviderPicker()
                _showSettingsSheet.value = false
                _activeOverlay.value = null
                _showOnboarding.value = false
                if (streamUri != null) {
                    onFilesPicked(listOf(streamUri))
                    _selectedTab.value = MainTab.SEND
                    _sendState.update { it.copy(subMode = SendSubMode.FILE) }
                } else if (!sharedText.isNullOrBlank()) {
                    _selectedTab.value = MainTab.SEND
                    _sendState.update { it.copy(subMode = SendSubMode.TEXT, textContent = sharedText) }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }?.takeIf { it.isNotEmpty() }
                    ?: intent.clipData?.let { cd ->
                        (0 until cd.itemCount).mapNotNull { cd.getItemAt(it).uri }
                    }?.takeIf { it.isNotEmpty() }

                if (!uris.isNullOrEmpty()) {
                    closeSendProviderPicker()
                    _showSettingsSheet.value = false
                    _activeOverlay.value = null
                    _showOnboarding.value = false
                    onFilesPicked(uris)
                    _selectedTab.value = MainTab.SEND
                    _sendState.update { it.copy(subMode = SendSubMode.FILE) }
                }
            }
        }
    }

    fun handleScannedOrDeepLink(rawValue: String, target: ScanTarget) {
        val value = rawValue.trim()
        if (value.isBlank()) return
        if (_activeOverlay.value is AppOverlay.QrScanner) {
            _activeOverlay.value = null
        }

        val uri = runCatching { Uri.parse(value) }.getOrNull()
        val pairFromQuery = uri?.getQueryParameter("pair")?.trim()
        val pairMatch = Regex("""hfm-[A-Za-z0-9]{36}""").find(pairFromQuery ?: value)
        val shortPairDigits = if (target == ScanTarget.PAIR_TOKEN) {
            value.filter { it.isDigit() }.takeIf { it.length == 5 }
        } else null

        if (pairMatch != null || shortPairDigits != null || target == ScanTarget.PAIR_TOKEN) {
            val tokenOrCode = pairMatch?.value ?: shortPairDigits ?: value
            storage.setDeviceLinkEnabled(true)
            _linkState.update { it.copy(pairToken = tokenOrCode, setupMode = "join", showPairModal = false) }
            _selectedTab.value = MainTab.LINK

            val existingGroup = _linkState.value.sync.group
            if (existingGroup != null) {
                requestConfirm(
                    title = tr("Switch Link Group?", "Chuyển sang nhóm ghép nối mới?"),
                    message = tr(
                        "This device is currently in \"${existingGroup.name}\". Leave it and pair with the scanned device?",
                        "Thiết bị đang nằm trong nhóm \"${existingGroup.name}\". Rời nhóm hiện tại để ghép nối với mã QR vừa quét?",
                    ),
                    confirmLabel = tr("Switch & Pair", "Chuyển & Ghép nối"),
                    isDestructive = false,
                    onConfirm = { joinLinkGroup(overrideToken = tokenOrCode, leaveCurrentFirst = true) },
                )
            } else if (pairMatch != null || shortPairDigits != null) {
                joinLinkGroup(overrideToken = tokenOrCode)
            } else {
                refreshLink(silent = true)
                showToast(tr("Pairing token captured", "Đã nhận mã ghép nối"), ToastType.SUCCESS)
            }
            return
        }

        val path = uri?.path.orEmpty()
        val codeParam = uri?.getQueryParameter("code")?.filter { it.isDigit() }?.take(5)
            ?: value.filter { it.isDigit() }.takeIf { it.length == 5 }

        if (codeParam != null && codeParam.length == 5) {
            when {
                path.contains("/space") -> {
                    _spaceState.update { it.copy(joinCode = codeParam, lobbyMode = "join") }
                    _selectedTab.value = MainTab.EXPLORE
                    openOverlay(AppOverlay.SpaceHub)
                    showToast(tr("Space $codeParam ready to join", "Space $codeParam sẵn sàng tham gia"), ToastType.INFO)
                }
                path.contains("/chat-room") -> {
                    _roomsState.update { it.copy(section = "chat", chatLobbyMode = "join", chatJoinCode = codeParam) }
                    _selectedTab.value = MainTab.EXPLORE
                    openOverlay(AppOverlay.RoomsHub)
                    showToast(tr("Chat room $codeParam ready to join", "Phòng chat $codeParam sẵn sàng tham gia"), ToastType.INFO)
                }
                path.contains("/board") -> {
                    _roomsState.update { it.copy(section = "board", boardLobbyMode = "join", boardJoinCode = codeParam) }
                    _selectedTab.value = MainTab.EXPLORE
                    openOverlay(AppOverlay.RoomsHub)
                    showToast(tr("Board $codeParam ready to join", "Bảng $codeParam sẵn sàng tham gia"), ToastType.INFO)
                }
                else -> {
                    _selectedTab.value = MainTab.RECEIVE
                    setReceiveCode(codeParam)
                    retrieveDrop(codeOverride = codeParam)
                }
            }
        } else {
            showToast(tr("Unrecognized QR code", "Mã QR không hợp lệ"), ToastType.ERROR)
        }
    }
    // endregion

    // region SEND TAB (File & Text)
    fun setSendSubMode(mode: SendSubMode) {
        _sendState.update { it.copy(subMode = mode) }
    }

    // region ADMIN DASHBOARD
    fun openAdminEntry() {
        val cur = _adminState.value
        if (cur.token.isNotBlank()) {
            _adminState.update { it.copy(showDashboard = true, busy = true) }
            viewModelScope.launch {
                runCatching { adminApi.fetchOverview(cur.token) }
                    .onSuccess { ov ->
                        _adminState.update { it.copy(busy = false, stats = ov.stats, r2Config = ov.r2) }
                    }
                    .onFailure {
                        _adminState.update { it.copy(busy = false, showDashboard = false, token = "", showLogin = true) }
                    }
            }
        } else {
            _adminState.update { it.copy(showLogin = true) }
        }
    }

    fun dismissAdminLogin() {
        _adminState.update { it.copy(showLogin = false, loginLoading = false) }
    }

    fun loginAdmin(password: String) {
        val clean = password.trim()
        if (clean.isEmpty()) {
            showToast(tr("Password required", "Vui lòng nhập mật khẩu"), ToastType.ERROR)
            return
        }
        _adminState.update { it.copy(loginLoading = true) }
        viewModelScope.launch {
            runCatching {
                val token = adminApi.login(clean)
                val overview = adminApi.fetchOverview(token)
                token to overview
            }.onSuccess { (token, ov) ->
                _adminState.update {
                    it.copy(
                        showLogin = false,
                        loginLoading = false,
                        token = token,
                        showDashboard = true,
                        stats = ov.stats,
                        r2Config = ov.r2,
                    )
                }
                showToast(tr("Admin session unlocked", "Đã mở khóa bảng quản trị"), ToastType.SUCCESS)
            }.onFailure { err ->
                _adminState.update { it.copy(loginLoading = false) }
                showToast(err.message ?: tr("Invalid admin password", "Sai mật khẩu quản trị"), ToastType.ERROR)
            }
        }
    }

    fun closeAdminDashboard() {
        _adminState.update { it.copy(showDashboard = false) }
    }

    fun logoutAdmin() {
        _adminState.value = AdminUiState(stats = _adminState.value.stats)
        showToast(tr("Admin signed out", "Đã đăng xuất Admin"), ToastType.INFO)
    }

    fun toggleAdminFreeze() {
        val cur = _adminState.value
        if (cur.token.isBlank()) return
        val target = !cur.stats.isFrozen
        _adminState.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { adminApi.updateStats(cur.token, isFrozen = target) }
                .onSuccess { st ->
                    _adminState.update { it.copy(busy = false, stats = st) }
                    _globalStats.update { it.copy(isFrozen = st.isFrozen) }
                    showToast(
                        if (st.isFrozen) tr("System frozen", "Đã đóng băng hệ thống") else tr("System unfrozen", "Đã mở khóa hệ thống"),
                        ToastType.SUCCESS,
                    )
                }
                .onFailure { err ->
                    _adminState.update { it.copy(busy = false) }
                    showToast(err.message ?: tr("Update failed", "Cập nhật thất bại"), ToastType.ERROR)
                }
        }
    }

    fun setAdminDeveloper(dev: String) {
        val cur = _adminState.value
        if (cur.token.isBlank()) return
        _adminState.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { adminApi.updateStats(cur.token, developer = dev) }
                .onSuccess { st ->
                    _adminState.update { it.copy(busy = false, stats = st) }
                    _globalStats.update { it.copy(developer = st.developer) }
                    showToast(tr("Developer updated: ${st.developer}", "Đã đổi: ${st.developer}"), ToastType.SUCCESS)
                }
                .onFailure { err ->
                    _adminState.update { it.copy(busy = false) }
                    showToast(err.message ?: tr("Update failed", "Cập nhật thất bại"), ToastType.ERROR)
                }
        }
    }

    fun updateAdminLikes(likes: Int) {
        val cur = _adminState.value
        if (cur.token.isBlank()) return
        _adminState.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { adminApi.updateStats(cur.token, likes = likes) }
                .onSuccess { st ->
                    _adminState.update { it.copy(busy = false, stats = st) }
                    _globalStats.update { it.copy(likes = st.likes) }
                    showToast(tr("Likes updated", "Đã cập nhật lượt thích"), ToastType.SUCCESS)
                }
                .onFailure { err ->
                    _adminState.update { it.copy(busy = false) }
                    showToast(err.message ?: tr("Update failed", "Cập nhật thất bại"), ToastType.ERROR)
                }
        }
    }

    fun sendAdminBroadcast(title: String, message: String, durationMinutes: Int) {
        val cur = _adminState.value
        if (cur.token.isBlank() || (title.isBlank() && message.isBlank())) return
        val now = System.currentTimeMillis()
        val expiresAt = if (durationMinutes <= 0) 0L else now + durationMinutes * 60_000L
        val bcObj = buildJsonObject {
            put("id", JsonPrimitive(UUID.randomUUID().toString().take(8)))
            put("title", JsonPrimitive(title.ifBlank { "SYSTEM ANNOUNCEMENT" }))
            put("message", JsonPrimitive(message.trim()))
            put("icon", JsonPrimitive("Bell"))
            put("theme", JsonPrimitive("blue"))
            put("timestamp", JsonPrimitive(now))
            put("expiresAt", JsonPrimitive(expiresAt))
        }
        _adminState.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { adminApi.updateStats(cur.token, broadcast = bcObj) }
                .onSuccess { st ->
                    _adminState.update { it.copy(busy = false, stats = st) }
                    showToast(tr("Broadcast sent", "Đã phát thông báo"), ToastType.SUCCESS)
                }
                .onFailure { err ->
                    _adminState.update { it.copy(busy = false) }
                    showToast(err.message ?: tr("Broadcast failed", "Phát thông báo thất bại"), ToastType.ERROR)
                }
        }
    }

    fun clearAdminBroadcast() {
        val cur = _adminState.value
        if (cur.token.isBlank()) return
        _adminState.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { adminApi.updateStats(cur.token, clearBroadcast = true) }
                .onSuccess { st ->
                    _adminState.update { it.copy(busy = false, stats = st) }
                    _globalStats.update { it.copy(broadcast = null) }
                    showToast(tr("Broadcast cleared", "Đã xóa thông báo"), ToastType.SUCCESS)
                }
                .onFailure { err ->
                    _adminState.update { it.copy(busy = false) }
                    showToast(err.message ?: tr("Clear failed", "Xóa thất bại"), ToastType.ERROR)
                }
        }
    }

    fun updateAdminPasswords(adminPass: String, secretPass: String) {
        val cur = _adminState.value
        if (cur.token.isBlank()) return
        if (adminPass.isBlank() && secretPass.isBlank()) {
            showToast(tr("Enter at least one new password", "Nhập ít nhất 1 mật khẩu mới"), ToastType.ERROR)
            return
        }
        _adminState.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { adminApi.updatePasswords(cur.token, adminPass, secretPass) }
                .onSuccess {
                    _adminState.update { it.copy(busy = false) }
                    showToast(tr("Backend passwords updated", "Đã cập nhật mật khẩu trên backend"), ToastType.SUCCESS)
                }
                .onFailure { err ->
                    _adminState.update { it.copy(busy = false) }
                    showToast(err.message ?: tr("Password update failed", "Đổi mật khẩu thất bại"), ToastType.ERROR)
                }
        }
    }

    fun updateAdminR2Config(accountId: String, accessKeyId: String, secretAccessKey: String, bucketName: String) {
        val cur = _adminState.value
        if (cur.token.isBlank()) return
        _adminState.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { adminApi.updateR2Config(cur.token, accountId, accessKeyId, secretAccessKey, bucketName) }
                .onSuccess { r2 ->
                    _adminState.update { it.copy(busy = false, r2Config = r2) }
                    showToast(tr("R2 credentials saved to backend", "Đã lưu 4 khóa R2 lên backend"), ToastType.SUCCESS)
                }
                .onFailure { err ->
                    _adminState.update { it.copy(busy = false) }
                    showToast(err.message ?: tr("R2 update failed", "Lưu cấu hình R2 thất bại"), ToastType.ERROR)
                }
        }
    }
    // endregion

    fun setFolderMode(enabled: Boolean) {
        _sendState.update { it.copy(isFolderMode = enabled, pickedFiles = emptyList()) }
    }

    fun onFilesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val previous = _sendState.value.pickedFiles
        val resolved = uris.map { uploader.resolvePickedFile(it) }
        val keptPaths = resolved.mapNotNull { it.tempFile?.absolutePath }.toSet()
        previous.forEach { old ->
            val f = old.tempFile
            if (f != null && f.absolutePath !in keptPaths) {
                runCatching { f.delete() }
            }
        }
        _sendState.update { it.copy(pickedFiles = resolved, isFolderMode = false) }
    }

    fun onFolderPicked(treeUri: Uri) {
        viewModelScope.launch {
            val token = UploadCancellationToken()
            fileCancelToken = token
            _sendState.update {
                it.copy(
                    fileUploading = true,
                    fileProgress = 0,
                    fileProgressFraction = 0f,
                    fileUploadedBytes = 0L,
                    fileTotalBytes = 0L,
                    fileStatus = tr("Zipping folder contents...", "Đang nén thư mục..."),
                )
            }
            try {
                val zipped = uploader.zipFolderTree(
                    treeUri = treeUri,
                    onProgress = { pct ->
                        _sendState.update {
                            it.copy(
                                fileProgress = pct,
                                fileProgressFraction = (pct / 100f).coerceIn(0f, 1f),
                            )
                        }
                    },
                    cancelToken = token,
                )
                _sendState.update {
                    it.copy(
                        pickedFiles = listOf(zipped),
                        isFolderMode = true,
                        fileUploading = false,
                        fileProgress = 0,
                        fileProgressFraction = 0f,
                        fileUploadedBytes = 0L,
                        fileTotalBytes = 0L,
                        fileStatus = "",
                    )
                }
                showToast(tr("Folder packed as ${zipped.name}", "Đã nén thư mục thành ${zipped.name}"), ToastType.SUCCESS)
            } catch (e: Throwable) {
                _sendState.update {
                    it.copy(
                        fileUploading = false,
                        fileProgress = 0,
                        fileProgressFraction = 0f,
                        fileUploadedBytes = 0L,
                        fileTotalBytes = 0L,
                        fileStatus = "",
                    )
                }
                if (e.message != "UPLOAD_CANCELED") {
                    showToast(e.message ?: tr("Failed to package folder", "Nén thư mục thất bại"), ToastType.ERROR)
                }
            }
        }
    }

    fun clearPickedFiles() {
        _sendState.value.pickedFiles.forEach { it.tempFile?.delete() }
        _sendState.update { it.copy(pickedFiles = emptyList()) }
    }

    fun removePickedFileAt(index: Int) {
        _sendState.update { st ->
            if (index !in st.pickedFiles.indices) return@update st
            st.pickedFiles[index].tempFile?.delete()
            st.copy(pickedFiles = st.pickedFiles.filterIndexed { i, _ -> i != index })
        }
    }

    fun renamePickedSingleFile(newName: String) {
        val clean = newName.trim()
        if (clean.isBlank()) return
        _sendState.update { st ->
            if (st.pickedFiles.size != 1) return@update st
            val first = st.pickedFiles.first()
            st.copy(pickedFiles = listOf(first.copy(name = clean)))
        }
    }

    fun selectUploadProvider(providerId: String) {
        _sendState.update {
            it.copy(
                selectedProviderId = providerId,
                fileExpire = UploadProviders.normalizeExpire(providerId, it.fileExpire, _customS3Providers.value),
            )
        }
    }

    fun setFileExpire(expire: String) = _sendState.update { it.copy(fileExpire = expire) }
    fun setFilePassword(pw: String) = _sendState.update { it.copy(filePassword = pw) }
    fun toggleFileOneTime() = _sendState.update { it.copy(fileOneTime = !it.fileOneTime, fileMaxDownloads = if (!it.fileOneTime) 1 else 0) }
    fun setFileMaxDownloads(limit: Int) = _sendState.update { it.copy(fileMaxDownloads = limit, fileOneTime = limit == 1) }
    fun setFileNote(note: String) = _sendState.update { it.copy(fileNote = note) }
    fun setFileAttachedText(text: String) = _sendState.update { it.copy(fileAttachedText = text) }
    fun toggleFileE2ee() = _sendState.update { it.copy(fileE2ee = !it.fileE2ee) }
    fun toggleFileCompressImages() = _sendState.update { it.copy(fileCompressImages = !it.fileCompressImages) }
    fun setR2CustomName(v: String) = _sendState.update { it.copy(r2CustomName = v) }
    fun setR2Description(v: String) = _sendState.update { it.copy(r2Description = v) }
    fun setTextNote(note: String) = _sendState.update { it.copy(textNote = note) }
    fun setTextMaxDownloads(limit: Int) = _sendState.update { it.copy(textMaxDownloads = limit, textOneTime = limit == 1) }
    fun toggleTextSpoilerMode() = _sendState.update { it.copy(textSpoilerMode = !it.textSpoilerMode) }

    fun cancelFileUpload() {
        fileCancelToken?.cancel()
        fileCancelToken = null
        _sendState.update {
            it.copy(
                fileUploading = false,
                fileProgress = 0,
                fileProgressFraction = 0f,
                fileUploadedBytes = 0L,
                fileTotalBytes = 0L,
                fileStatus = "",
            )
        }
        showToast(tr("Upload canceled", "Đã hủy tải lên"), ToastType.INFO)
    }

    fun resetFileResult(clearSelection: Boolean) {
        if (clearSelection) clearPickedFiles()
        _sendState.update {
            it.copy(
                fileResultCode = "",
                fileResultName = "",
                fileResultExpiresAt = null,
                fileResultIsR2 = false,
                filePassword = "",
                fileOneTime = false,
                fileMaxDownloads = 0,
                fileNote = "",
                fileAttachedText = "",
                r2CustomName = "",
                r2Description = "",
            )
        }
    }

    fun uploadFiles() {
        val st = _sendState.value
        if (st.pickedFiles.isEmpty()) {
            showToast(tr("Please select a file first", "Vui lòng chọn tệp trước"), ToastType.ERROR)
            return
        }
        if (!networkMonitor.isConnectedNow()) {
            showToast(tr("No internet connection", "Không có kết nối mạng"), ToastType.ERROR)
            return
        }
        val customList = _customS3Providers.value
        val selectedCfg = UploadProviders.getConfig(st.selectedProviderId, customList)
        val maxFileSize = st.pickedFiles.maxOf { it.size }
        val totalSize = st.pickedFiles.sumOf { it.size }
        val safeTotal = totalSize.coerceAtLeast(1L)

        // If file exceeds the selected provider's limit (e.g. > 100 MB on sto.care),
        // seamlessly auto-route to the first eligible large-file host (storage.to / Litterbox / Gofile / VikingFile).
        val effectiveProviderId = if (maxFileSize > selectedCfg.maxSizeBytes) {
            val autoHostId = UploadProviders.FALLBACK_PRIORITY.firstOrNull { id ->
                maxFileSize <= UploadProviders.getConfig(id, customList).maxSizeBytes
            }
            if (autoHostId == null) {
                showToast(
                    tr(
                        "File exceeds limit of ${selectedCfg.localizedMaxSize()} for ${selectedCfg.name}",
                        "Tệp vượt quá giới hạn ${selectedCfg.localizedMaxSize()} của ${selectedCfg.name}",
                    ),
                    ToastType.ERROR,
                )
                return
            }
            val autoCfg = UploadProviders.getConfig(autoHostId)
            showToast(
                tr(
                    "File > ${selectedCfg.localizedMaxSize()} (${selectedCfg.name}), routing via ${autoCfg.name}...",
                    "Tệp > ${selectedCfg.localizedMaxSize()} (${selectedCfg.name}), chuyển tuyến qua ${autoCfg.name}...",
                ),
                ToastType.INFO,
            )
            autoHostId
        } else {
            st.selectedProviderId
        }
        val effectiveCfg = UploadProviders.getConfig(effectiveProviderId)
        val effectiveExpire = UploadProviders.normalizeExpire(effectiveProviderId, st.fileExpire)

        val token = UploadCancellationToken()
        fileCancelToken = token
        _sendState.update {
            it.copy(
                fileUploading = true,
                fileProgress = 0,
                fileProgressFraction = 0f,
                fileUploadedBytes = 0L,
                fileTotalBytes = totalSize,
                fileStatus = tr("Preparing upload...", "Đang chuẩn bị tải lên..."),
            )
        }

        viewModelScope.launch {
            try {
                val isMulti = st.pickedFiles.size > 1
                var actualProviderName = effectiveCfg.name
                val uploadedEntries = mutableListOf<JsonObject>()
                val preparedFiles = mutableListOf<com.hefimer.app.data.network.LocalPickedFile>()
                val fileBytes = LongArray(st.pickedFiles.size)
                val e2eeKey = if (st.fileE2ee) com.hefimer.app.data.network.FileE2eeCrypto.generateKeyBase64() else null

                st.pickedFiles.forEachIndexed { idx, originalPicked ->
                    val prepared = if (st.fileCompressImages) {
                        _sendState.update {
                            it.copy(fileStatus = tr("Optimizing ${originalPicked.name}...", "Đang tối ưu ${originalPicked.name}..."))
                        }
                        com.hefimer.app.data.network.ImageOptimizer.optimizeIfBeneficial(getApplication(), originalPicked)
                    } else {
                        originalPicked
                    }
                    preparedFiles.add(prepared)
                    val uploadTarget = if (e2eeKey != null) {
                        _sendState.update {
                            it.copy(fileStatus = tr("Encrypting ${prepared.name} (E2EE)...", "Đang mã hóa ${prepared.name} (E2EE)..."))
                        }
                        com.hefimer.app.data.network.FileE2eeCrypto.encryptToTempFile(getApplication(), prepared, e2eeKey)
                    } else {
                        prepared
                    }
                    try {
                        val res = uploader.uploadWithFallback(
                            primaryProviderId = effectiveProviderId,
                            picked = uploadTarget,
                            expire = effectiveExpire,
                            cancelToken = token,
                            onProgress = { pct ->
                                if (uploadTarget.size <= 0L) {
                                    val approx = (pct / 100f / st.pickedFiles.size + idx.toFloat() / st.pickedFiles.size).coerceIn(0f, 1f)
                                    _sendState.update {
                                        it.copy(
                                            fileProgress = (approx * 100f).toInt().coerceIn(0, 100),
                                            fileProgressFraction = approx,
                                        )
                                    }
                                }
                            },
                            onBytesProgress = { loaded, _ ->
                                fileBytes[idx] = loaded.coerceIn(0L, uploadTarget.size.coerceAtLeast(loaded))
                                val cumLoaded = fileBytes.sum().coerceIn(0L, safeTotal)
                                val frac = (cumLoaded.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
                                val pct = (frac * 100f).toInt().coerceIn(0, 100)
                                _sendState.update {
                                    it.copy(
                                        fileProgress = pct,
                                        fileProgressFraction = frac,
                                        fileUploadedBytes = cumLoaded,
                                        fileTotalBytes = totalSize,
                                    )
                                }
                            },
                            onStatus = { msg ->
                                val prefix = if (isMulti) "[${idx + 1}/${st.pickedFiles.size}] " else ""
                                _sendState.update { it.copy(fileStatus = "$prefix$msg") }
                            },
                            onFallback = { from, to ->
                                fileBytes[idx] = 0L
                                showToast(tr("$from unavailable, switching to $to...", "$from đang bận, chuyển sang $to..."), ToastType.INFO)
                            },
                        )
                        fileBytes[idx] = prepared.size
                        actualProviderName = res.providerName
                        uploadedEntries.add(
                            buildJsonObject {
                                put("fileUrl", JsonPrimitive(res.fileUrl))
                                put("fileName", JsonPrimitive(prepared.name))
                                put("fileSize", JsonPrimitive(prepared.size))
                                put("mimeType", JsonPrimitive(prepared.mimeType))
                                if (e2eeKey != null) {
                                    put("e2eeKey", JsonPrimitive(e2eeKey))
                                    put("e2eeAlgo", JsonPrimitive(com.hefimer.app.data.network.FileE2eeCrypto.ALGO_LABEL))
                                }
                            },
                        )
                    } finally {
                        if (e2eeKey != null) {
                            runCatching { uploadTarget.tempFile?.delete() }
                        }
                        if (prepared !== originalPicked) {
                            runCatching { prepared.tempFile?.delete() }
                        }
                    }
                }

                val effectiveTotalSize = preparedFiles.sumOf { it.size }.coerceAtLeast(1L)
                _sendState.update {
                    it.copy(
                        fileProgress = 100,
                        fileProgressFraction = 1f,
                        fileUploadedBytes = effectiveTotalSize,
                        fileStatus = tr("Generating 5-digit drop code...", "Đang tạo mã Drop 5 chữ số..."),
                    )
                }
                val code = generateUniqueDropCode()
                val expiresAt = System.currentTimeMillis() + parseExpireDurationMs(st.fileExpire)
                val firstFile = preparedFiles.firstOrNull() ?: st.pickedFiles.first()
                val firstUrl = uploadedEntries.first()["fileUrl"]!!.jsonPrimitive.content
                val displayName = if (isMulti) tr("${uploadedEntries.size} files", "${uploadedEntries.size} tệp") else firstFile.name

                val textPayload = if (isMulti) {
                    "__HEFIMER_FILES__${JsonArray(uploadedEntries)}"
                } else {
                    "__HEFIMER_FILE__" + buildJsonObject {
                        put("isDirectFile", JsonPrimitive(true))
                        put("fileName", JsonPrimitive(firstFile.name))
                        put("fileUrl", JsonPrimitive(firstUrl))
                    }.toString()
                }

                val dropJson = buildJsonObject {
                    put("isDirectFile", JsonPrimitive(true))
                    put("fileName", JsonPrimitive(displayName))
                    put("fileUrl", JsonPrimitive(firstUrl))
                    put("mimeType", JsonPrimitive(if (isMulti) "application/octet-stream" else firstFile.mimeType))
                    put("type", JsonPrimitive("file"))
                    put("expire", JsonPrimitive(st.fileExpire))
                    put("text", JsonPrimitive(textPayload))
                    put("expiresAt", JsonPrimitive(expiresAt))
                    put("timestamp", FirebaseRtdbClient.serverTimestamp())
                    if (isMulti) put("files", JsonArray(uploadedEntries))
                    if (st.filePassword.isNotBlank()) put("password", JsonPrimitive(st.filePassword.trim()))
                    if (st.fileNote.isNotBlank()) put("description", JsonPrimitive(st.fileNote.trim()))
                    if (st.fileAttachedText.isNotBlank()) put("attachedText", JsonPrimitive(st.fileAttachedText))
                    if (st.fileOneTime || st.fileMaxDownloads == 1) put("isOneTime", JsonPrimitive(true))
                    if (st.fileMaxDownloads > 1) put("maxDownloads", JsonPrimitive(st.fileMaxDownloads))
                    if (e2eeKey != null) {
                        put("e2eeKey", JsonPrimitive(e2eeKey))
                        put("e2eeAlgo", JsonPrimitive(com.hefimer.app.data.network.FileE2eeCrypto.ALGO_LABEL))
                    }
                }

                rtdb.set("drops/$code", dropJson)
                autoCopyGeneratedCode(code)

                _standardStats.value = storage.recordUploadStats(effectiveTotalSize, false)
                recordHistory(
                    HistoryItem(
                        code = code,
                        type = "file",
                        action = "sent",
                        fileName = displayName,
                        fileSize = effectiveTotalSize,
                        expiresAt = expiresAt,
                        isOneTime = st.fileOneTime || st.fileMaxDownloads == 1,
                    ),
                )
                _sendState.update {
                    it.copy(
                        fileUploading = false,
                        fileProgress = 100,
                        fileProgressFraction = 1f,
                        fileUploadedBytes = totalSize,
                        fileTotalBytes = totalSize,
                        fileStatus = "",
                        fileResultCode = code,
                        fileResultName = displayName,
                        fileResultExpiresAt = expiresAt,
                        fileResultIsR2 = false,
                    )
                }
                showToast(tr("Uploaded via $actualProviderName!", "Đã tải lên qua $actualProviderName!"), ToastType.SUCCESS)
                offerDropToLinkedGroup(
                    DropCreatedOffer(
                        kind = "file",
                        name = displayName,
                        provider = actualProviderName,
                        sizeBytes = totalSize,
                        dropCode = code,
                        expiresAt = expiresAt,
                        payload = dropJson,
                    ),
                )
            } catch (e: Throwable) {
                if (!token.isCancelled() && e.message != "UPLOAD_CANCELED") {
                    showToast(e.message?.take(140) ?: tr("Upload failed", "Tải lên thất bại"), ToastType.ERROR)
                }
                _sendState.update {
                    it.copy(
                        fileUploading = false,
                        fileProgress = 0,
                        fileProgressFraction = 0f,
                        fileUploadedBytes = 0L,
                        fileStatus = "",
                    )
                }
            } finally {
                fileCancelToken = null
            }
        }
    }

    private fun uploadFilesToR2() {
        val st = _sendState.value
        val totalSize = st.pickedFiles.sumOf { it.size }
        val safeTotal = totalSize.coerceAtLeast(1L)
        val token = UploadCancellationToken()
        fileCancelToken = token
        _sendState.update {
            it.copy(
                fileUploading = true,
                fileProgress = 0,
                fileProgressFraction = 0f,
                fileUploadedBytes = 0L,
                fileTotalBytes = totalSize,
                fileStatus = tr("Preparing Secret R2...", "Đang chuẩn bị Secret R2..."),
            )
        }

        viewModelScope.launch {
            try {
                val isMulti = st.pickedFiles.size > 1
                val entries = mutableListOf<JsonObject>()
                val fileBytes = LongArray(st.pickedFiles.size)
                var singleKey = ""
                val singleName = st.r2CustomName.trim().ifBlank { st.pickedFiles.first().name }
                val e2eeKey = if (st.fileE2ee) com.hefimer.app.data.network.FileE2eeCrypto.generateKeyBase64() else null

                st.pickedFiles.forEachIndexed { idx, originalPicked ->
                    val prefix = if (isMulti) "[${idx + 1}/${st.pickedFiles.size}] " else ""
                    val prepared = if (st.fileCompressImages) {
                        _sendState.update {
                            it.copy(fileStatus = "${prefix}${tr("Optimizing ${originalPicked.name}...", "Đang tối ưu ${originalPicked.name}...")}")
                        }
                        com.hefimer.app.data.network.ImageOptimizer.optimizeIfBeneficial(getApplication(), originalPicked)
                    } else {
                        originalPicked
                    }
                    val targetName = if (!isMulti) {
                        if (st.r2CustomName.isNotBlank()) singleName else prepared.name
                    } else prepared.name
                    val uploadTarget = if (e2eeKey != null) {
                        _sendState.update {
                            it.copy(fileStatus = "${prefix}${tr("Encrypting ${prepared.name} (E2EE)...", "Đang mã hóa ${prepared.name} (E2EE)...")}")
                        }
                        com.hefimer.app.data.network.FileE2eeCrypto.encryptToTempFile(getApplication(), prepared, e2eeKey)
                    } else {
                        prepared
                    }
                    _sendState.update {
                        it.copy(fileStatus = "${prefix}${tr("Streaming to Secret R2", "Đang tải lên Secret R2")}: $targetName")
                    }
                    val key = try {
                        r2Service.uploadToR2(
                            picked = uploadTarget,
                            customName = targetName,
                            cancelToken = token,
                            onProgress = { loaded, _, _ ->
                                fileBytes[idx] = loaded.coerceIn(0L, uploadTarget.size.coerceAtLeast(loaded))
                                val cumLoaded = fileBytes.sum().coerceIn(0L, safeTotal)
                                val frac = (cumLoaded.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
                                val pct = (frac * 100f).toInt().coerceIn(0, 100)
                                _sendState.update {
                                    it.copy(
                                        fileProgress = pct,
                                        fileProgressFraction = frac,
                                        fileUploadedBytes = cumLoaded,
                                        fileTotalBytes = totalSize,
                                    )
                                }
                            },
                        )
                    } finally {
                        if (e2eeKey != null) {
                            runCatching { uploadTarget.tempFile?.delete() }
                        }
                        if (prepared !== originalPicked) {
                            runCatching { prepared.tempFile?.delete() }
                        }
                    }
                    fileBytes[idx] = prepared.size
                    if (!isMulti) singleKey = key
                    entries.add(
                        buildJsonObject {
                            put("objectKey", JsonPrimitive(key))
                            put("fileName", JsonPrimitive(targetName))
                            put("fileSize", JsonPrimitive(prepared.size))
                            put("contentType", JsonPrimitive(prepared.mimeType))
                        },
                    )
                }

                _sendState.update {
                    it.copy(
                        fileProgress = 100,
                        fileProgressFraction = 1f,
                        fileUploadedBytes = totalSize,
                        fileStatus = tr("Finalizing Secret R2 drop...", "Đang hoàn tất lưu trữ Secret R2..."),
                    )
                }
                val code = generateUniqueDropCode()
                val expiresAt = System.currentTimeMillis() + parseExpireDurationMs(st.fileExpire)
                val displayName = if (isMulti) tr("${entries.size} files", "${entries.size} tệp") else singleName

                val dropJson = buildJsonObject {
                    put("type", JsonPrimitive("r2_file"))
                    put("fileName", JsonPrimitive(displayName))
                    put("fileSize", JsonPrimitive(totalSize))
                    put("contentType", JsonPrimitive(if (isMulti) "application/octet-stream" else st.pickedFiles.first().mimeType))
                    put("description", JsonPrimitive(st.r2Description.trim()))
                    put("storageProvider", JsonPrimitive("hefimer-r2"))
                    put("isSecretR2", JsonPrimitive(true))
                    put("expiresAt", JsonPrimitive(expiresAt))
                    put("timestamp", FirebaseRtdbClient.serverTimestamp())
                    if (isMulti) put("files", JsonArray(entries)) else put("objectKey", JsonPrimitive(singleKey))
                    if (st.filePassword.isNotBlank()) put("password", JsonPrimitive(st.filePassword.trim()))
                    if (st.fileAttachedText.isNotBlank()) put("attachedText", JsonPrimitive(st.fileAttachedText))
                    if (st.fileOneTime || st.fileMaxDownloads == 1) put("isOneTime", JsonPrimitive(true))
                    if (st.fileMaxDownloads > 1) put("maxDownloads", JsonPrimitive(st.fileMaxDownloads))
                    if (e2eeKey != null) {
                        put("e2eeKey", JsonPrimitive(e2eeKey))
                        put("e2eeAlgo", JsonPrimitive(com.hefimer.app.data.network.FileE2eeCrypto.ALGO_LABEL))
                    }
                }

                rtdb.set("drops/$code", dropJson)
                autoCopyGeneratedCode(code)
                _r2Stats.value = storage.recordUploadStats(totalSize, true)
                recordHistory(
                    HistoryItem(
                        code = code,
                        type = "r2_file",
                        action = "sent",
                        fileName = displayName,
                        fileSize = totalSize,
                        isR2 = true,
                        expiresAt = expiresAt,
                        isOneTime = st.fileOneTime || st.fileMaxDownloads == 1,
                    ),
                )
                _sendState.update {
                    it.copy(
                        fileUploading = false,
                        fileProgress = 100,
                        fileProgressFraction = 1f,
                        fileUploadedBytes = totalSize,
                        fileTotalBytes = totalSize,
                        fileStatus = "",
                        fileResultCode = code,
                        fileResultName = displayName,
                        fileResultExpiresAt = expiresAt,
                        fileResultIsR2 = true,
                    )
                }
                showToast(tr("Uploaded to Secret Cloudflare R2!", "Đã tải lên Secret Cloudflare R2!"), ToastType.SUCCESS)
                offerDropToLinkedGroup(
                    DropCreatedOffer(
                        kind = "file",
                        name = displayName,
                        provider = "Secret Cloudflare R2",
                        sizeBytes = totalSize,
                        dropCode = code,
                        expiresAt = expiresAt,
                        payload = dropJson,
                    ),
                )
            } catch (e: Throwable) {
                if (!token.isCancelled() && e.message != "UPLOAD_CANCELED") {
                    showToast(e.message?.take(140) ?: tr("Secret R2 upload failed", "Tải lên Secret R2 thất bại"), ToastType.ERROR)
                }
                _sendState.update {
                    it.copy(
                        fileUploading = false,
                        fileProgress = 0,
                        fileProgressFraction = 0f,
                        fileUploadedBytes = 0L,
                        fileStatus = "",
                    )
                }
            } finally {
                fileCancelToken = null
            }
        }
    }

    fun setTextContent(value: String) = _sendState.update { it.copy(textContent = value) }
    fun setManualLangId(id: String?) = _sendState.update { it.copy(manualLangId = id) }
    fun setTextExpire(value: String) = _sendState.update { it.copy(textExpire = value) }
    fun setTextPassword(value: String) = _sendState.update { it.copy(textPassword = value) }
    fun toggleTextOneTime() = _sendState.update { it.copy(textOneTime = !it.textOneTime) }

    fun resetTextResult(clearContent: Boolean) {
        _sendState.update {
            it.copy(
                textContent = if (clearContent) "" else it.textContent,
                textResultCode = "",
                textResultExpiresAt = null,
                textPassword = "",
                textOneTime = false,
            )
        }
    }

    fun generateTextDrop() {
        val st = _sendState.value
        if (st.textContent.isBlank()) {
            showToast(tr("Please enter some text or code", "Vui lòng nhập văn bản hoặc mã nguồn"), ToastType.ERROR)
            return
        }
        if (!networkMonitor.isConnectedNow()) {
            showToast(tr("No internet connection", "Không có kết nối mạng"), ToastType.ERROR)
            return
        }
        _sendState.update { it.copy(textLoading = true) }
        viewModelScope.launch {
            try {
                val code = generateUniqueDropCode()
                val expiresAt = System.currentTimeMillis() + parseExpireDurationMs(st.textExpire)
                val dropJson = buildJsonObject {
                    put("text", JsonPrimitive(st.textContent))
                    put("type", JsonPrimitive("text"))
                    put("expire", JsonPrimitive(st.textExpire))
                    put("expiresAt", JsonPrimitive(expiresAt))
                    put("timestamp", FirebaseRtdbClient.serverTimestamp())
                    if (st.textPassword.isNotBlank()) put("password", JsonPrimitive(st.textPassword.trim()))
                    if (st.textNote.isNotBlank()) put("description", JsonPrimitive(st.textNote.trim()))
                    if (st.textSpoilerMode) put("spoilerMode", JsonPrimitive(true))
                    if (st.textOneTime || st.textMaxDownloads == 1) put("isOneTime", JsonPrimitive(true))
                    if (st.textMaxDownloads > 1) put("maxDownloads", JsonPrimitive(st.textMaxDownloads))
                }
                rtdb.set("drops/$code", dropJson)
                autoCopyGeneratedCode(code)

                recordHistory(
                    HistoryItem(
                        code = code,
                        type = "text",
                        action = "sent",
                        fileName = st.textNote.trim().ifBlank { null },
                        expiresAt = expiresAt,
                        isOneTime = st.textOneTime || st.textMaxDownloads == 1,
                    ),
                )
                _sendState.update {
                    it.copy(textLoading = false, textResultCode = code, textResultExpiresAt = expiresAt)
                }
                showToast(tr("Drop code $code generated!", "Đã tạo mã Drop $code!"), ToastType.SUCCESS)

                val lang = st.manualLangId?.let { id ->
                    CodeHighlighter.SUPPORTED_LANGUAGES.firstOrNull { it.id == id }
                } ?: CodeHighlighter.detectLanguage(st.textContent)
                offerDropToLinkedGroup(
                    DropCreatedOffer(
                        kind = "text",
                        name = if (lang.id == "text") tr("Shared text", "Văn bản chia sẻ") else tr("${lang.localizedLabel()} snippet", "Đoạn mã ${lang.localizedLabel()}"),
                        provider = "Hefimer",
                        sizeBytes = st.textContent.toByteArray().size.toLong(),
                        dropCode = code,
                        expiresAt = expiresAt,
                        payload = dropJson,
                    ),
                )
            } catch (e: Throwable) {
                _sendState.update { it.copy(textLoading = false) }
                showToast(e.message ?: tr("Failed to generate code", "Tạo mã thất bại"), ToastType.ERROR)
            }
        }
    }

    private suspend fun generateUniqueDropCode(): String {
        repeat(6) {
            val candidate = random5Digit()
            val existing = rtdb.get("drops/$candidate")
            if (existing == null) return candidate
        }
        throw IllegalStateException(
            tr(
                "Could not generate a unique 5-digit code",
                "Không thể tạo mã 5 chữ số duy nhất",
            ),
        )
    }
    // endregion

    // region RECEIVE TAB
    fun setReceiveCode(value: String) {
        val cleaned = value.filter { it.isDigit() }.take(5)
        _receiveState.update { it.copy(code = cleaned) }
    }

    fun resetReceive() {
        _receiveState.update { ReceiveUiState() }
    }

    fun dismissReceivePasswordPrompt() {
        _receiveState.update { it.copy(passwordPromptOpen = false, pendingDrop = null) }
    }

    fun unlockReceiveWithPassword(inputPassword: String) {
        val pending = _receiveState.value.pendingDrop ?: return
        if (inputPassword != pending.password) {
            showToast(tr("Incorrect password", "Sai mật khẩu"), ToastType.ERROR)
            return
        }
        finalizeReceivedDrop(pending)
    }

    fun retrieveDrop(codeOverride: String? = null) {
        val targetCode = (codeOverride ?: _receiveState.value.code).filter { it.isDigit() }.take(5)
        if (targetCode.length != 5) {
            showToast(tr("Please enter exactly 5 digits", "Vui lòng nhập đủ 5 chữ số"), ToastType.ERROR)
            return
        }
        if (!networkMonitor.isConnectedNow()) {
            showToast(tr("No internet connection", "Không có kết nối mạng"), ToastType.ERROR)
            return
        }
        _receiveState.update { it.copy(code = targetCode, loading = true) }

        viewModelScope.launch {
            try {
                val raw = rtdb.get("drops/$targetCode") as? JsonObject
                if (raw == null) {
                    if (!tryRouteUniversalCode(targetCode)) {
                        _receiveState.update { it.copy(loading = false) }
                        showToast(tr("Code not found", "Không tìm thấy mã"), ToastType.ERROR)
                    }
                    return@launch
                }
                val parsed = normalizeDropItem(targetCode, raw)
                if (parsed.expiresAt > 0L && parsed.expiresAt < System.currentTimeMillis()) {
                    _receiveState.update { it.copy(loading = false) }
                    showToast(tr("Code has expired", "Mã đã hết hạn"), ToastType.ERROR)
                    return@launch
                }
                if (!parsed.password.isNullOrBlank()) {
                    _receiveState.update {
                        it.copy(loading = false, passwordPromptOpen = true, pendingDrop = parsed)
                    }
                    return@launch
                }
                finalizeReceivedDrop(parsed)
            } catch (e: Throwable) {
                _receiveState.update { it.copy(loading = false) }
                showToast(e.message ?: tr("Failed to retrieve drop", "Không thể nhận dữ liệu"), ToastType.ERROR)
            }
        }
    }

    private suspend fun tryRouteUniversalCode(targetCode: String): Boolean {
        val (pollObj, spaceObj, chatObj, linkObj) = coroutineScope {
            val pollDef = async { runCatching { rtdb.get("polls/$targetCode") as? JsonObject }.getOrNull() }
            val spaceDef = async { runCatching { rtdb.get("spaces/$targetCode") as? JsonObject }.getOrNull() }
            val chatDef = async { runCatching { rtdb.get("chats/$targetCode") as? JsonObject }.getOrNull() }
            val linkDef = async { runCatching { rtdb.get("link_codes/$targetCode") as? JsonObject }.getOrNull() }
            listOf(pollDef.await(), spaceDef.await(), chatDef.await(), linkDef.await())
        }
        return when {
            pollObj != null -> {
                _receiveState.update { it.copy(loading = false) }
                _pollState.update { it.copy(lobbyMode = "join", joinCode = targetCode, needsPassword = false, joinPassword = "") }
                selectTab(MainTab.EXPLORE)
                joinPoll(codeOverride = targetCode)
                true
            }
            spaceObj != null -> {
                _receiveState.update { it.copy(loading = false) }
                _spaceState.update { it.copy(lobbyMode = "join", joinCode = targetCode, joinRequiresPassword = false, joinPassword = "") }
                selectTab(MainTab.EXPLORE)
                openOverlay(AppOverlay.SpaceHub)
                joinSpace(codeOverride = targetCode)
                true
            }
            chatObj != null -> {
                _receiveState.update { it.copy(loading = false) }
                _roomsState.update { it.copy(section = "chat", chatLobbyMode = "join", chatJoinCode = targetCode) }
                selectTab(MainTab.EXPLORE)
                openOverlay(AppOverlay.RoomsHub)
                joinChatRoom(codeOverride = targetCode)
                true
            }
            linkObj != null -> {
                _receiveState.update { it.copy(loading = false) }
                _linkState.update { it.copy(pairToken = targetCode, setupMode = "join", showPairModal = false) }
                selectTab(MainTab.LINK)
                val existingGroup = _linkState.value.sync.group
                if (existingGroup != null) {
                    requestConfirm(
                        title = tr("Switch Link Group?", "Chuyển sang nhóm ghép nối mới?"),
                        message = tr(
                            "This device is currently in \"${existingGroup.name}\". Leave it and pair with code $targetCode?",
                            "Thiết bị đang nằm trong nhóm \"${existingGroup.name}\". Rời nhóm hiện tại để ghép nối với mã $targetCode?",
                        ),
                        confirmLabel = tr("Switch & Pair", "Chuyển & Ghép nối"),
                        isDestructive = false,
                        onConfirm = { joinLinkGroup(overrideToken = targetCode, leaveCurrentFirst = true) },
                    )
                } else {
                    joinLinkGroup(overrideToken = targetCode)
                }
                true
            }
            else -> false
        }
    }

    private fun finalizeReceivedDrop(drop: DropItem) {
        _receiveState.update {
            it.copy(loading = false, passwordPromptOpen = false, pendingDrop = null, result = drop)
        }
        recordHistory(
            HistoryItem(
                code = drop.code,
                type = drop.type.ifBlank { "text" },
                action = "received",
                fileName = drop.fileName,
                isR2 = drop.isR2Drop,
            ),
        )
        showToast(tr("Drop retrieved!", "Đã nhận dữ liệu!"), ToastType.SUCCESS)

        // Notify Hefimer Link if this drop matched an incoming transfer
        markLinkedTransferReceived(drop.code)

        // Perform one-time / maxDownloads self-destruct cleanup matching web ReceiveResult
        val nextCount = drop.downloadCount + 1
        val reachedLimit = drop.isOneTime || (drop.maxDownloads > 0 && nextCount >= drop.maxDownloads)
        if (reachedLimit) {
            viewModelScope.launch {
                runCatching {
                    drop.objectKey?.takeIf { it.isNotBlank() }?.let { r2Service.deleteObject(it) }
                    drop.files?.forEach { f ->
                        if (f.objectKey.isNotBlank()) r2Service.deleteObject(f.objectKey)
                    }
                    rtdb.remove("drops/${drop.code}")
                    showToast(
                        if (drop.maxDownloads > 1) {
                            tr("Final view (${drop.maxDownloads}/${drop.maxDownloads}) — drop self-destructed", "Lượt cuối (${drop.maxDownloads}/${drop.maxDownloads}) — dữ liệu đã tự hủy")
                        } else {
                            tr("This drop self-destructed after viewing", "Dữ liệu này đã tự hủy sau khi xem")
                        },
                        ToastType.INFO,
                    )
                }
            }
        } else {
            viewModelScope.launch {
                runCatching { rtdb.incrementInt("drops/${drop.code}/downloadCount", 1) }
            }
        }
    }

    private fun normalizeDropItem(code: String, raw: JsonObject): DropItem {
        var item = runCatching {
            json.decodeFromJsonElement(DropItem.serializer(), raw)
        }.getOrDefault(DropItem()).copy(code = code)

        val textVal = item.text
        if (!textVal.isNullOrBlank() && textVal.startsWith("__HEFIMER_FILE__")) {
            runCatching {
                val obj = json.parseToJsonElement(textVal.removePrefix("__HEFIMER_FILE__")).jsonObject
                if (obj["isDirectFile"]?.jsonPrimitive?.booleanOrNull == true) {
                    item = item.copy(
                        type = "file",
                        fileName = obj["fileName"]?.jsonPrimitive?.contentOrNull ?: item.fileName,
                        fileUrl = obj["fileUrl"]?.jsonPrimitive?.contentOrNull ?: item.fileUrl,
                        objectKey = obj["objectKey"]?.jsonPrimitive?.contentOrNull ?: item.objectKey,
                        fileSize = obj["fileSize"]?.jsonPrimitive?.longOrNull ?: item.fileSize,
                        isSecretR2 = obj["isSecretR2"]?.jsonPrimitive?.booleanOrNull ?: item.isSecretR2,
                        text = null,
                    )
                }
            }
        } else if (!textVal.isNullOrBlank() && textVal.startsWith("__HEFIMER_FILES__")) {
            runCatching {
                val arr = json.parseToJsonElement(textVal.removePrefix("__HEFIMER_FILES__")).jsonArray
                val list = arr.map { json.decodeFromJsonElement(DropFileEntry.serializer(), it) }
                item = item.copy(files = list, text = null)
            }
        }
        return item
    }

    suspend fun resolveR2PreviewUrl(objectKey: String): String? {
        if (objectKey.isBlank()) return null
        return runCatching { r2Service.getDownloadUrl(objectKey) }.getOrNull()
    }

    fun cancelActiveDownload() {
        activeDownloadToken?.cancel()
        activeDownloadToken = null
        _downloadState.value = null
        showToast(tr("Download canceled", "Đã hủy tải xuống"), ToastType.INFO)
    }

    private fun entryDownloadKey(entry: DropFileEntry): String =
        entry.objectKey.ifBlank { entry.resolvedUrl }

    fun downloadDropFile(entry: DropFileEntry) {
        if (_confirmRedownload.value) {
            val prev = storage.findDownloadedFile(entryDownloadKey(entry), entry.resolvedName, entry.resolvedSize)
            if (prev != null) {
                _pendingRedownload.value = PendingRedownloadPrompt(files = listOf(entry), matchedRecord = prev)
                return
            }
        }
        viewModelScope.launch {
            downloadSingleDropEntry(entry)
        }
    }

    private suspend fun downloadSingleDropEntry(entry: DropFileEntry) {
        val token = DownloadCancellationToken()
        activeDownloadToken = token
        val knownSize = entry.resolvedSize.takeIf { it > 0L } ?: -1L
        _downloadState.value = DownloadProgressState(
            fileName = entry.resolvedName,
            loadedBytes = 0L,
            totalBytes = knownSize,
            percent = 0,
        )
        try {
            val outcome = if (entry.objectKey.isNotBlank()) {
                val url = r2Service.getDownloadUrl(entry.objectKey)
                val activeDropE2eeKey = entry.e2eeKey?.takeIf { it.isNotBlank() }
                    ?: _receiveState.value.result?.e2eeKey?.takeIf { it.isNotBlank() }
                DownloadHelper.streamDirectUrlToDownloads(
                    context = getApplication(),
                    url = url,
                    fileName = entry.resolvedName,
                    cancelToken = token,
                    e2eeKey = activeDropE2eeKey,
                    onProgress = { loaded, total, pct ->
                        val effectiveTotal = if (total > 0L) total else knownSize
                        val effectivePct = if (effectiveTotal > 0L) {
                            ((loaded * 100L) / effectiveTotal).toInt().coerceIn(0, 100)
                        } else {
                            pct
                        }
                        _downloadState.value = DownloadProgressState(
                            fileName = entry.resolvedName,
                            loadedBytes = loaded,
                            totalBytes = effectiveTotal,
                            percent = effectivePct,
                        )
                    },
                )
            } else {
                val url = entry.resolvedUrl
                if (!url.startsWith("http", ignoreCase = true)) {
                    showToast(tr("Invalid or missing file link", "Liên kết tệp không hợp lệ hoặc bị thiếu"), ToastType.ERROR)
                    return
                }
                val activeDropE2eeKey = entry.e2eeKey?.takeIf { it.isNotBlank() }
                    ?: _receiveState.value.result?.e2eeKey?.takeIf { it.isNotBlank() }
                DownloadHelper.downloadFile(
                    context = getApplication(),
                    url = url,
                    fileName = entry.resolvedName,
                    cancelToken = token,
                    e2eeKey = activeDropE2eeKey,
                    onProgress = { loaded, total, pct ->
                        val effectiveTotal = if (total > 0L) total else knownSize
                        val effectivePct = if (effectiveTotal > 0L) {
                            ((loaded * 100L) / effectiveTotal).toInt().coerceIn(0, 100)
                        } else {
                            pct
                        }
                        _downloadState.value = DownloadProgressState(
                            fileName = entry.resolvedName,
                            loadedBytes = loaded,
                            totalBytes = effectiveTotal,
                            percent = effectivePct,
                        )
                    },
                )
            }

            if (outcome.mode == "tab") {
                showToast(tr("Opening in browser...", "Đang mở trong trình duyệt..."), ToastType.SUCCESS)
            } else {
                storage.recordDownloadedFile(
                    DownloadedFileRecord(
                        key = entryDownloadKey(entry),
                        fileName = outcome.fileName.ifBlank { entry.resolvedName },
                        fileSize = outcome.sizeBytes.takeIf { it > 0L } ?: entry.resolvedSize,
                        mimeType = outcome.mimeType,
                        savedUri = outcome.savedUri?.toString().orEmpty(),
                    ),
                )
                showToast(
                    tr("Saved ${outcome.fileName.ifBlank { entry.resolvedName }} to Downloads", "Đã lưu ${outcome.fileName.ifBlank { entry.resolvedName }} vào Tải xuống"),
                    ToastType.SUCCESS,
                )
                notifyFileSaved(outcome)
            }
        } catch (e: Throwable) {
            if (!token.isCancelled() && e.message != "DOWNLOAD_CANCELED") {
                showToast(e.message?.take(140) ?: tr("Download failed", "Tải xuống thất bại"), ToastType.ERROR)
            }
        } finally {
            if (activeDownloadToken === token) {
                activeDownloadToken = null
                _downloadState.value = null
            }
        }
    }

    fun downloadAllDropFiles(files: List<DropFileEntry>) {
        if (files.isEmpty()) return
        if (_confirmRedownload.value) {
            val prev = files.firstNotNullOfOrNull { entry ->
                storage.findDownloadedFile(entryDownloadKey(entry), entry.resolvedName, entry.resolvedSize)
            }
            if (prev != null) {
                _pendingRedownload.value = PendingRedownloadPrompt(files = files, matchedRecord = prev)
                return
            }
        }
        viewModelScope.launch {
            showToast(tr("Downloading ${files.size} files...", "Đang tải ${files.size} tệp..."), ToastType.INFO)
            files.forEachIndexed { idx, entry ->
                downloadSingleDropEntry(entry)
                if (idx < files.lastIndex) delay(250L)
            }
        }
    }
    // endregion

    // region SPACE (Collaborative Live Canvas)
    fun setSpaceUserName(name: String) {
        storage.setUserName(name)
        _spaceState.update { it.copy(userName = name) }
        _roomsState.update { it.copy(userName = name) }
    }

    fun setSpaceLobbyMode(mode: String) = _spaceState.update { it.copy(lobbyMode = mode) }
    fun setSpaceJoinCode(code: String) = _spaceState.update {
        it.copy(joinCode = code.filter { c -> c.isDigit() }.take(5), joinRequiresPassword = false, joinPassword = "")
    }
    fun setSpaceJoinPassword(pw: String) = _spaceState.update { it.copy(joinPassword = pw) }
    fun setSpaceCreateTitle(t: String) = _spaceState.update { it.copy(createTitle = t) }
    fun setSpaceCreateExpire(e: String) = _spaceState.update { it.copy(createExpire = e) }
    fun setSpaceCreatePassword(pw: String) = _spaceState.update { it.copy(createPassword = pw) }

    fun setSpaceCreateCode(raw: String) {
        val clean = raw.filter { it.isDigit() }.take(5)
        _spaceState.update { it.copy(createCode = clean) }
        checkSpaceCodeAvailability(clean)
    }

    fun randomizeSpaceCode() = setSpaceCreateCode(random5Digit())

    fun selectSpaceProvider(id: String) {
        storage.setSpaceProvider(id)
        _spaceState.update { it.copy(selectedProviderId = id) }
    }

    private fun checkSpaceCodeAvailability(code: String) {
        codeCheckJob?.cancel()
        if (code.length != 5) {
            _spaceState.update { it.copy(createCodeStatus = "idle") }
            return
        }
        codeCheckJob = viewModelScope.launch {
            delay(280L)
            _spaceState.update { it.copy(createCodeStatus = "checking") }
            val existing = runCatching { rtdb.get("spaces/$code") as? JsonObject }.getOrNull()
            val status = if (existing != null) {
                val exp = existing["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L
                if (exp in 1 until System.currentTimeMillis()) "available" else "taken"
            } else {
                "available"
            }
            _spaceState.update { it.copy(createCodeStatus = status) }
        }
    }

    fun createSpace() {
        val st = _spaceState.value
        val name = st.userName.trim()
        val title = st.createTitle.trim()
        if (name.isBlank()) { showToast(tr("Please enter your display name", "Vui lòng nhập tên hiển thị của bạn"), ToastType.ERROR); return }
        if (title.isBlank()) { showToast(tr("Please enter a space title", "Vui lòng nhập tên Space"), ToastType.ERROR); return }
        if (st.createCode.length != 5) { showToast(tr("Code must be 5 digits", "Mã phải gồm 5 chữ số"), ToastType.ERROR); return }
        if (st.createCodeStatus == "taken") { showToast(tr("Space code is already taken", "Mã Space đã có người dùng"), ToastType.ERROR); return }

        _spaceState.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val expiresAt = System.currentTimeMillis() + parseExpireDurationMs(st.createExpire)
                val payload = buildJsonObject {
                    put("createdAt", FirebaseRtdbClient.serverTimestamp())
                    put("creator", JsonPrimitive(name))
                    put("name", JsonPrimitive(title))
                    put("expiresAt", JsonPrimitive(expiresAt))
                    if (st.createPassword.isNotBlank()) put("password", JsonPrimitive(st.createPassword.trim()))
                }
                rtdb.set("spaces/${st.createCode}", payload)
                val recents = storage.saveRecentSpace(st.createCode, title)
                recordHistory(HistoryItem(code = st.createCode, type = "space", action = "created", roomName = title))
                _spaceState.update {
                    it.copy(
                        loading = false,
                        createdCode = st.createCode,
                        createdName = title,
                        createdExpiresAt = expiresAt,
                        recentSpaces = recents,
                    )
                }
                showToast(tr("Space created!", "Đã tạo Space!"), ToastType.SUCCESS)
            } catch (e: Throwable) {
                _spaceState.update { it.copy(loading = false) }
                showToast(e.message ?: tr("Failed to create space", "Tạo Space thất bại"), ToastType.ERROR)
            }
        }
    }

    fun clearSpaceCreatedCard() {
        _spaceState.update { it.copy(createdCode = "", createdName = "", createdExpiresAt = null) }
        randomizeSpaceCode()
    }

    fun enterCreatedSpace() {
        val st = _spaceState.value
        if (st.createdCode.length != 5) return
        val code = st.createdCode
        val name = st.createdName
        val exp = st.createdExpiresAt ?: 0L
        _spaceState.update { it.copy(createdCode = "", createdName = "", createdExpiresAt = null) }
        startSpaceSession(code, name, exp)
    }

    fun joinSpace(codeOverride: String? = null) {
        val st = _spaceState.value
        val name = st.userName.trim().ifBlank { tr("Guest", "Khách") }
        val target = (codeOverride ?: st.joinCode).filter { it.isDigit() }.take(5)
        if (target.length != 5) { showToast(tr("Space code must be 5 digits", "Mã Space phải gồm 5 chữ số"), ToastType.ERROR); return }

        _spaceState.update { it.copy(loading = true, userName = name) }
        storage.setUserName(name)
        viewModelScope.launch {
            try {
                val obj = rtdb.get("spaces/$target") as? JsonObject
                if (obj == null) {
                    _spaceState.update { it.copy(loading = false) }
                    showToast(tr("Space not found", "Không tìm thấy Space"), ToastType.ERROR)
                    return@launch
                }
                val exp = obj["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L
                if (exp in 1 until System.currentTimeMillis()) {
                    _spaceState.update { it.copy(loading = false) }
                    showToast(tr("Space has expired", "Space đã hết hạn"), ToastType.ERROR)
                    return@launch
                }
                val pw = obj["password"]?.jsonPrimitive?.contentOrNull
                if (!pw.isNullOrBlank()) {
                    if (!st.joinRequiresPassword || st.joinPassword.isBlank()) {
                        _spaceState.update { it.copy(loading = false, joinRequiresPassword = true, joinCode = target) }
                        showToast(tr("This space requires a passcode", "Space này yêu cầu mật mã"), ToastType.INFO)
                        return@launch
                    }
                    if (st.joinPassword != pw) {
                        _spaceState.update { it.copy(loading = false) }
                        showToast(tr("Incorrect space passcode", "Sai mật mã Space"), ToastType.ERROR)
                        return@launch
                    }
                }
                val sName = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Space $target"
                val recents = storage.saveRecentSpace(target, sName)
                recordHistory(HistoryItem(code = target, type = "space", action = "joined", roomName = sName))
                _spaceState.update { it.copy(loading = false, recentSpaces = recents, joinRequiresPassword = false, joinPassword = "") }
                startSpaceSession(target, sName, exp)
            } catch (e: Throwable) {
                _spaceState.update { it.copy(loading = false) }
                showToast(e.message ?: tr("Failed to join space", "Không thể tham gia Space"), ToastType.ERROR)
            }
        }
    }

    private fun startSpaceSession(code: String, name: String, expiresAt: Long) {
        spaceObserverJob?.cancel()
        val displayName = _spaceState.value.userName.trim().ifBlank { tr("Guest", "Khách") }
        val userColor = getUserColor(displayName + clientId)

        _spaceState.update {
            it.copy(
                activeSpaceId = code,
                activeSpaceName = name,
                activeExpiresAt = expiresAt,
                items = emptyList(),
                members = emptyList(),
                cursors = emptyList(),
            )
        }
        openOverlay(AppOverlay.SpaceCanvas(code, name))

        spaceObserverJob = viewModelScope.launch {
            runCatching {
                rtdb.set(
                    "spaces/$code/members/$clientId",
                    buildJsonObject {
                        put("name", JsonPrimitive(displayName))
                        put("color", JsonPrimitive(userColor))
                        put("joinedAt", FirebaseRtdbClient.serverTimestamp())
                    },
                )
            }

            rtdb.observe("spaces/$code").collect { elem ->
                val obj = elem as? JsonObject
                if (obj == null) return@collect

                val exp = obj["expiresAt"]?.jsonPrimitive?.longOrNull ?: expiresAt
                val sName = obj["name"]?.jsonPrimitive?.contentOrNull ?: name

                val byId = linkedMapOf<String, SpaceItem>()
                (obj["files"] as? JsonObject)?.forEach { (id, v) ->
                    val vo = v as? JsonObject ?: return@forEach
                    byId[id] = parseLegacySpaceFile(id, vo)
                }
                (obj["items"] as? JsonObject)?.forEach { (id, v) ->
                    val vo = v as? JsonObject ?: return@forEach
                    byId[id] = parseSpaceItem(id, vo)
                }

                val membersList = (obj["members"] as? JsonObject)?.mapNotNull { (id, v) ->
                    val vo = v as? JsonObject ?: return@mapNotNull null
                    SpaceMember(
                        id = id,
                        name = vo["name"]?.jsonPrimitive?.contentOrNull ?: tr("Guest", "Khách"),
                        color = vo["color"]?.jsonPrimitive?.contentOrNull ?: getUserColor(id),
                        joinedAt = vo["joinedAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                    )
                }.orEmpty()

                val now = System.currentTimeMillis()
                val cursorsList = (obj["cursors"] as? JsonObject)?.mapNotNull { (id, v) ->
                    if (id == clientId) return@mapNotNull null
                    val vo = v as? JsonObject ?: return@mapNotNull null
                    val updated = vo["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L
                    if (now - updated > 20_000L) return@mapNotNull null
                    SpaceCursor(
                        id = id,
                        name = vo["name"]?.jsonPrimitive?.contentOrNull ?: tr("Guest", "Khách"),
                        color = vo["color"]?.jsonPrimitive?.contentOrNull ?: getUserColor(id),
                        x = vo["x"]?.jsonPrimitive?.floatOrNull ?: 0f,
                        y = vo["y"]?.jsonPrimitive?.floatOrNull ?: 0f,
                        updatedAt = updated,
                    )
                }.orEmpty()

                _spaceState.update {
                    it.copy(
                        activeSpaceName = sName,
                        activeExpiresAt = exp,
                        items = byId.values.sortedBy { item -> item.zIndex },
                        members = membersList,
                        cursors = cursorsList,
                    )
                }
            }
        }
    }

    fun leaveSpace() {
        val code = _spaceState.value.activeSpaceId
        spaceObserverJob?.cancel()
        spaceObserverJob = null
        if (code.isNotBlank()) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { rtdb.remove("spaces/$code/members/$clientId") }
                runCatching { rtdb.remove("spaces/$code/cursors/$clientId") }
            }
        }
        _spaceState.update {
            it.copy(activeSpaceId = "", items = emptyList(), members = emptyList(), cursors = emptyList())
        }
    }

    fun spaceAddItem(kind: String, name: String, content: String?, url: String?, noteColor: String, x: Float, y: Float) {
        val code = _spaceState.value.activeSpaceId
        if (code.isBlank()) return
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val nextZ = (_spaceState.value.items.maxOfOrNull { it.zIndex } ?: 1) + 1
        val author = _spaceState.value.userName.trim().ifBlank { tr("Guest", "Khách") }
        val payload = buildJsonObject {
            put("kind", JsonPrimitive(kind))
            put("name", JsonPrimitive(name.ifBlank { if (kind == "note") tr("Sticky Note", "Ghi chú") else tr("Untitled", "Không tiêu đề") }))
            content?.let { put("content", JsonPrimitive(it)) }
            url?.let { put("url", JsonPrimitive(it)) }
            if (kind == "note") put("noteColor", JsonPrimitive(noteColor))
            put("uploadedBy", JsonPrimitive(author))
            put("timestamp", JsonPrimitive(System.currentTimeMillis()))
            put("x", JsonPrimitive(x))
            put("y", JsonPrimitive(y))
            put("zIndex", JsonPrimitive(nextZ))
        }
        viewModelScope.launch {
            runCatching { rtdb.set("spaces/$code/items/$id", payload) }
                .onSuccess { showToast(tr("Placed on canvas", "Đã đặt lên bảng"), ToastType.SUCCESS) }
                .onFailure { showToast(tr("Failed to add item", "Không thể thêm mục"), ToastType.ERROR) }
        }
    }

    fun spaceUpdateItem(item: SpaceItem, name: String, content: String?, url: String?, noteColor: String) {
        val code = _spaceState.value.activeSpaceId
        if (code.isBlank()) return
        val patch = buildJsonObject {
            put("name", JsonPrimitive(name))
            content?.let { put("content", JsonPrimitive(it)) }
            url?.let { put("url", JsonPrimitive(it)) }
            if (item.kind == "note") put("noteColor", JsonPrimitive(noteColor))
        }
        viewModelScope.launch {
            runCatching { rtdb.update("spaces/$code/${item.sourceNode}/${item.id}", patch) }
                .onSuccess { showToast(tr("Updated item", "Đã cập nhật"), ToastType.SUCCESS) }
        }
    }

    fun spaceMoveItem(item: SpaceItem, x: Float, y: Float, zIndex: Int? = null) {
        val code = _spaceState.value.activeSpaceId
        if (code.isBlank()) return
        // Optimistic local update for buttery 120Hz responsiveness
        _spaceState.update { st ->
            st.copy(
                items = st.items.map {
                    if (it.id == item.id) it.copy(x = x, y = y, zIndex = zIndex ?: it.zIndex) else it
                },
            )
        }
        val patch = buildJsonObject {
            put("x", JsonPrimitive(x))
            put("y", JsonPrimitive(y))
            zIndex?.let { put("zIndex", JsonPrimitive(it)) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { rtdb.update("spaces/$code/${item.sourceNode}/${item.id}", patch) }
        }
    }

    fun spaceDeleteItem(item: SpaceItem) {
        val code = _spaceState.value.activeSpaceId
        if (code.isBlank()) return
        viewModelScope.launch {
            runCatching { rtdb.remove("spaces/$code/${item.sourceNode}/${item.id}") }
                .onSuccess { showToast(tr("Removed from space", "Đã xóa khỏi Space"), ToastType.SUCCESS) }
        }
    }

    fun spaceAutoArrange() {
        val st = _spaceState.value
        val code = st.activeSpaceId
        if (code.isBlank() || st.items.isEmpty()) return
        val kindOrder = mapOf("file" to 0, "note" to 1, "link" to 2, "code" to 3)
        val sorted = st.items.sortedWith(compareBy({ kindOrder[it.kind] ?: 9 }, { it.timestamp }))
        val cols = kotlin.math.ceil(kotlin.math.sqrt(sorted.size.toDouble())).toInt().coerceIn(1, 3)
        val patchMap = mutableMapOf<String, JsonElement>()
        var y = 100f
        sorted.chunked(cols).forEach { row ->
            row.forEachIndexed { colIdx, item ->
                val x = 64f + colIdx * 280f
                patchMap["spaces/$code/${item.sourceNode}/${item.id}/x"] = JsonPrimitive(x)
                patchMap["spaces/$code/${item.sourceNode}/${item.id}/y"] = JsonPrimitive(y)
            }
            y += 230f
        }
        viewModelScope.launch {
            runCatching { rtdb.update("", JsonObject(patchMap)) }
                .onSuccess { showToast(tr("Canvas auto-arranged", "Đã tự động sắp xếp bảng"), ToastType.SUCCESS) }
        }
    }

    fun spaceUploadFiles(uris: List<Uri>, startX: Float, startY: Float) {
        val st = _spaceState.value
        val code = st.activeSpaceId
        if (code.isBlank() || uris.isEmpty()) return
        val pickedList = uris.map { uploader.resolvePickedFile(it) }
        val token = UploadCancellationToken()
        spaceCancelToken = token
        val provName = UploadProviders.getConfig(st.selectedProviderId).name
        val tasks = pickedList.mapIndexed { i, f ->
            SpaceUploadTask(
                "up_${System.currentTimeMillis()}_$i",
                f.name,
                0,
                if (i == 0) tr("Starting...", "Đang bắt đầu...") else tr("Queued...", "Đang chờ..."),
                provName,
            )
        }
        _spaceState.update { it.copy(uploadTasks = it.uploadTasks + tasks) }

        viewModelScope.launch {
            pickedList.forEachIndexed { idx, picked ->
                if (token.isCancelled()) return@forEachIndexed
                val taskId = tasks[idx].id
                fun patchTask(fn: (SpaceUploadTask) -> SpaceUploadTask) {
                    _spaceState.update { s -> s.copy(uploadTasks = s.uploadTasks.map { if (it.id == taskId) fn(it) else it }) }
                }
                try {
                    val res = uploader.uploadWithFallback(
                        primaryProviderId = _spaceState.value.selectedProviderId,
                        picked = picked,
                        expire = "24h",
                        cancelToken = token,
                        onProgress = { pct -> patchTask { it.copy(progress = pct) } },
                        onStatus = { msg -> patchTask { it.copy(status = msg) } },
                        onFallback = { from, to ->
                            patchTask { it.copy(providerName = to, status = tr("Switching to $to...", "Đang chuyển sang $to...")) }
                            showToast(tr("$from unavailable, switching to $to", "$from đang bận, chuyển sang $to"), ToastType.INFO)
                        },
                    )
                    val itemId = UUID.randomUUID().toString().replace("-", "").take(12)
                    val nextZ = (_spaceState.value.items.maxOfOrNull { it.zIndex } ?: 1) + 1 + idx
                    val payload = buildJsonObject {
                        put("kind", JsonPrimitive("file"))
                        put("name", JsonPrimitive(picked.name))
                        put("size", JsonPrimitive(picked.size))
                        put("mimeType", JsonPrimitive(picked.mimeType))
                        put("url", JsonPrimitive(res.fileUrl))
                        put("providerName", JsonPrimitive(res.providerName))
                        put("uploadedBy", JsonPrimitive(_spaceState.value.userName.ifBlank { tr("Guest", "Khách") }))
                        put("timestamp", JsonPrimitive(System.currentTimeMillis()))
                        put("x", JsonPrimitive(startX + idx * 32f))
                        put("y", JsonPrimitive(startY + idx * 32f))
                        put("zIndex", JsonPrimitive(nextZ))
                    }
                    rtdb.set("spaces/$code/items/$itemId", payload)
                    showToast(tr("Uploaded ${picked.name} via ${res.providerName}", "Đã tải ${picked.name} qua ${res.providerName}"), ToastType.SUCCESS)
                } catch (e: Throwable) {
                    if (!token.isCancelled() && e.message != "UPLOAD_CANCELED") {
                        showToast(e.message ?: tr("Upload failed", "Tải lên thất bại"), ToastType.ERROR)
                    }
                } finally {
                    _spaceState.update { s -> s.copy(uploadTasks = s.uploadTasks.filterNot { it.id == taskId }) }
                }
            }
        }
    }

    fun cancelSpaceUpload() {
        spaceCancelToken?.cancel()
        spaceCancelToken = null
        _spaceState.update { it.copy(uploadTasks = emptyList()) }
    }

    private fun parseLegacySpaceFile(id: String, raw: JsonObject): SpaceItem = SpaceItem(
        id = id,
        kind = "file",
        name = raw["name"]?.jsonPrimitive?.contentOrNull ?: tr("Untitled file", "Tệp không tên"),
        x = raw["x"]?.jsonPrimitive?.floatOrNull ?: 100f,
        y = raw["y"]?.jsonPrimitive?.floatOrNull ?: 100f,
        zIndex = raw["zIndex"]?.jsonPrimitive?.intOrNull ?: 1,
        uploadedBy = raw["uploadedBy"]?.jsonPrimitive?.contentOrNull ?: tr("Anonymous", "Ẩn danh"),
        timestamp = raw["timestamp"]?.jsonPrimitive?.longOrNull ?: 0L,
        sourceNode = "files",
        url = raw["url"]?.jsonPrimitive?.contentOrNull,
        size = raw["size"]?.jsonPrimitive?.longOrNull ?: 0L,
        mimeType = raw["type"]?.jsonPrimitive?.contentOrNull ?: raw["mimeType"]?.jsonPrimitive?.contentOrNull,
        providerName = raw["providerName"]?.jsonPrimitive?.contentOrNull,
    )

    private fun parseSpaceItem(id: String, raw: JsonObject): SpaceItem {
        val kind = raw["kind"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it in setOf("file", "note", "link", "code") } ?: "file"
        return SpaceItem(
            id = id,
            kind = kind,
            name = raw["name"]?.jsonPrimitive?.contentOrNull
                ?: if (kind == "note") tr("Sticky Note", "Ghi chú") else tr("Untitled", "Không tiêu đề"),
            x = raw["x"]?.jsonPrimitive?.floatOrNull ?: 100f,
            y = raw["y"]?.jsonPrimitive?.floatOrNull ?: 100f,
            zIndex = raw["zIndex"]?.jsonPrimitive?.intOrNull ?: 1,
            uploadedBy = raw["uploadedBy"]?.jsonPrimitive?.contentOrNull ?: tr("Anonymous", "Ẩn danh"),
            timestamp = raw["timestamp"]?.jsonPrimitive?.longOrNull ?: 0L,
            sourceNode = "items",
            url = raw["url"]?.jsonPrimitive?.contentOrNull,
            size = raw["size"]?.jsonPrimitive?.longOrNull,
            mimeType = raw["mimeType"]?.jsonPrimitive?.contentOrNull,
            providerName = raw["providerName"]?.jsonPrimitive?.contentOrNull,
            content = raw["content"]?.jsonPrimitive?.contentOrNull,
            noteColor = raw["noteColor"]?.jsonPrimitive?.contentOrNull ?: "zinc",
            language = raw["language"]?.jsonPrimitive?.contentOrNull,
        )
    }

    private fun getUserColor(seed: String): String {
        val palette = listOf("#34d399", "#38bdf8", "#fbbf24", "#f472b6", "#a78bfa", "#fb7185", "#2dd4bf", "#facc15")
        var h = 0
        for (ch in seed) h = h * 31 + ch.code
        return palette[kotlin.math.abs(h) % palette.size]
    }
    // endregion

    // region ROOMS (Live Chat & Collaborative Whiteboard)
    fun setRoomsSection(section: String) = _roomsState.update { it.copy(section = section) }
    fun setChatLobbyMode(mode: String) = _roomsState.update { it.copy(chatLobbyMode = mode) }
    fun setChatJoinCode(v: String) = _roomsState.update { it.copy(chatJoinCode = v.filter { c -> c.isDigit() }.take(5)) }
    fun setChatCreateName(v: String) = _roomsState.update { it.copy(chatCreateName = v) }
    fun setChatCreateExpire(v: String) = _roomsState.update { it.copy(chatCreateExpire = v) }
    fun setChatCreateCode(v: String) {
        val clean = v.filter { it.isDigit() }.take(5)
        _roomsState.update { it.copy(chatCreateCode = clean) }
        checkChatCodeAvailability(clean)
    }
    fun randomizeChatCode() = setChatCreateCode(random5Digit())

    private fun checkChatCodeAvailability(code: String) {
        chatCodeCheckJob?.cancel()
        if (code.length != 5) {
            _roomsState.update { it.copy(chatCreateCodeStatus = "idle") }
            return
        }
        chatCodeCheckJob = viewModelScope.launch {
            delay(280L)
            _roomsState.update { it.copy(chatCreateCodeStatus = "checking") }
            val existing = runCatching { rtdb.get("chats/$code") as? JsonObject }.getOrNull()
            val status = if (existing != null) {
                val exp = existing["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L
                if (exp in 1 until System.currentTimeMillis()) "available" else "taken"
            } else {
                "available"
            }
            _roomsState.update { it.copy(chatCreateCodeStatus = status) }
        }
    }

    fun createChatRoom() {
        val st = _roomsState.value
        val user = st.userName.trim()
        val name = st.chatCreateName.trim()
        if (user.isBlank()) { showToast(tr("Please enter your name", "Vui lòng nhập tên của bạn"), ToastType.ERROR); return }
        if (name.isBlank()) { showToast(tr("Please enter a room name", "Vui lòng nhập tên phòng"), ToastType.ERROR); return }
        if (st.chatCreateCode.length != 5) { showToast(tr("Room code must be 5 digits", "Mã phòng phải gồm 5 chữ số"), ToastType.ERROR); return }
        if (st.chatCreateCodeStatus == "taken") { showToast(tr("Room code already taken", "Mã phòng đã được dùng"), ToastType.ERROR); return }

        _roomsState.update { it.copy(chatLoading = true) }
        viewModelScope.launch {
            try {
                val expiresAt = System.currentTimeMillis() + parseExpireDurationMs(st.chatCreateExpire)
                rtdb.set(
                    "chats/${st.chatCreateCode}",
                    buildJsonObject {
                        put("createdAt", FirebaseRtdbClient.serverTimestamp())
                        put("creator", JsonPrimitive(user))
                        put("name", JsonPrimitive(name))
                        put("expiresAt", JsonPrimitive(expiresAt))
                    },
                )
                recordHistory(HistoryItem(code = st.chatCreateCode, type = "room", action = "sent", roomName = name))
                _roomsState.update {
                    it.copy(
                        chatLoading = false,
                        chatCreatedCode = st.chatCreateCode,
                        chatCreatedName = name,
                        chatCreatedExpiresAt = expiresAt,
                    )
                }
                showToast(tr("Room created!", "Đã tạo phòng chat!"), ToastType.SUCCESS)
            } catch (e: Throwable) {
                _roomsState.update { it.copy(chatLoading = false) }
                showToast(e.message ?: tr("Failed to create room", "Tạo phòng thất bại"), ToastType.ERROR)
            }
        }
    }

    fun clearChatCreatedCard() {
        _roomsState.update { it.copy(chatCreatedCode = "", chatCreatedName = "", chatCreatedExpiresAt = null) }
        randomizeChatCode()
    }

    fun enterCreatedChatRoom() {
        val st = _roomsState.value
        if (st.chatCreatedCode.length != 5) return
        val code = st.chatCreatedCode
        val name = st.chatCreatedName
        val exp = st.chatCreatedExpiresAt ?: 0L
        _roomsState.update { it.copy(chatCreatedCode = "", chatCreatedName = "", chatCreatedExpiresAt = null) }
        startChatSession(code, name, exp)
    }

    fun joinChatRoom(codeOverride: String? = null) {
        val st = _roomsState.value
        val user = st.userName.trim()
        val target = (codeOverride ?: st.chatJoinCode).filter { it.isDigit() }.take(5)
        if (user.isBlank()) { showToast(tr("Please enter your name", "Vui lòng nhập tên của bạn"), ToastType.ERROR); return }
        if (target.length != 5) { showToast(tr("Room ID must be 5 digits", "Mã phòng phải gồm 5 chữ số"), ToastType.ERROR); return }

        _roomsState.update { it.copy(chatLoading = true) }
        viewModelScope.launch {
            try {
                val obj = rtdb.get("chats/$target") as? JsonObject
                if (obj == null) {
                    _roomsState.update { it.copy(chatLoading = false) }
                    showToast(tr("Room not found", "Không tìm thấy phòng"), ToastType.ERROR)
                    return@launch
                }
                val exp = obj["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L
                if (exp in 1 until System.currentTimeMillis()) {
                    _roomsState.update { it.copy(chatLoading = false) }
                    showToast(tr("Room has expired", "Phòng đã hết hạn"), ToastType.ERROR)
                    return@launch
                }
                val rName = obj["name"]?.jsonPrimitive?.contentOrNull ?: tr("Chat $target", "Phòng $target")
                recordHistory(HistoryItem(code = target, type = "room", action = "received", roomName = rName))
                _roomsState.update { it.copy(chatLoading = false) }
                startChatSession(target, rName, exp)
            } catch (e: Throwable) {
                _roomsState.update { it.copy(chatLoading = false) }
                showToast(e.message ?: tr("Failed to join room", "Không thể tham gia phòng"), ToastType.ERROR)
            }
        }
    }

    private fun startChatSession(roomId: String, roomName: String, expiresAt: Long) {
        chatObserverJob?.cancel()
        val memberKey = "and_${clientId}"
        activeChatMemberKey = memberKey
        _roomsState.update {
            it.copy(
                activeChatId = roomId,
                activeChatName = roomName,
                activeChatExpiresAt = expiresAt,
                chatMessages = emptyList(),
                chatMemberCount = 1,
            )
        }
        openOverlay(AppOverlay.ChatRoom(roomId, roomName))

        chatObserverJob = viewModelScope.launch {
            runCatching {
                rtdb.set(
                    "chats/$roomId/members/$memberKey",
                    buildJsonObject {
                        put("name", JsonPrimitive(_roomsState.value.userName.ifBlank { tr("Guest", "Khách") }))
                        put("joinedAt", FirebaseRtdbClient.serverTimestamp())
                    },
                )
            }
            rtdb.observe("chats/$roomId").collect { elem ->
                val obj = elem as? JsonObject ?: return@collect
                val exp = obj["expiresAt"]?.jsonPrimitive?.longOrNull ?: expiresAt
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: roomName
                val membersCount = (obj["members"] as? JsonObject)?.size ?: 1
                val msgs = (obj["messages"] as? JsonObject)?.mapNotNull { (id, v) ->
                    val vo = v as? JsonObject ?: return@mapNotNull null
                    val reactions = (vo["reactions"] as? JsonObject)?.mapNotNull { (rk, rv) ->
                        val count = rv.jsonPrimitive.intOrNull ?: return@mapNotNull null
                        rk to count
                    }?.toMap().orEmpty()
                    ChatMessage(
                        id = id,
                        sender = vo["sender"]?.jsonPrimitive?.contentOrNull ?: tr("Guest", "Khách"),
                        senderId = vo["senderId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        text = vo["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        timestamp = vo["timestamp"]?.jsonPrimitive?.longOrNull ?: 0L,
                        isAdmin = vo["isAdmin"]?.jsonPrimitive?.booleanOrNull ?: false,
                        reactions = reactions,
                    )
                }?.sortedBy { it.timestamp }.orEmpty()

                _roomsState.update {
                    it.copy(
                        activeChatName = name,
                        activeChatExpiresAt = exp,
                        chatMessages = msgs,
                        chatMemberCount = membersCount.coerceAtLeast(1),
                    )
                }
            }
        }
    }

    fun sendChatMessage(text: String) {
        val clean = text.trim()
        val roomId = _roomsState.value.activeChatId
        if (clean.isBlank() || roomId.isBlank()) return
        val sender = _roomsState.value.userName.ifBlank { tr("Guest", "Khách") }
        viewModelScope.launch {
            runCatching {
                rtdb.push(
                    "chats/$roomId/messages",
                    buildJsonObject {
                        put("sender", JsonPrimitive(sender))
                        put("senderId", JsonPrimitive(clientId))
                        put("text", JsonPrimitive(clean))
                        put("timestamp", JsonPrimitive(System.currentTimeMillis()))
                        put("isAdmin", JsonPrimitive(false))
                    },
                )
            }.onFailure {
                showToast(tr("Failed to send message", "Gửi tin nhắn thất bại"), ToastType.ERROR)
            }
        }
    }

    fun addChatReaction(msgId: String, reactionId: String) {
        val roomId = _roomsState.value.activeChatId
        if (roomId.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                rtdb.incrementInt("chats/$roomId/messages/$msgId/reactions/$reactionId", 1)
            }
        }
    }

    fun leaveChatRoom() {
        val roomId = _roomsState.value.activeChatId
        val key = activeChatMemberKey
        chatObserverJob?.cancel()
        chatObserverJob = null
        if (roomId.isNotBlank() && !key.isNullOrBlank()) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { rtdb.remove("chats/$roomId/members/$key") }
            }
        }
        _roomsState.update { it.copy(activeChatId = "", chatMessages = emptyList()) }
    }

    // Whiteboard
    fun setBoardLobbyMode(mode: String) = _roomsState.update { it.copy(boardLobbyMode = mode) }
    fun setBoardJoinCode(v: String) = _roomsState.update { it.copy(boardJoinCode = v.filter { c -> c.isDigit() }.take(5)) }
    fun setBoardCreateName(v: String) = _roomsState.update { it.copy(boardCreateName = v) }
    fun setBoardCreateExpire(v: String) = _roomsState.update { it.copy(boardCreateExpire = v) }

    fun createBoard() {
        val st = _roomsState.value
        val user = st.userName.trim()
        val name = st.boardCreateName.trim()
        if (user.isBlank() || name.isBlank()) {
            showToast(tr("Please enter board name and your name", "Vui lòng nhập tên bảng và tên của bạn"), ToastType.ERROR)
            return
        }
        _roomsState.update { it.copy(boardLoading = true) }
        viewModelScope.launch {
            try {
                val id = random5Digit()
                val expiresAt = System.currentTimeMillis() + parseExpireDurationMs(st.boardCreateExpire)
                rtdb.set(
                    "boards/$id",
                    buildJsonObject {
                        put("name", JsonPrimitive(name))
                        put("creator", JsonPrimitive(user))
                        put("expiresAt", JsonPrimitive(expiresAt))
                        put("width", JsonPrimitive(1280))
                        put("height", JsonPrimitive(720))
                        put("createdAt", FirebaseRtdbClient.serverTimestamp())
                    },
                )
                recordHistory(HistoryItem(code = id, type = "board", action = "created", boardName = name))
                _roomsState.update {
                    it.copy(
                        boardLoading = false,
                        boardCreatedCode = id,
                        boardCreatedName = name,
                        boardCreatedExpiresAt = expiresAt,
                    )
                }
                showToast(tr("Board created!", "Đã tạo bảng trắng!"), ToastType.SUCCESS)
            } catch (e: Throwable) {
                _roomsState.update { it.copy(boardLoading = false) }
                showToast(e.message ?: tr("Failed to create board", "Tạo bảng thất bại"), ToastType.ERROR)
            }
        }
    }

    fun clearBoardCreatedCard() {
        _roomsState.update { it.copy(boardCreatedCode = "", boardCreatedName = "", boardCreatedExpiresAt = null) }
    }

    fun enterCreatedBoard() {
        val st = _roomsState.value
        if (st.boardCreatedCode.length != 5) return
        val id = st.boardCreatedCode
        val name = st.boardCreatedName
        val exp = st.boardCreatedExpiresAt ?: 0L
        _roomsState.update { it.copy(boardCreatedCode = "", boardCreatedName = "", boardCreatedExpiresAt = null) }
        startBoardSession(id, name, exp)
    }

    fun joinBoard(codeOverride: String? = null) {
        val st = _roomsState.value
        val user = st.userName.trim()
        val target = (codeOverride ?: st.boardJoinCode).filter { it.isDigit() }.take(5)
        if (user.isBlank()) { showToast(tr("Please enter your name", "Vui lòng nhập tên của bạn"), ToastType.ERROR); return }
        if (target.length != 5) { showToast(tr("Board ID must be 5 digits", "Mã bảng phải gồm 5 chữ số"), ToastType.ERROR); return }

        _roomsState.update { it.copy(boardLoading = true) }
        viewModelScope.launch {
            try {
                val obj = rtdb.get("boards/$target") as? JsonObject
                if (obj == null) {
                    _roomsState.update { it.copy(boardLoading = false) }
                    showToast(tr("Board not found", "Không tìm thấy bảng"), ToastType.ERROR)
                    return@launch
                }
                val exp = obj["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L
                if (exp in 1 until System.currentTimeMillis()) {
                    _roomsState.update { it.copy(boardLoading = false) }
                    showToast(tr("Board has expired", "Bảng đã hết hạn"), ToastType.ERROR)
                    return@launch
                }
                val bName = obj["name"]?.jsonPrimitive?.contentOrNull ?: tr("Board $target", "Bảng $target")
                recordHistory(HistoryItem(code = target, type = "board", action = "joined", boardName = bName))
                _roomsState.update { it.copy(boardLoading = false) }
                startBoardSession(target, bName, exp)
            } catch (e: Throwable) {
                _roomsState.update { it.copy(boardLoading = false) }
                showToast(e.message ?: tr("Failed to join board", "Không thể tham gia bảng"), ToastType.ERROR)
            }
        }
    }

    private fun startBoardSession(boardId: String, boardName: String, expiresAt: Long) {
        boardObserverJob?.cancel()
        myBoardStrokeIds.clear()
        _roomsState.update {
            it.copy(
                activeBoardId = boardId,
                activeBoardName = boardName,
                activeBoardExpiresAt = expiresAt,
                boardWidth = 1280f,
                boardHeight = 720f,
                boardStrokes = emptyList(),
                canUndoBoardStroke = false,
            )
        }
        openOverlay(AppOverlay.Whiteboard(boardId, boardName))

        boardObserverJob = viewModelScope.launch {
            runCatching {
                val meta = rtdb.get("boards/$boardId") as? JsonObject
                val bw = meta?.get("width")?.jsonPrimitive?.floatOrNull?.takeIf { it >= 320f } ?: 1280f
                val bh = meta?.get("height")?.jsonPrimitive?.floatOrNull?.takeIf { it >= 240f } ?: 720f
                _roomsState.update { it.copy(boardWidth = bw, boardHeight = bh) }
            }

            rtdb.observe("board_paths/$boardId").collect { elem ->
                val obj = elem as? JsonObject
                if (obj == null) {
                    myBoardStrokeIds.clear()
                    _roomsState.update { it.copy(boardStrokes = emptyList(), canUndoBoardStroke = false) }
                    return@collect
                }
                val strokes = obj.mapNotNull { (id, v) ->
                    val vo = v as? JsonObject ?: return@mapNotNull null
                    val pts = (vo["points"] as? JsonArray)?.mapNotNull { pe ->
                        val po = pe as? JsonObject ?: return@mapNotNull null
                        val x = po["x"]?.jsonPrimitive?.floatOrNull ?: return@mapNotNull null
                        val y = po["y"]?.jsonPrimitive?.floatOrNull ?: return@mapNotNull null
                        BoardPoint(x, y)
                    }.orEmpty()
                    if (pts.isEmpty()) return@mapNotNull null
                    BoardStroke(
                        id = id,
                        color = vo["color"]?.jsonPrimitive?.contentOrNull ?: "#ffffff",
                        size = vo["size"]?.jsonPrimitive?.floatOrNull ?: 4f,
                        points = pts,
                        timestamp = vo["timestamp"]?.jsonPrimitive?.longOrNull ?: 0L,
                    )
                }.sortedBy { it.timestamp }
                _roomsState.update {
                    it.copy(
                        boardStrokes = strokes,
                        canUndoBoardStroke = myBoardStrokeIds.any { id -> strokes.any { s -> s.id == id } },
                    )
                }
            }
        }
    }

    fun pushBoardStroke(colorHex: String, strokeWidth: Float, points: List<BoardPoint>) {
        val boardId = _roomsState.value.activeBoardId
        if (boardId.isBlank() || points.isEmpty()) return
        val localTempId = "local_${System.currentTimeMillis()}_${points.size}"
        val localStroke = BoardStroke(
            id = localTempId,
            color = colorHex,
            size = strokeWidth,
            points = points,
            timestamp = System.currentTimeMillis(),
        )
        _roomsState.update {
            it.copy(
                boardStrokes = it.boardStrokes + localStroke,
                canUndoBoardStroke = true,
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                rtdb.push(
                    "board_paths/$boardId",
                    buildJsonObject {
                        put("color", JsonPrimitive(colorHex))
                        put("size", JsonPrimitive(strokeWidth))
                        put(
                            "points",
                            buildJsonArray {
                                points.forEach { p ->
                                    add(buildJsonObject {
                                        put("x", JsonPrimitive(p.x))
                                        put("y", JsonPrimitive(p.y))
                                    })
                                }
                            },
                        )
                        put("timestamp", FirebaseRtdbClient.serverTimestamp())
                    },
                )
            }.onSuccess { pushedKey ->
                if (pushedKey.isNotBlank()) {
                    myBoardStrokeIds.addLast(pushedKey)
                    while (myBoardStrokeIds.size > 40) myBoardStrokeIds.removeFirst()
                    _roomsState.update { st ->
                        st.copy(
                            boardStrokes = st.boardStrokes.map { if (it.id == localTempId) it.copy(id = pushedKey) else it },
                            canUndoBoardStroke = true,
                        )
                    }
                }
            }
        }
    }

    fun undoLastBoardStroke() {
        val boardId = _roomsState.value.activeBoardId
        if (boardId.isBlank()) return
        val existingIds = _roomsState.value.boardStrokes.map { it.id }.toSet()
        var targetId: String? = null
        while (myBoardStrokeIds.isNotEmpty()) {
            val cand = myBoardStrokeIds.removeLast()
            if (cand in existingIds) {
                targetId = cand
                break
            }
        }
        val finalTarget = targetId ?: _roomsState.value.boardStrokes.lastOrNull()?.id ?: return
        _roomsState.update { st ->
            val next = st.boardStrokes.filterNot { it.id == finalTarget }
            st.copy(
                boardStrokes = next,
                canUndoBoardStroke = myBoardStrokeIds.any { id -> next.any { s -> s.id == id } },
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { rtdb.remove("board_paths/$boardId/$finalTarget") }
        }
    }

    fun clearBoard() {
        val boardId = _roomsState.value.activeBoardId
        if (boardId.isBlank()) return
        myBoardStrokeIds.clear()
        viewModelScope.launch {
            runCatching { rtdb.remove("board_paths/$boardId") }
                .onSuccess {
                    _roomsState.update { it.copy(boardStrokes = emptyList(), canUndoBoardStroke = false) }
                    showToast(tr("Board cleared", "Đã xóa bảng"), ToastType.SUCCESS)
                }
                .onFailure { showToast(tr("Failed to clear board", "Xóa bảng thất bại"), ToastType.ERROR) }
        }
    }

    fun leaveBoard() {
        boardObserverJob?.cancel()
        boardObserverJob = null
        myBoardStrokeIds.clear()
        _roomsState.update { it.copy(activeBoardId = "", boardStrokes = emptyList(), canUndoBoardStroke = false) }
    }
    // endregion

    // region HEFIMER LINK (Paired Devices)
    private fun startLinkPolling() {
        viewModelScope.launch {
            if (storage.isDeviceLinkEnabled()) {
                refreshLink(silent = true)
            }
            while (isActive) {
                delay(4_500L)
                if (storage.isDeviceLinkEnabled() || _selectedTab.value == MainTab.LINK) {
                    refreshLink(silent = true)
                }
            }
        }
    }

    fun refreshLink(silent: Boolean = false) {
        if (linkSyncInFlight) return
        linkSyncInFlight = true
        if (!silent) {
            _linkState.update {
                it.copy(
                    loading = it.sync.device.id.isBlank(),
                    busyKey = if (it.sync.device.id.isNotBlank()) "refresh" else "",
                )
            }
        }
        viewModelScope.launch {
            try {
                deviceApi.ensureRegistered()
                val next = deviceApi.sync()
                val autoDownloads = if (firstLinkSync) {
                    emptyList()
                } else {
                    next.incoming.filter { tr ->
                        next.group?.autoApprove == true &&
                            tr.kind == "file" &&
                            tr.recipientStatus == "approved" &&
                            tr.id !in observedIncomingIds
                    }
                }
                val pendingToNotify = if (firstLinkSync) {
                    emptyList()
                } else {
                    next.incoming.filter { tr ->
                        tr.recipientStatus == "pending" && tr.id !in notifiedOfferIds
                    }
                }
                next.incoming.forEach {
                    observedIncomingIds.add(it.id)
                    if (it.recipientStatus == "pending") notifiedOfferIds.add(it.id)
                }
                firstLinkSync = false

                pendingToNotify.forEach { tr ->
                    com.hefimer.app.data.network.LinkOfferNotifier.showIncomingOfferNotification(getApplication(), tr)
                }

                _linkState.update {
                    it.copy(
                        loading = false,
                        busyKey = if (it.busyKey == "refresh") "" else it.busyKey,
                        error = "",
                        sync = next,
                        deviceNameInput = if (it.deviceNameInput.isBlank() || it.sync.device.id.isBlank()) next.device.name else it.deviceNameInput,
                    )
                }

                for (transfer in autoDownloads) {
                    launch { executeAutoDownload(transfer) }
                }
            } catch (e: Throwable) {
                _linkState.update {
                    it.copy(
                        loading = false,
                        busyKey = if (it.busyKey == "refresh") "" else it.busyKey,
                        error = e.message ?: tr("Device service is unavailable", "Dịch vụ thiết bị tạm không khả dụng"),
                    )
                }
            } finally {
                linkSyncInFlight = false
            }
        }
    }

    private suspend fun executeAutoDownload(transfer: DeviceTransfer) {
        try {
            deviceApi.updateTransferStatus(transfer.id, "downloading")
            val payload = transfer.payload
            val rootE2eeKey = payload?.get("e2eeKey")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val filesArr = payload?.get("files") as? JsonArray
            if (filesArr != null && filesArr.isNotEmpty()) {
                for (elem in filesArr) {
                    val obj = elem as? JsonObject ?: continue
                    val name = obj["fileName"]?.jsonPrimitive?.contentOrNull ?: transfer.name
                    val fileE2eeKey = obj["e2eeKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: rootE2eeKey
                    val objKey = obj["objectKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    if (objKey != null) {
                        val r2Url = r2Service.getDownloadUrl(objKey)
                        DownloadHelper.streamDirectUrlToDownloads(getApplication(), r2Url, name, e2eeKey = fileE2eeKey)
                    } else {
                        val url = listOf("fileUrl", "url", "raw_url", "downloadUrl")
                            .firstNotNullOfOrNull { obj[it]?.jsonPrimitive?.contentOrNull?.takeIf { u -> u.startsWith("https://", true) } }
                            ?: continue
                        DownloadHelper.downloadFile(getApplication(), url, name, e2eeKey = fileE2eeKey)
                    }
                    delay(350L)
                }
            } else if (payload != null) {
                val name = payload["fileName"]?.jsonPrimitive?.contentOrNull ?: transfer.name
                val objKey = payload["objectKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                if (objKey != null) {
                    val r2Url = r2Service.getDownloadUrl(objKey)
                    DownloadHelper.streamDirectUrlToDownloads(getApplication(), r2Url, name, e2eeKey = rootE2eeKey)
                } else {
                    val url = listOf("fileUrl", "url", "raw_url", "downloadUrl")
                        .firstNotNullOfOrNull { payload[it]?.jsonPrimitive?.contentOrNull?.takeIf { u -> u.startsWith("https://", true) } }
                    if (!url.isNullOrBlank()) {
                        DownloadHelper.downloadFile(getApplication(), url, name, e2eeKey = rootE2eeKey)
                    }
                }
            }
            deviceApi.updateTransferStatus(transfer.id, "received")
            showToast(tr("${transfer.name} downloading automatically", "Đang tự động tải xuống ${transfer.name}"), ToastType.SUCCESS)
        } catch (e: Throwable) {
            runCatching { deviceApi.updateTransferStatus(transfer.id, "failed") }
            showToast(e.message ?: tr("Auto-download failed", "Tự động tải xuống thất bại"), ToastType.ERROR)
        }
    }

    private fun offerDropToLinkedGroup(offer: DropCreatedOffer) {
        if (!storage.isDeviceLinkEnabled()) return
        viewModelScope.launch {
            runCatching {
                val current = deviceApi.sync()
                _linkState.update { it.copy(sync = current) }
                if (current.group == null) return@runCatching
                deviceApi.createTransfer(offer)
                val count = (current.members.size - 1).coerceAtLeast(0)
                showToast(
                    if (count > 0) {
                        tr(
                            "Offered to $count paired device${if (count == 1) "" else "s"}",
                            "Đã gửi tới $count thiết bị đã ghép nối",
                        )
                    } else {
                        tr("Saved to your device group", "Đã lưu vào nhóm thiết bị")
                    },
                    ToastType.SUCCESS,
                )
                refreshLink(silent = true)
            }
        }
    }

    private fun markLinkedTransferReceived(dropCode: String) {
        val transfer = _linkState.value.sync.incoming.firstOrNull { it.dropCode == dropCode } ?: return
        if (transfer.recipientStatus !in setOf("approved", "downloading")) return
        viewModelScope.launch {
            runCatching {
                if (transfer.recipientStatus == "approved") {
                    deviceApi.updateTransferStatus(transfer.id, "downloading")
                }
                deviceApi.updateTransferStatus(transfer.id, "received")
                refreshLink(silent = true)
            }
        }
    }

    fun setLinkSetupMode(m: String) = _linkState.update { it.copy(setupMode = m) }
    fun setLinkGroupName(v: String) = _linkState.update { it.copy(groupName = v) }
    fun setLinkDuration(v: String) = _linkState.update { it.copy(duration = v) }
    fun setLinkPairToken(v: String) = _linkState.update { it.copy(pairToken = v.trim()) }
    fun setLinkDeviceNameInput(v: String) = _linkState.update { it.copy(deviceNameInput = v) }
    fun setLinkSection(s: String) = _linkState.update { it.copy(section = s) }
    fun openLinkPairModal() = _linkState.update { it.copy(showPairModal = true) }
    fun closeLinkPairModal() = _linkState.update { it.copy(showPairModal = false) }

    fun dismissIncomingPrompt(id: String) {
        _linkState.update { it.copy(dismissedPromptIds = it.dismissedPromptIds + id) }
    }

    private fun runLinkAction(key: String, successMsg: String? = null, block: suspend () -> Unit) {
        _linkState.update { it.copy(busyKey = key) }
        viewModelScope.launch {
            try {
                storage.setDeviceLinkEnabled(true)
                block()
                if (!successMsg.isNullOrBlank()) showToast(successMsg, ToastType.SUCCESS)
                refreshLink(silent = true)
            } catch (e: Throwable) {
                showToast(e.message ?: tr("Action failed", "Thao tác thất bại"), ToastType.ERROR)
            } finally {
                _linkState.update { it.copy(busyKey = "") }
            }
        }
    }

    private suspend fun publishShortPairCode(invite: InviteResponse): String {
        val code = random5Digit()
        runCatching {
            rtdb.set(
                "link_codes/$code",
                buildJsonObject {
                    put("token", JsonPrimitive(invite.token))
                    put("expiresAt", JsonPrimitive(invite.expiresAt))
                },
            )
        }
        return code
    }

    fun createLinkGroup() {
        val st = _linkState.value
        runLinkAction("create", tr("Device group created", "Đã tạo nhóm thiết bị")) {
            deviceApi.createGroup(st.groupName.ifBlank { tr("My Hefimer Group", "Nhóm Hefimer của tôi") }, st.duration)
            val invite = deviceApi.createInvite()
            val shortCode = publishShortPairCode(invite)
            _linkState.update { it.copy(invite = invite, inviteShortCode = shortCode) }
        }
    }

    fun joinLinkGroup(overrideToken: String? = null, leaveCurrentFirst: Boolean = false) {
        val raw = (overrideToken ?: _linkState.value.pairToken).trim()
        if (raw.isBlank()) return
        runLinkAction("join", tr("Devices paired successfully", "Đã ghép nối thiết bị thành công")) {
            val resolvedToken = resolvePairingTokenInput(raw)
            if (leaveCurrentFirst || _linkState.value.sync.group != null) {
                runCatching { deviceApi.leaveGroup() }
            }
            deviceApi.joinGroup(resolvedToken)
            val cleanDigits = raw.filter { it.isDigit() }
            if (cleanDigits.length == 5) {
                runCatching { rtdb.remove("link_codes/$cleanDigits") }
            }
            _linkState.update { it.copy(pairToken = "", showPairModal = false, invite = null, inviteShortCode = "") }
        }
    }

    private suspend fun resolvePairingTokenInput(raw: String): String {
        val directMatch = Regex("""hfm-[A-Za-z0-9]{36}""").find(raw)
        if (directMatch != null) return directMatch.value

        val parsedUri = runCatching { Uri.parse(raw) }.getOrNull()
        val queryPair = parsedUri?.getQueryParameter("pair")?.trim()
        if (!queryPair.isNullOrBlank()) {
            val m = Regex("""hfm-[A-Za-z0-9]{36}""").find(queryPair)
            if (m != null) return m.value
        }

        val digits = raw.filter { it.isDigit() }
        if (digits.length == 5) {
            val obj = rtdb.get("link_codes/$digits") as? JsonObject
                ?: throw IllegalStateException(tr("Pairing code not found or expired", "Không tìm thấy hoặc mã ghép nối đã hết hạn"))
            val exp = obj["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L
            if (exp in 1 until System.currentTimeMillis()) {
                runCatching { rtdb.remove("link_codes/$digits") }
                throw IllegalStateException(tr("Pairing code has expired", "Mã ghép nối đã hết hạn"))
            }
            val tok = obj["token"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (!Regex("""^hfm-[A-Za-z0-9]{36}$""").matches(tok)) {
                throw IllegalStateException(tr("Invalid pairing code", "Mã ghép nối không hợp lệ"))
            }
            return tok
        }

        throw IllegalArgumentException(
            tr(
                "Enter a 5-digit pairing code, hfm-... token, or scan QR",
                "Nhập mã ghép 5 số, token hfm-... hoặc quét mã QR",
            ),
        )
    }

    fun createLinkInvite() = runLinkAction("invite") {
        val invite = deviceApi.createInvite()
        val shortCode = publishShortPairCode(invite)
        _linkState.update { it.copy(invite = invite, inviteShortCode = shortCode) }
    }

    fun renameLinkDevice() {
        val name = _linkState.value.deviceNameInput.trim()
        if (name.isBlank()) return
        runLinkAction("rename", tr("Device renamed", "Đã đổi tên thiết bị")) {
            deviceApi.rename(name)
        }
    }

    fun toggleLinkAutoApprove() {
        val cur = _linkState.value.sync.group?.autoApprove ?: return
        runLinkAction("auto", if (cur) tr("Approval required again", "Đã bật lại xác nhận thủ công") else tr("Auto-approve enabled", "Đã bật tự động chấp nhận")) {
            deviceApi.setAutoApprove(!cur)
        }
    }

    fun removeLinkDevice(deviceId: String) = runLinkAction("remove:$deviceId", tr("Device removed", "Đã gỡ thiết bị")) {
        deviceApi.removeDevice(deviceId)
    }

    fun leaveLinkGroup() {
        val isOwner = _linkState.value.sync.group?.ownerDeviceId == _linkState.value.sync.device.id
        runLinkAction("leave", if (isOwner) tr("Group deleted", "Đã xóa nhóm") else tr("Device unpaired", "Đã ngắt ghép nối thiết bị")) {
            deviceApi.leaveGroup()
            _linkState.update { it.copy(invite = null, inviteShortCode = "") }
        }
    }

    fun decideLinkTransfer(transfer: DeviceTransfer, decision: String) {
        com.hefimer.app.data.network.LinkOfferNotifier.cancelOfferNotification(getApplication(), transfer.id)
        runLinkAction("$decision:${transfer.id}") {
            deviceApi.decideTransfer(transfer.id, decision)
            if (decision == "approve") {
                _selectedTab.value = MainTab.RECEIVE
                setReceiveCode(transfer.dropCode)
                retrieveDrop(transfer.dropCode)
            }
        }
    }

    fun openLinkTransfer(transfer: DeviceTransfer) {
        viewModelScope.launch {
            if (transfer.recipientStatus == "approved") {
                runCatching { deviceApi.updateTransferStatus(transfer.id, "downloading") }
            }
            _selectedTab.value = MainTab.RECEIVE
            setReceiveCode(transfer.dropCode)
            retrieveDrop(transfer.dropCode)
        }
    }

    fun cancelLinkTransfer(transferId: String) = runLinkAction("cancel:$transferId", tr("Transfer cancelled", "Đã hủy truyền tải")) {
        deviceApi.cancelTransfer(transferId)
    }
    // endregion

    // region Live Polls (Explore Hub — max 48h, 5-digit code, optional password & images)
    data class PollDraftOption(
        val id: String = UUID.randomUUID().toString().take(8),
        val label: String = "",
        val imageUrl: String = "",
        val uploadingImage: Boolean = false,
    )

    data class PollUiState(
        val lobbyMode: String = "join", // "join" | "create"
        val joinCode: String = "",
        val joinPassword: String = "",
        val needsPassword: Boolean = false,
        val activePoll: com.hefimer.app.data.model.PollItem? = null,
        val votedOptionIds: Set<String> = emptySet(),
        val loading: Boolean = false,
        val question: String = "",
        val coverImageUrl: String = "",
        val uploadingCover: Boolean = false,
        val allowMultiple: Boolean = false,
        val allowRevote: Boolean = true,
        val expire: String = "24h",
        val createPassword: String = "",
        val draftOptions: List<PollDraftOption> = listOf(PollDraftOption(), PollDraftOption()),
    )

    private val _pollState = MutableStateFlow(PollUiState())
    val pollState: StateFlow<PollUiState> = _pollState.asStateFlow()
    private var pollObserverJob: kotlinx.coroutines.Job? = null

    fun setPollLobbyMode(mode: String) = _pollState.update { it.copy(lobbyMode = mode, needsPassword = false) }
    fun setPollJoinCode(code: String) = _pollState.update { it.copy(joinCode = code.filter { c -> c.isDigit() }.take(5), needsPassword = false) }
    fun setPollJoinPassword(pw: String) = _pollState.update { it.copy(joinPassword = pw) }
    fun setPollQuestion(q: String) = _pollState.update { it.copy(question = q) }
    fun setPollAllowMultiple(allow: Boolean) = _pollState.update { it.copy(allowMultiple = allow) }
    fun setPollAllowRevote(allow: Boolean) = _pollState.update { it.copy(allowRevote = allow) }
    fun setPollExpire(exp: String) = _pollState.update { it.copy(expire = exp) }
    fun setPollCreatePassword(pw: String) = _pollState.update { it.copy(createPassword = pw) }
    fun clearPollCoverImage() = _pollState.update { it.copy(coverImageUrl = "") }

    fun addPollDraftOption() {
        _pollState.update { st ->
            if (st.draftOptions.size >= 6) st
            else st.copy(draftOptions = st.draftOptions + PollDraftOption())
        }
    }

    fun removePollDraftOption(id: String) {
        _pollState.update { st ->
            if (st.draftOptions.size <= 2) st
            else st.copy(draftOptions = st.draftOptions.filterNot { it.id == id })
        }
    }

    fun updatePollDraftOptionLabel(id: String, label: String) {
        _pollState.update { st ->
            st.copy(draftOptions = st.draftOptions.map { if (it.id == id) it.copy(label = label) else it })
        }
    }

    fun clearPollDraftOptionImage(id: String) {
        _pollState.update { st ->
            st.copy(draftOptions = st.draftOptions.map { if (it.id == id) it.copy(imageUrl = "") else it })
        }
    }

    fun uploadPollImage(uri: android.net.Uri, targetOptionId: String?) {
        viewModelScope.launch {
            if (targetOptionId == null) {
                _pollState.update { it.copy(uploadingCover = true) }
            } else {
                _pollState.update { st ->
                    st.copy(draftOptions = st.draftOptions.map { if (it.id == targetOptionId) it.copy(uploadingImage = true) else it })
                }
            }
            try {
                val picked = uploader.resolvePickedFile(uri)
                val res = uploader.uploadVerifiedImage(
                    preferredProviderId = _defaultProviderId.value,
                    picked = picked,
                    expire = "48h",
                    cancelToken = UploadCancellationToken(),
                )
                if (targetOptionId == null) {
                    _pollState.update { it.copy(coverImageUrl = res.fileUrl, uploadingCover = false) }
                } else {
                    _pollState.update { st ->
                        st.copy(
                            draftOptions = st.draftOptions.map {
                                if (it.id == targetOptionId) it.copy(imageUrl = res.fileUrl, uploadingImage = false) else it
                            },
                        )
                    }
                }
                showToast(tr("Image attached", "Đã đính kèm ảnh"), ToastType.SUCCESS)
            } catch (e: Throwable) {
                if (targetOptionId == null) {
                    _pollState.update { it.copy(uploadingCover = false) }
                } else {
                    _pollState.update { st ->
                        st.copy(draftOptions = st.draftOptions.map { if (it.id == targetOptionId) it.copy(uploadingImage = false) else it })
                    }
                }
                showToast(e.message ?: tr("Image upload failed", "Tải ảnh thất bại"), ToastType.ERROR)
            }
        }
    }

    fun createPoll() {
        val st = _pollState.value
        val question = st.question.trim()
        val validOptions = st.draftOptions.filter { it.label.isNotBlank() || it.imageUrl.isNotBlank() }
        if (question.isBlank()) {
            showToast(tr("Enter a poll question", "Vui lòng nhập câu hỏi bình chọn"), ToastType.ERROR)
            return
        }
        if (validOptions.size < 2) {
            showToast(tr("Add at least 2 options", "Cần ít nhất 2 lựa chọn"), ToastType.ERROR)
            return
        }
        _pollState.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val code = (1..10).firstNotNullOfOrNull {
                    val candidate = Random.nextInt(10_000, 100_000).toString()
                    val existing = runCatching { rtdb.get("polls/$candidate") }.getOrNull()
                    if (existing == null || existing is JsonNull) candidate else null
                } ?: Random.nextInt(10_000, 100_000).toString()

                val durationMs = parseExpireDurationMs(st.expire).coerceAtMost(48L * 3_600_000L)
                val now = System.currentTimeMillis()
                val expiresAt = now + durationMs

                val optsJson = buildJsonObject {
                    validOptions.forEachIndexed { idx, opt ->
                        put(
                            opt.id,
                            buildJsonObject {
                                put("id", JsonPrimitive(opt.id))
                                put("label", JsonPrimitive(opt.label.trim().ifBlank { "Option ${idx + 1}" }))
                                if (opt.imageUrl.isNotBlank()) put("imageUrl", JsonPrimitive(opt.imageUrl))
                                put("votes", JsonPrimitive(0))
                            },
                        )
                    }
                }

                val payload = buildJsonObject {
                    put("code", JsonPrimitive(code))
                    put("question", JsonPrimitive(question))
                    if (st.coverImageUrl.isNotBlank()) put("coverImageUrl", JsonPrimitive(st.coverImageUrl))
                    put("allowMultiple", JsonPrimitive(st.allowMultiple))
                    put("allowRevote", JsonPrimitive(st.allowRevote))
                    if (st.createPassword.isNotBlank()) put("password", JsonPrimitive(st.createPassword.trim()))
                    put("expire", JsonPrimitive(st.expire))
                    put("createdAt", JsonPrimitive(now))
                    put("expiresAt", JsonPrimitive(expiresAt))
                    put("options", optsJson)
                }

                rtdb.set("polls/$code", payload)
                autoCopyGeneratedCode(code)
                recordHistory(
                    HistoryItem(
                        code = code,
                        type = "poll",
                        action = "created",
                        fileName = question,
                    ),
                )
                _pollState.update {
                    it.copy(
                        loading = false,
                        question = "",
                        coverImageUrl = "",
                        createPassword = "",
                        draftOptions = listOf(PollDraftOption(), PollDraftOption()),
                        votedOptionIds = emptySet(),
                    )
                }
                startObservingPoll(code)
                showToast(tr("Poll #$code created", "Đã tạo bình chọn #$code"), ToastType.SUCCESS)
            } catch (e: Throwable) {
                _pollState.update { it.copy(loading = false) }
                showToast(e.message ?: tr("Failed to create poll", "Tạo bình chọn thất bại"), ToastType.ERROR)
            }
        }
    }

    fun joinPoll(codeOverride: String? = null, passwordOverride: String? = null) {
        val code = (codeOverride ?: _pollState.value.joinCode).filter { it.isDigit() }.take(5)
        val pwInput = (passwordOverride ?: _pollState.value.joinPassword).trim()
        if (code.length != 5) {
            showToast(tr("Enter a 5-digit poll code", "Nhập mã bình chọn 5 chữ số"), ToastType.ERROR)
            return
        }
        _pollState.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val raw = rtdb.get("polls/$code")
                if (raw == null || raw is JsonNull) {
                    _pollState.update { it.copy(loading = false) }
                    showToast(tr("Poll #$code not found or expired", "Không tìm thấy bình chọn #$code"), ToastType.ERROR)
                    return@launch
                }
                val parsed = parsePollJson(code, raw.jsonObject)
                if (parsed.expiresAt in 1 until System.currentTimeMillis()) {
                    runCatching { rtdb.remove("polls/$code") }
                    _pollState.update { it.copy(loading = false) }
                    showToast(tr("This poll has expired", "Bình chọn này đã hết hạn"), ToastType.ERROR)
                    return@launch
                }
                if (!parsed.password.isNullOrBlank() && parsed.password != pwInput) {
                    _pollState.update { it.copy(loading = false, needsPassword = true) }
                    if (pwInput.isNotBlank()) {
                        showToast(tr("Incorrect poll password", "Sai mật khẩu bình chọn"), ToastType.ERROR)
                    }
                    return@launch
                }
                recordHistory(HistoryItem(code = code, type = "poll", action = "joined", fileName = parsed.question))
                _pollState.update { it.copy(loading = false, needsPassword = false, joinPassword = "") }
                startObservingPoll(code)
            } catch (e: Throwable) {
                _pollState.update { it.copy(loading = false) }
                showToast(e.message ?: tr("Could not open poll", "Không thể mở bình chọn"), ToastType.ERROR)
            }
        }
    }

    fun submitPollSelection(selectedIds: Set<String>) {
        val st = _pollState.value
        val poll = st.activePoll ?: return
        val prevVoted = st.votedOptionIds
        if (!poll.allowRevote && prevVoted.isNotEmpty()) {
            showToast(tr("You already confirmed your vote", "Bạn đã xác nhận bình chọn rồi"), ToastType.INFO)
            return
        }
        val normalized = if (!poll.allowMultiple) selectedIds.take(1).toSet() else selectedIds
        if (normalized.isEmpty() || normalized == prevVoted) return
        val toRemove = prevVoted - normalized
        val toAdd = normalized - prevVoted
        viewModelScope.launch {
            try {
                toRemove.forEach { id -> rtdb.incrementInt("polls/${poll.code}/options/$id/votes", -1) }
                toAdd.forEach { id -> rtdb.incrementInt("polls/${poll.code}/options/$id/votes", 1) }
                _pollState.update { it.copy(votedOptionIds = normalized) }
                showToast(
                    if (prevVoted.isEmpty()) tr("Vote confirmed!", "Đã xác nhận bình chọn!")
                    else tr("Vote updated!", "Đã cập nhật lựa chọn!"),
                    ToastType.SUCCESS,
                )
            } catch (e: Throwable) {
                showToast(e.message ?: tr("Vote failed", "Bình chọn thất bại"), ToastType.ERROR)
            }
        }
    }

    fun closeActivePoll() {
        pollObserverJob?.cancel()
        pollObserverJob = null
        _pollState.update { it.copy(activePoll = null, votedOptionIds = emptySet(), needsPassword = false) }
    }

    private fun startObservingPoll(code: String) {
        pollObserverJob?.cancel()
        pollObserverJob = viewModelScope.launch {
            rtdb.observe("polls/$code").collect { elem ->
                if (elem != null && elem !is JsonNull) {
                    runCatching { parsePollJson(code, elem.jsonObject) }.getOrNull()?.let { poll ->
                        _pollState.update { it.copy(activePoll = poll) }
                    }
                }
            }
        }
    }

    private fun parsePollJson(code: String, obj: JsonObject): com.hefimer.app.data.model.PollItem {
        val optsObj = obj["options"]?.jsonObject
        val options = optsObj?.entries?.map { (k, v) ->
            val o = v.jsonObject
            com.hefimer.app.data.model.PollOption(
                id = o["id"]?.jsonPrimitive?.contentOrNull ?: k,
                label = o["label"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                imageUrl = o["imageUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                votes = o["votes"]?.jsonPrimitive?.intOrNull ?: 0,
            )
        }.orEmpty()
        return com.hefimer.app.data.model.PollItem(
            code = code,
            question = obj["question"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            coverImageUrl = obj["coverImageUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            options = options,
            allowMultiple = obj["allowMultiple"]?.jsonPrimitive?.contentOrNull == "true",
            allowRevote = obj["allowRevote"]?.jsonPrimitive?.contentOrNull != "false",
            password = obj["password"]?.jsonPrimitive?.contentOrNull,
            expire = obj["expire"]?.jsonPrimitive?.contentOrNull ?: "24h",
            createdAt = obj["createdAt"]?.jsonPrimitive?.longOrNull ?: 0L,
            expiresAt = obj["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L,
        )
    }
    // endregion

    override fun onCleared() {
        spaceObserverJob?.cancel()
        chatObserverJob?.cancel()
        boardObserverJob?.cancel()
        pollObserverJob?.cancel()
        networkMonitor.close()
        _sendState.value.pickedFiles.forEach { file ->
            file.tempFile?.let { temp -> runCatching { temp.delete() } }
        }
        super.onCleared()
    }
}
