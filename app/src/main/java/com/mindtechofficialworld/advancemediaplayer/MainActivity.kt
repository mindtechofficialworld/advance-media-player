package com.mindtechofficialworld.advancemediaplayer

import android.Manifest
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class MainActivity : AppCompatActivity(), AssistantPlayerBridge {

    lateinit var config: ConfigManager
    lateinit var dsp: EqualizerDspEngine
    lateinit var onlineStream: OnlineStreamManager
    lateinit var aiAssistant: AiAssistantManager

    private lateinit var layoutTopBar: LinearLayout
    private lateinit var btnGoBack: Button
    private lateinit var appTitleHeading: TextView
    private lateinit var searchEditText: EditText
    private lateinit var btnSortBy: Button

    private lateinit var layoutSelectionTopBar: LinearLayout
    private lateinit var btnExitSelectionMode: Button
    private lateinit var tvSelectionCount: TextView
    private lateinit var btnSelectionSelectAll: Button

    private lateinit var layoutFolderPickerBar: LinearLayout
    private lateinit var btnFolderSelectAll: Button

    private lateinit var homeQuickButtonsGrid: GridView
    private lateinit var pinnedDividerTop: View
    private lateinit var layoutPinnedHeading: TextView
    private lateinit var pinnedGridView: GridView
    private lateinit var pinnedDividerBottom: View
    private lateinit var layoutSubHeading: TextView
    private lateinit var layoutNoResultsHeading: TextView

    private lateinit var layoutPickerTopControls: LinearLayout
    private lateinit var btnPickerFilterAll: Button
    private lateinit var btnPickerFilterAudio: Button
    private lateinit var btnPickerFilterVideo: Button
    private lateinit var btnPickerFilterFolders: Button
    private lateinit var btnPickerSelectAll: Button

    private lateinit var layoutPlaylistViewBar: LinearLayout
    private lateinit var btnPlPlayAll: Button
    private lateinit var btnPlShuffleAll: Button
    private lateinit var btnPlShare: Button
    private lateinit var btnPlSelectFilter: Button
    private lateinit var btnPlAddItems: Button

    private lateinit var layoutBrowserView: CardView
    private lateinit var mainListView: ListView

    private lateinit var layoutSelectionBottomBar: LinearLayout
    private lateinit var btnSelShare: Button
    private lateinit var btnSelDelete: Button
    private lateinit var btnSelAddPlaylist: Button
    private lateinit var btnSelMoreOptions: Button

    private lateinit var layoutHomeMiniPlayer: LinearLayout
    private lateinit var idMiniPlayerTitle: TextView
    private lateinit var btnCloseMiniPlayer: Button
    private lateinit var idMiniPrevBtn: Button
    private lateinit var idMiniRewindBtn: Button
    private lateinit var miniPlayPauseBtn: Button
    private lateinit var idMiniForwardBtn: Button
    private lateinit var idMiniNextBtn: Button

    private lateinit var layoutPlayLastBar: LinearLayout
    private lateinit var btnPlayLast: Button
    private lateinit var layoutPlaylistsBar: LinearLayout
    private lateinit var btnCreatePlaylist: Button
    private lateinit var layoutPickerBottomBar: LinearLayout
    private lateinit var btnPickerDone: Button

    private lateinit var layoutPlayerView: RelativeLayout
    private lateinit var playerTopControlsGroup: LinearLayout
    private lateinit var btnClosePlayer: Button
    private lateinit var idSongName: TextView
    private lateinit var btnPlayerMoreOptions: Button
    private lateinit var speedToggleButton: Button
    private lateinit var favToggleButton: Button
    private lateinit var btnOpenEqualizer: Button
    private lateinit var loopToggleButton: Button
    private lateinit var btnPlayerBgPlay: Button
    private lateinit var btnPlayerAi: Button
    private lateinit var btnPlayerVoiceCmd: Button
    private lateinit var btnChangeOrientation: Button

    private lateinit var playerBottomControlsGroup: LinearLayout
    private lateinit var idProgress: SeekBar
    private lateinit var idStartTime: TextView
    private lateinit var idEndTime: TextView
    private lateinit var idPreviousButton: Button
    private lateinit var idRewindButton: Button
    private lateinit var playPauseButton: Button
    private lateinit var idReplayButton: Button
    private lateinit var idForwardButton: Button
    private lateinit var idNextButton: Button

    private lateinit var idPlayerVideoContainer: RelativeLayout
    private lateinit var idPlayerVideoSurface: SurfaceView
    private lateinit var idPlayerEmptyPlayingArea: TextView

    private lateinit var layoutUndoDeleteBar: LinearLayout
    private lateinit var tvUndoDeleteMsg: TextView
    private lateinit var btnUndoDeleteAction: Button

    private lateinit var layoutBottomBar: LinearLayout
    private lateinit var tabHome: Button
    private lateinit var tabAudio: Button
    private lateinit var tabVideo: Button
    private lateinit var tabSettings: Button

    private var currentTab = "home"
    private var isInsideFolder = false
    private var openedFolderFromHome = false
    private var currentFolderPath = ""
    private var isInsideSettingsSection = false
    private var currentSettingsSectionId: String? = null
    private var currentSettingsSubPage: String? = null
    private var isInsideFolderPicker = false

    private var folderListItems = mutableListOf<MediaFolderItem>()
    private var activeFilteredFolders = mutableListOf<MediaFolderItem>()
    private var currentFileListItems = mutableListOf<MediaFileItem>()
    private var activeFilteredFiles = mutableListOf<MediaFileItem>()
    private var activePinnedItems = mutableListOf<PinnedItem>()
    private var currentActivePlaylist: PlaylistData? = null
    private var currentPlaylistFilter = "all"
    private var activePlaylistsList = mutableListOf<PlaylistData>()

    private var pickerCreatingName = ""
    private var pickerEditExisting = false
    private var pickerAllFiles = mutableListOf<MediaFileItem>()
    private var pickerSelectedMap = mutableSetOf<String>()
    private var pickerFilter = "all"
    private var pickerInsideFolder = false
    private var pickerCurrentFolder = ""
    private var pickerDisplayItems = mutableListOf<Pair<Boolean, String>>()

    private var isFileSelectionMode = false
    private val selectedPaths = linkedSetOf<String>()
    private var selectionScope = "files"

    private var pendingDeleteItems = mutableListOf<Pair<String, Boolean>>()
    private var undoRunnable: Runnable? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var isMediaPlayerPrepared = false
    private var isPlaying = false
    private var currentSoundFilePath: String? = null
    private var playbackQueue = mutableListOf<MediaFileItem>()
    private var playbackSpeed = 1.0f
    private var playbackPitch = 1.0f
    private var isRepeatActivated = false
    private var isShuffleActivated = false
    private var tempSessionBgPlay: Boolean? = null
    private var tempSessionAutoPlay: Boolean? = null
    private var isCurrentTrackVideo = false
    private var videoUnmutedManually = false
    private var isVideoSurfaceReady = false
    private var activeVideoHolder: SurfaceHolder? = null
    private var isPlayerControlsHidden = false
    private var currentActiveOrientation = "system"
    private var lastPlayerBackPressMs = 0L

    private var loopState = "off"
    private var loopStartMs: Int? = null
    private var loopEndMs: Int? = null

    private var sleepRunnable: Runnable? = null
    private var autoHideRunnable: Runnable? = null
    private var mediaSession: MediaSession? = null
    private var sensorManager: SensorManager? = null
    private var shakeListener: SensorEventListener? = null
    private var audioManager: AudioManager? = null
    private var isUpdatingSearch = false
    private var isScrubbing = false
    private var isToolInForeground = true
    private var pausedByBackground = false

    private val speedSteps = floatArrayOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
    private val pitchSteps = floatArrayOf(0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.35f, 1.5f, 1.75f, 2.0f)

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && config.isHeadphoneControlEnabled()) {
                if (isPlaying) pausePlayback()
            }
        }
    }

    private val progressUpdater = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            val pos = if (dsp.isSoftwareEngineActive()) dsp.getSoftwareEnginePosMs()
            else try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }
            val dur = try { mediaPlayer?.duration ?: 0 } catch (_: Exception) { 0 }
            if (loopState == "active" && loopStartMs != null && loopEndMs != null && pos >= loopEndMs!!) {
                seekToPosition(loopStartMs!!)
            } else if (!isScrubbing) {
                if (dur > 0) idProgress.max = dur
                idProgress.progress = pos
                idStartTime.text = formatTime(pos)
                if (pos > 0) config.saveTrackPosition(currentSoundFilePath, pos)
            }
            mainHandler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        config = ConfigManager(this)
        dsp = EqualizerDspEngine(this, config).apply {
            onEngCompleted = { handleTrackCompleted() }
        }
        onlineStream = OnlineStreamManager(this, dsp) { title, url, site, isVid, posMs ->
            aiAssistant.openOnlineStreamAskAi(title, url, site, isVid, posMs)
        }
        aiAssistant = AiAssistantManager(this, config, onlineStream, this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        bindViews()
        setupListeners()
        initMediaSession()
        registerNoisyReceiver()
        registerShakeDetector()
        requestNeededPermissions()

        config.runAutoCacheCleanup("startup")
        openStartupTab()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.data ?: return
        val path = data.path ?: return
        if (File(path).exists()) {
            openDedicatedPlayerScreen(MediaFileItem(File(path).name, path))
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= 29) perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        perms.add(Manifest.permission.RECORD_AUDIO)
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            AlertDialog.Builder(this)
                .setTitle("All Files Access")
                .setMessage("To browse all folders, rename, copy, move, and delete audio/video files, please allow All Files Access for Advance Media Player.")
                .setPositiveButton("Allow") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                    } catch (_: Exception) {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                }
                .setNegativeButton("Later", null)
                .show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        config.clearFolderScanCache()
        refreshCurrentView()
    }

    private fun bindViews() {
        layoutTopBar = findViewById(R.id.layout_topBar)
        btnGoBack = findViewById(R.id.btn_goBack)
        appTitleHeading = findViewById(R.id.app_title_heading)
        searchEditText = findViewById(R.id.searchEditText)
        btnSortBy = findViewById(R.id.btn_sortBy)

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
        idMiniPlayerTitle = findViewById(R.id.id_miniPlayerTitle)
        btnCloseMiniPlayer = findViewById(R.id.btn_closeMiniPlayer)
        idMiniPrevBtn = findViewById(R.id.id_miniPrevBtn)
        idMiniRewindBtn = findViewById(R.id.id_miniRewindBtn)
        miniPlayPauseBtn = findViewById(R.id.miniPlayPauseBtn)
        idMiniForwardBtn = findViewById(R.id.id_miniForwardBtn)
        idMiniNextBtn = findViewById(R.id.id_miniNextBtn)

        layoutPlayLastBar = findViewById(R.id.layout_playLastBar)
        btnPlayLast = findViewById(R.id.btn_playLast)
        layoutPlaylistsBar = findViewById(R.id.layout_playlistsBar)
        btnCreatePlaylist = findViewById(R.id.btn_createPlaylist)
        layoutPickerBottomBar = findViewById(R.id.layout_pickerBottomBar)
        btnPickerDone = findViewById(R.id.btn_pickerDone)

        layoutPlayerView = findViewById(R.id.layout_playerView)
        playerTopControlsGroup = findViewById(R.id.playerTopControlsGroup)
        btnClosePlayer = findViewById(R.id.btn_closePlayer)
        idSongName = findViewById(R.id.id_songName)
        btnPlayerMoreOptions = findViewById(R.id.btn_playerMoreOptions)
        speedToggleButton = findViewById(R.id.speedToggleButton)
        favToggleButton = findViewById(R.id.favToggleButton)
        btnOpenEqualizer = findViewById(R.id.btn_openEqualizer)
        loopToggleButton = findViewById(R.id.loopToggleButton)
        btnPlayerBgPlay = findViewById(R.id.btn_playerBgPlay)
        btnPlayerAi = findViewById(R.id.btn_playerAi)
        btnPlayerVoiceCmd = findViewById(R.id.btn_playerVoiceCmd)
        btnChangeOrientation = findViewById(R.id.btn_changeOrientation)

        playerBottomControlsGroup = findViewById(R.id.playerBottomControlsGroup)
        idProgress = findViewById(R.id.id_Progress)
        idStartTime = findViewById(R.id.id_startTime)
        idEndTime = findViewById(R.id.id_endTime)
        idPreviousButton = findViewById(R.id.id_previousButton)
        idRewindButton = findViewById(R.id.id_rewindButton)
        playPauseButton = findViewById(R.id.playPauseButton)
        idReplayButton = findViewById(R.id.id_replayButton)
        idForwardButton = findViewById(R.id.id_forwardButton)
        idNextButton = findViewById(R.id.id_nextButton)

        idPlayerVideoContainer = findViewById(R.id.id_playerVideoContainer)
        idPlayerVideoSurface = findViewById(R.id.id_playerVideoSurface)
        idPlayerEmptyPlayingArea = findViewById(R.id.id_playerEmptyPlayingArea)

        layoutUndoDeleteBar = findViewById(R.id.layout_undoDeleteBar)
        tvUndoDeleteMsg = findViewById(R.id.tv_undoDeleteMsg)
        btnUndoDeleteAction = findViewById(R.id.btn_undoDeleteAction)

        layoutBottomBar = findViewById(R.id.layout_bottomBar)
        tabHome = findViewById(R.id.tab_home)
        tabAudio = findViewById(R.id.tab_audio)
        tabVideo = findViewById(R.id.tab_video)
        tabSettings = findViewById(R.id.tab_settings)
    }

    private fun setupListeners() {
        btnGoBack.setOnClickListener { handleGoBack() }
        btnSortBy.setOnClickListener { showSortDialog() }
        btnExitSelectionMode.setOnClickListener { exitSelectionMode() }
        btnSelectionSelectAll.setOnClickListener { toggleSelectionSelectAll() }

        val quickItems = arrayOf("Favorites", "Playlists", "Editor", "AI", "Online Stream")
        homeQuickButtonsGrid.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, quickItems)
        homeQuickButtonsGrid.setOnItemClickListener { _, _, pos, _ ->
            when (pos) {
                0 -> loadFavoritesScreen()
                1 -> loadPlaylistsScreen()
                2 -> AlertDialog.Builder(this).setTitle("Editor").setMessage("Editor feature will be added soon.").setPositiveButton("OK", null).show()
                3 -> aiAssistant.openHomeAi()
                4 -> onlineStream.openOnlineStream()
            }
        }

        tabHome.setOnClickListener { loadHomeScreen() }
        tabAudio.setOnClickListener { loadAudioFolders() }
        tabVideo.setOnClickListener { loadVideoFolders() }
        tabSettings.setOnClickListener { loadSettingsScreen() }

        idMiniPlayerTitle.setOnClickListener {
            currentSoundFilePath?.let { p ->
                if (File(p).exists()) openDedicatedPlayerScreen(MediaFileItem(File(p).name, p))
            }
        }
        btnCloseMiniPlayer.setOnClickListener { stopCurrentPlayback() }
        idMiniPrevBtn.setOnClickListener { playPreviousTrack() }
        idMiniRewindBtn.setOnClickListener { rewindInterval() }
        miniPlayPauseBtn.setOnClickListener { togglePlayPause() }
        idMiniForwardBtn.setOnClickListener { forwardInterval() }
        idMiniNextBtn.setOnClickListener { playNextTrack(false) }
        btnPlayLast.setOnClickListener { playLastPlayedTrack() }

        btnCreatePlaylist.setOnClickListener { promptCreatePlaylist() }
        btnPlPlayAll.setOnClickListener {
            if (currentFileListItems.isNotEmpty()) {
                isShuffleActivated = false
                openDedicatedPlayerScreen(currentFileListItems[0])
            }
        }
        btnPlShuffleAll.setOnClickListener {
            if (currentFileListItems.isNotEmpty()) {
                isShuffleActivated = true
                openDedicatedPlayerScreen(currentFileListItems.random())
            }
        }
        btnPlShare.setOnClickListener {
            currentActivePlaylist?.let { pl -> if (pl.files.isNotEmpty()) shareFiles(pl.files) }
        }
        btnPlSelectFilter.setOnClickListener {
            val opts = arrayOf("All", "Audio only", "Video only")
            AlertDialog.Builder(this).setTitle("Select Filter").setItems(opts) { _, w ->
                currentPlaylistFilter = when (w) { 1 -> "audio"; 2 -> "video"; else -> "all" }
                refreshPlaylistView()
            }.show()
        }
        btnPlAddItems.setOnClickListener {
            currentActivePlaylist?.let { startPlaylistPicker(it.name, true) }
        }
        btnPickerFilterAll.setOnClickListener { pickerFilter = "all"; pickerInsideFolder = false; refreshPickerView() }
        btnPickerFilterAudio.setOnClickListener { pickerFilter = "audio"; pickerInsideFolder = false; refreshPickerView() }
        btnPickerFilterVideo.setOnClickListener { pickerFilter = "video"; pickerInsideFolder = false; refreshPickerView() }
        btnPickerFilterFolders.setOnClickListener { pickerFilter = "folders"; pickerInsideFolder = false; refreshPickerView() }
        btnPickerSelectAll.setOnClickListener {
            val allFilesInView = pickerDisplayItems.filter { !it.first }.map { it.second }
            val allSel = allFilesInView.isNotEmpty() && allFilesInView.all { pickerSelectedMap.contains(it) }
            if (allSel) pickerSelectedMap.removeAll(allFilesInView.toSet()) else pickerSelectedMap.addAll(allFilesInView)
            refreshPickerView()
        }
        btnPickerDone.setOnClickListener { finalizePlaylistPicker() }

        btnSelShare.setOnClickListener {
            val files = selectedPaths.filter { File(it).isFile }
            exitSelectionMode()
            if (files.isNotEmpty()) shareFiles(files)
        }
        btnSelDelete.setOnClickListener {
            val paths = selectedPaths.toList()
            if (paths.isEmpty()) return@setOnClickListener
            confirmDelete(paths) { exitSelectionMode() }
        }
        btnSelAddPlaylist.setOnClickListener {
            val files = selectedPaths.filter { File(it).isFile }
            exitSelectionMode()
            if (files.isNotEmpty()) showAddToPlaylistDialog(files)
        }
        btnSelMoreOptions.setOnClickListener { showSelectionMoreDialog() }

        btnClosePlayer.setOnClickListener { closeDedicatedPlayerScreen(false) }
        btnPlayerMoreOptions.setOnClickListener { showPlayerMoreOptionsDialog() }
        speedToggleButton.setOnClickListener { cyclePlaybackSpeed() }
        speedToggleButton.setOnLongClickListener { showSpeedPitchDialog(); true }
        favToggleButton.setOnClickListener { toggleFavoriteCurrentTrack() }
        btnOpenEqualizer.setOnClickListener { dsp.showDialog("player") }
        loopToggleButton.setOnClickListener { toggleAbLoop() }
        btnPlayerBgPlay.setOnClickListener { togglePlayerBgPlay() }
        btnPlayerAi.setOnClickListener {
            currentSoundFilePath?.let { p ->
                if (isPlaying) pausePlayback()
                val posMs = try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }
                aiAssistant.openPlayerAskAi(p, posMs, isCurrentTrackVideo)
            }
        }
        btnPlayerVoiceCmd.setOnClickListener { aiAssistant.startOneShotVoiceCommand() }
        btnChangeOrientation.setOnClickListener { toggleVideoOrientation() }
        idPreviousButton.setOnClickListener { playPreviousTrack() }
        idRewindButton.setOnClickListener { rewindInterval() }
        playPauseButton.setOnClickListener { togglePlayPause() }
        idReplayButton.setOnClickListener { replayCurrentTrack() }
        idForwardButton.setOnClickListener { forwardInterval() }
        idNextButton.setOnClickListener { playNextTrack(false) }
        btnUndoDeleteAction.setOnClickListener { undoPendingDelete() }

        idProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    seekToPosition(p)
                    idReplayButton.visibility = View.GONE
                    playPauseButton.visibility = View.VISIBLE
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) { isScrubbing = true }
            override fun onStopTrackingTouch(s: SeekBar?) { isScrubbing = false }
        })

        idPlayerVideoSurface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                isVideoSurfaceReady = true; activeVideoHolder = holder
                if (isCurrentTrackVideo) try { mediaPlayer?.setDisplay(holder) } catch (_: Exception) {}
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hgt: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) {
                isVideoSurfaceReady = false; activeVideoHolder = null
                try { mediaPlayer?.setDisplay(null) } catch (_: Exception) {}
            }
        })

        setupPlayingAreaGestures()

        searchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                if (!isUpdatingSearch) applySearchFilter(e?.toString() ?: "")
            }
        })
    }

    private fun setupPlayingAreaGestures() {
        val density = resources.displayMetrics.density
        val swipeThresh = (28 * density).toInt()
        var downX = 0f; var downY = 0f; var downMs = 0L; var lastTapMs = 0L
        idPlayerEmptyPlayingArea.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; downMs = System.currentTimeMillis(); true }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.rawX - downX; val dy = ev.rawY - downY
                    val adx = abs(dx); val ady = abs(dy)
                    val dt = System.currentTimeMillis() - downMs
                    if (ady >= swipeThresh && ady > adx) {
                        executeConfiguredGestureAction(if (dy < 0) "swipe_up" else "swipe_down")
                    } else if (adx >= swipeThresh && adx > ady && dt < 500) {
                        executeConfiguredGestureAction(if (dx > 0) "swipe_right" else "swipe_left")
                    } else if (adx < 12 * density && ady < 12 * density && isCurrentTrackVideo) {
                        val now = System.currentTimeMillis()
                        if (isPlayerControlsHidden) setPlayerControlsHidden(false)
                        else if (now - lastTapMs <= 350) { setPlayerControlsHidden(true); lastTapMs = 0L }
                        else lastTapMs = now
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun initMediaSession() {
        mediaSession = MediaSession(this, "AdvanceMediaPlayerSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { if (!isPlaying) togglePlayPause() }
                override fun onPause() { if (isPlaying) pausePlayback() }
                override fun onSkipToNext() { playNextTrack(false) }
                override fun onSkipToPrevious() { playPreviousTrack() }
                override fun onFastForward() { forwardInterval() }
                override fun onRewind() { rewindInterval() }
                override fun onStop() { stopCurrentPlayback() }
                override fun onSeekTo(pos: Long) { seekToPosition(pos.toInt()) }
            })
            isActive = true
        }
    }

    private fun updateMediaSessionState() {
        val sess = mediaSession ?: return
        val path = currentSoundFilePath
        if (path == null || !File(path).exists()) {
            sess.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0L, 0f).build())
            MediaPlaybackService.stopService(this)
            return
        }
        val pos = try { mediaPlayer?.currentPosition?.toLong() ?: 0L } catch (_: Exception) { 0L }
        val dur = try { mediaPlayer?.duration?.toLong() ?: 0L } catch (_: Exception) { 0L }
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_SEEK_TO
        sess.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, pos, if (isPlaying) playbackSpeed else 0f)
                .build()
        )
        sess.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, File(path).name)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, dur)
                .build()
        )
        if (isBackgroundAllowedNow() && isPlaying) {
            MediaPlaybackService.updateNotification(this, File(path).name, true)
        } else {
            MediaPlaybackService.stopService(this)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event?.repeatCount == 0) {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { togglePlayPause(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { if (!isPlaying) togglePlayPause(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (isPlaying) pausePlayback(); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { playNextTrack(false); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { playPreviousTrack(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { forwardInterval(); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { rewindInterval(); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleGoBack()
    }

    private fun registerShakeDetector() {
        unregisterShakeDetector()
        val sm = getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensorManager = sm
        var gravX = 0f; var gravY = 0f; var gravZ = 9.80665f; var init = false
        var lastPeakMs = 0L; var lastTrigMs = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(ev: SensorEvent?) {
                if (ev == null) return
                if (!isToolInForeground && !aiAssistant.isLiveModeActive) return
                val x = ev.values[0]; val y = ev.values[1]; val z = ev.values[2]
                if (!init) { gravX = x; gravY = y; gravZ = z; init = true; return }
                gravX = 0.8f * gravX + 0.2f * x
                gravY = 0.8f * gravY + 0.2f * y
                gravZ = 0.8f * gravZ + 0.2f * z
                val lx = (x - gravX) / 9.80665f; val ly = (y - gravY) / 9.80665f; val lz = (z - gravZ) / 9.80665f
                val linG = sqrt(lx * lx + ly * ly + lz * lz)
                val gF = sqrt((x / 9.80665f) * (x / 9.80665f) + (y / 9.80665f) * (y / 9.80665f) + (z / 9.80665f) * (z / 9.80665f))
                if (linG > 1.15f || gF > 1.95f) {
                    if (!config.isGestureControlsEnabled()) return
                    val act = config.getGestureAction("shake")
                    if (act == "none") return
                    val now = System.currentTimeMillis()
                    if (now - lastTrigMs > 1500) {
                        if (now - lastPeakMs in 66L..699L) {
                            lastTrigMs = now; lastPeakMs = 0L
                            mainHandler.post { vibrateShort(35); executeConfiguredGestureAction("shake") }
                        } else {
                            lastPeakMs = now
                        }
                    }
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        shakeListener = listener
        sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun unregisterShakeDetector() {
        try { shakeListener?.let { sensorManager?.unregisterListener(it) } } catch (_: Exception) {}
        shakeListener = null
    }

    private fun executeConfiguredGestureAction(gestureKey: String): Boolean {
        if (!config.isGestureControlsEnabled()) return false
        val act = config.getGestureAction(gestureKey)
        if (act == "none") return false
        when (act) {
            "live_mode" -> { aiAssistant.toggleLiveModeFromOutside(); return true }
            "voice_command" -> { aiAssistant.startOneShotVoiceCommand(); return true }
            "play_pause" -> togglePlayPause()
            "next" -> playNextTrack(false)
            "previous" -> playPreviousTrack()
            "forward" -> forwardInterval()
            "rewind" -> rewindInterval()
            "vol_up" -> audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "vol_down" -> audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "bg_play" -> togglePlayerBgPlay()
            "auto_play" -> { tempSessionAutoPlay = !isAutoPlayAllowedNow() }
            "repeat" -> { isRepeatActivated = !isRepeatActivated }
            "shuffle" -> { isShuffleActivated = !isShuffleActivated }
            "ab_loop" -> toggleAbLoop()
            "favorite" -> toggleFavoriteCurrentTrack()
            "speed_up" -> {
                val i = speedSteps.indices.minByOrNull { abs(speedSteps[it] - playbackSpeed) } ?: 3
                applyPlaybackSpeed(speedSteps[min(speedSteps.lastIndex, i + 1)])
            }
            "speed_down" -> {
                val i = speedSteps.indices.minByOrNull { abs(speedSteps[it] - playbackSpeed) } ?: 3
                applyPlaybackSpeed(speedSteps[max(0, i - 1)])
            }
            "equalizer" -> dsp.showDialog("player")
            "orientation" -> toggleVideoOrientation()
        }
        return true
    }

    private fun registerNoisyReceiver() {
        try { registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)) } catch (_: Exception) {}
    }

    private fun openStartupTab() {
        var tab = config.getDefaultStartupTab()
        if (tab == "last") tab = config.getLastOpenedTab()
        when (tab) {
            "audio" -> loadAudioFolders()
            "video" -> loadVideoFolders()
            "settings" -> loadSettingsScreen()
            else -> loadHomeScreen()
        }
    }

    private fun updateTabsUi() {
        tabHome.text = if (currentTab == "home") "Home tab selected" else "Home tab"
        tabAudio.text = if (currentTab == "audio") "Audio tab selected" else "Audio tab"
        tabVideo.text = if (currentTab == "video") "Video tab selected" else "Video tab"
        tabSettings.text = if (currentTab == "settings") "Settings tab selected" else "Settings tab"
        updateSeekButtonLabels()
    }

    private fun updateSeekButtonLabels() {
        val (rv, ru) = config.getRewindConfig()
        val (fv, fu) = config.getForwardConfig()
        val rTxt = "Rewind $rv${if (ru == "minutes") "m" else "s"}"
        val fTxt = "Forward $fv${if (fu == "minutes") "m" else "s"}"
        idRewindButton.text = rTxt; idMiniRewindBtn.text = rTxt
        idForwardButton.text = fTxt; idMiniForwardBtn.text = fTxt
    }

    private fun hideHomeExtras() {
        homeQuickButtonsGrid.visibility = View.GONE
        pinnedDividerTop.visibility = View.GONE
        layoutPinnedHeading.visibility = View.GONE
        pinnedGridView.visibility = View.GONE
        pinnedDividerBottom.visibility = View.GONE
    }

    private fun clearSearchBox() {
        isUpdatingSearch = true
        searchEditText.setText("")
        isUpdatingSearch = false
        hideKeyboard()
    }

    private fun hideKeyboard() {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(searchEditText.windowToken, 0)
            searchEditText.clearFocus()
        } catch (_: Exception) {}
    }

    fun loadHomeScreen() {
        exitSelectionMode(skipRefresh = true)
        currentTab = "home"; config.saveLastOpenedTab("home")
        isInsideFolder = false; openedFolderFromHome = false; isInsideSettingsSection = false; isInsideFolderPicker = false
        clearSearchBox()

        btnGoBack.text = "Exit"
        appTitleHeading.text = "Advance Media Player"
        layoutSubHeading.text = "Recently Played"; layoutSubHeading.visibility = View.VISIBLE
        searchEditText.visibility = View.VISIBLE; btnSortBy.visibility = View.GONE
        layoutFolderPickerBar.visibility = View.GONE; layoutPlaylistsBar.visibility = View.GONE
        layoutPlaylistViewBar.visibility = View.GONE; layoutPickerTopControls.visibility = View.GONE
        layoutPickerBottomBar.visibility = View.GONE; layoutPlayerView.visibility = View.GONE
        layoutTopBar.visibility = View.VISIBLE; layoutBrowserView.visibility = View.VISIBLE
        layoutBottomBar.visibility = View.VISIBLE

        homeQuickButtonsGrid.visibility = View.VISIBLE
        pinnedDividerTop.visibility = View.VISIBLE
        pinnedDividerBottom.visibility = View.VISIBLE
        refreshPinnedGrid()

        currentFileListItems = config.loadRecentList().map { p ->
            val f = File(p)
            MediaFileItem(f.name, p, f.lastModified() / 1000L, f.length(), config.getMediaTypeByExt(f.name) == "video")
        }.toMutableList()
        activeFilteredFiles = currentFileListItems.toMutableList()
        bindFileList(activeFilteredFiles, "recent")
        updateTabsUi()
        updateMiniPlayerUi()
    }

    private fun refreshPinnedGrid() {
        activePinnedItems = config.loadPinnedList()
        if (activePinnedItems.isEmpty()) {
            layoutPinnedHeading.text = "No pinned items"; layoutPinnedHeading.visibility = View.VISIBLE
            pinnedGridView.visibility = View.GONE
        } else {
            layoutPinnedHeading.text = "Pinned List"; layoutPinnedHeading.visibility = View.VISIBLE
            pinnedGridView.visibility = View.VISIBLE
            val labels = activePinnedItems.map { if (it.isFolder) "${it.name} (Folder)" else it.name }
            pinnedGridView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
            pinnedGridView.setOnItemClickListener { _, _, pos, _ ->
                val itm = activePinnedItems.getOrNull(pos) ?: return@setOnItemClickListener
                if (itm.isFolder) { openedFolderFromHome = true; openFolderFiles(itm.path) }
                else {
                    playbackQueue = activePinnedItems.filter { !it.isFolder }.map { MediaFileItem(it.name, it.path) }.toMutableList()
                    openDedicatedPlayerScreen(MediaFileItem(itm.name, itm.path))
                }
            }
            pinnedGridView.setOnItemLongClickListener { _, _, pos, _ ->
                val itm = activePinnedItems.getOrNull(pos) ?: return@setOnItemLongClickListener false
                if (itm.isFolder) showFolderActionMenu(itm.path, itm.name)
                else showFileActionMenu(itm.path, "pinned")
                true
            }
        }
    }

    fun loadAudioFolders() = loadMediaFolders("audio", "Audio Folders")
    fun loadVideoFolders() = loadMediaFolders("video", "Video Folders")

    private fun loadMediaFolders(type: String, heading: String) {
        exitSelectionMode(skipRefresh = true)
        currentTab = type; config.saveLastOpenedTab(type)
        isInsideFolder = false; isInsideSettingsSection = false; isInsideFolderPicker = false
        clearSearchBox()
        val hidden = config.loadHiddenFoldersMap()
        folderListItems = config.scanAllDeviceMediaFolders(type).filter { !hidden.contains(it.path) }.toMutableList()
        sortFolders(folderListItems)
        activeFilteredFolders = folderListItems.toMutableList()

        btnGoBack.text = "Exit"
        appTitleHeading.text = "Advance Media Player"
        layoutSubHeading.text = "$heading (${folderListItems.size} folders)"; layoutSubHeading.visibility = View.VISIBLE
        searchEditText.visibility = View.VISIBLE; btnSortBy.visibility = View.VISIBLE
        hideHomeExtras()
        layoutHomeMiniPlayer.visibility = View.GONE; layoutPlayLastBar.visibility = View.GONE
        layoutFolderPickerBar.visibility = View.GONE; layoutPlaylistsBar.visibility = View.GONE
        layoutPlaylistViewBar.visibility = View.GONE; layoutPickerTopControls.visibility = View.GONE
        layoutPickerBottomBar.visibility = View.GONE; layoutPlayerView.visibility = View.GONE
        layoutTopBar.visibility = View.VISIBLE; layoutBrowserView.visibility = View.VISIBLE
        layoutBottomBar.visibility = View.VISIBLE
        bindFolderList(activeFilteredFolders)
        updateTabsUi()
    }

    fun openFolderFiles(folderPath: String) {
        exitSelectionMode(skipRefresh = true)
        isInsideFolder = true; currentFolderPath = folderPath
        clearSearchBox()
        val dir = File(folderPath)
        currentFileListItems = mutableListOf()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && !config.isPathPendingDelete(f.absolutePath)) {
                val mt = config.getMediaTypeByExt(f.name)
                if (mt != null && (currentTab == "home" || currentTab == mt)) {
                    currentFileListItems.add(MediaFileItem(f.name, f.absolutePath, f.lastModified() / 1000L, f.length(), mt == "video"))
                }
            }
        }
        sortFiles(currentFileListItems)
        activeFilteredFiles = currentFileListItems.toMutableList()
        playbackQueue = currentFileListItems.toMutableList()

        btnGoBack.text = "Navigate up"
        appTitleHeading.text = "${dir.name} (${currentFileListItems.size} items)"
        layoutSubHeading.visibility = View.GONE
        searchEditText.visibility = View.VISIBLE; btnSortBy.visibility = View.VISIBLE
        hideHomeExtras()
        layoutHomeMiniPlayer.visibility = View.GONE; layoutPlayLastBar.visibility = View.GONE
        layoutBottomBar.visibility = View.GONE; layoutPlayerView.visibility = View.GONE
        layoutTopBar.visibility = View.VISIBLE; layoutBrowserView.visibility = View.VISIBLE
        bindFileList(activeFilteredFiles, "folder")
    }

    private fun loadFavoritesScreen() {
        exitSelectionMode(skipRefresh = true)
        currentTab = "favorites"; isInsideFolder = false; clearSearchBox()
        btnGoBack.text = "Navigate up"; appTitleHeading.text = "Favorites"
        layoutSubHeading.visibility = View.GONE; searchEditText.visibility = View.VISIBLE; btnSortBy.visibility = View.GONE
        hideHomeExtras()
        layoutHomeMiniPlayer.visibility = View.GONE; layoutPlayLastBar.visibility = View.GONE
        layoutPlaylistsBar.visibility = View.GONE; layoutPlaylistViewBar.visibility = View.GONE
        layoutBottomBar.visibility = View.GONE; layoutPlayerView.visibility = View.GONE
        layoutTopBar.visibility = View.VISIBLE; layoutBrowserView.visibility = View.VISIBLE

        currentFileListItems = config.loadFavoritesList().map { p ->
            val f = File(p)
            MediaFileItem(f.name, p, f.lastModified() / 1000L, f.length(), config.getMediaTypeByExt(f.name) == "video")
        }.toMutableList()
        activeFilteredFiles = currentFileListItems.toMutableList()
        bindFileList(activeFilteredFiles, "favorites")
    }

    private fun loadPlaylistsScreen() {
        exitSelectionMode(skipRefresh = true)
        currentTab = "playlists"; isInsideFolder = false; clearSearchBox()
        btnGoBack.text = "Navigate up"; appTitleHeading.text = "Playlists"
        layoutSubHeading.visibility = View.GONE; searchEditText.visibility = View.VISIBLE; btnSortBy.visibility = View.GONE
        hideHomeExtras()
        layoutHomeMiniPlayer.visibility = View.GONE; layoutPlayLastBar.visibility = View.GONE
        layoutPlaylistsBar.visibility = View.VISIBLE; layoutPlaylistViewBar.visibility = View.GONE
        layoutPickerTopControls.visibility = View.GONE; layoutPickerBottomBar.visibility = View.GONE
        layoutBottomBar.visibility = View.GONE; layoutPlayerView.visibility = View.GONE
        layoutTopBar.visibility = View.VISIBLE; layoutBrowserView.visibility = View.VISIBLE

        activePlaylistsList = config.loadAllPlaylists()
        val labels = activePlaylistsList.map { "${it.name} (${it.files.size} tracks)" }
        mainListView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        mainListView.setOnItemClickListener { _, _, pos, _ ->
            activePlaylistsList.getOrNull(pos)?.let { openPlaylistView(it) }
        }
        mainListView.setOnItemLongClickListener { _, _, pos, _ ->
            val pl = activePlaylistsList.getOrNull(pos) ?: return@setOnItemLongClickListener false
            AlertDialog.Builder(this).setTitle(pl.name).setItems(arrayOf("Rename", "Delete")) { _, w ->
                val all = config.loadAllPlaylists()
                if (w == 0) {
                    val et = EditText(this).apply { setText(pl.name) }
                    AlertDialog.Builder(this).setTitle("Rename Playlist").setView(et).setPositiveButton("Save") { _, _ ->
                        val nn = et.text.toString().trim()
                        if (nn.isNotEmpty()) { all.find { it.name == pl.name }?.name = nn; config.saveAllPlaylists(all); loadPlaylistsScreen() }
                    }.setNegativeButton("Cancel", null).show()
                } else {
                    all.removeAll { it.name == pl.name }; config.saveAllPlaylists(all); loadPlaylistsScreen()
                }
            }.show()
            true
        }
    }

    private fun openPlaylistView(pl: PlaylistData) {
        currentTab = "playlist_view"; currentActivePlaylist = pl; currentPlaylistFilter = "all"; clearSearchBox()
        btnGoBack.text = "Navigate up"; appTitleHeading.text = pl.name
        layoutPlaylistsBar.visibility = View.GONE; layoutPlaylistViewBar.visibility = View.VISIBLE
        btnSortBy.visibility = View.VISIBLE
        refreshPlaylistView()
    }

    private fun refreshPlaylistView() {
        val pl = currentActivePlaylist ?: return
        currentFileListItems = pl.files.mapNotNull { p ->
            val f = File(p)
            if (!f.exists() || config.isPathPendingDelete(p)) null
            else {
                val isVid = config.getMediaTypeByExt(f.name) == "video"
                val ok = currentPlaylistFilter == "all" || (currentPlaylistFilter == "video" && isVid) || (currentPlaylistFilter == "audio" && !isVid)
                if (ok) MediaFileItem(f.name, p, f.lastModified() / 1000L, f.length(), isVid) else null
            }
        }.toMutableList()
        sortFiles(currentFileListItems)
        activeFilteredFiles = currentFileListItems.toMutableList()
        bindFileList(activeFilteredFiles, "playlist_view")
    }

    private fun promptCreatePlaylist() {
        val et = EditText(this).apply { hint = "Playlist name"; setSingleLine(true) }
        AlertDialog.Builder(this).setTitle("Create Playlist").setView(et)
            .setPositiveButton("Next") { _, _ ->
                val nm = et.text.toString().trim()
                if (nm.isNotEmpty()) startPlaylistPicker(nm, false)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun startPlaylistPicker(plName: String, editExisting: Boolean) {
        currentTab = "playlist_picker"; pickerCreatingName = plName; pickerEditExisting = editExisting
        pickerSelectedMap.clear(); pickerFilter = "all"; pickerInsideFolder = false; pickerCurrentFolder = ""
        if (editExisting) currentActivePlaylist?.files?.let { pickerSelectedMap.addAll(it) }
        clearSearchBox()
        btnGoBack.text = "Navigate up"; appTitleHeading.text = plName
        layoutPlaylistsBar.visibility = View.GONE; layoutPlaylistViewBar.visibility = View.GONE
        layoutPickerTopControls.visibility = View.VISIBLE; layoutPickerBottomBar.visibility = View.VISIBLE
        layoutBottomBar.visibility = View.GONE
        pickerAllFiles.clear()
        for (fld in config.scanAllDeviceMediaFolders("all")) {
            File(fld.path).listFiles()?.forEach { f ->
                if (f.isFile && !config.isPathPendingDelete(f.absolutePath)) {
                    val mt = config.getMediaTypeByExt(f.name)
                    if (mt != null) pickerAllFiles.add(MediaFileItem(f.name, f.absolutePath, f.lastModified() / 1000L, f.length(), mt == "video"))
                }
            }
        }
        refreshPickerView()
    }

    private fun refreshPickerView() {
        pickerDisplayItems.clear()
        val labels = mutableListOf<String>()
        val q = searchEditText.text.toString().trim().lowercase()
        if (pickerFilter == "folders" && !pickerInsideFolder) {
            val flds = config.scanAllDeviceMediaFolders("all").filter { q.isEmpty() || it.name.lowercase().contains(q) }
            for (f in flds) { pickerDisplayItems.add(true to f.path); labels.add("[Folder] ${f.name} (${f.count} items)") }
        } else {
            val flt = pickerAllFiles.filter { it ->
                val okTab = when (pickerFilter) {
                    "audio" -> !it.isVideo
                    "video" -> it.isVideo
                    "folders" -> File(it.filePath).parent == pickerCurrentFolder
                    else -> true
                }
                okTab && (q.isEmpty() || it.displayName.lowercase().contains(q))
            }
            for (f in flt) {
                pickerDisplayItems.add(false to f.filePath)
                labels.add((if (pickerSelectedMap.contains(f.filePath)) "[Checked] " else "[Unchecked] ") + f.displayName)
            }
        }
        mainListView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        mainListView.setOnItemClickListener { _, _, pos, _ ->
            val (isFld, path) = pickerDisplayItems.getOrNull(pos) ?: return@setOnItemClickListener
            if (isFld) { pickerInsideFolder = true; pickerCurrentFolder = path; refreshPickerView() }
            else { if (!pickerSelectedMap.add(path)) pickerSelectedMap.remove(path); refreshPickerView() }
        }
    }

    private fun finalizePlaylistPicker() {
        if (pickerSelectedMap.isEmpty()) { Toast.makeText(this, "Select at least one file", Toast.LENGTH_SHORT).show(); return }
        val all = config.loadAllPlaylists()
        if (pickerEditExisting && currentActivePlaylist != null) {
            all.find { it.name == currentActivePlaylist!!.name }?.let {
                it.files.clear(); it.files.addAll(pickerSelectedMap)
                currentActivePlaylist = it
            }
            config.saveAllPlaylists(all)
            openPlaylistView(currentActivePlaylist!!)
        } else {
            all.add(PlaylistData(pickerCreatingName, pickerSelectedMap.toMutableList()))
            config.saveAllPlaylists(all)
            loadPlaylistsScreen()
        }
    }

    private fun bindFolderList(list: List<MediaFolderItem>) {
        val labels = list.map { "${it.name}, ${it.count} items" }
        mainListView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        mainListView.setOnItemClickListener { _, _, pos, _ ->
            list.getOrNull(pos)?.let { openFolderFiles(it.path) }
        }
        mainListView.setOnItemLongClickListener { _, _, pos, _ ->
            list.getOrNull(pos)?.let { vibrateShort(80); showFolderActionMenu(it.path, it.name) }
            true
        }
    }

    private fun bindFileList(list: List<MediaFileItem>, ctxMode: String) {
        val inSel = isFileSelectionMode && selectionScope != "pinned"
        mainListView.adapter = object : BaseAdapter() {
            override fun getCount() = list.size
            override fun getItem(p: Int) = list[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = convertView ?: LayoutInflater.from(this@MainActivity).inflate(R.layout.item_file_row, parent, false)
                val tv = v.findViewById<TextView>(R.id.rowTitleText)
                val btn = v.findViewById<Button>(R.id.rowActionBtn)
                val item = list[position]
                tv.text = if (inSel && selectedPaths.contains(item.filePath)) "[Selected] ${item.displayName}" else item.displayName
                if (inSel) {
                    btn.visibility = View.GONE
                } else {
                    btn.visibility = View.VISIBLE
                    btn.setOnClickListener { showFileActionMenu(item.filePath, ctxMode) }
                }
                return v
            }
        }
        mainListView.setOnItemClickListener { _, _, pos, _ ->
            val item = list.getOrNull(pos) ?: return@setOnItemClickListener
            if (isFileSelectionMode) {
                if (!selectedPaths.add(item.filePath)) selectedPaths.remove(item.filePath)
                updateSelectionUi()
            } else {
                playbackQueue = list.toMutableList()
                openDedicatedPlayerScreen(item)
            }
        }
        mainListView.setOnItemLongClickListener { _, _, pos, _ ->
            val item = list.getOrNull(pos) ?: return@setOnItemLongClickListener false
            vibrateShort(80)
            enterSelectionMode(item.filePath, ctxMode)
            true
        }
    }

    private fun enterSelectionMode(firstPath: String, ctxMode: String) {
        isFileSelectionMode = true
        selectionScope = ctxMode
        selectedPaths.clear(); selectedPaths.add(firstPath)
        layoutTopBar.visibility = View.GONE; layoutBottomBar.visibility = View.GONE
        layoutHomeMiniPlayer.visibility = View.GONE; layoutPlayLastBar.visibility = View.GONE
        layoutSelectionTopBar.visibility = View.VISIBLE; layoutSelectionBottomBar.visibility = View.VISIBLE
        updateSelectionUi()
    }

    private fun updateSelectionUi() {
        tvSelectionCount.text = "${selectedPaths.size} selected"
        btnSelectionSelectAll.text = if (activeFilteredFiles.isNotEmpty() && selectedPaths.size >= activeFilteredFiles.size) "Deselect All" else "Select All"
        bindFileList(activeFilteredFiles, selectionScope)
    }

    private fun toggleSelectionSelectAll() {
        if (btnSelectionSelectAll.text == "Deselect All") selectedPaths.clear()
        else activeFilteredFiles.forEach { selectedPaths.add(it.filePath) }
        updateSelectionUi()
    }

    private fun exitSelectionMode(skipRefresh: Boolean = false) {
        if (!isFileSelectionMode) return
        isFileSelectionMode = false; selectedPaths.clear()
        layoutSelectionTopBar.visibility = View.GONE; layoutSelectionBottomBar.visibility = View.GONE
        if (!skipRefresh) refreshCurrentView()
    }

    private fun showSelectionMoreDialog() {
        val paths = selectedPaths.toList()
        if (paths.isEmpty()) return
        val opts = mutableListOf("Copy", "Move", "Pin / Unpin Home", "Add / Remove Favorites")
        if (paths.size == 1) { opts.add("Rename"); opts.add("File Details") }
        AlertDialog.Builder(this).setTitle("More Actions (${paths.size})").setItems(opts.toTypedArray()) { _, w ->
            when (opts[w]) {
                "Copy" -> { exitSelectionMode(true); showCopyMoveDialog(paths, false) }
                "Move" -> { exitSelectionMode(true); showCopyMoveDialog(paths, true) }
                "Pin / Unpin Home" -> { paths.forEach { config.togglePinItem(it, File(it).isDirectory) }; exitSelectionMode() }
                "Add / Remove Favorites" -> {
                    val favs = config.loadFavoritesList()
                    paths.forEach { if (!favs.remove(it)) favs.add(0, it) }
                    config.saveFavoritesList(favs); exitSelectionMode()
                }
                "Rename" -> { exitSelectionMode(true); showRenameDialog(paths[0], File(paths[0]).isDirectory) }
                "File Details" -> showDetailsDialog(paths[0])
            }
        }.show()
    }

    private fun applySearchFilter(rawQ: String) {
        val q = rawQ.trim().lowercase()
        if (currentTab == "playlist_picker") { refreshPickerView(); return }
        if (q.isEmpty()) { refreshCurrentView(); return }
        if (!isInsideFolder && (currentTab == "audio" || currentTab == "video")) {
            activeFilteredFolders = folderListItems.filter { it.name.lowercase().contains(q) }.toMutableList()
            layoutSubHeading.text = "Search Result (${activeFilteredFolders.size} items)"
            bindFolderList(activeFilteredFolders)
        } else {
            activeFilteredFiles = currentFileListItems.filter { it.displayName.lowercase().contains(q) }.toMutableList()
            layoutSubHeading.text = "Search Result (${activeFilteredFiles.size} items)"; layoutSubHeading.visibility = View.VISIBLE
            bindFileList(activeFilteredFiles, currentTab)
        }
    }

    private fun sortFolders(list: MutableList<MediaFolderItem>) {
        when (config.getSavedFolderSort()) {
            "a_to_z" -> list.sortBy { it.name.lowercase() }
            "z_to_a" -> list.sortByDescending { it.name.lowercase() }
            "oldest" -> list.sortBy { it.latestTime }
            "largest" -> list.sortByDescending { it.totalSize }
            "smallest" -> list.sortBy { it.totalSize }
            else -> list.sortByDescending { it.latestTime }
        }
    }

    private fun sortFiles(list: MutableList<MediaFileItem>) {
        when (config.getSavedFileSort()) {
            "a_to_z" -> list.sortBy { it.displayName.lowercase() }
            "z_to_a" -> list.sortByDescending { it.displayName.lowercase() }
            "oldest" -> list.sortBy { it.dateAdded }
            "largest" -> list.sortByDescending { it.size }
            "smallest" -> list.sortBy { it.size }
            else -> list.sortByDescending { it.dateAdded }
        }
    }

    private fun showSortDialog() {
        val opts = arrayOf("Newest first", "Oldest first", "Name A to Z", "Name Z to A", "Largest first", "Smallest first")
        val keys = arrayOf("newest", "oldest", "a_to_z", "z_to_a", "largest", "smallest")
        AlertDialog.Builder(this).setTitle("Sort By").setItems(opts) { _, w ->
            if (!isInsideFolder && (currentTab == "audio" || currentTab == "video")) config.saveFolderSort(keys[w])
            else config.saveFileSort(keys[w])
            refreshCurrentView()
        }.show()
    }

    private fun refreshCurrentView() {
        when {
            isInsideFolder && currentFolderPath.isNotEmpty() -> openFolderFiles(currentFolderPath)
            currentTab == "audio" -> loadAudioFolders()
            currentTab == "video" -> loadVideoFolders()
            currentTab == "favorites" -> loadFavoritesScreen()
            currentTab == "playlists" -> loadPlaylistsScreen()
            currentTab == "playlist_view" -> refreshPlaylistView()
            currentTab == "settings" -> {
                if (isInsideSettingsSection && currentSettingsSectionId != null) openSettingsSection(currentSettingsSectionId!!)
                else loadSettingsScreen()
            }
            else -> loadHomeScreen()
        }
    }

    fun loadSettingsScreen() {
        exitSelectionMode(skipRefresh = true)
        currentTab = "settings"; config.saveLastOpenedTab("settings")
        isInsideFolder = false; isInsideSettingsSection = false; isInsideFolderPicker = false
        currentSettingsSectionId = null; currentSettingsSubPage = null
        clearSearchBox()

        btnGoBack.text = "Exit"; appTitleHeading.text = "Advance Media Player"
        layoutSubHeading.text = "Settings"; layoutSubHeading.visibility = View.VISIBLE
        searchEditText.visibility = View.GONE; btnSortBy.visibility = View.GONE
        hideHomeExtras()
        layoutHomeMiniPlayer.visibility = View.GONE; layoutPlayLastBar.visibility = View.GONE
        layoutFolderPickerBar.visibility = View.GONE; layoutPlaylistsBar.visibility = View.GONE
        layoutPlaylistViewBar.visibility = View.GONE; layoutPickerTopControls.visibility = View.GONE
        layoutPickerBottomBar.visibility = View.GONE; layoutPlayerView.visibility = View.GONE
        layoutTopBar.visibility = View.VISIBLE; layoutBrowserView.visibility = View.VISIBLE
        layoutBottomBar.visibility = View.VISIBLE
        updateTabsUi()

        val sections = listOf(
            "playback" to "Playback Settings",
            "equalizer" to "Equalizer",
            "gestures" to "Gesture Controls",
            "library" to "Library",
            "navigation" to "Navigation"
        )
        mainListView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, sections.map { it.second })
        mainListView.setOnItemClickListener { _, _, pos, _ -> openSettingsSection(sections[pos].first) }
        mainListView.setOnItemLongClickListener(null)
    }

    fun openSettingsSection(secId: String) {
        isInsideSettingsSection = true; isInsideFolderPicker = false; currentSettingsSectionId = secId; currentSettingsSubPage = null
        btnGoBack.text = "Navigate up"
        layoutSubHeading.visibility = View.GONE; layoutBottomBar.visibility = View.GONE
        layoutFolderPickerBar.visibility = View.GONE; searchEditText.visibility = View.GONE; btnSortBy.visibility = View.GONE
        appTitleHeading.text = when (secId) {
            "playback" -> "Playback Settings"
            "equalizer" -> "Equalizer"
            "gestures" -> "Gesture Controls"
            "library" -> "Library"
            else -> "Navigation"
        }

        val items: List<Pair<String, () -> Unit>> = when (secId) {
            "playback" -> listOf(
                "Background Play: ${if (config.isBgPlaySettingEnabled()) "ON" else "OFF"}" to {
                    config.setBgPlaySettingEnabled(!config.isBgPlaySettingEnabled()); tempSessionBgPlay = null; openSettingsSection(secId)
                },
                "Auto Play: ${if (config.isAutoPlayEnabled()) "ON" else "OFF"}" to {
                    config.setAutoPlayEnabled(!config.isAutoPlayEnabled()); tempSessionAutoPlay = null; openSettingsSection(secId)
                },
                "Fade In / Fade Out: ${if (config.isFadeInOutEnabled()) "ON" else "OFF"}" to {
                    config.setFadeInOutEnabled(!config.isFadeInOutEnabled()); openSettingsSection(secId)
                },
                "Slide to Seek: ${config.getSlideSeekMode()}" to {
                    val m = arrayOf("off", "rewind_forward", "unlimited")
                    AlertDialog.Builder(this).setTitle("Slide to Seek").setItems(arrayOf("Off", "Rewind / Forward", "Unlimited")) { _, w ->
                        config.saveSlideSeekMode(m[w]); openSettingsSection(secId)
                    }.show()
                },
                "On Folder End: ${config.getFolderEndBehavior()}" to {
                    val m = arrayOf("loop", "pause")
                    AlertDialog.Builder(this).setTitle("On Folder End").setItems(arrayOf("Play from start", "Pause after last file")) { _, w ->
                        config.saveFolderEndBehavior(m[w]); openSettingsSection(secId)
                    }.show()
                },
                "Playback Start: ${config.getPlaybackStartMode()}" to {
                    val m = arrayOf("beginning", "resume")
                    AlertDialog.Builder(this).setTitle("Playback Start").setItems(arrayOf("Start from beginning", "Resume from last position")) { _, w ->
                        config.savePlaybackStartMode(m[w]); openSettingsSection(secId)
                    }.show()
                },
                "Select Orientation Mode: ${config.getOrientationMode()}" to {
                    val m = arrayOf("auto", "landscape", "portrait", "system")
                    AlertDialog.Builder(this).setTitle("Orientation Mode").setItems(arrayOf("Auto", "Landscape", "Portrait", "System")) { _, w ->
                        config.saveOrientationMode(m[w]); openSettingsSection(secId)
                    }.show()
                },
                "Auto Hide Controls: ${config.getAutoHideControlsSec()}s" to {
                    val s = intArrayOf(3, 5, 10, 0)
                    AlertDialog.Builder(this).setTitle("Auto Hide Controls").setItems(arrayOf("3 seconds", "5 seconds", "10 seconds", "Never")) { _, w ->
                        config.saveAutoHideControlsSec(s[w]); openSettingsSection(secId)
                    }.show()
                },
                "Keep Screen On (Video): ${if (config.isVideoKeepScreenOnEnabled()) "ON" else "OFF"}" to {
                    config.setVideoKeepScreenOnEnabled(!config.isVideoKeepScreenOnEnabled()); openSettingsSection(secId)
                },
                "Mute Video on Start: ${if (config.isVideoMuteOnStartEnabled()) "ON" else "OFF"}" to {
                    config.setVideoMuteOnStartEnabled(!config.isVideoMuteOnStartEnabled()); openSettingsSection(secId)
                },
                "Select Default Sleep Timer: ${config.getGlobalSleepMinutes()}m" to { showSleepTimerDialog(true) },
                "Seek Interval (${config.getRewindConfig().first}${config.getRewindConfig().second.first()} / ${config.getForwardConfig().first}${config.getForwardConfig().second.first()})" to { showSeekIntervalDialog() },
                "Default Playback Speed: ${config.getDefaultSpeed()}x" to {
                    AlertDialog.Builder(this).setTitle("Default Speed").setItems(speedSteps.map { "${it}x" }.toTypedArray()) { _, w ->
                        config.saveDefaultSpeed(speedSteps[w]); openSettingsSection(secId)
                    }.show()
                },
                "Audio Ducking: ${if (config.isAudioDuckingEnabled()) "ON" else "OFF"}" to {
                    config.setAudioDuckingEnabled(!config.isAudioDuckingEnabled()); openSettingsSection(secId)
                },
                "Headphone / Bluetooth Control: ${if (config.isHeadphoneControlEnabled()) "ON" else "OFF"}" to {
                    config.setHeadphoneControlEnabled(!config.isHeadphoneControlEnabled()); openSettingsSection(secId)
                }
            )
            "equalizer" -> listOf(
                "Equalizer: ${if (config.isSettingsEqEnabled()) "ON" else "OFF"}" to {
                    config.setSettingsEqEnabled(!config.isSettingsEqEnabled()); openSettingsSection(secId)
                },
                "Customize Equalizer & Effects" to { dsp.showDialog("settings") },
                "Reset Settings Equalizer" to {
                    dsp.resetAll(); Toast.makeText(this, "Equalizer reset", Toast.LENGTH_SHORT).show(); openSettingsSection(secId)
                }
            )
            "gestures" -> listOf(
                "Gesture Controls: ${if (config.isGestureControlsEnabled()) "ON" else "OFF"}" to {
                    config.setGestureControlsEnabled(!config.isGestureControlsEnabled()); openSettingsSection(secId)
                },
                "Two-Finger Swipe Up: ${config.getGestureAction("swipe_up")}" to { showGesturePicker("swipe_up", "Swipe Up") },
                "Two-Finger Swipe Down: ${config.getGestureAction("swipe_down")}" to { showGesturePicker("swipe_down", "Swipe Down") },
                "Two-Finger Swipe Left: ${config.getGestureAction("swipe_left")}" to { showGesturePicker("swipe_left", "Swipe Left") },
                "Two-Finger Swipe Right: ${config.getGestureAction("swipe_right")}" to { showGesturePicker("swipe_right", "Swipe Right") },
                "Shake Phone: ${config.getGestureAction("shake")}" to { showGesturePicker("shake", "Shake Phone") }
            )
            "library" -> listOf(
                "Select Folders to Show" to { openSelectFoldersDialog() },
                "Select Extensions to Play" to { openSelectExtensionsDialog() },
                "Ignore Short Audio: ${config.getIgnoreShortAudioSec()}s" to {
                    val s = intArrayOf(0, 5, 10, 30)
                    AlertDialog.Builder(this).setTitle("Ignore Short Audio").setItems(arrayOf("Off", "Under 5s", "Under 10s", "Under 30s")) { _, w ->
                        config.saveIgnoreShortAudioSec(s[w]); config.clearFolderScanCache(); openSettingsSection(secId)
                    }.show()
                },
                "History" to { openHistorySettingsDialog() },
                "Clear Cache (${config.getCacheAutoClearMode()})" to { openClearCacheDialog() },
                "Backup & Restore" to {
                    AlertDialog.Builder(this).setTitle("Backup & Restore").setItems(arrayOf("Export Backup", "Import Backup")) { _, w ->
                        if (w == 0) config.exportBackupData() else config.importBackupData()
                    }.show()
                }
            )
            else -> listOf(
                "Default Startup Tab: ${config.getDefaultStartupTab()}" to {
                    val t = arrayOf("home", "audio", "video", "settings", "last")
                    AlertDialog.Builder(this).setTitle("Default Startup Tab").setItems(arrayOf("Home", "Audio", "Video", "Settings", "Last opened")) { _, w ->
                        config.saveDefaultStartupTab(t[w]); openSettingsSection(secId)
                    }.show()
                },
                "Double Back to Close Player: ${if (config.isDoubleBackPlayerCloseEnabled()) "ON" else "OFF"}" to {
                    config.setDoubleBackPlayerCloseEnabled(!config.isDoubleBackPlayerCloseEnabled()); openSettingsSection(secId)
                }
            )
        }

        mainListView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, items.map { it.first })
        mainListView.setOnItemClickListener { _, _, pos, _ -> items[pos].second.invoke() }
    }

    private fun showGesturePicker(key: String, title: String) {
        val opts = listOf(
            "play_pause" to "Play / Pause", "next" to "Next", "previous" to "Previous",
            "forward" to "Fast Forward", "rewind" to "Rewind", "vol_up" to "Increase Media Volume",
            "vol_down" to "Decrease Media Volume", "bg_play" to "Background Play ON / OFF",
            "auto_play" to "Auto Play ON / OFF", "repeat" to "Repeat ON / OFF",
            "shuffle" to "Shuffle ON / OFF", "ab_loop" to "A-B Loop", "favorite" to "Add / Remove Favorites",
            "speed_up" to "Increase Speed", "speed_down" to "Decrease Speed",
            "equalizer" to "Open Equalizer", "orientation" to "Change Orientation",
            "live_mode" to "Live Mode ON / OFF", "voice_command" to "Voice Command", "none" to "None (Disabled)"
        )
        val cur = config.getGestureAction(key)
        val labels = opts.map { (id, l) -> if (id == cur) "$l selected" else l }.toTypedArray()
        AlertDialog.Builder(this).setTitle(title).setItems(labels) { _, w ->
            config.saveGestureAction(key, opts[w].first)
            currentSettingsSectionId?.let { openSettingsSection(it) }
        }.show()
    }

    private fun showSeekIntervalDialog() {
        val opts = arrayOf("5 Seconds", "10 Seconds", "15 Seconds", "30 Seconds", "1 Minute", "5 Minutes")
        val vals = arrayOf(5 to "seconds", 10 to "seconds", 15 to "seconds", 30 to "seconds", 1 to "minutes", 5 to "minutes")
        AlertDialog.Builder(this).setTitle("Set Rewind & Forward Interval").setItems(opts) { _, w ->
            config.saveRewindConfig(vals[w].first, vals[w].second)
            config.saveForwardConfig(vals[w].first, vals[w].second)
            updateSeekButtonLabels()
            currentSettingsSectionId?.let { openSettingsSection(it) }
        }.show()
    }

    private fun openSelectFoldersDialog() {
        val all = config.scanAllDeviceMediaFolders("all", true)
        val hidden = config.loadHiddenFoldersMap()
        val names = all.map { it.name }.toTypedArray()
        val checked = BooleanArray(all.size) { !hidden.contains(all[it].path) }
        AlertDialog.Builder(this).setTitle("Select Folders to Show")
            .setMultiChoiceItems(names, checked) { _, w, c -> checked[w] = c }
            .setPositiveButton("Save") { _, _ ->
                val newHidden = mutableSetOf<String>()
                for (i in all.indices) if (!checked[i]) newHidden.add(all[i].path)
                config.saveHiddenFoldersMap(newHidden)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun openSelectExtensionsDialog() {
        val all = config.getAllSupportedExtensions()
        val dis = config.getDisabledExtensionsMap()
        val names = all.map { ".${it.ext} (${it.mediaType})" }.toTypedArray()
        val checked = BooleanArray(all.size) { !dis.contains(all[it].ext) }
        AlertDialog.Builder(this).setTitle("Select Extensions to Play")
            .setMultiChoiceItems(names, checked) { _, w, c -> checked[w] = c }
            .setPositiveButton("Save") { _, _ ->
                val newDis = mutableSetOf<String>()
                for (i in all.indices) if (!checked[i]) newDis.add(all[i].ext)
                config.saveDisabledExtensionsMap(newDis)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun openHistorySettingsDialog() {
        val items = arrayOf(
            "Save Recent History: ${if (config.isSaveHistoryEnabled()) "ON" else "OFF"}",
            "Recent History Limit: ${config.getRecentHistoryLimit()} tracks",
            "Clear Recent History"
        )
        AlertDialog.Builder(this).setTitle("History").setItems(items) { _, w ->
            when (w) {
                0 -> config.setSaveHistoryEnabled(!config.isSaveHistoryEnabled())
                1 -> {
                    val lims = intArrayOf(5, 10, 20, 30, 50)
                    AlertDialog.Builder(this).setTitle("Limit").setItems(lims.map { "$it tracks" }.toTypedArray()) { _, li ->
                        config.saveRecentHistoryLimit(lims[li])
                    }.show()
                }
                2 -> { config.clearRecentHistory(); Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show() }
            }
        }.show()
    }

    private fun openClearCacheDialog() {
        val opts = arrayOf("Clear Cache Now", "Auto: When Closing Tool", "Auto: 1 Hour", "Auto: 24 Hours", "Auto: Never")
        val modes = arrayOf("", "on_close", "1h", "24h", "never")
        AlertDialog.Builder(this).setTitle("Clear Cache").setItems(opts) { _, w ->
            if (w == 0) {
                val freed = config.clearCacheNow()
                Toast.makeText(this, "Cleared ${formatSize(freed)}", Toast.LENGTH_SHORT).show()
            } else {
                config.saveCacheAutoClearMode(modes[w])
            }
            currentSettingsSectionId?.let { openSettingsSection(it) }
        }.show()
    }

    fun openDedicatedPlayerScreen(item: MediaFileItem) {
        exitSelectionMode(skipRefresh = true)
        hideKeyboard()
        layoutTopBar.visibility = View.GONE; layoutSubHeading.visibility = View.GONE
        layoutBrowserView.visibility = View.GONE; layoutBottomBar.visibility = View.GONE
        layoutPlayLastBar.visibility = View.GONE; layoutHomeMiniPlayer.visibility = View.GONE
        hideHomeExtras()
        layoutPlaylistsBar.visibility = View.GONE; layoutPlaylistViewBar.visibility = View.GONE
        layoutPickerTopControls.visibility = View.GONE; layoutPickerBottomBar.visibility = View.GONE
        layoutPlayerView.visibility = View.VISIBLE

        if (currentSoundFilePath != item.filePath) {
            playSound(item.filePath)
        } else {
            updatePlayerButtonsUi()
        }
    }

    private fun closeDedicatedPlayerScreen(fromBack: Boolean) {
        if (fromBack && config.isDoubleBackPlayerCloseEnabled()) {
            val now = System.currentTimeMillis()
            if (now - lastPlayerBackPressMs > 650) {
                lastPlayerBackPressMs = now
                Toast.makeText(this, "Press back again to close player", Toast.LENGTH_SHORT).show()
                return
            }
            lastPlayerBackPressMs = 0L
        }
        cancelAutoHideTimer()
        try { mediaPlayer?.setDisplay(null) } catch (_: Exception) {}
        setPlayerControlsHidden(false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (!isBackgroundAllowedNow() && isPlaying) pausePlayback()
        layoutPlayerView.visibility = View.GONE
        refreshCurrentView()
    }

    private fun playSound(filePath: String) {
        val f = File(filePath)
        if (!f.exists() || config.isPathPendingDelete(filePath)) return
        resetAbLoop()
        idReplayButton.visibility = View.GONE; playPauseButton.visibility = View.VISIBLE
        currentSoundFilePath?.let { prev ->
            try { mediaPlayer?.currentPosition?.let { if (it > 0) config.saveTrackPosition(prev, it) } } catch (_: Exception) {}
        }

        if (!dsp.hasActiveSessionOverride) {
            playbackSpeed = config.getSavedTrackSpeed(filePath)
            playbackPitch = config.getSavedTrackPitch(filePath)
        }

        try { mediaPlayer?.stop(); mediaPlayer?.release() } catch (_: Exception) {}
        isMediaPlayerPrepared = false
        isCurrentTrackVideo = config.getMediaTypeByExt(f.name) == "video"
        videoUnmutedManually = false

        val mp = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            setDataSource(filePath)
            if (isCurrentTrackVideo) {
                setScreenOnWhilePlaying(config.isVideoKeepScreenOnEnabled())
                if (isVideoSurfaceReady && activeVideoHolder != null) setDisplay(activeVideoHolder)
            }
            setOnCompletionListener { handleTrackCompleted() }
            setOnErrorListener { _, _, _ -> true }
            prepare()
        }
        mediaPlayer = mp
        isMediaPlayerPrepared = true
        currentSoundFilePath = filePath
        idSongName.text = f.name

        val dur = mp.duration
        idProgress.max = max(1, dur)
        idEndTime.text = formatTime(dur)
        if (config.getPlaybackStartMode() == "resume") {
            val savedPos = config.getSavedTrackPosition(filePath)
            if (savedPos in 2000..(dur - 3000)) mp.seekTo(savedPos)
        }
        if (isCurrentTrackVideo && config.isVideoMuteOnStartEnabled()) mp.setVolume(0f, 0f)
        mp.start()
        isPlaying = mp.isPlaying

        if (isCurrentTrackVideo) {
            idPlayerVideoContainer.visibility = View.VISIBLE
            btnChangeOrientation.visibility = View.VISIBLE
            applyInitialOrientation()
            scheduleAutoHideTimer()
        } else {
            idPlayerVideoContainer.visibility = View.GONE
            btnChangeOrientation.visibility = View.GONE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        dsp.syncWithMediaPlayer(mp, filePath, isPlaying, isCurrentTrackVideo, videoUnmutedManually, playbackSpeed, playbackPitch)
        config.addRecentTrack(filePath, currentTab, currentFolderPath)
        updatePlayerButtonsUi()
        updateMediaSessionState()
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.postDelayed(progressUpdater, 250)
    }

    private fun handleTrackCompleted() {
        if (loopState == "active" && loopStartMs != null) { seekToPosition(loopStartMs!!); return }
        config.saveTrackPosition(currentSoundFilePath, 0)
        if (isRepeatActivated) { seekToPosition(0); return }
        if (!isAutoPlayAllowedNow()) {
            isPlaying = false
            dsp.pauseAllAux()
            playPauseButton.visibility = View.GONE
            idReplayButton.visibility = View.VISIBLE
            miniPlayPauseBtn.text = "Play"
            updateMediaSessionState()
            return
        }
        playNextTrack(true)
    }

    private fun togglePlayPause() {
        val p = currentSoundFilePath ?: return
        if (!File(p).exists()) return
        if (isPlaying) {
            pausePlayback()
        } else {
            idReplayButton.visibility = View.GONE; playPauseButton.visibility = View.VISIBLE
            if (mediaPlayer != null && isMediaPlayerPrepared) {
                try {
                    mediaPlayer?.start()
                    isPlaying = true
                    dsp.syncWithMediaPlayer(mediaPlayer, p, true, isCurrentTrackVideo, videoUnmutedManually, playbackSpeed, playbackPitch)
                    updatePlayerButtonsUi()
                    updateMediaSessionState()
                    mainHandler.removeCallbacks(progressUpdater)
                    mainHandler.postDelayed(progressUpdater, 250)
                    if (isCurrentTrackVideo) scheduleAutoHideTimer()
                } catch (_: Exception) { playSound(p) }
            } else {
                playSound(p)
            }
        }
    }

    private fun pausePlayback() {
        try {
            mediaPlayer?.let { m ->
                config.saveTrackPosition(currentSoundFilePath, m.currentPosition)
                if (m.isPlaying) m.pause()
            }
        } catch (_: Exception) {}
        isPlaying = false
        dsp.pauseAllAux()
        cancelAutoHideTimer()
        if (isCurrentTrackVideo) setPlayerControlsHidden(false)
        mainHandler.removeCallbacks(progressUpdater)
        updatePlayerButtonsUi()
        updateMediaSessionState()
    }

    private fun replayCurrentTrack() {
        currentSoundFilePath?.let { p ->
            idReplayButton.visibility = View.GONE; playPauseButton.visibility = View.VISIBLE
            playSound(p)
        }
    }

    fun stopCurrentPlayback() {
        pausePlayback()
        resetAbLoop()
        dsp.releaseAll()
        try { mediaPlayer?.stop(); mediaPlayer?.release() } catch (_: Exception) {}
        mediaPlayer = null; isMediaPlayerPrepared = false
        currentSoundFilePath = null
        tempSessionBgPlay = null; tempSessionAutoPlay = null
        updateMediaSessionState()
        updateMiniPlayerUi()
    }

    private fun playNextTrack(fromCompletion: Boolean) {
        val q = playbackQueue.filter { File(it.filePath).exists() && !config.isPathPendingDelete(it.filePath) }
        if (q.isEmpty()) return
        val next = if (isShuffleActivated && q.size > 1) {
            q.filter { it.filePath != currentSoundFilePath }.random()
        } else {
            val idx = q.indexOfFirst { it.filePath == currentSoundFilePath }
            if (idx >= q.lastIndex) {
                if (fromCompletion && config.getFolderEndBehavior() == "pause") { pausePlayback(); return }
                q[0]
            } else q[idx + 1]
        }
        playSound(next.filePath)
    }

    private fun playPreviousTrack() {
        val pos = try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }
        if (pos > 2000) { seekToPosition(0); return }
        val q = playbackQueue.filter { File(it.filePath).exists() && !config.isPathPendingDelete(it.filePath) }
        if (q.isEmpty()) return
        val idx = q.indexOfFirst { it.filePath == currentSoundFilePath }
        val prev = if (idx <= 0) q.last() else q[idx - 1]
        playSound(prev.filePath)
    }

    private fun seekToPosition(posMs: Int) {
        val dur = try { mediaPlayer?.duration ?: 0 } catch (_: Exception) { 0 }
        val clamped = posMs.coerceIn(0, max(0, dur))
        if (dsp.isSoftwareEngineActive()) dsp.seekSoftwareEngineMs(clamped)
        else try { mediaPlayer?.seekTo(clamped) } catch (_: Exception) {}
        idProgress.progress = clamped
        idStartTime.text = formatTime(clamped)
        config.saveTrackPosition(currentSoundFilePath, clamped)
        updateMediaSessionState()
    }

    private fun rewindInterval(customSec: Int? = null) {
        val delta = (customSec?.times(1000L) ?: config.getRewindIntervalMs()).toInt()
        val cur = if (dsp.isSoftwareEngineActive()) dsp.getSoftwareEnginePosMs() else try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }
        seekToPosition(max(0, cur - delta))
    }

    private fun forwardInterval(customSec: Int? = null) {
        val delta = (customSec?.times(1000L) ?: config.getForwardIntervalMs()).toInt()
        val cur = if (dsp.isSoftwareEngineActive()) dsp.getSoftwareEnginePosMs() else try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }
        seekToPosition(cur + delta)
    }

    private fun applyPlaybackSpeed(spd: Float) {
        playbackSpeed = spd.coerceIn(0.25f, 3.0f)
        config.saveTrackSpeed(currentSoundFilePath, playbackSpeed)
        dsp.applyRate(playbackSpeed, playbackPitch)
        updatePlayerButtonsUi()
        updateMediaSessionState()
    }

    private fun cyclePlaybackSpeed() {
        val i = speedSteps.indexOfFirst { abs(it - playbackSpeed) < 0.01f }.let { if (it < 0) 3 else it }
        applyPlaybackSpeed(speedSteps[(i + 1) % speedSteps.size])
    }

    private fun showSpeedPitchDialog() {
        val items = arrayOf("Select Speed (${playbackSpeed}x)", "Select Pitch (${playbackPitch}x)", "Reset Speed & Pitch (1.0x)")
        AlertDialog.Builder(this).setTitle("Speed & Pitch").setItems(items) { _, w ->
            when (w) {
                0 -> AlertDialog.Builder(this).setTitle("Speed").setItems(speedSteps.map { "${it}x" }.toTypedArray()) { _, si -> applyPlaybackSpeed(speedSteps[si]) }.show()
                1 -> AlertDialog.Builder(this).setTitle("Pitch").setItems(pitchSteps.map { "${it}x" }.toTypedArray()) { _, pi ->
                    playbackPitch = pitchSteps[pi]; config.saveTrackPitch(currentSoundFilePath, playbackPitch)
                    dsp.applyRate(playbackSpeed, playbackPitch); updatePlayerButtonsUi()
                }.show()
                2 -> { playbackPitch = 1.0f; config.saveTrackPitch(currentSoundFilePath, 1.0f); applyPlaybackSpeed(1.0f) }
            }
        }.show()
    }

    private fun toggleFavoriteCurrentTrack() {
        val p = currentSoundFilePath ?: return
        val favs = config.loadFavoritesList()
        if (!favs.remove(p)) favs.add(0, p)
        config.saveFavoritesList(favs)
        updatePlayerButtonsUi()
    }

    private fun toggleAbLoop() {
        val cur = try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }
        when (loopState) {
            "off" -> { loopStartMs = cur; loopEndMs = null; loopState = "a_set" }
            "a_set" -> {
                var a = loopStartMs ?: 0; var b = cur
                if (b < a) { val t = a; a = b; b = t }
                if (b - a < 500) b = a + 1000
                loopStartMs = a; loopEndMs = b; loopState = "active"
                seekToPosition(a)
            }
            else -> resetAbLoop()
        }
        updatePlayerButtonsUi()
    }

    private fun resetAbLoop() {
        loopState = "off"; loopStartMs = null; loopEndMs = null
        updatePlayerButtonsUi()
    }

    private fun isBackgroundAllowedNow(): Boolean = tempSessionBgPlay ?: config.isBgPlaySettingEnabled()
    private fun isAutoPlayAllowedNow(): Boolean = tempSessionAutoPlay ?: config.isAutoPlayEnabled()

    private fun togglePlayerBgPlay() {
        tempSessionBgPlay = !isBackgroundAllowedNow()
        updatePlayerButtonsUi()
        updateMediaSessionState()
    }

    private fun applyInitialOrientation() {
        when (config.getOrientationMode()) {
            "landscape" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            "portrait" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            "system" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else -> {
                val w = try { mediaPlayer?.videoWidth ?: 0 } catch (_: Exception) { 0 }
                val h = try { mediaPlayer?.videoHeight ?: 0 } catch (_: Exception) { 0 }
                requestedOrientation = if (w > h) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
        }
    }

    private fun toggleVideoOrientation() {
        if (!isCurrentTrackVideo) return
        currentActiveOrientation = if (currentActiveOrientation == "landscape") "portrait" else "landscape"
        requestedOrientation = if (currentActiveOrientation == "landscape") ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }

    private fun setPlayerControlsHidden(hide: Boolean) {
        isPlayerControlsHidden = hide && isCurrentTrackVideo
        playerTopControlsGroup.visibility = if (isPlayerControlsHidden) View.GONE else View.VISIBLE
        playerBottomControlsGroup.visibility = if (isPlayerControlsHidden) View.GONE else View.VISIBLE
        if (!isPlayerControlsHidden && isCurrentTrackVideo && isPlaying) scheduleAutoHideTimer()
        else cancelAutoHideTimer()
    }

    private fun cancelAutoHideTimer() {
        autoHideRunnable?.let { mainHandler.removeCallbacks(it) }; autoHideRunnable = null
    }

    private fun scheduleAutoHideTimer() {
        cancelAutoHideTimer()
        val sec = config.getAutoHideControlsSec()
        if (!isCurrentTrackVideo || !isPlaying || sec <= 0) return
        autoHideRunnable = Runnable { if (isCurrentTrackVideo && isPlaying && layoutPlayerView.visibility == View.VISIBLE) setPlayerControlsHidden(true) }
        mainHandler.postDelayed(autoHideRunnable!!, sec * 1000L)
    }

    private fun updatePlayerButtonsUi() {
        playPauseButton.text = if (isPlaying) "Pause" else "play"
        miniPlayPauseBtn.text = if (isPlaying) "Pause" else "Play"
        speedToggleButton.text = if (abs(playbackSpeed - 1.0f) < 0.01f && abs(playbackPitch - 1.0f) < 0.01f) "normal speed"
        else if (abs(playbackPitch - 1.0f) < 0.01f) "${playbackSpeed}x speed"
        else "${playbackSpeed}x | ${playbackPitch}x"
        val isFav = currentSoundFilePath != null && config.loadFavoritesList().contains(currentSoundFilePath)
        favToggleButton.text = if (isFav) "Remove from favorites" else "Add to favorites"
        loopToggleButton.text = when (loopState) {
            "a_set" -> "Loop: A (${formatTime(loopStartMs ?: 0)}) - Set B"
            "active" -> "Loop: ${formatTime(loopStartMs ?: 0)} - ${formatTime(loopEndMs ?: 0)}"
            else -> "Loop: Off"
        }
        btnPlayerBgPlay.text = if (isBackgroundAllowedNow()) "Background Play: ON" else "Background Play: OFF"
        updateMiniPlayerUi()
    }

    private fun updateMiniPlayerUi() {
        if (currentTab == "home" && !isInsideFolder && !isFileSelectionMode && layoutPlayerView.visibility != View.VISIBLE) {
            val p = currentSoundFilePath
            if (p != null && File(p).exists()) {
                idMiniPlayerTitle.text = "Now Playing: ${File(p).name}"
                miniPlayPauseBtn.text = if (isPlaying) "Pause" else "Play"
                layoutHomeMiniPlayer.visibility = View.VISIBLE
                layoutPlayLastBar.visibility = View.GONE
            } else {
                layoutHomeMiniPlayer.visibility = View.GONE
                layoutPlayLastBar.visibility = View.VISIBLE
            }
        } else {
            layoutHomeMiniPlayer.visibility = View.GONE
            layoutPlayLastBar.visibility = View.GONE
        }
    }

    private fun playLastPlayedTrack() {
        val lp = config.getLastPlayedTrack() ?: config.loadRecentList().firstOrNull()
        if (lp != null && File(lp).exists()) {
            openDedicatedPlayerScreen(MediaFileItem(File(lp).name, lp))
        } else {
            Toast.makeText(this, "No recent track found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPlayerMoreOptionsDialog() {
        val path = currentSoundFilePath ?: return
        val pinned = config.isItemPinned(path)
        val items = arrayOf(
            "Repeat: ${if (isRepeatActivated) "ON" else "OFF"}",
            "Shuffle: ${if (isShuffleActivated) "ON" else "OFF"}",
            "Auto Play: ${if (isAutoPlayAllowedNow()) "ON" else "OFF"}",
            "Sleep Timer",
            "Add to Playlist",
            if (pinned) "Remove from Home tab" else "Pin to Home tab",
            "Open with",
            "Copy",
            "Move",
            "Rename",
            "Delete",
            "Share",
            "File Details"
        )
        AlertDialog.Builder(this).setTitle("More Options").setItems(items) { _, w ->
            when (w) {
                0 -> isRepeatActivated = !isRepeatActivated
                1 -> isShuffleActivated = !isShuffleActivated
                2 -> tempSessionAutoPlay = !isAutoPlayAllowedNow()
                3 -> showSleepTimerDialog(false)
                4 -> showAddToPlaylistDialog(listOf(path))
                5 -> config.togglePinItem(path, false)
                6 -> openWithExternalApp(path)
                7 -> showCopyMoveDialog(listOf(path), false)
                8 -> showCopyMoveDialog(listOf(path), true)
                9 -> showRenameDialog(path, false)
                10 -> confirmDelete(listOf(path)) { closeDedicatedPlayerScreen(false) }
                11 -> shareFiles(listOf(path))
                12 -> showDetailsDialog(path)
            }
        }.show()
    }

    private fun showSleepTimerDialog(isGlobal: Boolean) {
        val opts = arrayOf("Off", "5 minutes", "10 minutes", "15 minutes", "30 minutes", "45 minutes", "60 minutes")
        val mins = intArrayOf(0, 5, 10, 15, 30, 45, 60)
        AlertDialog.Builder(this).setTitle("Sleep Timer").setItems(opts) { _, w ->
            setSleepTimerSeconds(mins[w] * 60, isGlobal)
        }.show()
    }

    private fun setSleepTimerSeconds(secs: Int, isGlobal: Boolean) {
        sleepRunnable?.let { mainHandler.removeCallbacks(it) }; sleepRunnable = null
        if (isGlobal) config.saveGlobalSleepMinutes(if (secs > 0) max(1, secs / 60) else 0)
        if (secs <= 0) { Toast.makeText(this, "Sleep timer off", Toast.LENGTH_SHORT).show(); return }
        sleepRunnable = Runnable { if (isPlaying) pausePlayback(); Toast.makeText(this, "Sleep timer ended", Toast.LENGTH_SHORT).show() }
        mainHandler.postDelayed(sleepRunnable!!, secs * 1000L)
        Toast.makeText(this, "Sleep timer set (${secs / 60}m ${secs % 60}s)", Toast.LENGTH_SHORT).show()
    }

    private fun showFileActionMenu(filePath: String, ctxMode: String) {
        val isFav = config.loadFavoritesList().contains(filePath)
        val isPin = config.isItemPinned(filePath)
        val opts = mutableListOf("Share", "Copy", "Move", "Rename", "Open with", "File Details", "Add to Playlist",
            if (isFav) "Remove from favorites" else "Add to favorites",
            if (isPin) "Remove from Home tab" else "Pin to Home tab", "Delete")
        if (ctxMode == "recent") opts.add(0, "Remove from Recent History")
        AlertDialog.Builder(this).setTitle(File(filePath).name).setItems(opts.toTypedArray()) { _, w ->
            when (opts[w]) {
                "Remove from Recent History" -> { config.removeRecentTrack(filePath); refreshCurrentView() }
                "Share" -> shareFiles(listOf(filePath))
                "Copy" -> showCopyMoveDialog(listOf(filePath), false)
                "Move" -> showCopyMoveDialog(listOf(filePath), true)
                "Rename" -> showRenameDialog(filePath, false)
                "Open with" -> openWithExternalApp(filePath)
                "File Details" -> showDetailsDialog(filePath)
                "Add to Playlist" -> showAddToPlaylistDialog(listOf(filePath))
                "Add to favorites", "Remove from favorites" -> {
                    val f = config.loadFavoritesList(); if (!f.remove(filePath)) f.add(0, filePath)
                    config.saveFavoritesList(f); refreshCurrentView()
                }
                "Pin to Home tab", "Remove from Home tab" -> { config.togglePinItem(filePath, false); refreshCurrentView() }
                "Delete" -> confirmDelete(listOf(filePath)) { refreshCurrentView() }
            }
        }.show()
    }

    private fun showFolderActionMenu(folderPath: String, folderName: String) {
        val isPin = config.isItemPinned(folderPath)
        val opts = arrayOf("Share", "Copy", "Move", "Rename", "Folder Details",
            if (isPin) "Remove from Home tab" else "Pin to Home tab", "Delete")
        AlertDialog.Builder(this).setTitle(folderName).setItems(opts) { _, w ->
            when (w) {
                0 -> {
                    val fs = File(folderPath).listFiles()?.filter { it.isFile }?.map { it.absolutePath } ?: emptyList()
                    if (fs.isNotEmpty()) shareFiles(fs)
                }
                1 -> showCopyMoveDialog(listOf(folderPath), false)
                2 -> showCopyMoveDialog(listOf(folderPath), true)
                3 -> showRenameDialog(folderPath, true)
                4 -> showDetailsDialog(folderPath)
                5 -> { config.togglePinItem(folderPath, true); refreshCurrentView() }
                6 -> confirmDelete(listOf(folderPath)) { refreshCurrentView() }
            }
        }.show()
    }

    private fun showAddToPlaylistDialog(files: List<String>) {
        val all = config.loadAllPlaylists()
        val labels = (all.map { it.name } + listOf("+ Create New Playlist")).toTypedArray()
        AlertDialog.Builder(this).setTitle("Add to Playlist").setItems(labels) { _, w ->
            if (w == all.size) {
                val et = EditText(this).apply { hint = "Playlist name" }
                AlertDialog.Builder(this).setTitle("New Playlist").setView(et).setPositiveButton("Create") { _, _ ->
                    val nm = et.text.toString().trim()
                    if (nm.isNotEmpty()) { all.add(PlaylistData(nm, files.toMutableList())); config.saveAllPlaylists(all) }
                }.show()
            } else {
                val pl = all[w]
                files.forEach { if (!pl.files.contains(it)) pl.files.add(it) }
                config.saveAllPlaylists(all)
                Toast.makeText(this, "Added to ${pl.name}", Toast.LENGTH_SHORT).show()
            }
        }.show()
    }

    private fun showRenameDialog(oldPath: String, isFolder: Boolean) {
        val f = File(oldPath)
        val base = if (isFolder) f.name else f.nameWithoutExtension
        val ext = if (isFolder || !f.name.contains('.')) "" else ".${f.extension}"
        val et = EditText(this).apply { setText(base); setSingleLine(true) }
        AlertDialog.Builder(this).setTitle("Rename").setView(et).setPositiveButton("Save") { _, _ ->
            val nn = et.text.toString().trim()
            if (nn.isNotEmpty()) {
                val dest = File(f.parentFile, nn + ext)
                if (f.renameTo(dest)) {
                    config.updatePathAcrossStorage(oldPath, dest.absolutePath, isFolder)
                    if (currentSoundFilePath == oldPath) { currentSoundFilePath = dest.absolutePath; idSongName.text = dest.name }
                    refreshCurrentView()
                }
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun showCopyMoveDialog(paths: List<String>, isMove: Boolean) {
        val folders = config.scanAllDeviceMediaFolders("all")
        val names = folders.map { it.name }.toTypedArray()
        AlertDialog.Builder(this).setTitle(if (isMove) "Move to Folder" else "Copy to Folder").setItems(names) { _, w ->
            val destDir = File(folders[w].path)
            Thread {
                for (p in paths) {
                    val src = File(p)
                    val dst = File(destDir, src.name)
                    try {
                        if (src.isDirectory) src.copyRecursively(dst, overwrite = false)
                        else src.copyTo(dst, overwrite = false)
                        if (isMove) {
                            if (src.isDirectory) src.deleteRecursively() else src.delete()
                            config.updatePathAcrossStorage(p, dst.absolutePath, src.isDirectory)
                        }
                    } catch (_: Exception) {}
                }
                config.clearFolderScanCache()
                mainHandler.post { Toast.makeText(this, if (isMove) "Moved" else "Copied", Toast.LENGTH_SHORT).show(); refreshCurrentView() }
            }.start()
        }.show()
    }

    private fun confirmDelete(paths: List<String>, onDone: () -> Unit) {
        val msg = if (paths.size == 1) "Are you sure you want to delete \"${File(paths[0]).name}\"?"
        else "Are you sure you want to delete ${paths.size} items?"
        AlertDialog.Builder(this).setTitle("Confirm Delete").setMessage(msg)
            .setPositiveButton("Delete") { _, _ ->
                scheduleDelayedDelete(paths)
                onDone()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun scheduleDelayedDelete(paths: List<String>) {
        commitPendingDeleteNow()
        pendingDeleteItems.clear()
        for (p in paths) {
            config.pendingDeletePaths.add(p)
            pendingDeleteItems.add(p to File(p).isDirectory)
            if (currentSoundFilePath == p) stopCurrentPlayback()
        }
        tvUndoDeleteMsg.text = "Delete successful (${paths.size})"
        layoutUndoDeleteBar.visibility = View.VISIBLE
        layoutUndoDeleteBar.announceForAccessibility("Delete successful")
        refreshCurrentView()
        undoRunnable = Runnable { commitPendingDeleteNow() }
        mainHandler.postDelayed(undoRunnable!!, 5000L)
    }

    private fun commitPendingDeleteNow() {
        undoRunnable?.let { mainHandler.removeCallbacks(it) }; undoRunnable = null
        layoutUndoDeleteBar.visibility = View.GONE
        for ((p, isFld) in pendingDeleteItems) {
            val f = File(p)
            try { if (isFld) f.deleteRecursively() else f.delete() } catch (_: Exception) {}
            config.pendingDeletePaths.remove(p)
        }
        pendingDeleteItems.clear()
        config.clearFolderScanCache()
    }

    private fun undoPendingDelete() {
        undoRunnable?.let { mainHandler.removeCallbacks(it) }; undoRunnable = null
        layoutUndoDeleteBar.visibility = View.GONE
        for ((p, _) in pendingDeleteItems) config.pendingDeletePaths.remove(p)
        pendingDeleteItems.clear()
        refreshCurrentView()
    }

    private fun shareFiles(paths: List<String>) {
        try {
            val uris = ArrayList<Uri>()
            for (p in paths) {
                val f = File(p)
                if (f.exists()) uris.add(FileProvider.getUriForFile(this, "$packageName.fileprovider", f))
            }
            if (uris.isEmpty()) return
            val intent = Intent().apply {
                if (uris.size == 1) { action = Intent.ACTION_SEND; putExtra(Intent.EXTRA_STREAM, uris[0]) }
                else { action = Intent.ACTION_SEND_MULTIPLE; putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris) }
                type = "*/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share"))
        } catch (e: Exception) {
            Toast.makeText(this, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openWithExternalApp(path: String) {
        try {
            val f = File(path)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            val mime = if (config.getMediaTypeByExt(f.name) == "video") "video/*" else "audio/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Open with"))
        } catch (_: Exception) {}
    }

    private fun showDetailsDialog(path: String) {
        val f = File(path)
        val dt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(f.lastModified()))
        val msg = "Name: ${f.name}\nSize: ${formatSize(f.length())}\nLast Modified: $dt\nLocation: ${f.absolutePath}"
        AlertDialog.Builder(this).setTitle("Details").setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun handleGoBack() {
        hideKeyboard()
        if (layoutPlayerView.visibility == View.VISIBLE) { closeDedicatedPlayerScreen(true); return }
        if (isFileSelectionMode) { exitSelectionMode(); return }
        if (isInsideSettingsSection) { loadSettingsScreen(); return }
        if (currentTab == "playlist_picker") {
            if (pickerInsideFolder) { pickerInsideFolder = false; refreshPickerView(); return }
            if (pickerEditExisting && currentActivePlaylist != null) { openPlaylistView(currentActivePlaylist!!); return }
            loadPlaylistsScreen(); return
        }
        if (currentTab == "playlist_view") { loadPlaylistsScreen(); return }
        if (currentTab == "playlists" || currentTab == "favorites") { loadHomeScreen(); return }
        if (isInsideFolder) {
            if (currentTab == "home" || openedFolderFromHome) loadHomeScreen()
            else if (currentTab == "audio") loadAudioFolders()
            else loadVideoFolders()
            return
        }
        finish()
    }

    override fun executeAction(action: String, params: JSONObject): Pair<Boolean, String?> {
        return when (action) {
            "play" -> { if (currentSoundFilePath == null) playLastPlayedTrack() else if (!isPlaying) togglePlayPause(); true to "Playing" }
            "pause" -> { if (isPlaying) pausePlayback(); true to "Paused" }
            "play_pause" -> { togglePlayPause(); true to if (isPlaying) "Playing" else "Paused" }
            "next" -> { playNextTrack(false); true to "Next track" }
            "previous" -> { playPreviousTrack(); true to "Previous track" }
            "rewind" -> { val s = params.optInt("seconds", 0); rewindInterval(if (s > 0) s else null); true to "Rewound" }
            "forward", "fast_forward" -> { val s = params.optInt("seconds", 0); forwardInterval(if (s > 0) s else null); true to "Forwarded" }
            "repeat" -> { isRepeatActivated = if (params.has("enabled")) params.optBoolean("enabled") else !isRepeatActivated; true to "Repeat ${if (isRepeatActivated) "ON" else "OFF"}" }
            "shuffle" -> { isShuffleActivated = if (params.has("enabled")) params.optBoolean("enabled") else !isShuffleActivated; true to "Shuffle ${if (isShuffleActivated) "ON" else "OFF"}" }
            "favorite" -> { toggleFavoriteCurrentTrack(); true to "Favorite updated" }
            "orientation" -> { toggleVideoOrientation(); true to "Orientation changed" }
            "equalizer" -> { dsp.showDialog("player"); true to "Opened Equalizer" }
            "apply_effect", "audio_effect" -> dsp.applyEffectByName(params.optString("effect", params.optString("name", "")), params.optBoolean("in_settings", false))
            "reset_equalizer" -> { dsp.resetAll(); true to "Equalizer reset" }
            "speed", "set_speed" -> { applyPlaybackSpeed(params.optDouble("value", params.optDouble("speed", 1.0)).toFloat()); true to "Speed set to ${playbackSpeed}x" }
            "pitch", "set_pitch" -> { playbackPitch = params.optDouble("value", params.optDouble("pitch", 1.0)).toFloat(); dsp.applyRate(playbackSpeed, playbackPitch); true to "Pitch set" }
            "set_volume", "volume" -> {
                val pct = params.optInt("percent", params.optInt("value", 50)).coerceIn(0, 100)
                val maxV = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, (pct * maxV) / 100, AudioManager.FLAG_SHOW_UI)
                true to "Volume $pct%"
            }
            "player_bg_play" -> { tempSessionBgPlay = if (params.has("enabled")) params.optBoolean("enabled") else !isBackgroundAllowedNow(); updatePlayerButtonsUi(); true to "Background play updated" }
            "player_auto_play" -> { tempSessionAutoPlay = if (params.has("enabled")) params.optBoolean("enabled") else !isAutoPlayAllowedNow(); true to "Auto play updated" }
            "player_sleep_timer" -> { val s = params.optInt("seconds", params.optInt("minutes", 0) * 60); setSleepTimerSeconds(s, false); true to "Sleep timer set" }
            "settings_bg_play" -> { config.setBgPlaySettingEnabled(if (params.has("enabled")) params.optBoolean("enabled") else !config.isBgPlaySettingEnabled()); true to "Settings BG play updated" }
            "settings_auto_play" -> { config.setAutoPlayEnabled(if (params.has("enabled")) params.optBoolean("enabled") else !config.isAutoPlayEnabled()); true to "Settings Auto play updated" }
            "open_settings" -> {
                val sec = params.optString("section", "").lowercase()
                loadSettingsScreen()
                if (sec.contains("playback")) openSettingsSection("playback")
                else if (sec.contains("equal")) openSettingsSection("equalizer")
                else if (sec.contains("gest")) openSettingsSection("gestures")
                else if (sec.contains("lib")) openSettingsSection("library")
                else if (sec.contains("nav")) openSettingsSection("navigation")
                true to "Settings opened"
            }
            "open_folder" -> {
                val q = params.optString("folder", params.optString("name", "")).lowercase()
                val match = config.scanAllDeviceMediaFolders("all").firstOrNull { it.name.lowercase().contains(q) }
                if (match != null) { openFolderFiles(match.path); true to "Opened ${match.name}" } else false to "Folder not found"
            }
            "play_media_by_name", "play_file" -> {
                val q = params.optString("query", params.optString("name", "")).lowercase()
                var found: File? = null
                for (fld in config.scanAllDeviceMediaFolders("all")) {
                    found = File(fld.path).listFiles()?.firstOrNull { it.isFile && it.name.lowercase().contains(q) && config.getMediaTypeByExt(it.name) != null }
                    if (found != null) break
                }
                if (found != null) { openDedicatedPlayerScreen(MediaFileItem(found.name, found.absolutePath)); true to "Playing ${found.nameWithoutExtension}" }
                else false to "File not found: $q"
            }
            "play_last_track" -> { playLastPlayedTrack(); true to "Playing last track" }
            "create_playlist" -> {
                val nm = params.optString("name", "").trim()
                if (nm.isNotEmpty()) {
                    val all = config.loadAllPlaylists(); all.add(PlaylistData(nm, mutableListOf())); config.saveAllPlaylists(all)
                    true to "Created playlist $nm"
                } else false to "Specify playlist name"
            }
            else -> false to null
        }
    }

    override fun getStatusSnapshot(): String {
        return "Live Status: Playing=$isPlaying, Speed=${playbackSpeed}x, Pitch=${playbackPitch}x, Repeat=$isRepeatActivated, Shuffle=$isShuffleActivated, AutoPlay=${isAutoPlayAllowedNow()}, BgPlay=${isBackgroundAllowedNow()}."
    }

    private fun formatTime(ms: Int): String {
        val s = max(0, ms / 1000)
        return String.format("%02d:%02d", s / 60, s % 60)
    }

    private fun formatSize(b: Long): String = when {
        b >= 1073741824L -> String.format("%.2f GB", b / 1073741824.0)
        b >= 1048576L -> String.format("%.2f MB", b / 1048576.0)
        b >= 1024L -> String.format("%.1f KB", b / 1024.0)
        else -> "$b B"
    }

    private fun vibrateShort(ms: Long) {
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            else @Suppress("DEPRECATION") v.vibrate(ms)
        } catch (_: Exception) {}
    }

    override fun onResume() {
        super.onResume()
        isToolInForeground = true
        if (pausedByBackground && !isPlaying && currentSoundFilePath != null) {
            pausedByBackground = false
            if (!isBackgroundAllowedNow()) togglePlayPause()
        }
    }

    override fun onPause() {
        super.onPause()
        isToolInForeground = false
        if (!isBackgroundAllowedNow() && isPlaying) {
            pausedByBackground = true
            pausePlayback()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        config.runAutoCacheCleanup("on_close")
        if (!(aiAssistant.isLiveModeActive && aiAssistant.isBgLiveConversationEnabled())) {
            aiAssistant.stopLiveMode(true)
            unregisterShakeDetector()
        }
        try { unregisterReceiver(noisyReceiver) } catch (_: Exception) {}
        if (!isBackgroundAllowedNow()) {
            pausePlayback()
            MediaPlaybackService.stopService(this)
        }
        mediaSession?.release()
    }
}
