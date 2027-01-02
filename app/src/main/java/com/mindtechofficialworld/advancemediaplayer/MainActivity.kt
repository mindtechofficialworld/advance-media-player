package com.mindtechofficialworld.advancemediaplayer

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RelativeLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.random.Random

data class DisplayRowItem(
    val label: String,
    val isFile: Boolean = false,
    val isFolder: Boolean = false,
    val filePath: String = "",
    val folderPath: String = "",
    val contextMode: String = "folder",
    val isVirtualAll: Boolean = false
)

class MainActivity : AppCompatActivity() {

    private lateinit var config: ConfigManager
    private lateinit var dsp: EqualizerDspEngine
    private lateinit var player: PlayerController
    private lateinit var dialogs: DialogsManager
    private lateinit var settings: SettingsManager
    private lateinit var onlineStream: OnlineStreamManager
    private lateinit var aiAssistant: AiAssistantManager

    private val handler = Handler(Looper.getMainLooper())
    private val mediaScanExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var lastUiLoadGen = 0L
    private var mainListAdapter: BaseAdapter? = null
    private var toolOpenedAtMs = System.currentTimeMillis()
    private var isToolWindowOpen = true
    private var lastBackPlayerAtMs = 0L
    private var lastMainGestureAtMs = 0L

    // Navigation & List State
    private var currentTab = "home"
    private var isInsideFolder = false
    private var openedFolderFromHome = false
    private var isVirtualMediaSwitcherActive = false
    private var returnToAiAfterNavigation = false
    private var homeFolderMediaFilter = "all"
    private var currentFolderPath = ""
    private var currentActivePlaylist: PlaylistData? = null
    private var currentPlaylistFilter = "all"

    private var folderListItems = mutableListOf<MediaFolderItem>()
    private var currentFileListItems = mutableListOf<TrackQueueItem>()
    private var displayItems = mutableListOf<DisplayRowItem>()
    private var activePinnedItems = mutableListOf<PinnedItem>()
    private var activeSearchQueueItems: List<TrackQueueItem>? = null

    // Selection Mode
    private var isFileSelectionMode = false
    private val selectedFilesMap = mutableMapOf<String, Boolean>()
    private var selectionContextMode = "folder"
    private var selectionScope = "files"

    // Playlist Picker
    private var pickerPlaylistName = ""
    private var pickerEditExisting = false
    private var pickerCurrentFilter = "all"
    private var pickerInsideFolder = false
    private var pickerCurrentFolder = ""
    private var pickerAllFiles = mutableListOf<TrackQueueItem>()
    private val pickerSelectedMap = mutableMapOf<String, Boolean>()
    private var pickerDisplayedRows = mutableListOf<DisplayRowItem>()

    // Bookmarks playback state
    private var isPlayingFromBookmarks = false
    private var activePlayingBookmark: BookmarkItem? = null
    private var activeBookmarkType = ""
    private var returnToBookmarksAfterPlayer = false

    private var isUpdatingSearchText = false
    private var lastMainListPos = 0

    // Views
    private lateinit var layoutTopBar: View
    private lateinit var btnGoBack: Button
    private lateinit var appTitleHeading: TextView
    private lateinit var searchEditText: EditText
    private lateinit var btnSortBy: Button
    private lateinit var btnTopMoreOptions: Button

    private lateinit var layoutSelectionTopBar: View
    private lateinit var btnExitSelectionMode: Button
    private lateinit var tvSelectionCount: TextView
    private lateinit var btnSelectionSelectAll: Button

    private lateinit var layoutFolderPickerBar: View
    private lateinit var btnFolderSelectAll: Button

    private lateinit var homeQuickButtonsGrid: GridView
    private lateinit var pinnedDividerTop: View
    private lateinit var layoutPinnedHeading: TextView
    private lateinit var pinnedGridView: GridView
    private lateinit var pinnedDividerBottom: View
    private lateinit var layoutSubHeading: TextView
    private lateinit var layoutNoResultsHeading: TextView

    private lateinit var layoutPickerTopControls: View
    private lateinit var btnPickerFilterAll: Button
    private lateinit var btnPickerFilterAudio: Button
    private lateinit var btnPickerFilterVideo: Button
    private lateinit var btnPickerFilterFolders: Button
    private lateinit var btnPickerSelectAll: Button

    private lateinit var layoutPlaylistViewBar: View
    private lateinit var btnPlPlayAll: Button
    private lateinit var btnPlShuffleAll: Button
    private lateinit var btnPlShare: Button
    private lateinit var btnPlSelectFilter: Button
    private lateinit var btnPlAddItems: Button

    private lateinit var layoutBrowserView: View
    private lateinit var mainListView: ListView

    private lateinit var layoutSelectionBottomBar: View
    private lateinit var btnSelShare: Button
    private lateinit var btnSelDelete: Button
    private lateinit var btnSelAddPlaylist: Button
    private lateinit var btnSelMoreOptions: Button

    private lateinit var layoutHomeMiniPlayer: View
    private lateinit var layoutPlayLastBar: View
    private lateinit var btnPlayLast: Button
    private lateinit var layoutPlaylistsBar: View
    private lateinit var btnCreatePlaylist: Button
    private lateinit var layoutPickerBottomBar: View
    private lateinit var btnPickerDone: Button

    private lateinit var layoutPlayerView: View
    private lateinit var layoutUndoDeleteBar: View
    private lateinit var layoutBottomBar: View
    private lateinit var tabHome: Button
    private lateinit var tabAudio: Button
    private lateinit var tabVideo: Button
    private lateinit var tabSettings: Button

    private var pendingCopyMoveSources: List<String>? = null
    private var pendingCopyMoveIsMove = false
    private var pendingCopyMoveDone: (() -> Unit)? = null

    private val folderTreeLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val srcs = pendingCopyMoveSources
        val isMv = pendingCopyMoveIsMove
        val done = pendingCopyMoveDone
        pendingCopyMoveSources = null
        pendingCopyMoveDone = null
        if (uri != null && srcs != null) {
            val path = uri.path?.replace("/tree/primary:", "/storage/emulated/0/")
            if (path != null && File(path).exists()) {
                dialogs.executeCopyOrMoveToFolder(srcs, path, isMv) { done?.invoke() }
            }
        }
    }

    private val backupFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            settings.handlePickedBackupUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = ConfigManager(this)
        applyThemeMode(config.getAppTheme())
        setContentView(R.layout.activity_main)
        toolOpenedAtMs = System.currentTimeMillis()

        bindViews()
        initControllers()
        wireUiListeners()
        requestRuntimePermissionsIfNeeded()

        config.runAutoCacheCleanup("startup")
        setupHomeQuickButtonsGrid()
        handleStartupTab()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun isStartupTouchGuardActive(): Boolean = (System.currentTimeMillis() - toolOpenedAtMs) < 120L

    private fun bindViews() {
        layoutTopBar = findViewById(R.id.layout_topBar)
        btnGoBack = findViewById(R.id.btn_goBack)
        appTitleHeading = findViewById(R.id.app_title_heading)
        searchEditText = findViewById(R.id.searchEditText)
        btnSortBy = findViewById(R.id.btn_sortBy)
        btnTopMoreOptions = findViewById(R.id.btn_topMoreOptions)

        layoutSelectionTopBar = findViewById(R.id.layout_selectionTopBar)
        btnExitSelectionMode = findViewById(R.id.btn_exitSelectionMode)
        tvSelectionCount = findViewById(R.id.tv_selectionCount)
        btnSelectionSelectAll = findViewById(R.id.btn_selectionSelectAll)

        layoutFolderPickerBar = findViewById(R.id.layout_folderPickerBar)
        btnFolderSelectAll = findViewById(R.id.btn_folderSelectAll)

        homeQuickButtonsGrid = findViewById(R.id.homeQuickButtonsGrid)
        pinnedDividerTop = findViewById(R.id.pinnedDividerTop)
        layoutPinnedHeading = findViewById(R.id.layout_pinnedHeading)
        pinnedGridView = findViewById(R.id.pinnedGridView)
        pinnedDividerBottom = findViewById(R.id.pinnedDividerBottom)
        layoutSubHeading = findViewById(R.id.layout_subHeading)
        layoutNoResultsHeading = findViewById(R.id.layout_noResultsHeading)

        layoutPickerTopControls = findViewById(R.id.layout_pickerTopControls)
        btnPickerFilterAll = findViewById(R.id.btn_pickerFilterAll)
        btnPickerFilterAudio = findViewById(R.id.btn_pickerFilterAudio)
        btnPickerFilterVideo = findViewById(R.id.btn_pickerFilterVideo)
        btnPickerFilterFolders = findViewById(R.id.btn_pickerFilterFolders)
        btnPickerSelectAll = findViewById(R.id.btn_pickerSelectAll)

        layoutPlaylistViewBar = findViewById(R.id.layout_playlistViewBar)
        btnPlPlayAll = findViewById(R.id.btn_plPlayAll)
        btnPlShuffleAll = findViewById(R.id.btn_plShuffleAll)
        btnPlShare = findViewById(R.id.btn_plShare)
        btnPlSelectFilter = findViewById(R.id.btn_plSelectFilter)
        btnPlAddItems = findViewById(R.id.btn_plAddItems)

        layoutBrowserView = findViewById(R.id.layout_browserView)
        mainListView = findViewById(R.id.mainListView)

        layoutSelectionBottomBar = findViewById(R.id.layout_selectionBottomBar)
        btnSelShare = findViewById(R.id.btn_selShare)
        btnSelDelete = findViewById(R.id.btn_selDelete)
        btnSelAddPlaylist = findViewById(R.id.btn_selAddPlaylist)
        btnSelMoreOptions = findViewById(R.id.btn_selMoreOptions)

        layoutHomeMiniPlayer = findViewById(R.id.layout_homeMiniPlayer)
        layoutPlayLastBar = findViewById(R.id.layout_playLastBar)
        btnPlayLast = findViewById(R.id.btn_playLast)
        layoutPlaylistsBar = findViewById(R.id.layout_playlistsBar)
        btnCreatePlaylist = findViewById(R.id.btn_createPlaylist)
        layoutPickerBottomBar = findViewById(R.id.layout_pickerBottomBar)
        btnPickerDone = findViewById(R.id.btn_pickerDone)

        layoutPlayerView = findViewById(R.id.layout_playerView)
        layoutUndoDeleteBar = findViewById(R.id.layout_undoDeleteBar)
        layoutBottomBar = findViewById(R.id.layout_bottomBar)
        tabHome = findViewById(R.id.tab_home)
        tabAudio = findViewById(R.id.tab_audio)
        tabVideo = findViewById(R.id.tab_video)
        tabSettings = findViewById(R.id.tab_settings)
    }

    private fun initControllers() {
        dsp = EqualizerDspEngine(this, config)
        player = PlayerController(this, config, dsp).apply {
            layoutPlayerView = this@MainActivity.layoutPlayerView
            playerTopControlsGroup = findViewById(R.id.playerTopControlsGroup)
            playerBottomControlsGroup = findViewById(R.id.playerBottomControlsGroup)
            idPlayerVideoContainer = findViewById(R.id.id_playerVideoContainer)
            idPlayerVideoSurface = findViewById(R.id.id_playerVideoSurface)
            idPlayerEmptyPlayingArea = findViewById(R.id.id_playerEmptyPlayingArea)
            idSongName = findViewById(R.id.id_songName)
            idStartTime = findViewById(R.id.id_startTime)
            idEndTime = findViewById(R.id.id_endTime)
            idProgress = findViewById(R.id.id_Progress)
            playPauseButton = findViewById(R.id.playPauseButton)
            idReplayButton = findViewById(R.id.id_replayButton)
            idRewindButton = findViewById(R.id.id_rewindButton)
            idForwardButton = findViewById(R.id.id_forwardButton)
            speedToggleButton = findViewById(R.id.speedToggleButton)
            loopToggleButton = findViewById(R.id.loopToggleButton)
            btnPlayerBgPlay = findViewById(R.id.btn_playerBgPlay)
            btnUnlockScreen = findViewById(R.id.btn_unlockScreen)
            btnPlayerBookmark = findViewById(R.id.btn_playerBookmark)
            btnChangeOrientation = findViewById(R.id.btn_changeOrientation)
            favToggleButton = findViewById(R.id.favToggleButton)

            layoutHomeMiniPlayer = this@MainActivity.layoutHomeMiniPlayer
            layoutPlayLastBar = this@MainActivity.layoutPlayLastBar
            idMiniPlayerTitle = findViewById(R.id.id_miniPlayerTitle)
            miniPlayPauseBtn = findViewById(R.id.miniPlayPauseBtn)
            idMiniRewindBtn = findViewById(R.id.id_miniRewindBtn)
            idMiniForwardBtn = findViewById(R.id.id_miniForwardBtn)
        }
        dialogs = DialogsManager(this, config, player).apply {
            layoutUndoDeleteBar = this@MainActivity.layoutUndoDeleteBar
            tvUndoDeleteMsg = findViewById(R.id.tv_undoDeleteMsg)
            btnUndoDeleteAction = findViewById(R.id.btn_undoDeleteAction)
        }
        settings = SettingsManager(this, config, player, dsp, dialogs)
        onlineStream = OnlineStreamManager(this, config, player, dsp, dialogs)
        aiAssistant = AiAssistantManager(this, config, player, dsp, dialogs, onlineStream)

        // Wire cross-module callbacks
        settings.onPickBackupFile = {
            runCatching { backupFileLauncher.launch(arrayOf("*/*")) }
        }
        onlineStream.onPlayLocalFile = { name, path ->
            openDedicatedPlayerScreen(TrackQueueItem(name, path, "folder"), false)
        }
        dsp.onEqualizerGesture = { key ->
            val handled = config.isGestureControlsEnabled() && config.getGestureAction(key) != "none"
            if (handled) executeConfiguredGestureAction(key)
            handled
        }
        dsp.onEqualizerMediaKey = { code -> player.dispatchMediaKeyAction(code, true) }
        player.onSpeak = { /* Non-AI toggles/notifications stay silent; system screen reader handles them */ }
        player.onUpdateFavoriteUI = { updateFavoriteButtonUI() }
        player.onRegisterChildDialog = { dialogs.registerChildDialog(it) }
        player.isAnyChildDialogShowing = { dialogs.isAnyChildDialogShowing() }
        player.isToolWindowOpen = { isToolWindowOpen }
        player.currentTabProvider = { currentTab }
        player.isInsideFolderProvider = { isInsideFolder }
        player.isSelectionModeProvider = { isFileSelectionMode }
        player.onExecuteGestureAction = { key -> executeConfiguredGestureAction(key) }
        player.onShowSpeedDialog = { dialogs.showSpeedSelectorDialog() }
        player.onShowSingleSeekDialog = { kind -> dialogs.showSingleSeekIntervalDialog(kind) }
        player.onTriggerOneShotVoice = { aiAssistant.startOneShotVoiceCommand() }
        player.onOnlineStreamMediaKey = { code -> onlineStream.dispatchOnlineStreamMediaKey(code) }
        player.isOnlineStreamActive = { onlineStream.isOnlineStreamActive }
        player.onBookmarkTrimRequested = { baseName, path, startMs, endMs ->
            Thread {
                val isAud = config.getMediaTypeByExt(File(path).name) != "video"
                val clip = dialogs.createBookmarkTrimmedClip(path, baseName, startMs, endMs, isAud)
                config.addBookmark(baseName, path, startMs, endMs, clip ?: "")
                handler.post { player.safeSpeak("Advance bookmark saved") }
            }.start()
        }
        player.onBookmarkSegmentsTrimRequested = { baseName, segs ->
            Thread {
                val first = segs.first()
                val isAud = segs.all { config.getMediaTypeByExt(File(it.filePath).name) != "video" }
                val clip = dialogs.createBookmarkMergedClip(segs, baseName, isAud)
                val totalDur = segs.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }
                config.addBookmark(baseName, first.filePath, first.startMs, first.startMs + totalDur, clip ?: "")
                handler.post { player.safeSpeak("Advance bookmark saved") }
            }.start()
        }

        dialogs.currentTabProvider = { currentTab }
        dialogs.currentPlaylistFilterProvider = { currentPlaylistFilter }
        dialogs.setCurrentPlaylistFilter = { currentPlaylistFilter = it }
        dialogs.isFileInFavorites = { isFileInFavorites(it) }
        dialogs.updateFavoriteButtonUI = { updateFavoriteButtonUI() }
        dialogs.refreshCurrentActiveListView = { refreshCurrentActiveListView() }
        dialogs.refreshPlaylistTracksView = { refreshPlaylistTracksView() }
        dialogs.applyFolderSorting = { applyFolderSorting(it) }
        dialogs.applyFileSorting = { applyFileSorting(it) }
        dialogs.applyFolderPickerSorting = { settings.applyFolderPickerSorting(it) }
        dialogs.refreshPickerView = { refreshPickerView() }
        dialogs.startPlaylistPicker = { name, add -> startPlaylistPicker(name, add) }
        dialogs.openDedicatedPlayer = { item, fromMini -> openDedicatedPlayerScreen(item, fromMini) }
        dialogs.closeDedicatedPlayer = { fromBack -> closeDedicatedPlayerScreen(fromBack) }
        dialogs.showEditorPlaceholder = { showEditorPlaceholderDialog() }
        dialogs.isPlayingFromBookmarksProvider = { isPlayingFromBookmarks }
        dialogs.activePlayingBookmarkProvider = { activePlayingBookmark }
        dialogs.activeBookmarkTypeProvider = { activeBookmarkType }
        dialogs.clearActiveBookmarkState = {
            isPlayingFromBookmarks = false
            activePlayingBookmark = null
            activeBookmarkType = ""
        }
        dialogs.onFolderTreePickerRequested = { srcs, isMv, done ->
            pendingCopyMoveSources = srcs
            pendingCopyMoveIsMove = isMv
            pendingCopyMoveDone = done
            folderTreeLauncher.launch(null)
        }

        settings.onSetTab = { currentTab = it }
        settings.onBindListItems = { labels ->
            displayItems.clear()
            labels.forEach { displayItems.add(DisplayRowItem(it)) }
            bindMainListView()
        }
        settings.onSetTitleAndSubHeading = { t, sub ->
            appTitleHeading.text = t
            layoutSubHeading.text = sub
        }
        settings.onSetGoBackText = { btnGoBack.text = it }
        settings.onUpdateTabButtons = { updateTabButtonsUI() }
        settings.onHideNonSettingsBars = {
            homeQuickButtonsGrid.visibility = View.GONE
            pinnedDividerTop.visibility = View.GONE
            layoutPinnedHeading.visibility = View.GONE
            pinnedGridView.visibility = View.GONE
            pinnedDividerBottom.visibility = View.GONE
            layoutPlayLastBar.visibility = View.GONE
            layoutHomeMiniPlayer.visibility = View.GONE
            layoutPlaylistsBar.visibility = View.GONE
            layoutPlaylistViewBar.visibility = View.GONE
            layoutPickerTopControls.visibility = View.GONE
            layoutPickerBottomBar.visibility = View.GONE
            btnTopMoreOptions.visibility = View.GONE
            layoutBottomBar.visibility = View.VISIBLE
        }
        settings.onShowFolderPickerBars = { show ->
            layoutFolderPickerBar.visibility = if (show) View.VISIBLE else View.GONE
        }
        settings.onSetSortSearchVisible = { sortVis, searchVis ->
            btnSortBy.visibility = if (sortVis) View.VISIBLE else View.GONE
            searchEditText.visibility = if (searchVis) View.VISIBLE else View.GONE
        }
        settings.onClearSearch = { safeClearSearch() }
        settings.onHideKeyboard = { hideKeyboard() }
        settings.onApplyThemeMode = { applyThemeMode(it) }
        settings.onLoadHomeScreen = { loadHomeScreen() }
        settings.onSetBottomBarVisible = { vis -> layoutBottomBar.visibility = if (vis) View.VISIBLE else View.GONE }
        settings.onSetSubHeadingVisible = { vis -> layoutSubHeading.visibility = if (vis) View.VISIBLE else View.GONE }
        settings.onSetGoBackVisible = { vis -> btnGoBack.visibility = if (vis) View.VISIBLE else View.GONE }

        onlineStream.onOpenAskAi = { title, url, site, isVid, pos ->
            aiAssistant.openOnlineStreamAskAi(title, url, site, isVid, pos)
        }
        onlineStream.onTriggerVoiceCmd = { aiAssistant.startOneShotVoiceCommand() }

        aiAssistant.onOpenTab = { tab ->
            when (tab.lowercase()) {
                "audio", "folders" -> { returnToAiAfterNavigation = true; loadAudioFolders() }
                "video" -> { returnToAiAfterNavigation = true; loadVideoFolders() }
                "settings" -> { returnToAiAfterNavigation = true; settings.loadSettingsScreen() }
                "favorites" -> { returnToAiAfterNavigation = true; loadFavoritesScreen() }
                "playlists" -> { returnToAiAfterNavigation = true; loadPlaylistsScreen() }
                "bookmarks" -> loadBookmarksScreen()
                "recent" -> { returnToAiAfterNavigation = true; loadRecentHistoryScreen() }
                "online_stream", "online" -> onlineStream.openOnlineStream()
                "ai" -> aiAssistant.openHomeAi()
                else -> loadHomeScreen()
            }
        }
        aiAssistant.onOpenSettingsSection = { sec ->
            when (sec.lowercase()) {
                "equalizer" -> {
                    returnToAiAfterNavigation = true
                    settings.loadSettingsScreen()
                    dsp.showEqualizerDialog("settings")
                }
                "theme" -> {
                    returnToAiAfterNavigation = true
                    settings.loadSettingsScreen()
                    settings.showThemeSelectorPage()
                }
                "ai" -> aiAssistant.openHomeAi()
                "backup", "updates", "about" -> showTopMoreOptionsDialog()
                else -> {
                    returnToAiAfterNavigation = true
                    settings.loadSettingsScreen()
                    settings.openSettingsSection(sec.lowercase())
                }
            }
        }
        aiAssistant.onOpenFolderByName = { q ->
            val cleanQ = q.trim().lowercase()
            val targetPath = when {
                cleanQ == "all audio" || cleanQ == "__all_audio__" -> "__ALL_AUDIO__"
                cleanQ == "all video" || cleanQ == "__all_video__" -> "__ALL_VIDEO__"
                else -> {
                    val flds = config.scanAllDeviceMediaFolders("all", false)
                    (flds.firstOrNull { it.name.equals(q.trim(), true) }
                        ?: flds.firstOrNull { it.name.lowercase().contains(cleanQ) })?.path
                }
            }
            if (targetPath != null) {
                returnToAiAfterNavigation = true
                openFolderFiles(targetPath)
                true
            } else false
        }
        aiAssistant.onOpenBookmarks = { loadBookmarksScreen() }
        aiAssistant.onOpenFavorites = { loadFavoritesScreen() }
        aiAssistant.onOpenPlaylists = { loadPlaylistsScreen() }
        aiAssistant.onClickFocused = {
            val focused = currentFocus ?: window?.decorView?.findFocus()
            if (focused != null && focused.isClickable) {
                focused.performClick()
                true
            } else false
        }
        aiAssistant.onClickButtonByName = { labelQuery ->
            val rootView = findViewById<View>(R.id.rootLayout)
            val v = if (rootView != null) findClickableViewByLabel(rootView, labelQuery) else null
            if (v != null) {
                v.performClick()
                true
            } else false
        }
        aiAssistant.onGetFileInfo = { q ->
            val cleanQ = q.trim().lowercase()
            val curPath = player.currentSoundFilePath
            val targetFile = if (cleanQ.isBlank() || cleanQ == "current" || cleanQ == "this") {
                curPath?.let { File(it) }?.takeIf { it.exists() }
            } else {
                val all = player.scanFolderMedia("__ALL_MEDIA__")
                (all.firstOrNull { it.displayName.lowercase() == cleanQ }
                    ?: all.firstOrNull { it.displayName.lowercase().contains(cleanQ) })?.let { File(it.filePath) }
                    ?: curPath?.let { File(it) }?.takeIf { it.exists() }
            }
            if (targetFile != null && targetFile.exists()) {
                val type = config.getMediaTypeByExt(targetFile.name) ?: "media"
                val mb = String.format(java.util.Locale.US, "%.2f MB", targetFile.length() / (1024.0 * 1024.0))
                var durTxt = ""
                var resTxt = ""
                runCatching {
                    val mmr = android.media.MediaMetadataRetriever()
                    mmr.setDataSource(targetFile.absolutePath)
                    val dMs = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    if (dMs > 0) durTxt = ", duration: ${player.formatTime(dMs.toInt())}"
                    if (type == "video") {
                        val w = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                        val h = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        if (!w.isNullOrEmpty() && !h.isNullOrEmpty()) resTxt = ", resolution: ${w}x$h"
                    }
                    mmr.release()
                }
                val isCur = curPath == targetFile.absolutePath
                val posTxt = if (isCur) ", current position: ${player.formatTime(player.currentPosition)} (${if (player.isPlaying) "Playing" else "Paused"})" else ""
                "File: ${targetFile.name}\nFolder: ${targetFile.parentFile?.name ?: "Storage"}\nType: $type, Size: $mb$durTxt$resTxt$posTxt"
            } else {
                "No matching file found."
            }
        }
        aiAssistant.onListFolderFiles = { folderQ, mType ->
            val flds = config.scanAllDeviceMediaFolders("all", false)
            val cleanQ = folderQ.trim().lowercase()
            val fld = flds.firstOrNull { it.name.equals(folderQ.trim(), true) }
                ?: flds.firstOrNull { it.name.lowercase().contains(cleanQ) }
            if (fld != null) {
                val files = File(fld.path).listFiles()?.filter { f ->
                    val ext = config.getMediaTypeByExt(f.name)
                    f.isFile && ext != null && (mType == "all" || ext == mType)
                }?.sortedBy { it.name.lowercase() } ?: emptyList()
                val totalMb = String.format(java.util.Locale.US, "%.1f MB", files.sumOf { it.length() } / (1024.0 * 1024.0))
                val names = files.take(15).mapIndexed { i, f -> "${i + 1}. ${f.name}" }.joinToString("\n")
                val more = if (files.size > 15) "\n...and ${files.size - 15} more." else ""
                "Folder '${fld.name}' has ${files.size} file(s) ($totalMb):\n$names$more"
            } else {
                "Folder '$folderQ' not found. Available folders: ${flds.take(12).joinToString(", ") { it.name }}"
            }
        }
        aiAssistant.onCreatePlaylistByName = { name ->
            val clean = name.trim()
            val pls = config.loadAllPlaylists()
            if (pls.any { it.name.equals(clean, true) }) {
                "Playlist '$clean' already exists."
            } else {
                pls.add(0, PlaylistData(clean, mutableListOf()))
                config.saveAllPlaylists(pls)
                if (currentTab == "playlists") loadPlaylistsScreen()
                "Created playlist '$clean'."
            }
        }
        aiAssistant.onSetSeekInterval = { kind, value, unit ->
            val u = if (unit.lowercase().startsWith("m")) "minutes" else "seconds"
            if (kind.lowercase().startsWith("r")) {
                config.saveRewindConfig(value.coerceAtLeast(1), u)
            } else {
                config.saveForwardConfig(value.coerceAtLeast(1), u)
            }
            player.updateSeekButtonsLabels()
            "Updated $kind interval to $value $u."
        }
        aiAssistant.onClosePlayer = {
            if (player.isDedicatedPlayerVisible()) closeDedicatedPlayerScreen(false)
        }
        aiAssistant.onPlayLastTrack = {
            playLastTrackClicked()
            "Playing last track."
        }
        aiAssistant.onToggleFavorite = {
            toggleFavoriteCurrentTrack()
            "Toggled favorite."
        }
        aiAssistant.onPlayMediaByName = { q, mType -> playMediaByNameForAi(q, mType) }
        aiAssistant.onPlayPendingChoice = { idx -> playPendingChoiceForAi(idx) }

        player.initVideoSurfaceHolder()
        player.bindPlayerGestures()
        player.attachTouchDuckingDetector(findViewById(R.id.rootLayout))
        player.registerReceivers()
        player.registerShakeDetector()
        player.ensureMediaSession()
        checkForAppUpdateInBackground()
    }

    private fun wireUiListeners() {
        btnGoBack.isSoundEffectsEnabled = false
        btnSortBy.isSoundEffectsEnabled = false
        btnTopMoreOptions.isSoundEffectsEnabled = false
        btnGoBack.setOnClickListener { config.playClickSound(null); handleGoBack() }
        btnSortBy.setOnClickListener { config.playClickSound(null); dialogs.showSortDialog() }
        btnTopMoreOptions.setOnClickListener { config.playClickSound(null); showTopMoreOptionsDialog() }

        btnExitSelectionMode.setOnClickListener { exitFileSelectionMode() }
        btnSelectionSelectAll.setOnClickListener { toggleSelectionSelectAll() }
        btnFolderSelectAll.setOnClickListener { settings.toggleFolderPickerSelectAll() }

        btnSelShare.setOnClickListener { handleSelectionActionShare() }
        btnSelDelete.setOnClickListener { handleSelectionActionDelete() }
        btnSelAddPlaylist.setOnClickListener { handleSelectionActionAddToPlaylist() }
        btnSelMoreOptions.setOnClickListener { showSelectionMoreOptionsDialog() }

        btnPlayLast.setOnClickListener { if (!isStartupTouchGuardActive()) playLastTrackClicked() }
        btnCreatePlaylist.setOnClickListener { dialogs.promptCreatePlaylistName() }
        btnPickerDone.setOnClickListener { finalizeCreatePlaylist() }

        btnPickerFilterAll.setOnClickListener { pickerCurrentFilter = "all"; pickerInsideFolder = false; refreshPickerView() }
        btnPickerFilterAudio.setOnClickListener { pickerCurrentFilter = "audio"; pickerInsideFolder = false; refreshPickerView() }
        btnPickerFilterVideo.setOnClickListener { pickerCurrentFilter = "video"; pickerInsideFolder = false; refreshPickerView() }
        btnPickerFilterFolders.setOnClickListener { pickerCurrentFilter = "folders"; pickerInsideFolder = false; refreshPickerView() }
        btnPickerSelectAll.setOnClickListener { togglePickerSelectAll() }

        btnPlPlayAll.setOnClickListener {
            if (currentFileListItems.isNotEmpty()) {
                player.isShuffleActivated = false
                player.resetShuffleHistory()
                openDedicatedPlayerScreen(currentFileListItems[0], false)
            }
        }
        btnPlShuffleAll.setOnClickListener {
            if (currentFileListItems.isNotEmpty()) {
                player.isShuffleActivated = true
                player.resetShuffleHistory()
                val rnd = Random.nextInt(currentFileListItems.size)
                player.shufflePlayedHistory.add(currentFileListItems[rnd].filePath)
                openDedicatedPlayerScreen(currentFileListItems[rnd], false)
            }
        }
        btnPlShare.setOnClickListener { shareCurrentPlaylist() }
        btnPlSelectFilter.setOnClickListener { dialogs.showSelectFilterDialog() }
        btnPlAddItems.setOnClickListener {
            currentActivePlaylist?.let { startPlaylistPicker(it.name, true) }
        }

        // Mini player
        findViewById<TextView>(R.id.id_miniPlayerTitle).setOnClickListener {
            player.ensurePlaybackQueueLoaded()
            player.currentSoundFilePath?.let { p ->
                openDedicatedPlayerScreen(TrackQueueItem(File(p).name, p), true)
            }
        }
        findViewById<Button>(R.id.btn_closeMiniPlayer).setOnClickListener { player.stopCurrentPlayback() }
        findViewById<Button>(R.id.btn_miniPrev).setOnClickListener { player.playPreviousTrack() }
        findViewById<Button>(R.id.id_miniRewindBtn).setOnClickListener { player.rewind10Seconds() }
        findViewById<Button>(R.id.miniPlayPauseBtn).setOnClickListener { player.stopPauseButtonClicked() }
        findViewById<Button>(R.id.id_miniForwardBtn).setOnClickListener { player.fastForward10Seconds() }
        findViewById<Button>(R.id.btn_miniNext).setOnClickListener { player.playNextTrack() }

        // Dedicated player
        findViewById<Button>(R.id.btn_closePlayer).setOnClickListener { closeDedicatedPlayerScreen(false) }
        findViewById<Button>(R.id.btn_playerMoreOptions).setOnClickListener { dialogs.showMoreOptionsDialog() }
        findViewById<Button>(R.id.speedToggleButton).setOnClickListener { player.togglePlaybackSpeed() }
        findViewById<Button>(R.id.favToggleButton).setOnClickListener { toggleFavoriteCurrentTrack() }
        findViewById<Button>(R.id.btn_openEqualizer).setOnClickListener { dsp.showEqualizerDialog("player") }
        findViewById<Button>(R.id.loopToggleButton).setOnClickListener { player.toggleLoopMode() }
        findViewById<Button>(R.id.btn_playerBookmark).setOnClickListener { player.toggleBookmarkRecording() }
        findViewById<Button>(R.id.btn_playerBgPlay).setOnClickListener { player.togglePlayerScreenLock() }
        findViewById<Button>(R.id.btn_playerAi).setOnClickListener { showAiPlaceholderDialog() }
        findViewById<Button>(R.id.btn_playerVoiceCmd).setOnClickListener { aiAssistant.startOneShotVoiceCommand() }
        findViewById<Button>(R.id.btn_changeOrientation).setOnClickListener { player.toggleVideoOrientation() }

        findViewById<Button>(R.id.id_previousButton).setOnClickListener { player.playPreviousTrack() }
        findViewById<Button>(R.id.id_rewindButton).setOnClickListener { player.rewind10Seconds() }
        findViewById<Button>(R.id.playPauseButton).setOnClickListener { player.stopPauseButtonClicked() }
        findViewById<Button>(R.id.id_replayButton).setOnClickListener { player.replayCurrentTrack() }
        findViewById<Button>(R.id.id_forwardButton).setOnClickListener { player.fastForward10Seconds() }
        findViewById<Button>(R.id.id_nextButton).setOnClickListener { player.playNextTrack() }

        findViewById<SeekBar>(R.id.id_Progress).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    player.idStartTime?.text = player.formatTime(progress)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                sb?.let { player.seekToPosition(it.progress) }
            }
        })

        findViewById<Button>(R.id.btn_undoDeleteAction).setOnClickListener { dialogs.undoPendingDelete() }

        // Bottom tabs
        tabHome.isSoundEffectsEnabled = false
        tabAudio.isSoundEffectsEnabled = false
        tabVideo.isSoundEffectsEnabled = false
        tabSettings.isSoundEffectsEnabled = false
        tabHome.setOnClickListener { returnToAiAfterNavigation = false; config.playClickSound(null); loadHomeScreen() }
        tabAudio.setOnClickListener { returnToAiAfterNavigation = false; config.playClickSound(null); loadAudioFolders() }
        tabVideo.setOnClickListener { returnToAiAfterNavigation = false; config.playClickSound(null); loadVideoFolders() }
        tabSettings.setOnClickListener { returnToAiAfterNavigation = false; config.playClickSound(null); settings.loadSettingsScreen() }

        searchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                if (!isUpdatingSearchText) searchFilesOrFolders(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        mainListView.setOnItemClickListener { _, _, pos, _ ->
            if (isStartupTouchGuardActive()) return@setOnItemClickListener
            config.playClickSound(null)
            lastMainListPos = pos
            handleMainListClick(pos)
        }
        mainListView.setOnItemLongClickListener { _, _, pos, _ ->
            handleMainListLongClick(pos)
            true
        }

        bindTabSwipe(mainListView)
        bindTabSwipe(layoutBottomBar)
    }

    private fun handleStartupTab() {
        val rawMode = config.getDefaultStartupTab()
        val mode = if (rawMode == "last") config.getLastOpenedTab() else rawMode
        when {
            mode == "audio" -> loadAudioFolders()
            mode == "video" -> loadVideoFolders()
            mode == "settings" -> settings.loadSettingsScreen()
            mode == "feature:favorites" -> { loadHomeScreen(); loadFavoritesScreen() }
            mode == "feature:playlists" -> { loadHomeScreen(); loadPlaylistsScreen() }
            mode == "feature:bookmarks" -> { loadHomeScreen(); loadBookmarksScreen() }
            mode == "feature:online_stream" -> { loadHomeScreen(); onlineStream.openOnlineStream() }
            mode == "feature:ai" -> { loadHomeScreen(); showAiPlaceholderDialog() }
            mode == "feature:recent" -> { loadHomeScreen(); loadRecentHistoryScreen() }
            mode.startsWith("folder:") -> {
                loadHomeScreen()
                val target = mode.removePrefix("folder:")
                currentTab = "home"
                openedFolderFromHome = true
                if (target.startsWith("__ALL_") || File(target).exists()) openFolderFiles(target)
            }
            else -> loadHomeScreen()
        }
    }

    private fun setupHomeQuickButtonsGrid() {
        val items = listOf("Favorites", "Playlists", "Bookmarks", "Editor", "AI", "Online Stream", "Downloader")
        homeQuickButtonsGrid.adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(p: Int) = items[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                val v = cv ?: LayoutInflater.from(this@MainActivity).inflate(R.layout.item_pinned_tile, parent, false)
                v.findViewById<TextView>(R.id.pinnedItemTitle).text = items[p]
                return v
            }
        }
        homeQuickButtonsGrid.setOnItemClickListener { _, _, pos, _ ->
            if (isStartupTouchGuardActive()) return@setOnItemClickListener
            config.playClickSound(null)
            when (pos) {
                0 -> loadFavoritesScreen()
                1 -> loadPlaylistsScreen()
                2 -> loadBookmarksScreen()
                3 -> showEditorPlaceholderDialog()
                4 -> showAiPlaceholderDialog()
                5 -> onlineStream.openOnlineStream()
                6 -> onlineStream.openDownloaderScreen()
            }
        }
    }

    private fun refreshHomePinnedGrid() {
        if (currentTab != "home" || isInsideFolder) {
            pinnedDividerTop.visibility = View.GONE
            layoutPinnedHeading.visibility = View.GONE
            pinnedGridView.visibility = View.GONE
            pinnedDividerBottom.visibility = View.GONE
            return
        }
        activePinnedItems = config.loadPinnedList()
        if (activePinnedItems.isEmpty()) {
            layoutPinnedHeading.text = "No pinned items"
            pinnedGridView.visibility = View.GONE
            return
        }
        layoutPinnedHeading.text = "Pinned List (${activePinnedItems.size})"
        pinnedGridView.visibility = View.VISIBLE
        val rows = ceil(activePinnedItems.size / 2.0).toInt().coerceAtLeast(1)
        val density = resources.displayMetrics.density
        pinnedGridView.layoutParams = pinnedGridView.layoutParams.apply {
            height = (rows * 64 * density).toInt()
        }
        pinnedGridView.requestLayout()
        pinnedGridView.adapter = object : BaseAdapter() {
            override fun getCount() = activePinnedItems.size
            override fun getItem(p: Int) = activePinnedItems[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                val v = cv ?: LayoutInflater.from(this@MainActivity).inflate(R.layout.item_pinned_tile, parent, false)
                val item = activePinnedItems[p]
                val selPrefix = if (isFileSelectionMode && selectionScope == "pinned" && selectedFilesMap[item.path] == true) "[Sel] " else ""
                val suffix = if (item.isFolder) " (${item.count})" else ""
                v.findViewById<TextView>(R.id.pinnedItemTitle).text = "$selPrefix${item.name}$suffix"
                return v
            }
        }
        pinnedGridView.setOnItemClickListener { _, _, pos, _ ->
            if (isStartupTouchGuardActive() || pos !in activePinnedItems.indices) return@setOnItemClickListener
            config.playClickSound(null)
            val item = activePinnedItems[pos]
            if (isFileSelectionMode && selectionScope == "pinned") {
                selectedFilesMap[item.path] = !(selectedFilesMap[item.path] ?: false)
                updateSelectionModeUI()
                return@setOnItemClickListener
            }
            if (isFileSelectionMode) exitFileSelectionMode(true)
            if (item.isFolder) {
                openedFolderFromHome = true
                openFolderFiles(item.path)
            } else {
                val fileOnly = activePinnedItems.filter { !it.isFolder }.map { TrackQueueItem(it.name, it.path, "pinned") }
                currentFileListItems = fileOnly.toMutableList()
                player.isPlayingFromPinned = true
                openDedicatedPlayerScreen(TrackQueueItem(item.name, item.path, "pinned"), false)
            }
        }
        pinnedGridView.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos !in activePinnedItems.indices) return@setOnItemLongClickListener true
            val item = activePinnedItems[pos]
            if (isFileSelectionMode) exitFileSelectionMode(true)
            if (item.isFolder) {
                dialogs.showFolderLongPressDialog(item.path, item.name) { refreshHomePinnedGrid() }
            } else {
                dialogs.showFileLongPressDialog(item.path, "pinned") { refreshHomePinnedGrid() }
            }
            true
        }
    }

    // --- Screens ---
    fun loadHomeScreen() {
        currentTab = "home"
        isInsideFolder = false
        openedFolderFromHome = false
        isVirtualMediaSwitcherActive = false
        config.saveLastOpenedTab("home")
        safeClearSearch()
        hideKeyboard()

        btnGoBack.visibility = View.GONE
        appTitleHeading.text = "Advance Media Player"
        layoutSubHeading.visibility = View.VISIBLE
        layoutNoResultsHeading.visibility = View.GONE
        btnSortBy.visibility = View.GONE
        btnTopMoreOptions.visibility = View.VISIBLE
        searchEditText.visibility = View.VISIBLE
        homeQuickButtonsGrid.visibility = View.VISIBLE
        pinnedDividerTop.visibility = View.VISIBLE
        layoutPinnedHeading.visibility = View.VISIBLE
        pinnedDividerBottom.visibility = View.VISIBLE
        layoutPlaylistsBar.visibility = View.GONE
        layoutPlaylistViewBar.visibility = View.GONE
        layoutPickerTopControls.visibility = View.GONE
        layoutPickerBottomBar.visibility = View.GONE
        layoutFolderPickerBar.visibility = View.GONE
        layoutBottomBar.visibility = View.VISIBLE

        refreshHomePinnedGrid()
        updateTabButtonsUI()
        player.updateHomeMiniPlayerUI()

        if (config.isHomeShowAllFolders()) {
            val loadGen = ++lastUiLoadGen
            val fMode = config.getHomeFoldersFilter()
            homeFolderMediaFilter = fMode
            val hidden = config.loadHiddenFoldersMap()
            when (fMode) {
                "audio_folders", "video_folders", "all_folders", "" -> {
                    val effectiveMode = if (fMode.isEmpty()) {
                        config.setHomeFoldersFilter("all_folders")
                        homeFolderMediaFilter = "all_folders"
                        "all_folders"
                    } else fMode
                    val mediaType = when (effectiveMode) {
                        "audio_folders" -> "audio"
                        "video_folders" -> "video"
                        else -> "all"
                    }
                    val prefix = when (effectiveMode) {
                        "audio_folders" -> "Audio Folders"
                        "video_folders" -> "Video Folders"
                        else -> "All Folders"
                    }
                    val cached = config.scanAllDeviceMediaFolders(mediaType, false)
                        .filter { !hidden.contains(it.path) && !config.isPathPendingDelete(it.path) }
                        .toMutableList()
                    folderListItems = cached
                    layoutSubHeading.text = "$prefix (${cached.size} items)"
                    applyFolderSorting(config.folderSortMode)

                    val stale = cached.isEmpty() || (System.currentTimeMillis() - config.lastFolderScanAtMs) > 20_000L
                    if (stale) {
                        mediaScanExecutor.execute {
                            val fresh = config.scanAllDeviceMediaFolders(mediaType, true)
                                .filter { !hidden.contains(it.path) && !config.isPathPendingDelete(it.path) }
                                .toMutableList()
                            val prevKey = cached.map { "${it.path}:${it.count}" }
                            val freshKey = fresh.map { "${it.path}:${it.count}" }
                            if (freshKey != prevKey || cached.isEmpty()) {
                                runOnUiThread {
                                    if (loadGen == lastUiLoadGen && currentTab == "home" && !isInsideFolder) {
                                        folderListItems = fresh
                                        layoutSubHeading.text = "$prefix (${fresh.size} items)"
                                        applyFolderSorting(config.folderSortMode)
                                    }
                                }
                            }
                        }
                    }
                }
                "only_audio", "only_video" -> {
                    val vPath = if (fMode == "only_audio") "__ALL_AUDIO__" else "__ALL_VIDEO__"
                    val prefix = if (fMode == "only_audio") "All Audio" else "All Video"
                    val hasCache = config.cachedFolderTracks.containsKey(vPath)
                    if (hasCache) {
                        val files = player.scanFolderMedia(vPath)
                        currentFileListItems = files.toMutableList()
                        layoutSubHeading.text = "$prefix (${currentFileListItems.size} items)"
                        applyFileSorting(config.fileSortMode)
                    } else {
                        currentFileListItems = mutableListOf()
                        displayItems = mutableListOf()
                        layoutSubHeading.text = "$prefix (Loading...)"
                        bindMainListView()
                    }
                    val stale = !hasCache || (System.currentTimeMillis() - config.lastFolderScanAtMs) > 20_000L
                    if (stale) {
                        mediaScanExecutor.execute {
                            config.scanAllDeviceMediaFolders(if (fMode == "only_audio") "audio" else "video", true)
                            val fresh = player.scanFolderMedia(vPath)
                            runOnUiThread {
                                if (loadGen == lastUiLoadGen && currentTab == "home" && !isInsideFolder) {
                                    val prevPaths = currentFileListItems.map { it.filePath }
                                    val nextPaths = fresh.map { it.filePath }
                                    if (!hasCache || prevPaths != nextPaths) {
                                        currentFileListItems = fresh.toMutableList()
                                        layoutSubHeading.text = "$prefix (${currentFileListItems.size} items)"
                                        applyFileSorting(config.fileSortMode)
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    config.setHomeFoldersFilter("all_folders")
                    homeFolderMediaFilter = "all_folders"
                    val cached = config.scanAllDeviceMediaFolders("all", false)
                        .filter { !hidden.contains(it.path) && !config.isPathPendingDelete(it.path) }
                        .toMutableList()
                    folderListItems = cached
                    layoutSubHeading.text = "All Folders (${cached.size} items)"
                    applyFolderSorting(config.folderSortMode)

                    val stale = cached.isEmpty() || (System.currentTimeMillis() - config.lastFolderScanAtMs) > 20_000L
                    if (stale) {
                        mediaScanExecutor.execute {
                            val fresh = config.scanAllDeviceMediaFolders("all", true)
                                .filter { !hidden.contains(it.path) && !config.isPathPendingDelete(it.path) }
                                .toMutableList()
                            val prevKey = cached.map { "${it.path}:${it.count}" }
                            val freshKey = fresh.map { "${it.path}:${it.count}" }
                            if (freshKey != prevKey || cached.isEmpty()) {
                                runOnUiThread {
                                    if (loadGen == lastUiLoadGen && currentTab == "home" && !isInsideFolder) {
                                        folderListItems = fresh
                                        layoutSubHeading.text = "All Folders (${fresh.size} items)"
                                        applyFolderSorting(config.folderSortMode)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            ++lastUiLoadGen
            homeFolderMediaFilter = "all"
            layoutSubHeading.text = "Recently Played"
            val recs = config.loadRecentList().filter { File(it).exists() && !config.isPathPendingDelete(it) }
            currentFileListItems = recs.map { TrackQueueItem(File(it).name, it, "recent") }.toMutableList()
            displayItems = currentFileListItems.map { DisplayRowItem(it.displayName, isFile = true, filePath = it.filePath, contextMode = "recent") }.toMutableList()
            bindMainListView()
        }
    }

    fun loadAudioFolders() = loadMediaFolders("audio")
    fun loadVideoFolders() = loadMediaFolders("video")

    private fun loadMediaFolders(type: String) {
        currentTab = type
        isInsideFolder = false
        openedFolderFromHome = false
        config.saveLastOpenedTab(type)
        safeClearSearch()
        hideKeyboard()

        btnGoBack.visibility = View.GONE
        appTitleHeading.text = "Advance Media Player"
        layoutSubHeading.visibility = View.VISIBLE
        layoutSubHeading.text = if (type == "audio") "Audio Folders" else "Video Folders"
        btnSortBy.visibility = View.VISIBLE
        btnTopMoreOptions.visibility = View.GONE
        searchEditText.visibility = View.VISIBLE
        homeQuickButtonsGrid.visibility = View.GONE
        pinnedDividerTop.visibility = View.GONE
        layoutPinnedHeading.visibility = View.GONE
        pinnedGridView.visibility = View.GONE
        pinnedDividerBottom.visibility = View.GONE
        layoutPlayLastBar.visibility = View.GONE
        layoutHomeMiniPlayer.visibility = View.GONE
        layoutPlaylistsBar.visibility = View.GONE
        layoutPlaylistViewBar.visibility = View.GONE
        layoutPickerTopControls.visibility = View.GONE
        layoutPickerBottomBar.visibility = View.GONE
        layoutFolderPickerBar.visibility = View.GONE
        layoutBottomBar.visibility = View.VISIBLE

        updateTabButtonsUI()

        val loadGen = ++lastUiLoadGen
        val hidden = config.loadHiddenFoldersMap()
        val cached = config.scanAllDeviceMediaFolders(type, false)
            .filter { !hidden.contains(it.path) && !config.isPathPendingDelete(it.path) }
            .toMutableList()
        val cachedCnt = cached.sumOf { it.count }
        val cachedVirtual = MediaFolderItem(
            name = if (type == "audio") "All Audio" else "All Video",
            path = if (type == "audio") "__ALL_AUDIO__" else "__ALL_VIDEO__",
            count = cachedCnt,
            isVirtualAll = true
        )
        folderListItems = (listOf(cachedVirtual) + cached).toMutableList()
        applyFolderSorting(config.folderSortMode)

        val stale = cached.isEmpty() || (System.currentTimeMillis() - config.lastFolderScanAtMs) > 20_000L
        if (stale) {
            mediaScanExecutor.execute {
                val fresh = config.scanAllDeviceMediaFolders(type, true)
                    .filter { !hidden.contains(it.path) && !config.isPathPendingDelete(it.path) }
                    .toMutableList()
                val prevKey = cached.map { "${it.path}:${it.count}" }
                val freshKey = fresh.map { "${it.path}:${it.count}" }
                if (freshKey != prevKey || cached.isEmpty()) {
                    val freshCnt = fresh.sumOf { it.count }
                    val freshVirtual = MediaFolderItem(
                        name = if (type == "audio") "All Audio" else "All Video",
                        path = if (type == "audio") "__ALL_AUDIO__" else "__ALL_VIDEO__",
                        count = freshCnt,
                        isVirtualAll = true
                    )
                    runOnUiThread {
                        if (loadGen == lastUiLoadGen && currentTab == type && !isInsideFolder) {
                            folderListItems = (listOf(freshVirtual) + fresh).toMutableList()
                            applyFolderSorting(config.folderSortMode)
                        }
                    }
                }
            }
        }
    }

    fun applyFolderSorting(mode: String) {
        config.saveFolderSort(mode)
        val virtual = folderListItems.filter { it.isVirtualAll }
        val real = folderListItems.filter { !it.isVirtualAll }
        val sortedReal = when (mode) {
            "z_to_a" -> real.map { it to it.name.lowercase() }.sortedByDescending { it.second }.map { it.first }
            "newest" -> real.sortedByDescending { it.latestTime }
            "oldest" -> real.sortedBy { it.latestTime }
            "largest" -> real.sortedByDescending { it.totalSize }
            "smallest" -> real.sortedBy { it.totalSize }
            else -> real.map { it to it.name.lowercase() }.sortedBy { it.second }.map { it.first }
        }
        folderListItems = (virtual + sortedReal).toMutableList()
        displayItems = folderListItems.map {
            DisplayRowItem("${it.name} (${it.count})", isFolder = true, folderPath = it.path, isVirtualAll = it.isVirtualAll)
        }.toMutableList()
        bindMainListView()
    }

    fun applyFileSorting(mode: String) {
        config.saveFileSort(mode)
        val sorted = when (mode) {
            "z_to_a" -> currentFileListItems.map { it to it.displayName.lowercase() }.sortedByDescending { it.second }.map { it.first }
            "newest" -> currentFileListItems.map { it to config.getFileLastModifiedFast(it.filePath) }.sortedByDescending { it.second }.map { it.first }
            "oldest" -> currentFileListItems.map { it to config.getFileLastModifiedFast(it.filePath) }.sortedBy { it.second }.map { it.first }
            "largest" -> currentFileListItems.map { it to config.getFileSizeFast(it.filePath) }.sortedByDescending { it.second }.map { it.first }
            "smallest" -> currentFileListItems.map { it to config.getFileSizeFast(it.filePath) }.sortedBy { it.second }.map { it.first }
            else -> currentFileListItems.map { it to it.displayName.lowercase() }.sortedBy { it.second }.map { it.first }
        }
        currentFileListItems = sorted.toMutableList()
        displayItems = currentFileListItems.map {
            DisplayRowItem(it.displayName, isFile = true, filePath = it.filePath, contextMode = it.contextMode)
        }.toMutableList()
        bindMainListView()
    }

    fun openFolderFiles(folderPath: String, keepVirtualSwitcher: Boolean = false) {
        val loadGen = ++lastUiLoadGen
        isInsideFolder = true
        currentFolderPath = folderPath
        isVirtualMediaSwitcherActive = (folderPath == "__ALL_MEDIA__") || (keepVirtualSwitcher && isVirtualMediaSwitcherActive)
        safeClearSearch()
        hideKeyboard()

        btnGoBack.visibility = View.VISIBLE
        btnGoBack.text = "Navigate up"
        btnSortBy.visibility = View.GONE
        btnTopMoreOptions.visibility = View.VISIBLE
        homeQuickButtonsGrid.visibility = View.GONE
        pinnedDividerTop.visibility = View.GONE
        layoutPinnedHeading.visibility = View.GONE
        pinnedGridView.visibility = View.GONE
        pinnedDividerBottom.visibility = View.GONE
        layoutPlayLastBar.visibility = View.GONE
        layoutHomeMiniPlayer.visibility = View.GONE
        layoutBottomBar.visibility = View.GONE

        val name = when (folderPath) {
            "__ALL_AUDIO__" -> "All Audio"
            "__ALL_VIDEO__" -> "All Video"
            "__ALL_MEDIA__" -> "All (Audio & Video)"
            else -> File(folderPath).name
        }

        val applyLoadedItems = { items: List<TrackQueueItem> ->
            val filtered = when {
                folderPath == "__ALL_AUDIO__" -> items.filter { config.getMediaTypeByExt(it.displayName) == "audio" }
                folderPath == "__ALL_VIDEO__" -> items.filter { config.getMediaTypeByExt(it.displayName) == "video" }
                folderPath == "__ALL_MEDIA__" -> items
                currentTab == "video" -> items.filter { config.getMediaTypeByExt(it.displayName) == "video" }
                currentTab == "audio" -> items.filter { config.getMediaTypeByExt(it.displayName) == "audio" }
                currentTab == "home" && homeFolderMediaFilter == "audio_folders" -> items.filter { config.getMediaTypeByExt(it.displayName) == "audio" }
                currentTab == "home" && homeFolderMediaFilter == "video_folders" -> items.filter { config.getMediaTypeByExt(it.displayName) == "video" }
                else -> items
            }
            currentFileListItems = filtered.toMutableList()
            appTitleHeading.text = "$name (${currentFileListItems.size})"
            layoutSubHeading.visibility = View.GONE
            player.playbackQueueItems.clear()
            player.playbackQueueItems.addAll(currentFileListItems)
            player.rebuildPlaybackQueueCache(folderPath)
            applyFileSorting(config.fileSortMode)
        }

        val hasCache = config.cachedFolderTracks.containsKey(folderPath)
        if (hasCache) {
            applyLoadedItems(player.scanFolderMedia(folderPath))
        } else {
            currentFileListItems = mutableListOf()
            displayItems = mutableListOf()
            appTitleHeading.text = "$name (Loading...)"
            layoutSubHeading.visibility = View.GONE
            bindMainListView()
            mediaScanExecutor.execute {
                val scanned = player.scanFolderMedia(folderPath)
                runOnUiThread {
                    if (loadGen == lastUiLoadGen && isInsideFolder && currentFolderPath == folderPath) {
                        applyLoadedItems(scanned)
                    }
                }
            }
        }
    }

    fun loadRecentHistoryScreen() {
        currentTab = "recent_history"
        isInsideFolder = false
        btnGoBack.visibility = View.VISIBLE
        btnGoBack.text = "Navigate up"
        appTitleHeading.text = "Recent History"
        layoutSubHeading.visibility = View.VISIBLE
        layoutSubHeading.text = "Recently Played"
        btnTopMoreOptions.visibility = View.VISIBLE
        btnSortBy.visibility = View.GONE
        homeQuickButtonsGrid.visibility = View.GONE
        pinnedDividerTop.visibility = View.GONE
        layoutPinnedHeading.visibility = View.GONE
        pinnedGridView.visibility = View.GONE
        pinnedDividerBottom.visibility = View.GONE
        layoutPlayLastBar.visibility = View.GONE
        layoutHomeMiniPlayer.visibility = View.GONE
        layoutBottomBar.visibility = View.GONE

        val recs = config.loadRecentList().filter { File(it).exists() && !config.isPathPendingDelete(it) }
        currentFileListItems = recs.map { TrackQueueItem(File(it).name, it, "recent") }.toMutableList()
        displayItems = currentFileListItems.map { DisplayRowItem(it.displayName, isFile = true, filePath = it.filePath, contextMode = "recent") }.toMutableList()
        bindMainListView()
    }

    fun loadFavoritesScreen() {
        currentTab = "favorites"
        isInsideFolder = false
        btnGoBack.visibility = View.VISIBLE
        btnGoBack.text = "Navigate up"
        appTitleHeading.text = "Favorites"
        layoutSubHeading.visibility = View.VISIBLE
        layoutSubHeading.text = "Favorites"
        btnTopMoreOptions.visibility = View.VISIBLE
        btnSortBy.visibility = View.GONE
        homeQuickButtonsGrid.visibility = View.GONE
        pinnedDividerTop.visibility = View.GONE
        layoutPinnedHeading.visibility = View.GONE
        pinnedGridView.visibility = View.GONE
        pinnedDividerBottom.visibility = View.GONE
        layoutPlayLastBar.visibility = View.GONE
        layoutHomeMiniPlayer.visibility = View.GONE
        layoutBottomBar.visibility = View.GONE

        val favs = config.loadFavoritesList().filter { File(it).exists() && !config.isPathPendingDelete(it) }
        currentFileListItems = favs.map { TrackQueueItem(File(it).name, it, "favorites") }.toMutableList()
        displayItems = currentFileListItems.map { DisplayRowItem(it.displayName, isFile = true, filePath = it.filePath, contextMode = "favorites") }.toMutableList()
        bindMainListView()
    }

    fun loadPlaylistsScreen() {
        currentTab = "playlists"
        isInsideFolder = false
        btnGoBack.visibility = View.VISIBLE
        btnGoBack.text = "Navigate up"
        appTitleHeading.text = "Playlists"
        layoutSubHeading.visibility = View.VISIBLE
        layoutSubHeading.text = "Playlists"
        btnTopMoreOptions.visibility = View.GONE
        btnSortBy.visibility = View.GONE
        homeQuickButtonsGrid.visibility = View.GONE
        pinnedDividerTop.visibility = View.GONE
        layoutPinnedHeading.visibility = View.GONE
        pinnedGridView.visibility = View.GONE
        pinnedDividerBottom.visibility = View.GONE
        layoutPlayLastBar.visibility = View.GONE
        layoutHomeMiniPlayer.visibility = View.GONE
        layoutPlaylistsBar.visibility = View.VISIBLE
        layoutPlaylistViewBar.visibility = View.GONE
        layoutBottomBar.visibility = View.GONE

        val pls = config.loadAllPlaylists()
        displayItems = pls.map { DisplayRowItem("${it.name} (${it.files.size} tracks)") }.toMutableList()
        bindMainListView()
    }

    fun openPlaylistView(pl: PlaylistData) {
        currentTab = "playlist_view"
        currentActivePlaylist = pl
        currentPlaylistFilter = "all"
        btnGoBack.text = "Navigate up"
        appTitleHeading.text = pl.name
        layoutSubHeading.text = pl.name
        btnSortBy.visibility = View.VISIBLE
        layoutPlaylistsBar.visibility = View.GONE
        layoutPlaylistViewBar.visibility = View.VISIBLE
        refreshPlaylistTracksView()
    }

    fun refreshPlaylistTracksView() {
        val pl = currentActivePlaylist ?: return
        val fresh = config.loadAllPlaylists().firstOrNull { it.name == pl.name } ?: pl
        currentActivePlaylist = fresh
        val filtered = fresh.files.filter { p ->
            File(p).exists() && !config.isPathPendingDelete(p) && when (currentPlaylistFilter) {
                "audio" -> config.getMediaTypeByExt(File(p).name) == "audio"
                "video" -> config.getMediaTypeByExt(File(p).name) == "video"
                else -> true
            }
        }
        currentFileListItems = filtered.map { TrackQueueItem(File(it).name, it, "playlist_view") }.toMutableList()
        applyFileSorting(config.fileSortMode)
    }

    private fun shareCurrentPlaylist() {
        val paths = currentFileListItems.map { it.filePath }
        dialogs.shareMultipleFiles(paths)
    }

    fun startPlaylistPicker(playlistName: String, isAddingToExisting: Boolean) {
        currentTab = "playlist_picker"
        pickerPlaylistName = playlistName
        pickerEditExisting = isAddingToExisting
        pickerCurrentFilter = "all"
        pickerInsideFolder = false
        pickerSelectedMap.clear()
        if (isAddingToExisting) {
            currentActivePlaylist?.files?.forEach { pickerSelectedMap[it] = true }
        }
        btnGoBack.text = "Navigate up"
        appTitleHeading.text = "Select Tracks"
        layoutSubHeading.text = playlistName
        layoutPlaylistsBar.visibility = View.GONE
        layoutPlaylistViewBar.visibility = View.GONE
        layoutPickerTopControls.visibility = View.VISIBLE
        layoutPickerBottomBar.visibility = View.VISIBLE
        btnSortBy.visibility = View.VISIBLE

        val folders = config.scanAllDeviceMediaFolders("all", false)
        pickerAllFiles.clear()
        for (fld in folders) {
            File(fld.path).listFiles()?.forEach { f ->
                if (f.isFile && !config.isPathPendingDelete(f.absolutePath) && config.getMediaTypeByExt(f.name) != null) {
                    pickerAllFiles.add(TrackQueueItem(f.name, f.absolutePath, "picker"))
                }
            }
        }
        refreshPickerView()
    }

    fun refreshPickerView() {
        val q = searchEditText.text?.toString()?.trim()?.lowercase() ?: ""
        pickerDisplayedRows.clear()
        if (pickerCurrentFilter == "folders" && !pickerInsideFolder) {
            val flds = config.scanAllDeviceMediaFolders("all", false).filter {
                q.isEmpty() || it.name.lowercase().contains(q)
            }
            flds.forEach { pickerDisplayedRows.add(DisplayRowItem("${it.name} (${it.count})", isFolder = true, folderPath = it.path)) }
        } else {
            val base = if (pickerInsideFolder) {
                pickerAllFiles.filter { File(it.filePath).parent == pickerCurrentFolder }
            } else {
                pickerAllFiles.filter {
                    when (pickerCurrentFilter) {
                        "audio" -> config.getMediaTypeByExt(it.displayName) == "audio"
                        "video" -> config.getMediaTypeByExt(it.displayName) == "video"
                        else -> true
                    }
                }
            }
            base.filter { q.isEmpty() || it.displayName.lowercase().contains(q) }.forEach {
                val sel = if (pickerSelectedMap[it.filePath] == true) "[Selected] " else ""
                pickerDisplayedRows.add(DisplayRowItem("$sel${it.displayName}", isFile = true, filePath = it.filePath))
            }
        }
        displayItems = pickerDisplayedRows.toMutableList()
        bindMainListView()
    }

    fun togglePickerSelectAll() {
        val fileRows = pickerDisplayedRows.filter { it.isFile }
        val allSel = fileRows.isNotEmpty() && fileRows.all { pickerSelectedMap[it.filePath] == true }
        for (r in fileRows) pickerSelectedMap[r.filePath] = !allSel
        refreshPickerView()
    }

    fun finalizeCreatePlaylist() {
        val selected = pickerSelectedMap.filter { it.value }.keys.toMutableList()
        val pls = config.loadAllPlaylists()
        if (pickerEditExisting) {
            pls.firstOrNull { it.name == pickerPlaylistName }?.let {
                it.files.clear()
                it.files.addAll(selected)
            }
        } else {
            pls.add(0, PlaylistData(pickerPlaylistName, selected))
        }
        config.saveAllPlaylists(pls)
        layoutPickerTopControls.visibility = View.GONE
        layoutPickerBottomBar.visibility = View.GONE
        if (pickerEditExisting) {
            val pl = pls.firstOrNull { it.name == pickerPlaylistName }
            if (pl != null) openPlaylistView(pl) else loadPlaylistsScreen()
        } else {
            loadPlaylistsScreen()
        }
    }

    // --- Bookmarks Fullscreen Dialog ---
    fun loadBookmarksScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(16, 16, 16, 16)
        }
        val densityTop = resources.displayMetrics.density
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val btnUp = Button(this).apply { text = "Navigate up"; isAllCaps = false; textSize = 11f; minWidth = 0; minimumWidth = 0 }
        val tvT = TextView(this).apply {
            text = "Bookmarks"
            setTextColor(Color.WHITE)
            textSize = 15f
            isSingleLine = true
            setPadding((6 * densityTop).toInt(), 0, (4 * densityTop).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val etSearch = EditText(this).apply {
            hint = "search"
            isSingleLine = true
            textSize = 12f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#90A4AE"))
            contentDescription = "Search bookmarks"
            setPadding((6 * densityTop).toInt(), (2 * densityTop).toInt(), (6 * densityTop).toInt(), (2 * densityTop).toInt())
            layoutParams = LinearLayout.LayoutParams((86 * densityTop).toInt(), (36 * densityTop).toInt())
        }
        val btnMore = Button(this).apply { text = "More Options"; isAllCaps = false; textSize = 11f; minWidth = 0; minimumWidth = 0 }
        top.addView(btnUp); top.addView(tvT); top.addView(etSearch); top.addView(btnMore)
        root.addView(top)

        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(listBox)
        })

        val dlg = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        dialogs.registerChildDialog(dlg)
        var bmSortMode = "newest"
        var bmSearchQ = ""

        fun refresh() {
            listBox.removeAllViews()
            val rawBms = config.loadBookmarksList()
            val filtered = if (bmSearchQ.isBlank()) rawBms else rawBms.filter {
                it.name.contains(bmSearchQ, true) || File(it.filePath).name.contains(bmSearchQ, true)
            }
            val bms = when (bmSortMode) {
                "oldest" -> filtered.reversed()
                "a_to_z" -> filtered.sortedBy { it.name.lowercase() }
                "z_to_a" -> filtered.sortedByDescending { it.name.lowercase() }
                else -> filtered
            }
            if (bms.isEmpty()) {
                listBox.addView(TextView(this).apply { text = "No bookmarks"; setTextColor(Color.GRAY); setPadding(16, 24, 16, 24) })
                return
            }
            for (bm in bms) {
                val isNote = bm.kind == "note"
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 4, 0, 4)
                }
                val openAction = {
                    dlg.dismiss()
                    if (bm.filePath.startsWith("http") && bm.clipPath.isEmpty()) {
                        onlineStream.playBookmarkFromUrl(bm)
                    } else {
                        val playPath = if (bm.clipPath.isNotEmpty() && File(bm.clipPath).exists()) bm.clipPath else bm.filePath
                        isPlayingFromBookmarks = true
                        activePlayingBookmark = bm
                        activeBookmarkType = if (bm.clipPath.isNotEmpty()) "advance" else "simple"
                        returnToBookmarksAfterPlayer = true
                        activeSearchQueueItems = null
                        currentFileListItems = bms.filter { !it.filePath.startsWith("http") || it.clipPath.isNotEmpty() }.map {
                            val p = if (it.clipPath.isNotEmpty() && File(it.clipPath).exists()) it.clipPath else it.filePath
                            TrackQueueItem(it.name, p, "bookmarks")
                        }.toMutableList()
                        val seekStart = if (bm.clipPath.isEmpty() && bm.startMs > 0) bm.startMs.toInt() else null
                        openDedicatedPlayerScreen(TrackQueueItem(bm.name, playPath, "bookmarks"), false, seekStart)
                    }
                }
                val showBmActionMenu = {
                    if (isNote) {
                        val tStr = player.formatTime(bm.startMs.toInt())
                        val opts = arrayOf("Jump to $tStr", "Edit Note", "Remove Note")
                        AlertDialog.Builder(this@MainActivity).setTitle(bm.name).setItems(opts) { _, w ->
                            when (w) {
                                0 -> openAction()
                                1 -> {
                                    val et = EditText(this@MainActivity).apply { setText(bm.name) }
                                    AlertDialog.Builder(this@MainActivity)
                                        .setTitle("Edit Note ($tStr)")
                                        .setView(et)
                                        .setPositiveButton("Save") { _, _ ->
                                            val nv = et.text?.toString()?.trim()?.replace("|::|", " ")
                                            if (!nv.isNullOrEmpty()) {
                                                config.updateBookmarkNote(bm.id, nv)
                                                refresh()
                                            }
                                        }
                                        .setNegativeButton("Cancel", null)
                                        .show()
                                }
                                2 -> { config.removeBookmarkById(bm.id); refresh() }
                            }
                        }.show()
                    } else {
                        val opts = arrayOf("Save to Device", "Remove Bookmark")
                        AlertDialog.Builder(this@MainActivity).setTitle(bm.name).setItems(opts) { _, w ->
                            when (w) {
                                0 -> dialogs.saveBookmarkFileToDevice(bm)
                                1 -> { config.removeBookmarkById(bm.id); refresh() }
                            }
                        }.show()
                    }
                }
                val rowText = if (isNote) {
                    val srcName = if (bm.filePath.startsWith("http")) bm.filePath else File(bm.filePath).name
                    "[Note] ${bm.name} (${player.formatTime(bm.startMs.toInt())}) - $srcName"
                } else {
                    "${bm.name} (${player.formatTime(bm.startMs.toInt())} - ${player.formatTime(bm.endMs.toInt())})"
                }
                row.addView(Button(this).apply {
                    text = rowText
                    isAllCaps = false
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener { openAction() }
                    setOnLongClickListener { showBmActionMenu(); true }
                })
                row.addView(Button(this).apply {
                    text = "ACTION MENU"
                    isAllCaps = false
                    textSize = 11f
                    setOnClickListener { showBmActionMenu() }
                })
                listBox.addView(row)
            }
        }

        btnUp.setOnClickListener { dlg.dismiss() }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                bmSearchQ = s?.toString() ?: ""
                refresh()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        btnMore.setOnClickListener {
            val opts = arrayOf("Sort By", "Clear All")
            AlertDialog.Builder(this).setItems(opts) { _, w ->
                when (w) {
                    0 -> {
                        val sOpts = arrayOf("Newest First", "Oldest First", "Name (A to Z)", "Name (Z to A)")
                        val sKeys = arrayOf("newest", "oldest", "a_to_z", "z_to_a")
                        AlertDialog.Builder(this).setTitle("Sort By").setItems(sOpts) { _, sw ->
                            bmSortMode = sKeys[sw]
                            refresh()
                        }.show()
                    }
                    1 -> dialogs.showConfirmDeleteDialog("Clear all bookmarks?") {
                        config.clearAllBookmarks()
                        refresh()
                    }
                }
            }.show()
        }
        refresh()
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    // --- List Binding & Clicks ---
    fun bindMainListView() {
        var adapter = mainListAdapter
        if (adapter == null) {
            adapter = object : BaseAdapter() {
                override fun getCount() = displayItems.size
                override fun getItem(p: Int) = displayItems[p]
                override fun getItemId(p: Int) = p.toLong()
                override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                    val v: View
                    val tv: TextView
                    val btn: Button
                    if (cv == null) {
                        v = LayoutInflater.from(this@MainActivity).inflate(R.layout.item_file_row, parent, false)
                        tv = v.findViewById(R.id.rowTitleText)
                        btn = v.findViewById(R.id.rowActionBtn)
                        btn.isSoundEffectsEnabled = false
                        v.tag = Pair(tv, btn)
                    } else {
                        v = cv
                        @Suppress("UNCHECKED_CAST")
                        val holder = v.tag as Pair<TextView, Button>
                        tv = holder.first
                        btn = holder.second
                    }
                    val item = displayItems[p]
                    val inSel = isFileSelectionMode && selectionScope != "pinned"
                    if (item.isFile) {
                        val sel = inSel && selectedFilesMap[item.filePath] == true
                        tv.text = if (sel) "[Selected] ${item.label}" else item.label
                        btn.visibility = if (inSel) View.GONE else View.VISIBLE
                        btn.setOnClickListener {
                            if (isStartupTouchGuardActive()) return@setOnClickListener
                            config.playClickSound(btn)
                            if (isFileSelectionMode) exitFileSelectionMode(true)
                            hideKeyboard()
                            dialogs.showFileLongPressDialog(item.filePath, item.contextMode) { refreshCurrentActiveListView() }
                        }
                    } else {
                        tv.text = item.label
                        btn.visibility = View.GONE
                    }
                    return v
                }
            }
            mainListAdapter = adapter
            mainListView.adapter = adapter
        } else {
            if (mainListView.adapter !== adapter) mainListView.adapter = adapter
            adapter.notifyDataSetChanged()
        }
        layoutNoResultsHeading.visibility = if (displayItems.isEmpty() && searchEditText.text?.isNotEmpty() == true) View.VISIBLE else View.GONE
    }

    private fun handleMainListClick(pos: Int) {
        if (currentTab == "settings") {
            settings.handleSettingsItemClick(pos)
            return
        }
        if (currentTab == "playlist_picker") {
            if (pos !in pickerDisplayedRows.indices) return
            val r = pickerDisplayedRows[pos]
            if (r.isFolder) {
                pickerInsideFolder = true
                pickerCurrentFolder = r.folderPath
                refreshPickerView()
            } else if (r.isFile) {
                pickerSelectedMap[r.filePath] = !(pickerSelectedMap[r.filePath] ?: false)
                refreshPickerView()
            }
            return
        }
        if (pos !in displayItems.indices) return
        val item = displayItems[pos]

        if (isFileSelectionMode && item.isFile) {
            selectedFilesMap[item.filePath] = !(selectedFilesMap[item.filePath] ?: false)
            updateSelectionModeUI()
            return
        }

        if (currentTab == "playlists") {
            val pls = config.loadAllPlaylists()
            if (pos in pls.indices) openPlaylistView(pls[pos])
            return
        }

        if (item.isFolder) {
            if (currentTab == "home") openedFolderFromHome = true
            openFolderFiles(item.folderPath)
            return
        }

        if (item.isFile) {
            player.isPlayingFromPinned = false
            openDedicatedPlayerScreen(TrackQueueItem(item.label, item.filePath, item.contextMode), false)
        }
    }

    private fun handleMainListLongClick(pos: Int) {
        if (currentTab == "settings" || currentTab == "playlist_picker") return
        if (currentTab == "playlists") {
            val pls = config.loadAllPlaylists()
            if (pos in pls.indices) {
                val pl = pls[pos]
                AlertDialog.Builder(this)
                    .setTitle(pl.name)
                    .setItems(arrayOf("Rename Playlist", "Remove Playlist", "Cancel")) { _, w ->
                        when (w) {
                            0 -> {
                                val et = EditText(this).apply { setText(pl.name) }
                                AlertDialog.Builder(this).setTitle("Rename Playlist").setView(et)
                                    .setPositiveButton("Rename") { _, _ ->
                                        val nm = et.text.toString().trim()
                                        if (nm.isNotEmpty()) {
                                            pl.name = nm; config.saveAllPlaylists(pls); loadPlaylistsScreen()
                                        }
                                    }.setNegativeButton("Cancel", null).show()
                            }
                            1 -> { pls.removeAt(pos); config.saveAllPlaylists(pls); loadPlaylistsScreen() }
                        }
                    }.show()
            }
            return
        }
        if (pos !in displayItems.indices) return
        val item = displayItems[pos]
        if (item.isFolder) {
            if (item.isVirtualAll) {
                val opts = arrayOf("Play All", "Shuffle All", "Reset Played Positions", "Pin to Home tab", "Cancel")
                AlertDialog.Builder(this)
                    .setTitle(item.label)
                    .setItems(opts) { _, w ->
                        when (w) {
                            0 -> {
                                val tracks = player.scanFolderMedia(item.folderPath)
                                if (tracks.isNotEmpty()) {
                                    player.isShuffleActivated = false
                                    player.playbackQueueItems.clear()
                                    player.playbackQueueItems.addAll(tracks)
                                    player.rebuildPlaybackQueueCache(item.folderPath)
                                    openDedicatedPlayerScreen(tracks[0], false)
                                }
                            }
                            1 -> {
                                val tracks = player.scanFolderMedia(item.folderPath)
                                if (tracks.isNotEmpty()) {
                                    player.isShuffleActivated = true
                                    player.playbackQueueItems.clear()
                                    player.playbackQueueItems.addAll(tracks)
                                    player.rebuildPlaybackQueueCache(item.folderPath)
                                    openDedicatedPlayerScreen(tracks[Random.nextInt(tracks.size)], false)
                                }
                            }
                            2 -> {
                                config.resetFolderTrackPositions(item.folderPath)
                                player.safeSpeak("Positions reset")
                            }
                            3 -> {
                                config.togglePinItem(item.folderPath, true)
                                refreshHomePinnedGrid()
                            }
                        }
                    }.show()
            } else {
                dialogs.showFolderLongPressDialog(item.folderPath, item.label) { refreshCurrentActiveListView() }
            }
        } else if (item.isFile) {
            enterFileSelectionMode(item.filePath, item.contextMode)
        }
    }

    // --- Selection Mode ---
    private fun getSelectedFilePathsList(): List<String> = selectedFilesMap.filter { it.value }.keys.toList()

    private fun enterFileSelectionMode(initialFilePath: String, ctxMode: String) {
        isFileSelectionMode = true
        selectedFilesMap.clear()
        selectionContextMode = ctxMode
        selectionScope = if (ctxMode == "pinned") "pinned" else if (ctxMode == "recent") "recent" else "files"
        if (initialFilePath.isNotEmpty()) selectedFilesMap[initialFilePath] = true

        hideKeyboard()
        layoutTopBar.visibility = View.GONE
        layoutBottomBar.visibility = View.GONE
        layoutHomeMiniPlayer.visibility = View.GONE
        layoutPlayLastBar.visibility = View.GONE
        layoutPlaylistViewBar.visibility = View.GONE
        layoutSelectionTopBar.visibility = View.VISIBLE
        layoutSelectionBottomBar.visibility = View.VISIBLE
        updateSelectionModeUI()
    }

    fun exitFileSelectionMode(skipRefresh: Boolean = false) {
        if (!isFileSelectionMode) return
        isFileSelectionMode = false
        selectedFilesMap.clear()
        selectionScope = "files"
        layoutSelectionTopBar.visibility = View.GONE
        layoutSelectionBottomBar.visibility = View.GONE
        layoutTopBar.visibility = View.VISIBLE
        if (!skipRefresh) refreshCurrentActiveListView()
    }

    private fun updateSelectionModeUI() {
        val sel = getSelectedFilePathsList()
        tvSelectionCount.text = "${sel.size} selected"
        val fileRows = displayItems.filter { it.isFile }
        val allSel = fileRows.isNotEmpty() && fileRows.all { selectedFilesMap[it.filePath] == true }
        btnSelectionSelectAll.text = if (allSel) "Deselect All" else "Select All"
        bindMainListView()
    }

    private fun toggleSelectionSelectAll() {
        val fileRows = displayItems.filter { it.isFile }
        val allSel = fileRows.isNotEmpty() && fileRows.all { selectedFilesMap[it.filePath] == true }
        if (allSel) selectedFilesMap.clear() else fileRows.forEach { selectedFilesMap[it.filePath] = true }
        updateSelectionModeUI()
    }

    private fun handleSelectionActionShare() {
        val paths = getSelectedFilePathsList().filter { !File(it).isDirectory }
        exitFileSelectionMode()
        dialogs.shareMultipleFiles(paths)
    }

    private fun handleSelectionActionDelete() {
        val paths = getSelectedFilePathsList()
        if (paths.isEmpty()) return
        dialogs.showConfirmDeleteDialog("Delete ${paths.size} selected items?") {
            val items = paths.map { PendingDeleteItem(it, File(it).isDirectory) }
            exitFileSelectionMode(true)
            dialogs.scheduleDelayedDelete(items, { refreshCurrentActiveListView() }, { refreshCurrentActiveListView() })
        }
    }

    private fun handleSelectionActionAddToPlaylist() {
        val paths = getSelectedFilePathsList().filter { !File(it).isDirectory }
        exitFileSelectionMode()
        dialogs.showAddToPlaylistDialog(paths)
    }

    private fun showSelectionMoreOptionsDialog() {
        val paths = getSelectedFilePathsList()
        if (paths.isEmpty()) return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 16, 24, 16) }
        val dlg = AlertDialog.Builder(this).setTitle("More Actions (${paths.size})").setView(ScrollView(this).apply { addView(box) }).create()
        dialogs.registerChildDialog(dlg)
        fun addBtn(lbl: String, act: () -> Unit) {
            box.addView(Button(this).apply { text = lbl; isAllCaps = false; setOnClickListener { dlg.dismiss(); act() } })
        }
        addBtn("Copy to") { exitFileSelectionMode(true); dialogs.showCopyMovePickerDialog(paths, false) { refreshCurrentActiveListView() } }
        addBtn("Move to") { exitFileSelectionMode(true); dialogs.showCopyMovePickerDialog(paths, true) { refreshCurrentActiveListView() } }
        if (paths.size == 1) {
            addBtn("Rename") { exitFileSelectionMode(); dialogs.showRenameDialog(paths[0], File(paths[0]).isDirectory) { refreshCurrentActiveListView() } }
            addBtn("Details") { dialogs.showFileDetailsDialog(paths[0]) }
        }
        addBtn("Pin / Unpin Home") {
            paths.forEach { config.togglePinItem(it, File(it).isDirectory) }
            exitFileSelectionMode()
        }
        dlg.show()
    }

    // --- Dedicated Player Open/Close ---
    fun openDedicatedPlayerScreen(fileItem: TrackQueueItem, fromMiniPlayer: Boolean, startAtMs: Int? = null) {
        if (!fromMiniPlayer) {
            val queueSrc = activeSearchQueueItems ?: currentFileListItems
            if (queueSrc.isNotEmpty()) {
                player.playbackQueueItems.clear()
                player.playbackQueueItems.addAll(queueSrc)
                player.rebuildPlaybackQueueCache(currentFolderPath)
            }
        }
        layoutTopBar.visibility = View.GONE
        layoutBottomBar.visibility = View.GONE
        layoutHomeMiniPlayer.visibility = View.GONE
        layoutPlayLastBar.visibility = View.GONE
        layoutBrowserView.visibility = View.GONE
        homeQuickButtonsGrid.visibility = View.GONE
        pinnedDividerTop.visibility = View.GONE
        layoutPinnedHeading.visibility = View.GONE
        pinnedGridView.visibility = View.GONE
        pinnedDividerBottom.visibility = View.GONE
        layoutSubHeading.visibility = View.GONE
        layoutPlaylistViewBar.visibility = View.GONE

        layoutPlayerView.visibility = View.VISIBLE
        if (!fromMiniPlayer || player.currentSoundFilePath != fileItem.filePath) {
            handler.postDelayed({ player.playSound(fileItem.filePath, startAtMs) }, 16L)
        } else {
            if (startAtMs != null) player.seekToPosition(startAtMs)
            player.configureMediaVisualForTrack(fileItem.filePath)
            player.updatePlayerUIAll()
        }
    }

    fun closeDedicatedPlayerScreen(fromBackButton: Boolean) {
        if (player.isPlayerScreenLocked) {
            player.btnUnlockScreen?.announceForAccessibility("Screen is locked. Long press Unlock Screen button to unlock.")
            player.safeVibrate(25L)
            return
        }
        if (fromBackButton && config.isDoubleBackPlayerCloseEnabled()) {
            val now = System.currentTimeMillis()
            if (now - lastBackPlayerAtMs > 650L) {
                lastBackPlayerAtMs = now
                player.safeSpeak("Press back again to close player")
                return
            }
        }
        player.setPlayerScreenLocked(false, true)
        player.applyPlayerFullscreenMode(false)
        player.detachVideoDisplay()
        player.resetOrientationToSystem()
        layoutPlayerView.visibility = View.GONE
        layoutTopBar.visibility = View.VISIBLE
        layoutBrowserView.visibility = View.VISIBLE
        layoutSubHeading.visibility = View.VISIBLE
        refreshCurrentActiveListView()
        if (returnToBookmarksAfterPlayer) {
            returnToBookmarksAfterPlayer = false
            loadBookmarksScreen()
        }
    }

    fun handleGoBack() {
        val prevFocus = currentFocus
        when {
            player.isDedicatedPlayerVisible() && player.isPlayerScreenLocked -> {
                player.btnUnlockScreen?.announceForAccessibility("Screen is locked. Long press Unlock Screen button to unlock.")
                player.safeVibrate(25L)
                return
            }
            player.isDedicatedPlayerVisible() -> closeDedicatedPlayerScreen(true)
            isFileSelectionMode -> exitFileSelectionMode()
            currentTab == "settings" && settings.handleSettingsBack() -> {}
            currentTab == "playlist_picker" -> {
                if (pickerInsideFolder) {
                    pickerInsideFolder = false
                    refreshPickerView()
                } else {
                    layoutPickerTopControls.visibility = View.GONE
                    layoutPickerBottomBar.visibility = View.GONE
                    loadPlaylistsScreen()
                }
            }
            currentTab == "playlist_view" -> loadPlaylistsScreen()
            currentTab in listOf("playlists", "favorites", "recent_history") -> {
                if (returnToAiAfterNavigation) {
                    returnToAiAfterNavigation = false
                    loadHomeScreen()
                    aiAssistant.openHomeAi()
                    return
                }
                loadHomeScreen()
            }
            currentTab == "settings" -> {
                if (returnToAiAfterNavigation) {
                    returnToAiAfterNavigation = false
                    loadHomeScreen()
                    aiAssistant.openHomeAi()
                    return
                }
                loadHomeScreen()
            }
            isInsideFolder -> {
                if (returnToAiAfterNavigation) {
                    returnToAiAfterNavigation = false
                    loadHomeScreen()
                    aiAssistant.openHomeAi()
                    return
                }
                if (currentTab == "home" || openedFolderFromHome) loadHomeScreen()
                else if (currentTab == "audio") loadAudioFolders()
                else loadVideoFolders()
            }
            else -> finish()
        }
        handler.postDelayed({
            val target: View = if (btnGoBack.visibility == View.VISIBLE) btnGoBack else appTitleHeading
            target.requestFocus()
            target.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
        }, 120L)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event?.repeatCount == 0) {
            handleGoBack()
            return true
        }
        if (event?.repeatCount == 0 && player.dispatchMediaKeyAction(keyCode)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun playLastTrackClicked() {
        val lastPath = config.getLastPlayedTrack() ?: config.loadRecentList().firstOrNull { File(it).exists() } ?: return
        val f = File(lastPath)
        if (!f.exists()) return
        val wasSame = (player.currentSoundFilePath == lastPath)
        openDedicatedPlayerScreen(TrackQueueItem(f.name, lastPath, "recent"), wasSame)
        if (wasSame && !player.isPlaying) player.stopPauseButtonClicked()
    }

    private fun searchFilesOrFolders(query: String) {
        if (isFileSelectionMode) exitFileSelectionMode(true)
        if (currentTab == "settings") {
            if (settings.isInsideFolderPicker) settings.searchFolderPicker(query)
            return
        }
        if (currentTab == "playlist_picker") {
            refreshPickerView()
            return
        }
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            activeSearchQueueItems = null
            if (currentTab == "home" && !isInsideFolder) {
                if (!config.isHomeShowAllFolders()) layoutSubHeading.text = "Recently Played"
                layoutNoResultsHeading.visibility = View.GONE
            }
            refreshCurrentActiveListView()
            return
        }
        if (currentTab == "home" && !isInsideFolder && config.isHomeShowAllFolders()) {
            if (homeFolderMediaFilter == "only_audio" || homeFolderMediaFilter == "only_video") {
                val matched = currentFileListItems.filter { it.displayName.lowercase().contains(q) }
                activeSearchQueueItems = matched
                displayItems = matched.map { DisplayRowItem(it.displayName, isFile = true, filePath = it.filePath, contextMode = it.contextMode) }.toMutableList()
                layoutSubHeading.text = "Search result ${matched.size} ${if (matched.size == 1) "item" else "items"}"
                layoutNoResultsHeading.text = "No search results found"
                layoutNoResultsHeading.visibility = if (matched.isEmpty()) View.VISIBLE else View.GONE
                bindMainListView()
            } else {
                val matched = folderListItems.filter { it.name.lowercase().contains(q) }
                displayItems = matched.map { DisplayRowItem("${it.name} (${it.count})", isFolder = true, folderPath = it.path, isVirtualAll = it.isVirtualAll) }.toMutableList()
                layoutSubHeading.text = "Search result ${matched.size} ${if (matched.size == 1) "folder" else "folders"}"
                layoutNoResultsHeading.text = "No search results found"
                layoutNoResultsHeading.visibility = if (matched.isEmpty()) View.VISIBLE else View.GONE
                bindMainListView()
            }
            return
        }
        if (currentTab == "home" && !isInsideFolder) {
            val found = mutableListOf<TrackQueueItem>()
            fun queryMedia(uri: Uri) {
                runCatching {
                    contentResolver.query(
                        uri,
                        arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME),
                        "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                        arrayOf("%$q%"),
                        null
                    )?.use { c ->
                        while (c.moveToNext()) {
                            val p = c.getString(0) ?: continue
                            val nm = c.getString(1) ?: File(p).name
                            if (File(p).exists() && !config.isPathPendingDelete(p) && config.getMediaTypeByExt(nm) != null) {
                                found.add(TrackQueueItem(nm, p, "folder"))
                            }
                        }
                    }
                }
            }
            queryMedia(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            activeSearchQueueItems = found
            displayItems = found.map { DisplayRowItem(it.displayName, isFile = true, filePath = it.filePath, contextMode = "folder") }.toMutableList()
            layoutSubHeading.text = if (found.isEmpty()) "Search result 0" else "Search result ${found.size} ${if (found.size == 1) "item" else "items"}"
            layoutNoResultsHeading.text = "No search results found"
            layoutNoResultsHeading.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
            bindMainListView()
            return
        }
        if ((currentTab == "audio" || currentTab == "video") && !isInsideFolder) {
            val matched = folderListItems.filter { it.name.lowercase().contains(q) }
            displayItems = matched.map { DisplayRowItem("${it.name} (${it.count})", isFolder = true, folderPath = it.path, isVirtualAll = it.isVirtualAll) }.toMutableList()
            bindMainListView()
            return
        }
        val matchedFiles = currentFileListItems.filter { it.displayName.lowercase().contains(q) }
        activeSearchQueueItems = matchedFiles
        displayItems = matchedFiles.map { DisplayRowItem(it.displayName, isFile = true, filePath = it.filePath, contextMode = it.contextMode) }.toMutableList()
        bindMainListView()
    }

    fun refreshCurrentActiveListView() {
        when {
            currentTab == "home" && !isInsideFolder -> loadHomeScreen()
            currentTab == "audio" && !isInsideFolder -> loadAudioFolders()
            currentTab == "video" && !isInsideFolder -> loadVideoFolders()
            currentTab == "settings" -> settings.loadSettingsScreen()
            currentTab == "favorites" -> loadFavoritesScreen()
            currentTab == "recent_history" -> loadRecentHistoryScreen()
            currentTab == "playlists" -> loadPlaylistsScreen()
            currentTab == "playlist_view" -> refreshPlaylistTracksView()
            isInsideFolder -> openFolderFiles(currentFolderPath)
        }
    }

    private fun showHomeFoldersFilterDialog() {
        val cur = config.getHomeFoldersFilter()
        val pairs = listOf(
            "All Folders" to "all_folders",
            "Show Only Audio Folders" to "audio_folders",
            "Show Only Video Folders" to "video_folders",
            "Show Only Audio" to "only_audio",
            "Show All Videos" to "only_video"
        )
        val labels = pairs.map { (l, k) -> if (k == cur) "$l selected" else l }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Filter")
            .setItems(labels) { _, which ->
                config.setHomeShowAllFolders(true)
                config.setHomeFoldersFilter(pairs[which].second)
                loadHomeScreen()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showTopMoreOptionsDialog() {
        val optsList = mutableListOf<String>()
        when {
            currentTab == "home" && !isInsideFolder -> {
                if (config.isHomeShowAllFolders()) {
                    optsList.addAll(listOf("Hide Folders", "Sort By", "Filter", "Share App"))
                } else {
                    optsList.addAll(listOf("Show All Folders", "Share App"))
                }
            }
            isInsideFolder -> {
                when {
                    currentFolderPath == "__ALL_MEDIA__" -> {
                        optsList.add("Switch to Audio")
                        optsList.add("Switch to Video")
                    }
                    isVirtualMediaSwitcherActive && currentFolderPath == "__ALL_AUDIO__" -> {
                        optsList.add("Switch to Video")
                        optsList.add("Switch to All (Audio & Video)")
                    }
                    isVirtualMediaSwitcherActive && currentFolderPath == "__ALL_VIDEO__" -> {
                        optsList.add("Switch to Audio")
                        optsList.add("Switch to All (Audio & Video)")
                    }
                }
                optsList.addAll(listOf("Play All", "Shuffle All", "Sort By", "Reset Positions (This Folder)"))
            }
            currentTab == "favorites" -> {
                optsList.addAll(listOf("Sort By", "Reset Positions (Favorites)", "Clear All"))
            }
            else -> {
                optsList.addAll(listOf("Sort By", "Clear All"))
            }
        }
        val opts = optsList.toTypedArray()
        AlertDialog.Builder(this)
            .setItems(opts) { _, w ->
                when (opts[w]) {
                    "Show All Folders" -> {
                        config.setHomeShowAllFolders(true)
                        loadHomeScreen()
                    }
                    "Hide Folders" -> {
                        config.setHomeShowAllFolders(false)
                        loadHomeScreen()
                    }
                    "Filter" -> showHomeFoldersFilterDialog()
                    "Share App" -> dialogs.shareInstalledApk()
                    "Switch to Audio" -> openFolderFiles("__ALL_AUDIO__", keepVirtualSwitcher = true)
                    "Switch to Video" -> openFolderFiles("__ALL_VIDEO__", keepVirtualSwitcher = true)
                    "Switch to All (Audio & Video)" -> openFolderFiles("__ALL_MEDIA__", keepVirtualSwitcher = true)
                    "Play All" -> {
                        if (currentFileListItems.isNotEmpty()) {
                            player.isShuffleActivated = false
                            openDedicatedPlayerScreen(currentFileListItems[0], false)
                        }
                    }
                    "Shuffle All" -> {
                        if (currentFileListItems.isNotEmpty()) {
                            player.isShuffleActivated = true
                            val pick = currentFileListItems[Random.nextInt(currentFileListItems.size)]
                            openDedicatedPlayerScreen(pick, false)
                        }
                    }
                    "Sort By" -> dialogs.showSortDialog()
                    "Reset Positions (This Folder)" -> {
                        currentFileListItems.forEach { config.saveTrackPosition(it.filePath, 0) }
                        player.safeSpeak("Positions reset for this folder")
                    }
                    "Reset Positions (Favorites)" -> config.loadFavoritesList().forEach { config.saveTrackPosition(it, 0) }
                    "Clear All" -> {
                        if (currentTab == "favorites") config.saveFavoritesList(emptyList())
                        else config.saveRecentList(emptyList())
                        refreshCurrentActiveListView()
                    }
                }
            }.show()
    }

    private fun isFileInFavorites(path: String): Boolean = config.loadFavoritesList().contains(path)

    private fun updateFavoriteButtonUI() {
        val p = player.currentSoundFilePath
        val favBtn = findViewById<Button>(R.id.favToggleButton)
        favBtn.text = if (p != null && isFileInFavorites(p)) "Remove from favorites" else "Add to favorites"
    }

    private fun toggleFavoriteCurrentTrack() {
        val p = player.currentSoundFilePath ?: return
        val favs = config.loadFavoritesList()
        if (favs.contains(p)) {
            favs.removeAll { it == p }
            player.safeSpeak("Removed from favorites")
        } else {
            favs.add(0, p)
            player.safeSpeak("Added to favorites")
        }
        config.saveFavoritesList(favs)
        updateFavoriteButtonUI()
    }

    private fun updateTabButtonsUI() {
        tabHome.text = if (currentTab == "home") "Home tab selected" else "Home tab"
        tabAudio.text = if (currentTab == "audio") "Audio tab selected" else "Audio tab"
        tabVideo.text = if (currentTab == "video") "Video tab selected" else "Video tab"
        tabSettings.text = if (currentTab == "settings") "Settings tab selected" else "Settings tab"
    }

    private fun safeClearSearch() {
        isUpdatingSearchText = true
        searchEditText.setText("")
        isUpdatingSearchText = false
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchEditText.windowToken, 0)
    }

    private fun showEditorPlaceholderDialog() {
        AlertDialog.Builder(this)
            .setTitle("Editor")
            .setMessage("Audio/Video Editor coming soon!")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showAiPlaceholderDialog() {
        if (player.isDedicatedPlayerVisible() && player.currentSoundFilePath != null) {
            if (player.isPlaying) player.stopPauseButtonClicked(true)
            aiAssistant.openPlayerAskAi(player.currentSoundFilePath, player.currentPosition.toLong(), player.isCurrentTrackVideo)
        } else {
            aiAssistant.openHomeAi()
        }
    }

    private fun findClickableViewByLabel(root: View, query: String): View? {
        val q = query.trim().lowercase()
        if (q.isEmpty() || root.visibility != View.VISIBLE) return null
        if (root.isClickable) {
            val txt = (root as? TextView)?.text?.toString()?.lowercase() ?: ""
            val desc = root.contentDescription?.toString()?.lowercase() ?: ""
            if ((txt.isNotEmpty() && (txt == q || txt.contains(q) || q.contains(txt))) ||
                (desc.isNotEmpty() && (desc == q || desc.contains(q) || q.contains(desc)))) {
                return root
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findClickableViewByLabel(root.getChildAt(i), query)?.let { return it }
            }
        }
        return null
    }

    private fun executeConfiguredGestureAction(gestureKey: String) {
        if (!config.isGestureControlsEnabled()) return
        val action = config.getGestureAction(gestureKey)
        if (action == "none") return
        val now = System.currentTimeMillis()
        if (now - lastMainGestureAtMs < 220L) return
        lastMainGestureAtMs = now
        val onl = onlineStream.isOnlineStreamActive
        when (action) {
            "play_pause" -> if (onl) onlineStream.togglePlayPause() else player.stopPauseButtonClicked()
            "next" -> if (onl) onlineStream.playNext() else player.playNextTrack()
            "previous" -> if (onl) onlineStream.playPrev() else player.playPreviousTrack()
            "forward" -> if (onl) onlineStream.seekBy(10_000) else player.fastForward10Seconds()
            "rewind" -> if (onl) onlineStream.seekBy(-10_000) else player.rewind10Seconds()
            "vol_up" -> (getSystemService(Context.AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "vol_down" -> (getSystemService(Context.AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "lock_screen" -> player.togglePlayerScreenLock()
            "hide_controls" -> player.togglePlayerControlsHidden()
            "bg_play" -> player.togglePlayerBackgroundPlay()
            "auto_play" -> player.toggleSessionAutoPlay()
            "repeat" -> player.toggleRepeatMode()
            "shuffle" -> player.toggleShuffleMode()
            "ab_loop" -> player.toggleLoopMode()
            "playback_queue" -> dialogs.showPlaybackQueueDialog()
            "add_note" -> dialogs.showAddNoteDialog(player.currentSoundFilePath, player.currentPosition.toLong())
            "view_notes" -> dialogs.showNotesForTrackDialog(player.currentSoundFilePath, player.currentPosition.toLong()) { ms ->
                player.seekToPosition(ms.toInt())
            }
            "bookmark_toggle" -> player.toggleBookmarkRecording()
            "favorite" -> toggleFavoriteCurrentTrack()
            "speed_dialog" -> dialogs.showSpeedSelectorDialog()
            "speed_up" -> player.applyPlaybackSpeed(player.playbackSpeed + 0.25f)
            "speed_down" -> player.applyPlaybackSpeed(player.playbackSpeed - 0.25f)
            "pitch_up" -> player.applyPlaybackPitch(player.playbackPitch + 0.25f)
            "pitch_down" -> player.applyPlaybackPitch(player.playbackPitch - 0.25f)
            "equalizer" -> dsp.showEqualizerDialog("player")
            "orientation" -> player.toggleVideoOrientation()
            "mute_video" -> {
                val next = !config.isVideoMuteOnStartEnabled()
                config.setVideoMuteOnStartEnabled(next)
                player.videoUnmutedManually = !next
                player.applyEffectiveMediaVolume()
            }
            "audio_ducking" -> {
                config.setAudioDuckingEnabled(!config.isAudioDuckingEnabled())
                player.updateDuckingState()
            }
            "sleep_timer" -> dialogs.showSleepTimerDialog()
            "more_options" -> dialogs.showMoreOptionsDialog()
            "ask_ai" -> showAiPlaceholderDialog()
            "live_mode" -> aiAssistant.toggleLiveModeFromOutside()
            "voice_command" -> aiAssistant.startOneShotVoiceCommand()
            "close_player" -> closeDedicatedPlayerScreen(false)
            "open_favorites" -> loadFavoritesScreen()
            "open_playlists" -> loadPlaylistsScreen()
            "open_editor" -> showEditorPlaceholderDialog()
            "open_ai" -> showAiPlaceholderDialog()
            "open_online_stream" -> onlineStream.openOnlineStream()
        }
    }

    private fun bindTabSwipe(v: View) {
        var downX = 0f; var downY = 0f; var downAt = 0L
        val minPx = 55f * resources.displayMetrics.density
        v.setOnTouchListener { _, ev ->
            player.detectContinuousCompoundGesture(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; downAt = System.currentTimeMillis() }
                MotionEvent.ACTION_UP -> {
                    val dt = System.currentTimeMillis() - downAt
                    val dx = ev.x - downX; val dy = ev.y - downY
                    if (dt <= 550L && abs(dx) >= minPx && abs(dx) > abs(dy) * 1.45f &&
                        !isInsideFolder && !isFileSelectionMode && !player.isDedicatedPlayerVisible() && !settings.isInsideSettingsSection
                    ) {
                        val tabs = listOf("home", "audio", "video", "settings")
                        val idx = tabs.indexOf(currentTab)
                        if (idx >= 0) {
                            val nextIdx = if (dx < 0) (idx + 1) % tabs.size else (idx - 1 + tabs.size) % tabs.size
                            when (tabs[nextIdx]) {
                                "home" -> loadHomeScreen()
                                "audio" -> loadAudioFolders()
                                "video" -> loadVideoFolders()
                                "settings" -> settings.loadSettingsScreen()
                            }
                            return@setOnTouchListener true
                        }
                    }
                }
            }
            false
        }
    }

    // --- AI Media Search & Disambiguation ---
    private fun playMediaByNameForAi(query: String, mediaType: String): String {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return "Please say a song or video name."

        val vPath = when (mediaType) {
            "audio" -> "__ALL_AUDIO__"
            "video" -> "__ALL_VIDEO__"
            else -> "__ALL_MEDIA__"
        }
        val allTracks = player.scanFolderMedia(vPath)
        val exactMatches = allTracks.filter { it.displayName.lowercase().contains(q) }
            .map { PendingMediaChoice(it.displayName, it.filePath) }
        if (exactMatches.size == 1) {
            val m = exactMatches[0]
            openDedicatedPlayerScreen(TrackQueueItem(m.displayName, m.filePath, "folder"), false)
            return "Playing ${m.displayName}."
        }
        if (exactMatches.size > 1) {
            aiAssistant.pendingMediaChoices.clear()
            aiAssistant.pendingMediaChoices.addAll(exactMatches.take(5))
            val listTxt = aiAssistant.pendingMediaChoices.mapIndexed { i, m -> "${i + 1}. ${m.displayName}" }.joinToString("\n")
            return "Found ${exactMatches.size} files:\n$listTxt\nSay a number to play."
        }

        fun normalizePhonetic(raw: String): String {
            var s = raw.lowercase().substringBeforeLast('.')
            s = s.replace(Regex("[_\\-.()\\[\\]{}]+"), " ").replace(Regex("\\s+"), " ").trim()
            val pairs = listOf(
                "ph" to "f", "bh" to "b", "kh" to "k", "gh" to "g", "jh" to "j",
                "ch" to "c", "sh" to "s", "zh" to "z", "th" to "t", "dh" to "d",
                "ee" to "i", "oo" to "u", "aa" to "a", "w" to "v", "q" to "k", "z" to "s"
            )
            for ((src, dst) in pairs) s = s.replace(src, dst)
            return s.replace(Regex("(.)\\1+"), "$1")
        }

        fun levenshteinSim(a: String, b: String): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            if (a == b) return 1.0
            val s1 = if (a.length > 64) a.substring(0, 64) else a
            val s2 = if (b.length > 64) b.substring(0, 64) else b
            val prev = IntArray(s2.length + 1) { it }
            val curr = IntArray(s2.length + 1)
            for (i in 1..s1.length) {
                curr[0] = i
                for (j in 1..s2.length) {
                    val cost = if (s1[i - 1] == s2[j - 1]) 0 else 1
                    curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
                }
                curr.copyInto(prev)
            }
            return 1.0 - (prev[s2.length].toDouble() / maxOf(s1.length, s2.length).toDouble())
        }

        val qNorm = normalizePhonetic(q)
        val qTokens = qNorm.split(" ").filter { it.length >= 2 }
        var bestTrack: TrackQueueItem? = null
        var bestScore = 0.0
        for (t in allTracks) {
            val tNorm = normalizePhonetic(t.displayName)
            if (tNorm.contains(qNorm) && qNorm.length >= 2) {
                bestTrack = t
                bestScore = 0.92
                break
            }
            val tTokens = tNorm.split(" ").filter { it.length >= 2 }
            val fullSim = levenshteinSim(qNorm, tNorm)
            val tokScore = if (qTokens.isNotEmpty() && tTokens.isNotEmpty()) {
                val sum = qTokens.sumOf { qt ->
                    tTokens.maxOfOrNull { tt ->
                        if (tt.contains(qt) || qt.contains(tt)) 0.92 else levenshteinSim(qt, tt)
                    } ?: 0.0
                }
                sum / qTokens.size.toDouble()
            } else 0.0
            val score = maxOf(fullSim, tokScore)
            if (score > bestScore) {
                bestScore = score
                bestTrack = t
            }
        }

        if (bestTrack != null && bestScore >= 0.42) {
            aiAssistant.pendingMediaChoices.clear()
            aiAssistant.pendingMediaChoices.add(PendingMediaChoice(bestTrack.displayName, bestTrack.filePath))
            val hasDevanagari = query.any { it in '\u0900'..'\u097F' }
            return if (hasDevanagari) {
                "क्या आप '${bestTrack.displayName}' प्ले करना चाहते हैं? 'हाँ' या 'हाँ प्ले कर दो' बोलें।"
            } else {
                "Did you mean '${bestTrack.displayName}'? Say 'Yes' or 'Haan play kar do' to play."
            }
        }
        return "No matching file found for $query."
    }

    private fun playPendingChoiceForAi(index1Based: Int): String {
        val idx = index1Based - 1
        if (idx !in aiAssistant.pendingMediaChoices.indices) return "Invalid choice number."
        val chosen = aiAssistant.pendingMediaChoices[idx]
        aiAssistant.pendingMediaChoices.clear()
        openDedicatedPlayerScreen(TrackQueueItem(chosen.displayName, chosen.filePath, "folder"), false)
        return "Playing ${chosen.displayName}."
    }

    private fun applyThemeMode(mode: String) {
        when (mode) {
            "light" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            "dark" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
            else -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val uri = intent.data ?: return
            val path = uri.path
            if (path != null && File(path).exists()) {
                openDedicatedPlayerScreen(TrackQueueItem(File(path).name, path, "folder"), false)
            }
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (player.handlePlayerDispatchTouch(ev)) {
            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchPopulateAccessibilityEvent(event: AccessibilityEvent): Boolean {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED &&
            config.isAudioDuckingEnabled() &&
            player.isPlaying) {
            val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            if (am?.isTouchExplorationEnabled == true) {
                player.notifySpeechDucking(1400L)
            }
        }
        return super.dispatchPopulateAccessibilityEvent(event)
    }

    override fun onPause() {
        super.onPause()
        if (!player.isBackgroundAllowedNow() && player.isPlaying) {
            player.pausedByToolBackground = true
            player.stopPauseButtonClicked(true)
        }
    }

    override fun onResume() {
        super.onResume()
        player.ensureMediaSession()
        if (player.pausedByToolBackground && !player.isPlaying) {
            player.pausedByToolBackground = false
            player.stopPauseButtonClicked(true)
        } else if (player.isPlaying) {
            player.updateMediaSessionPlaybackState(true, true)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (player.isDedicatedPlayerVisible() && player.isCurrentTrackVideo) {
            if (newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && config.getAutoHideControlsSec() != 0) {
                player.setPlayerControlsHidden(true)
            } else if (newConfig.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
                player.setPlayerControlsHidden(false)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (player.isBackgroundAllowedNow() && player.isPlaying) {
            player.currentSoundFilePath?.let { p ->
                MediaPlaybackService.startOrUpdate(this, File(p).name, true)
            }
        }
    }

    private fun checkForAppUpdateInBackground() {
        Thread {
            runCatching {
                val url = java.net.URL("https://api.github.com/repos/mindtechofficialworld/advance-media-player/releases/latest")
                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "AdvanceMediaPlayer-Updater")
                }
                if (conn.responseCode !in 200..299) return@Thread
                val json = org.json.JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tag = json.optString("tag_name", "").removePrefix("v").trim()
                if (tag.isEmpty()) return@Thread
                val curVer = runCatching { packageManager.getPackageInfo(packageName, 0).versionName ?: "0" }.getOrDefault("0")
                if (!isRemoteVersionNewer(tag, curVer)) return@Thread
                val assets = json.optJSONArray("assets") ?: return@Thread
                var apkUrl = ""
                var apkName = "update.apk"
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val nm = a.optString("name", "")
                    if (nm.endsWith(".apk", true)) {
                        apkUrl = a.optString("browser_download_url", "")
                        apkName = nm
                        break
                    }
                }
                if (apkUrl.isEmpty()) return@Thread
                handler.post {
                    if (isFinishing || isDestroyed) return@post
                    AlertDialog.Builder(this)
                        .setTitle("Update Available (v$tag)")
                        .setMessage("A new version of Advance Media Player is available. Update now?")
                        .setPositiveButton("Update Now") { _, _ -> downloadAndInstallUpdate(apkUrl, apkName) }
                        .setNegativeButton("Later", null)
                        .show()
                }
            }
        }.start()
    }

    private fun isRemoteVersionNewer(remote: String, local: String): Boolean {
        val rParts = remote.split(".").mapNotNull { it.toIntOrNull() }
        val lParts = local.split(".").mapNotNull { it.toIntOrNull() }
        val len = maxOf(rParts.size, lParts.size)
        for (i in 0 until len) {
            val rv = rParts.getOrElse(i) { 0 }
            val lv = lParts.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    private fun downloadAndInstallUpdate(apkUrl: String, apkName: String) {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val activeConn = java.util.concurrent.atomic.AtomicReference<java.net.HttpURLConnection?>(null)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 28, 40, 28) }
        val tvProg = TextView(this).apply { text = "Downloading update: 0%"; textSize = 15f; setPadding(0, 0, 0, 12) }
        val pb = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = 0 }
        box.addView(tvProg); box.addView(pb)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Updating App")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Cancel") { d, _ ->
                cancelled.set(true)
                Thread { runCatching { activeConn.get()?.disconnect() } }.start()
                d.dismiss()
            }
            .create()
        dlg.show()
        Thread {
            val dir = File(cacheDir, "updates").apply { mkdirs() }
            val outFile = File(dir, apkName)
            runCatching {
                val conn = (java.net.URL(apkUrl).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                }
                activeConn.set(conn)
                val total = conn.contentLengthLong.coerceAtLeast(1L)
                val buf = ByteArray(65536)
                var readTotal = 0L
                var lastPct = -1
                conn.inputStream.use { ins ->
                    outFile.outputStream().use { outs ->
                        while (!cancelled.get()) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            outs.write(buf, 0, n)
                            readTotal += n
                            val pct = ((readTotal * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                handler.post {
                                    if (!cancelled.get() && dlg.isShowing) {
                                        pb.progress = pct
                                        tvProg.text = "Downloading update: $pct%"
                                    }
                                }
                            }
                        }
                    }
                }
                if (cancelled.get()) {
                    runCatching { outFile.delete() }
                    return@runCatching
                }
                handler.post {
                    if (cancelled.get()) return@post
                    runCatching { dlg.dismiss() }
                    val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(intent)
                }
            }.onFailure {
                runCatching { outFile.delete() }
                handler.post { runCatching { dlg.dismiss() } }
            }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        isToolWindowOpen = false
        config.runAutoCacheCleanup("on_close")
        player.stopProgressHandler()
        player.unregisterReceivers()
        player.unregisterShakeDetector()
        if (!config.isBgLiveConversationEnabled()) aiAssistant.stopLiveMode(true)
    }
}
