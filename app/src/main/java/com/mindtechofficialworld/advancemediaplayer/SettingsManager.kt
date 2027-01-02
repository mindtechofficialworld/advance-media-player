package com.mindtechofficialworld.advancemediaplayer

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

data class SettingsRowItem(
    val id: String,
    val label: String,
    val isSection: Boolean = false,
    val mode: String = ""
)

class SettingsManager(
    private val activity: Activity,
    private val config: ConfigManager,
    private val player: PlayerController,
    private val dsp: EqualizerDspEngine,
    private val dialogs: DialogsManager
) {
    var isInsideSettingsSection = false
    var isInsideFolderPicker = false
    var currentSettingsSection = ""
    var currentSettingsSubPage = ""
    var lastSettingsSectionPos = 0

    private var pickerAllFolders = mutableListOf<MediaFolderItem>()
    private var pickerFilteredFolders = mutableListOf<MediaFolderItem>()
    private var pickerSearchQuery = ""

    // Hooks to MainActivity
    var onSetTab: ((String) -> Unit)? = null
    var onBindListItems: ((List<String>) -> Unit)? = null
    var onSetTitleAndSubHeading: ((String, String) -> Unit)? = null
    var onSetGoBackText: ((String) -> Unit)? = null
    var onUpdateTabButtons: (() -> Unit)? = null
    var onHideNonSettingsBars: (() -> Unit)? = null
    var onShowFolderPickerBars: ((Boolean) -> Unit)? = null
    var onSetSortSearchVisible: ((Boolean, Boolean) -> Unit)? = null
    var onClearSearch: (() -> Unit)? = null
    var onHideKeyboard: (() -> Unit)? = null
    var onApplyThemeMode: ((String) -> Unit)? = null
    var onLoadHomeScreen: (() -> Unit)? = null
    var onSetBottomBarVisible: ((Boolean) -> Unit)? = null
    var onSetSubHeadingVisible: ((Boolean) -> Unit)? = null
    var onSetGoBackVisible: ((Boolean) -> Unit)? = null

    val currentDisplayedRows = mutableListOf<SettingsRowItem>()

    private fun createTrackedDialog(): AlertDialog.Builder = AlertDialog.Builder(activity)

    fun loadSettingsScreen() {
        onSetTab?.invoke("settings")
        config.saveLastOpenedTab("settings")
        isInsideSettingsSection = false
        isInsideFolderPicker = false
        currentSettingsSection = ""
        currentSettingsSubPage = ""

        onHideNonSettingsBars?.invoke()
        onShowFolderPickerBars?.invoke(false)
        onSetSortSearchVisible?.invoke(false, false)
        onSetBottomBarVisible?.invoke(true)
        onSetSubHeadingVisible?.invoke(true)
        onSetGoBackVisible?.invoke(false)
        onSetTitleAndSubHeading?.invoke("Advance Media Player", "Settings")
        onUpdateTabButtons?.invoke()

        val themeLabel = when (config.getAppTheme()) {
            "light" -> "Light"
            "dark" -> "Dark"
            else -> "System"
        }

        val rows = listOf(
            SettingsRowItem("playback", "Playback Settings", isSection = true),
            SettingsRowItem("equalizer", "Equalizer Setting", isSection = true),
            SettingsRowItem("gestures", "Gesture Controls", isSection = true),
            SettingsRowItem("library", "Library", isSection = true),
            SettingsRowItem("navigation", "Navigation", isSection = true),
            SettingsRowItem("theme", "Theme: $themeLabel", isSection = true)
        )
        currentDisplayedRows.clear()
        currentDisplayedRows.addAll(rows)
        onBindListItems?.invoke(rows.map { it.label })
    }

    fun openSettingsSection(sectionId: String) {
        isInsideSettingsSection = true
        isInsideFolderPicker = false
        currentSettingsSection = sectionId
        currentSettingsSubPage = ""
        onShowFolderPickerBars?.invoke(false)
        onSetSortSearchVisible?.invoke(false, false)
        onSetBottomBarVisible?.invoke(false)
        onSetSubHeadingVisible?.invoke(false)
        onSetGoBackVisible?.invoke(true)
        onSetGoBackText?.invoke("Navigate up")

        val title = when (sectionId) {
            "playback" -> "Playback Settings"
            "equalizer" -> "Equalizer Setting"
            "gestures" -> "Gesture Controls"
            "library" -> "Library"
            "navigation" -> "Navigation"
            else -> "Settings"
        }
        onSetTitleAndSubHeading?.invoke(title, "")

        val rows = buildSectionRows(sectionId)
        currentDisplayedRows.clear()
        currentDisplayedRows.addAll(rows)
        onBindListItems?.invoke(rows.map { it.label })
    }

    private fun buildSectionRows(sectionId: String): List<SettingsRowItem> {
        return when (sectionId) {
            "playback" -> {
                val bgOn = config.sp.getBoolean("bg_play_enabled", false)
                val autoOn = config.isAutoPlayEnabled()
                val fadeOn = config.isFadeInOutEnabled()
                val slideLabel = when (config.getSlideSeekMode()) {
                    "off" -> "Off"
                    "rewind_forward" -> "Rewind / Forward"
                    else -> "Unlimited"
                }
                val dtSeek = config.isDoubleTapSeekEnabled()
                val dtPP = config.isDoubleTapPlayPauseEnabled()
                val foldEnd = if (config.getFolderEndBehavior() == "pause") "Pause after last file" else "Play from start"
                val startMode = if (config.getPlaybackStartMode() == "beginning") "Start from beginning" else "Resume from last position"
                val orientLabel = when (config.getOrientationMode()) {
                    "landscape" -> "Landscape"
                    "portrait" -> "Portrait"
                    else -> "System Orientation"
                }
                val ahSec = config.getAutoHideControlsSec()
                val ahLabel = when (ahSec) {
                    0 -> "Never"
                    -1 -> "System (${config.getSystemScreenTimeoutSec()}s)"
                    else -> "$ahSec seconds"
                }
                val keepScr = config.isVideoKeepScreenOnEnabled()
                val muteVid = config.isVideoMuteOnStartEnabled()
                val glSleep = config.getGlobalSleepMinutes()
                val sleepLabel = if (glSleep > 0) "$glSleep minutes" else "Off"
                val (rwV, rwU) = config.getRewindConfig()
                val (fwV, fwU) = config.getForwardConfig()
                val defSpd = config.getDefaultSpeed()
                val defPtc = config.getDefaultPitch()
                val duckOn = config.isAudioDuckingEnabled()
                val hpOn = config.isHeadphoneControlEnabled()

                listOf(
                    SettingsRowItem("bg_play", "Background Play: ${if (bgOn) "ON" else "OFF"}"),
                    SettingsRowItem("auto_play", "Auto Play: ${if (autoOn) "ON" else "OFF"}"),
                    SettingsRowItem("fade_in_out", "Fade In / Fade Out: ${if (fadeOn) "ON" else "OFF"}"),
                    SettingsRowItem("slide_seek", "Slide to Seek: $slideLabel"),
                    SettingsRowItem("double_tap_seek", "Double Tap to Seek: ${if (dtSeek) "ON" else "OFF"}"),
                    SettingsRowItem("double_tap_play_pause", "Double Tap to Play / Pause: ${if (dtPP) "ON" else "OFF"}"),
                    SettingsRowItem("folder_end_action", "On Folder End: $foldEnd"),
                    SettingsRowItem("resume_pos", "Playback Start: $startMode"),
                    SettingsRowItem("orientation_mode", "Select Orientation Mode: $orientLabel"),
                    SettingsRowItem("auto_hide_controls", "Auto Hide Controls: $ahLabel"),
                    SettingsRowItem("video_keep_screen_on", "Keep Screen On (Video): ${if (keepScr) "ON" else "OFF"}"),
                    SettingsRowItem("video_mute_on_start", "Mute Video on Start: ${if (muteVid) "ON" else "OFF"}"),
                    SettingsRowItem("sleep_timer", "Sleep Timer: $sleepLabel"),
                    SettingsRowItem(
                        "seek_interval",
                        "Seek Interval (Rewind $rwV${if (rwU == "minutes") "m" else "s"}, Forward $fwV${if (fwU == "minutes") "m" else "s"})"
                    ),
                    SettingsRowItem(
                        "default_speed",
                        String.format(Locale.US, "Playback Speed & Pitch: Speed %.2fx, Pitch %.2fx", defSpd, defPtc)
                    ),
                    SettingsRowItem("audio_ducking", "Audio Ducking: ${if (duckOn) "ON" else "OFF"}"),
                    SettingsRowItem("headphone_ctrl", "Headphone / Bluetooth Control: ${if (hpOn) "ON" else "OFF"}"),
                    SettingsRowItem("reset_all_positions", "Reset All Played Positions")
                )
            }
            "equalizer" -> {
                val eqOn = config.isSettingsEqEnabled()
                listOf(
                    SettingsRowItem("settings_eq_toggle", "Equalizer: ${if (eqOn) "ON" else "OFF"}"),
                    SettingsRowItem("settings_eq_open", "Customize Equalizer & Effects"),
                    SettingsRowItem("settings_eq_reset", "Reset Settings Equalizer")
                )
            }
            "gestures" -> {
                val gOn = config.isGestureControlsEnabled()
                val gestures = listOf(
                    "swipe_up" to "Two-Finger Swipe Up",
                    "swipe_down" to "Two-Finger Swipe Down",
                    "swipe_left" to "Two-Finger Swipe Left",
                    "swipe_right" to "Two-Finger Swipe Right",
                    "shake" to "Shake Phone",
                    "swipe_up_down" to "Swipe Up then Down",
                    "swipe_down_up" to "Swipe Down then Up",
                    "swipe_left_right" to "Swipe Left then Right",
                    "swipe_right_left" to "Swipe Right then Left",
                    "swipe_down_right" to "Swipe Down then Right",
                    "swipe_down_left" to "Swipe Down then Left",
                    "swipe_up_right" to "Swipe Up then Right",
                    "swipe_up_left" to "Swipe Up then Left",
                    "swipe_right_down" to "Swipe Right then Down",
                    "swipe_left_down" to "Swipe Left then Down",
                    "swipe_right_up" to "Swipe Right then Up",
                    "swipe_left_up" to "Swipe Left then Up"
                )
                listOf(SettingsRowItem("gesture_master", "Gesture Controls: ${if (gOn) "ON" else "OFF"}")) +
                    gestures.map { (k, lbl) ->
                        val act = config.getGestureAction(k)
                        SettingsRowItem("g_$k", "$lbl: ${getGestureActionLabel(act)}", mode = k)
                    }
            }
            "library" -> {
                val ignSec = config.getIgnoreShortAudioSec()
                val ignLabel = if (ignSec > 0) "Under ${ignSec}s" else "Off"
                listOf(
                    SettingsRowItem("select_folders", "Select Folders to Show"),
                    SettingsRowItem("select_extensions", "Select Extensions to Play"),
                    SettingsRowItem("ignore_short", "Ignore Short Audio: $ignLabel"),
                    SettingsRowItem("history_menu", "History"),
                    SettingsRowItem("clear_cache_menu", "Clear Cache"),
                    SettingsRowItem("backup_restore_menu", "Backup & Restore"),
                    SettingsRowItem("reset_settings_menu", "Reset Settings")
                )
            }
            "navigation" -> {
                val dbOn = config.isDoubleBackPlayerCloseEnabled()
                listOf(
                    SettingsRowItem("startup_tab", "Default Startup Tab: ${getStartupTabLabel(config.getDefaultStartupTab())}"),
                    SettingsRowItem("double_back_player", "Double Back to Close Player: ${if (dbOn) "ON" else "OFF"}")
                )
            }
            else -> emptyList()
        }
    }

    fun handleSettingsItemClick(position: Int) {
        if (isInsideFolderPicker) {
            if (position in pickerFilteredFolders.indices) {
                val f = pickerFilteredFolders[position]
                val nowHidden = !config.isFolderHidden(f.path)
                config.setFolderHidden(f.path, nowHidden)
                refreshFolderPickerList()
            }
            return
        }

        if (currentSettingsSubPage == "theme") {
            if (position in currentDisplayedRows.indices) {
                val mode = currentDisplayedRows[position].mode
                config.setAppTheme(mode)
                onApplyThemeMode?.invoke(mode)
                showThemeSelectorPage()
            }
            return
        }

        if (currentSettingsSubPage == "history") {
            if (position in currentDisplayedRows.indices) {
                when (currentDisplayedRows[position].id) {
                    "history_toggle" -> {
                        val next = !config.isSaveHistoryEnabled()
                        config.setSaveHistoryEnabled(next)
                        openHistorySubScreen()
                    }
                    "recent_limit" -> showRecentLimitDialog { openHistorySubScreen() }
                    "clear_recent" -> dialogs.showConfirmDeleteDialog("Are you sure you want to clear all recent history?") {
                        config.saveRecentList(emptyList())
                        config.sp.edit().putString("last_played_track", "").apply()
                    }
                }
            }
            return
        }

        if (position !in currentDisplayedRows.indices) return
        val item = currentDisplayedRows[position]

        if (!isInsideSettingsSection) {
            lastSettingsSectionPos = position
            when (item.id) {
                "equalizer" -> dsp.showEqualizerDialog("settings")
                "theme" -> showThemeSelectorPage()
                else -> openSettingsSection(item.id)
            }
            return
        }

        when (item.id) {
            // Playback
            "bg_play" -> {
                val next = !config.sp.getBoolean("bg_play_enabled", false)
                config.sp.edit().putBoolean("bg_play_enabled", next).remove("temp_session_bg_play").apply()
                player.tempSessionBgPlay = null
                player.updatePlayerBgPlayButtonUI()
                openSettingsSection("playback")
            }
            "auto_play" -> {
                val next = !config.isAutoPlayEnabled()
                player.applyGlobalAutoPlaySetting(next)
                openSettingsSection("playback")
            }
            "fade_in_out" -> {
                val next = !config.isFadeInOutEnabled()
                config.setFadeInOutEnabled(next)
                openSettingsSection("playback")
            }
            "slide_seek" -> showSlideSeekDialog()
            "double_tap_seek" -> {
                config.setDoubleTapSeekEnabled(!config.isDoubleTapSeekEnabled())
                openSettingsSection("playback")
            }
            "double_tap_play_pause" -> {
                config.setDoubleTapPlayPauseEnabled(!config.isDoubleTapPlayPauseEnabled())
                openSettingsSection("playback")
            }
            "folder_end_action" -> showFolderEndBehaviorDialog()
            "resume_pos" -> showPlaybackStartDialog()
            "orientation_mode" -> showOrientationModeDialog()
            "auto_hide_controls" -> showAutoHideControlsDialog()
            "video_keep_screen_on" -> {
                config.setVideoKeepScreenOnEnabled(!config.isVideoKeepScreenOnEnabled())
                openSettingsSection("playback")
            }
            "video_mute_on_start" -> {
                config.setVideoMuteOnStartEnabled(!config.isVideoMuteOnStartEnabled())
                openSettingsSection("playback")
            }
            "sleep_timer" -> showGlobalSleepTimerDialog()
            "seek_interval" -> showSeekIntervalDialog()
            "default_speed" -> showDefaultSpeedAndPitchDialog()
            "audio_ducking" -> {
                config.setAudioDuckingEnabled(!config.isAudioDuckingEnabled())
                player.updateDuckingState()
                openSettingsSection("playback")
            }
            "headphone_ctrl" -> {
                config.setHeadphoneControlEnabled(!config.isHeadphoneControlEnabled())
                openSettingsSection("playback")
            }
            "reset_all_positions" -> {
                val dlg = createTrackedDialog()
                    .setTitle("Reset All Played Positions")
                    .setMessage("Reset saved resume positions for all tracks?")
                    .setPositiveButton("OK") { _, _ ->
                        config.resetAllSavedTrackPositions()
                        player.currentPosition = 0
                        player.safeSpeak("All positions reset")
                    }
                    .setNegativeButton("Cancel", null)
                    .create()
                dialogs.registerChildDialog(dlg)
                dlg.show()
            }

            // Equalizer
            "settings_eq_toggle" -> {
                val next = !config.isSettingsEqEnabled()
                config.setSettingsEqEnabled(next)
                dsp.clearSessionOverride()
                dsp.state.enabled = next
                dsp.saveDspState()
                openSettingsSection("equalizer")
            }
            "settings_eq_open" -> dsp.showEqualizerDialog("settings")
            "settings_eq_reset" -> {
                config.resetSettingsEqProfile()
                dsp.clearSessionOverride()
                dsp.resetAll()
                openSettingsSection("equalizer")
            }

            // Gestures
            "gesture_master" -> {
                config.setGestureControlsEnabled(!config.isGestureControlsEnabled())
                openSettingsSection("gestures")
            }

            // Library
            "select_folders" -> openFolderSelectionWindow()
            "select_extensions" -> showSelectExtensionsDialog()
            "ignore_short" -> showIgnoreShortAudioDialog()
            "history_menu" -> openHistorySubScreen()
            "clear_cache_menu" -> showClearCacheDialog()
            "backup_restore_menu" -> showBackupRestoreDialog()
            "reset_settings_menu" -> showResetAllSettingsConfirmDialog()

            // Navigation
            "startup_tab" -> showDefaultStartupTabDialog()
            "double_back_player" -> {
                config.setDoubleBackPlayerCloseEnabled(!config.isDoubleBackPlayerCloseEnabled())
                openSettingsSection("navigation")
            }

            else -> {
                if (item.id.startsWith("g_")) {
                    showGestureActionPickerDialog(item.mode, item.label.substringBefore(":"))
                }
            }
        }
    }

    fun handleSettingsBack(): Boolean {
        if (isInsideFolderPicker) {
            isInsideFolderPicker = false
            onClearSearch?.invoke()
            onHideKeyboard?.invoke()
            openSettingsSection("library")
            return true
        }
        if (currentSettingsSubPage == "theme") {
            currentSettingsSubPage = ""
            loadSettingsScreen()
            return true
        }
        if (currentSettingsSubPage == "history") {
            currentSettingsSubPage = ""
            openSettingsSection("library")
            return true
        }
        if (isInsideSettingsSection) {
            loadSettingsScreen()
            return true
        }
        return false
    }

    // --- Playback Sub-dialogs ---
    private fun showSlideSeekDialog() {
        val cur = config.getSlideSeekMode()
        val opts = listOf("Off" to "off", "Rewind / Forward" to "rewind_forward", "Unlimited" to "unlimited")
        val labels = opts.map { (l, m) -> if (m == cur) "$l selected" else l }.toTypedArray()
        val dlg = createTrackedDialog()
            .setTitle("Slide to Seek")
            .setItems(labels) { _, w ->
                config.saveSlideSeekMode(opts[w].second)
                openSettingsSection("playback")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun showFolderEndBehaviorDialog() {
        val cur = config.getFolderEndBehavior()
        val opts = listOf("Play from start" to "loop", "Pause after last file" to "pause")
        val labels = opts.map { (l, m) -> if (m == cur) "$l selected" else l }.toTypedArray()
        val dlg = createTrackedDialog()
            .setTitle("On Folder End")
            .setItems(labels) { _, w ->
                config.saveFolderEndBehavior(opts[w].second)
                openSettingsSection("playback")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun showPlaybackStartDialog() {
        val cur = config.getPlaybackStartMode()
        val opts = listOf("Resume from last position" to "resume", "Start from beginning" to "beginning")
        val labels = opts.map { (l, m) -> if (m == cur) "$l selected" else l }.toTypedArray()
        val dlg = createTrackedDialog()
            .setTitle("Playback Start")
            .setItems(labels) { _, w ->
                config.savePlaybackStartMode(opts[w].second)
                openSettingsSection("playback")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun showOrientationModeDialog() {
        val cur = config.getOrientationMode()
        val opts = listOf("System Orientation" to "system", "Auto" to "auto", "Landscape" to "landscape", "Portrait" to "portrait")
        val labels = opts.map { (l, m) -> if (m == cur) "$l selected" else l }.toTypedArray()
        val dlg = createTrackedDialog()
            .setTitle("Orientation Mode")
            .setItems(labels) { _, w ->
                config.saveOrientationMode(opts[w].second)
                openSettingsSection("playback")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun showAutoHideControlsDialog() {
        val cur = config.getAutoHideControlsSec()
        val sysSec = config.getSystemScreenTimeoutSec()
        val opts = listOf("3 seconds" to 3, "5 seconds" to 5, "10 seconds" to 10, "System (${sysSec}s)" to -1, "Never" to 0)
        val labels = opts.map { (l, m) -> if (m == cur) "$l selected" else l }.toTypedArray()
        val dlg = createTrackedDialog()
            .setTitle("Auto Hide Controls")
            .setItems(labels) { _, w ->
                config.saveAutoHideControlsSec(opts[w].second)
                openSettingsSection("playback")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun showGlobalSleepTimerDialog() {
        val cur = config.getGlobalSleepMinutes()
        val opts = listOf("Off" to 0, "5 minutes" to 5, "10 minutes" to 10, "15 minutes" to 15, "30 minutes" to 30, "45 minutes" to 45, "60 minutes" to 60)
        val labels = opts.map { (l, m) -> if (m == cur) "$l selected" else l }.toTypedArray()
        val dlg = createTrackedDialog()
            .setTitle("Sleep Timer")
            .setItems(labels) { _, w ->
                player.setGlobalSleepTimer(opts[w].second)
                openSettingsSection("playback")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun showSeekIntervalDialog() {
        val (rwV, rwU) = config.getRewindConfig()
        val (fwV, fwU) = config.getForwardConfig()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 20, 30, 20)
        }
        fun buildSection(title: String, initVal: Int, initUnit: String): () -> Pair<Int, String> {
            root.addView(TextView(activity).apply { text = title; textSize = 15f; setPadding(0, 10, 0, 4) })
            val uSpin = Spinner(activity)
            uSpin.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("Seconds", "Minutes"))
            uSpin.setSelection(if (initUnit == "minutes") 1 else 0)
            val et = EditText(activity).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(initVal.toString())
            }
            root.addView(uSpin)
            root.addView(et)
            return {
                val u = if (uSpin.selectedItemPosition == 1) "minutes" else "seconds"
                val v = (et.text.toString().toIntOrNull() ?: initVal).coerceAtLeast(1)
                v to u
            }
        }
        val getRw = buildSection("Rewind Interval", rwV, rwU)
        val getFw = buildSection("Forward Interval", fwV, fwU)

        val dlg = createTrackedDialog()
            .setTitle("Seek Interval")
            .setView(ScrollView(activity).apply { addView(root) })
            .setPositiveButton("OK") { _, _ ->
                val (rv, ru) = getRw()
                val (fv, fu) = getFw()
                config.saveRewindConfig(rv, ru)
                config.saveForwardConfig(fv, fu)
                player.updateSeekButtonsLabels()
                openSettingsSection("playback")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun showDefaultSpeedAndPitchDialog() {
        var spd = config.getDefaultSpeed()
        var ptc = config.getDefaultPitch()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 20, 30, 20)
        }
        val presets = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
        fun addPresetRow(current: Float, onPick: (Float) -> Unit): android.widget.HorizontalScrollView {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (v in presets) {
                val lbl = if (v == 1.0f) "1.0x" else String.format(Locale.US, "%sx", if (v % 1f == 0f) v.toInt().toString() else v.toString().trimEnd('0'))
                row.addView(Button(activity).apply {
                    text = if (kotlin.math.abs(current - v) < 0.01f) "✓ $lbl" else lbl
                    isAllCaps = false; textSize = 11f; minWidth = 0; minimumWidth = 0
                    setOnClickListener { onPick(v) }
                })
            }
            return android.widget.HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        }
        val tvSpd = TextView(activity).apply { text = String.format(Locale.US, "Speed: %.2fx", spd) }
        val sbSpd = SeekBar(activity).apply {
            max = 275
            progress = ((spd - 0.25f) * 100f).toInt().coerceIn(0, 275)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    spd = 0.25f + p / 100f
                    tvSpd.text = String.format(Locale.US, "Speed: %.2fx", spd)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val spdPresets = addPresetRow(spd) { v ->
            spd = v; sbSpd.progress = ((v - 0.25f) * 100f).toInt().coerceIn(0, 275)
            tvSpd.text = String.format(Locale.US, "Speed: %.2fx", spd)
        }
        val tvPtc = TextView(activity).apply { text = String.format(Locale.US, "Pitch: %.2fx", ptc); setPadding(0, 12, 0, 0) }
        val sbPtc = SeekBar(activity).apply {
            max = 275
            progress = ((ptc - 0.25f) * 100f).toInt().coerceIn(0, 275)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    ptc = 0.25f + p / 100f
                    tvPtc.text = String.format(Locale.US, "Pitch: %.2fx", ptc)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val ptcPresets = addPresetRow(ptc) { v ->
            ptc = v; sbPtc.progress = ((v - 0.25f) * 100f).toInt().coerceIn(0, 275)
            tvPtc.text = String.format(Locale.US, "Pitch: %.2fx", ptc)
        }
        root.addView(tvSpd); root.addView(sbSpd); root.addView(spdPresets)
        root.addView(tvPtc); root.addView(sbPtc); root.addView(ptcPresets)

        val dlg = createTrackedDialog()
            .setTitle("Default Speed & Pitch")
            .setView(ScrollView(activity).apply { addView(root) })
            .setPositiveButton("Save") { _, _ ->
                config.saveDefaultSpeed(spd)
                config.saveDefaultPitch(ptc)
                player.applyPlaybackSpeed(spd)
                player.playbackPitch = ptc
                player.dsp.applyRateToActiveTarget()
                openSettingsSection("playback")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    // --- Gestures ---
    private val gestureActionOptions = listOf(
        "play_pause" to "Play / Pause",
        "next" to "Next Track",
        "previous" to "Previous Track",
        "forward" to "Fast Forward",
        "rewind" to "Rewind",
        "vol_up" to "Volume Up",
        "vol_down" to "Volume Down",
        "lock_screen" to "Lock Screen",
        "hide_controls" to "Show / Hide Player Controls",
        "bg_play" to "Toggle Background Play",
        "auto_play" to "Toggle Auto Play",
        "repeat" to "Toggle Repeat",
        "shuffle" to "Toggle Shuffle",
        "ab_loop" to "A-B Loop",
        "playback_queue" to "Playback Queue",
        "add_note" to "Add Note / Chapter",
        "view_notes" to "View Notes / Chapters",
        "bookmark_toggle" to "Start / Stop Bookmark",
        "favorite" to "Toggle Favorite",
        "speed_dialog" to "Speed & Pitch Dialog",
        "speed_up" to "Speed Up",
        "speed_down" to "Speed Down",
        "pitch_up" to "Pitch Up",
        "pitch_down" to "Pitch Down",
        "equalizer" to "Open Equalizer",
        "orientation" to "Change Orientation",
        "mute_video" to "Mute / Unmute Video",
        "audio_ducking" to "Toggle Audio Ducking",
        "sleep_timer" to "Sleep Timer",
        "more_options" to "Player More Options",
        "ask_ai" to "Ask AI (Current Media)",
        "live_mode" to "AI Live Mode",
        "voice_command" to "Voice Command",
        "switch_mode" to "Switch Audio / Video (Online)",
        "close_player" to "Close Player",
        "open_favorites" to "Open Favorites",
        "open_playlists" to "Open Playlists",
        "open_editor" to "Open Editor",
        "open_downloader" to "Open Downloader",
        "open_ai" to "Open AI Assistant",
        "open_online_stream" to "Open Online Stream",
        "none" to "None (Off)"
    )

    private fun getGestureActionLabel(id: String): String =
        gestureActionOptions.firstOrNull { it.first == id }?.second ?: "None (Off)"

    private fun showGestureActionPickerDialog(gestureKey: String, gestureTitle: String) {
        val cur = config.getGestureAction(gestureKey)
        val labels = gestureActionOptions.map { (id, lbl) -> if (id == cur) "$lbl selected" else lbl }.toTypedArray()
        val dlg = createTrackedDialog()
            .setTitle(gestureTitle)
            .setItems(labels) { _, w ->
                config.saveGestureAction(gestureKey, gestureActionOptions[w].first)
                openSettingsSection("gestures")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    // --- Library ---
    private fun openFolderSelectionWindow() {
        isInsideFolderPicker = true
        onShowFolderPickerBars?.invoke(true)
        onSetSortSearchVisible?.invoke(true, true)
        onSetBottomBarVisible?.invoke(false)
        onSetSubHeadingVisible?.invoke(false)
        onSetGoBackText?.invoke("Navigate up")
        onSetTitleAndSubHeading?.invoke("Select Folders to Show", "")
        pickerAllFolders = config.scanAllDeviceMediaFolders("all", true)
        pickerSearchQuery = ""
        refreshFolderPickerList()
    }

    fun searchFolderPicker(query: String) {
        pickerSearchQuery = query
        refreshFolderPickerList()
    }

    fun applyFolderPickerSorting(mode: String) {
        config.saveFolderSort(mode)
        refreshFolderPickerList()
    }

    fun toggleFolderPickerSelectAll() {
        val allSelected = pickerFilteredFolders.all { !config.isFolderHidden(it.path) }
        for (f in pickerFilteredFolders) {
            config.setFolderHidden(f.path, allSelected)
        }
        refreshFolderPickerList()
    }

    private fun refreshFolderPickerList() {
        var list = if (pickerSearchQuery.isBlank()) pickerAllFolders.toList()
        else pickerAllFolders.filter { it.name.lowercase().contains(pickerSearchQuery.lowercase()) }
        list = when (config.folderSortMode) {
            "z_to_a" -> list.sortedByDescending { it.name.lowercase() }
            "newest" -> list.sortedByDescending { it.latestTime }
            "oldest" -> list.sortedBy { it.latestTime }
            "largest" -> list.sortedByDescending { it.totalSize }
            "smallest" -> list.sortedBy { it.totalSize }
            else -> list.sortedBy { it.name.lowercase() }
        }
        pickerFilteredFolders.clear()
        pickerFilteredFolders.addAll(list)
        val labels = list.map { f ->
            val sel = if (config.isFolderHidden(f.path)) "[Unselected]" else "[Selected]"
            "$sel ${f.name} (${f.count})"
        }
        onBindListItems?.invoke(labels)
    }

    private fun showSelectExtensionsDialog() {
        val allExts = config.getAllSupportedExtensions()
        val tempDisabled = config.getDisabledExtensionsMap().toMutableSet()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
        }
        val buttons = mutableListOf<Pair<String, Button>>()
        val selectAllBtn = Button(activity).apply { isAllCaps = false }
        fun refreshLabels() {
            val allOn = tempDisabled.isEmpty()
            selectAllBtn.text = if (allOn) "Deselect All" else "Select All"
            for ((ext, btn) in buttons) {
                val type = allExts.first { it.first == ext }.second.replaceFirstChar { it.uppercase() }
                btn.text = "${if (tempDisabled.contains(ext)) "[Unselected]" else "[Selected]"} .$ext ($type)"
            }
        }
        selectAllBtn.setOnClickListener {
            if (tempDisabled.isEmpty()) tempDisabled.addAll(allExts.map { it.first })
            else tempDisabled.clear()
            refreshLabels()
        }
        box.addView(selectAllBtn)
        for ((ext, _) in allExts) {
            val b = Button(activity).apply {
                isAllCaps = false
                setOnClickListener {
                    if (tempDisabled.contains(ext)) tempDisabled.remove(ext) else tempDisabled.add(ext)
                    refreshLabels()
                }
            }
            buttons.add(ext to b)
            box.addView(b)
        }
        refreshLabels()
        val dlg = createTrackedDialog()
            .setTitle("Select Extensions to Play")
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton("Save") { _, _ -> config.saveDisabledExtensionsMap(tempDisabled) }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun showIgnoreShortAudioDialog() {
        val cur = config.getIgnoreShortAudioSec()
        val opts = listOf("Off" to 0, "Under 5 seconds" to 5, "Under 10 seconds" to 10, "Under 30 seconds" to 30)
        val labels = opts.map { (l, m) -> if (m == cur) "$l selected" else l }.toTypedArray()
        val dlg = createTrackedDialog()
            .setTitle("Ignore Short Audio")
            .setItems(labels) { _, w ->
                config.saveIgnoreShortAudioSec(opts[w].second)
                openSettingsSection("library")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun openHistorySubScreen() {
        currentSettingsSubPage = "history"
        onSetBottomBarVisible?.invoke(false)
        onSetSubHeadingVisible?.invoke(false)
        onSetTitleAndSubHeading?.invoke("History", "")
        val saveOn = config.isSaveHistoryEnabled()
        val lim = config.getRecentHistoryLimit()
        val rows = listOf(
            SettingsRowItem("history_toggle", "Save Recent History: ${if (saveOn) "ON" else "OFF"}"),
            SettingsRowItem("recent_limit", "Recent History Limit: $lim tracks"),
            SettingsRowItem("clear_recent", "Clear Recent History")
        )
        currentDisplayedRows.clear()
        currentDisplayedRows.addAll(rows)
        onBindListItems?.invoke(rows.map { it.label })
    }

    private fun showRecentLimitDialog(onUpdated: () -> Unit) {
        val cur = config.getRecentHistoryLimit()
        val limits = listOf(5, 10, 20, 30, 50)
        val labels = limits.map { if (it == cur) "$it tracks selected" else "$it tracks" }.toTypedArray()
        val dlg = createTrackedDialog()
            .setTitle("Recent History Limit")
            .setItems(labels) { _, w ->
                config.saveRecentHistoryLimit(limits[w])
                onUpdated()
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun showClearCacheDialog() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 20, 30, 20)
        }
        val modes = listOf(
            "When Closing app" to "on_close",
            "1 Hour" to "1h",
            "24 Hours" to "24h",
            "2 Days" to "2d",
            "7 Days" to "7d",
            "When Screen Turns Off" to "on_screen_off",
            "Never" to "never"
        )
        val spinner = Spinner(activity)
        spinner.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, modes.map { it.first })
        val curMode = config.getCacheAutoClearMode()
        spinner.setSelection(modes.indexOfFirst { it.second == curMode }.coerceAtLeast(0))
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                config.saveCacheAutoClearMode(modes[pos].second)
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }

        val btnClear = Button(activity).apply { isAllCaps = false }
        fun refreshSize() {
            val sz = config.getCacheSizeBytes()
            btnClear.text = "Clear Cache (${dialogs.getReadableFileSize(sz)})"
            btnClear.isEnabled = sz > 0L
        }
        btnClear.setOnClickListener {
            config.clearAllCacheFilesNow()
            refreshSize()
            player.safeSpeak("Cache cleared")
        }
        refreshSize()

        root.addView(TextView(activity).apply { text = "Auto Clear Cache"; textSize = 15f })
        root.addView(spinner)
        root.addView(btnClear)

        val dlg = createTrackedDialog()
            .setTitle("Clear Cache")
            .setView(root)
            .setPositiveButton("Close", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    var onPickBackupFile: (() -> Unit)? = null

    fun handlePickedBackupUri(uri: Uri) {
        val label = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected backup file"
        showRestoreConfirmDialog(backupFilePath = null, backupUri = uri, displayTitle = label)
    }

    private fun makeFullscreenSettingsDialog(title: String, bodyBuilder: (LinearLayout, Dialog) -> Unit): Dialog {
        val d = activity.resources.displayMetrics.density
        val pad = (14 * d).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D1017"))
            setPadding(pad, pad, pad, pad)
        }
        val dlg = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (10 * d).toInt())
        }
        val btnUp = Button(activity).apply {
            text = "Navigate up"
            isAllCaps = false
            isSoundEffectsEnabled = false
            setOnClickListener { config.playClickSound(null); dlg.dismiss() }
        }
        val tvHeading = TextView(activity).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding((12 * d).toInt(), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(btnUp)
        topBar.addView(tvHeading)
        root.addView(topBar)

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        bodyBuilder(content, dlg)
        root.addView(content)

        dlg.setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        dialogs.registerChildDialog(dlg)
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        return dlg
    }

    private fun shareBackupFile(filePath: String) {
        runCatching {
            val file = File(filePath)
            if (!file.exists()) return
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Share Backup"))
        }
    }

    private fun showBackupRestoreDialog() {
        val d = activity.resources.displayMetrics.density
        makeFullscreenSettingsDialog("Backup & Restore") { content, _ ->
            val infoTv = TextView(activity).apply {
                text = "Export or restore your app settings, library data, AI instructions/settings, or shareable API keys only."
                setTextColor(Color.parseColor("#B0BEC5"))
                textSize = 13f
                setPadding(0, (4 * d).toInt(), 0, (14 * d).toInt())
            }
            val btnExport = Button(activity).apply {
                text = "Export Backup"
                isAllCaps = false
                textSize = 16f
                isSoundEffectsEnabled = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
                setOnClickListener {
                    config.playClickSound(null)
                    showExportSelectionDialog()
                }
            }
            val btnRestore = Button(activity).apply {
                text = "Restore Backup"
                isAllCaps = false
                textSize = 16f
                isSoundEffectsEnabled = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (10 * d).toInt()
                }
                setOnClickListener {
                    config.playClickSound(null)
                    showRestoreFileBrowserDialog()
                }
            }
            val count = config.listBackupFiles().size
            val hintTv = TextView(activity).apply {
                text = "Saved backups found: $count"
                setTextColor(Color.parseColor("#80CBC4"))
                textSize = 13f
                setPadding((4 * d).toInt(), (16 * d).toInt(), 0, 0)
            }
            content.addView(infoTv)
            content.addView(btnExport)
            content.addView(btnRestore)
            content.addView(hintTv)
        }
    }

    private fun buildBackupCheckboxes(container: LinearLayout): MutableList<CheckBox> {
        val labels = listOf(
            "Playlists",
            "Settings",
            "Favorites",
            "Pinned Items",
            "Hidden Folders",
            "AI Settings (Instructions & Config)",
            "API Keys Only (Shareable)"
        )
        val boxes = mutableListOf<CheckBox>()
        for (lbl in labels) {
            val cb = CheckBox(activity).apply {
                text = lbl
                isChecked = true
                setTextColor(Color.WHITE)
                textSize = 15f
                setPadding(12, 16, 12, 16)
            }
            boxes.add(cb)
            container.addView(cb)
        }
        return boxes
    }

    private fun showExportSelectionDialog() {
        val d = activity.resources.displayMetrics.density
        makeFullscreenSettingsDialog("Export Backup") { content, dlg ->
            val btnToggleAll = Button(activity).apply {
                text = "Deselect All"
                isAllCaps = false
                isSoundEffectsEnabled = false
            }
            content.addView(btnToggleAll)

            val listHolder = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val boxes = buildBackupCheckboxes(listHolder)
            val scroll = ScrollView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                addView(listHolder)
            }
            content.addView(scroll)

            fun updateToggleLbl() {
                val allOn = boxes.all { it.isChecked }
                btnToggleAll.text = if (allOn) "Deselect All" else "Select All"
            }
            boxes.forEach { cb -> cb.setOnCheckedChangeListener { _, _ -> updateToggleLbl() } }
            btnToggleAll.setOnClickListener {
                config.playClickSound(null)
                val target = !boxes.all { it.isChecked }
                boxes.forEach { it.isChecked = target }
                updateToggleLbl()
            }

            val noteTv = TextView(activity).apply {
                text = "Tip: Uncheck everything except \"API Keys Only\" if you want to share only your API keys."
                setTextColor(Color.parseColor("#90A4AE"))
                textSize = 12f
                setPadding(4, (8 * d).toInt(), 4, (8 * d).toInt())
            }
            val btnExportNow = Button(activity).apply {
                text = "Export Now"
                isAllCaps = false
                textSize = 16f
                isSoundEffectsEnabled = false
                setOnClickListener {
                    config.playClickSound(null)
                    val opts = BackupOptions(
                        playlists = boxes[0].isChecked,
                        settings = boxes[1].isChecked,
                        favorites = boxes[2].isChecked,
                        pinned = boxes[3].isChecked,
                        hidden = boxes[4].isChecked,
                        aiSettings = boxes[5].isChecked,
                        apiKeys = boxes[6].isChecked
                    )
                    if (!opts.playlists && !opts.settings && !opts.favorites && !opts.pinned && !opts.hidden && !opts.aiSettings && !opts.apiKeys) {
                        player.safeSpeak("Please select at least one item")
                        return@setOnClickListener
                    }
                    val (ok, msg) = config.exportBackupData(opts)
                    if (ok) dlg.dismiss()
                    val resDlg = createTrackedDialog()
                        .setTitle(if (ok) "Backup Saved" else "Export Failed")
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                    if (ok) {
                        resDlg.setNeutralButton("Share File") { _, _ -> shareBackupFile(msg) }
                    }
                    val created = resDlg.create()
                    dialogs.registerChildDialog(created)
                    created.show()
                }
            }
            content.addView(noteTv)
            content.addView(btnExportNow)
        }
    }

    private fun showRestoreFileBrowserDialog() {
        val d = activity.resources.displayMetrics.density
        makeFullscreenSettingsDialog("Restore Backup") { content, dlg ->
            val btnPick = Button(activity).apply {
                text = "Choose from File"
                isAllCaps = false
                textSize = 15f
                isSoundEffectsEnabled = false
                setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
                setOnClickListener {
                    config.playClickSound(null)
                    val picker = onPickBackupFile
                    if (picker != null) {
                        picker.invoke()
                    } else {
                        player.safeSpeak("File picker unavailable")
                    }
                }
            }
            content.addView(btnPick)

            val listHeading = TextView(activity).apply {
                text = "Previous Backups"
                setTextColor(Color.parseColor("#80CBC4"))
                textSize = 14f
                setPadding(4, (14 * d).toInt(), 4, (6 * d).toInt())
            }
            content.addView(listHeading)

            val listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val scroll = ScrollView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                addView(listBox)
            }
            content.addView(scroll)

            fun populate() {
                listBox.removeAllViews()
                val files = config.listBackupFiles()
                if (files.isEmpty()) {
                    listBox.addView(TextView(activity).apply {
                        text = "No previous backup files found. Use \"Choose from File\" above to select one."
                        setTextColor(Color.parseColor("#B0BEC5"))
                        textSize = 14f
                        setPadding(8, 24, 8, 24)
                    })
                    return
                }
                val sdf = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
                for (f in files) {
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
                    }
                    val meta = "${f.name}\n${dialogs.getReadableFileSize(f.length())} • ${sdf.format(Date(f.lastModified()))}"
                    val btnFile = Button(activity).apply {
                        text = meta
                        isAllCaps = false
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        isSoundEffectsEnabled = false
                        textSize = 13f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        setOnClickListener {
                            config.playClickSound(null)
                            showRestoreConfirmDialog(f.absolutePath, null, f.name)
                        }
                    }
                    val btnShare = Button(activity).apply {
                        text = "Share"
                        isAllCaps = false
                        textSize = 11f
                        isSoundEffectsEnabled = false
                        setOnClickListener {
                            config.playClickSound(null)
                            shareBackupFile(f.absolutePath)
                        }
                    }
                    row.addView(btnFile)
                    row.addView(btnShare)
                    listBox.addView(row)
                }
            }
            populate()

            val btnRefresh = Button(activity).apply {
                text = "Refresh List"
                isAllCaps = false
                isSoundEffectsEnabled = false
                setOnClickListener {
                    config.playClickSound(null)
                    populate()
                }
            }
            content.addView(btnRefresh)
            dlg.setOnDismissListener { }
        }
    }

    private fun showRestoreConfirmDialog(
        backupFilePath: String?,
        backupUri: Uri? = null,
        displayTitle: String = backupFilePath?.let { File(it).name } ?: "Backup"
    ) {
        val d = activity.resources.displayMetrics.density
        makeFullscreenSettingsDialog("Restore Options") { content, dlg ->
            val tvFile = TextView(activity).apply {
                text = "File: $displayTitle"
                setTextColor(Color.parseColor("#80CBC4"))
                textSize = 14f
                setPadding(4, (4 * d).toInt(), 4, (8 * d).toInt())
            }
            content.addView(tvFile)

            val btnToggleAll = Button(activity).apply {
                text = "Deselect All"
                isAllCaps = false
                isSoundEffectsEnabled = false
            }
            content.addView(btnToggleAll)

            val listHolder = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val boxes = buildBackupCheckboxes(listHolder)
            val scroll = ScrollView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                addView(listHolder)
            }
            content.addView(scroll)

            fun updateToggleLbl() {
                btnToggleAll.text = if (boxes.all { it.isChecked }) "Deselect All" else "Select All"
            }
            boxes.forEach { cb -> cb.setOnCheckedChangeListener { _, _ -> updateToggleLbl() } }
            btnToggleAll.setOnClickListener {
                config.playClickSound(null)
                val target = !boxes.all { it.isChecked }
                boxes.forEach { it.isChecked = target }
                updateToggleLbl()
            }

            val btnRestoreNow = Button(activity).apply {
                text = "Restore Now"
                isAllCaps = false
                textSize = 16f
                isSoundEffectsEnabled = false
                setOnClickListener {
                    config.playClickSound(null)
                    val opts = BackupOptions(
                        playlists = boxes[0].isChecked,
                        settings = boxes[1].isChecked,
                        favorites = boxes[2].isChecked,
                        pinned = boxes[3].isChecked,
                        hidden = boxes[4].isChecked,
                        aiSettings = boxes[5].isChecked,
                        apiKeys = boxes[6].isChecked
                    )
                    val (ok, msg) = if (backupUri != null) {
                        config.importBackupFromUri(backupUri, opts)
                    } else {
                        config.importBackupData(backupFilePath, opts)
                    }
                    player.safeSpeak(if (ok) "Backup restored" else msg)
                    val resDlg = createTrackedDialog()
                        .setTitle(if (ok) "Backup Restored" else "Restore Failed")
                        .setMessage(if (ok) "Selected items restored from $displayTitle" else msg)
                        .setPositiveButton("OK") { _, _ ->
                            if (ok) {
                                dlg.dismiss()
                                openSettingsSection("library")
                            }
                        }
                        .create()
                    dialogs.registerChildDialog(resDlg)
                    resDlg.show()
                }
            }
            content.addView(btnRestoreNow)
        }
    }

    private fun showResetAllSettingsConfirmDialog() {
        val dlg = createTrackedDialog()
            .setTitle("Reset Settings")
            .setMessage("Reset all app settings to default?")
            .setPositiveButton("OK") { _, _ ->
                config.resetAllAppSettingsToDefault()
                player.updateSeekButtonsLabels()
                player.updatePlayerBgPlayButtonUI()
                player.safeSpeak("All settings reset")
                openSettingsSection("library")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    // --- Navigation & Theme ---
    private fun getStartupTabLabel(mode: String): String = when (mode) {
        "home" -> "Home tab"
        "audio" -> "Audio tab"
        "video" -> "Video tab"
        "settings" -> "Settings tab"
        "last" -> "Last opened tab"
        "feature:favorites" -> "Favorites"
        "feature:playlists" -> "Playlists"
        "feature:bookmarks" -> "Bookmarks"
        "feature:online_stream" -> "Online Stream"
        "feature:ai" -> "AI"
        "feature:recent" -> "Recent History"
        "folder:__ALL_MEDIA__" -> "All (Audio & Video)"
        "folder:__ALL_AUDIO__" -> "All Audio"
        "folder:__ALL_VIDEO__" -> "All Video"
        else -> if (mode.startsWith("folder:")) File(mode.removePrefix("folder:")).name else "Home tab"
    }

    private fun showDefaultStartupTabDialog() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(24, 24, 24, 24)
        }
        val dlg = createTrackedDialog().setView(root).create()
        dialogs.registerChildDialog(dlg)

        val btnNavUp = Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } }
        val tvCur = TextView(activity).apply {
            text = "Current: ${getStartupTabLabel(config.getDefaultStartupTab())}"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(0, 12, 0, 12)
        }
        root.addView(btnNavUp)
        root.addView(tvCur)

        fun saveAndClose(mode: String) {
            config.saveDefaultStartupTab(mode)
            tvCur.text = "Current: ${getStartupTabLabel(mode)}"
            openSettingsSection("navigation")
        }

        root.addView(Button(activity).apply {
            text = "Tabs"
            isAllCaps = false
            setOnClickListener {
                val opts = listOf("Home tab" to "home", "Audio tab" to "audio", "Video tab" to "video", "Settings tab" to "settings", "Last opened tab" to "last")
                val d = createTrackedDialog().setTitle("Tabs").setItems(opts.map { it.first }.toTypedArray()) { _, w -> saveAndClose(opts[w].second) }.create()
                dialogs.registerChildDialog(d); d.show()
            }
        })
        root.addView(Button(activity).apply {
            text = "Features"
            isAllCaps = false
            setOnClickListener {
                val opts = listOf(
                    "Favorites" to "feature:favorites", "Playlists" to "feature:playlists",
                    "Bookmarks" to "feature:bookmarks", "Online Stream" to "feature:online_stream",
                    "AI" to "feature:ai", "Recent History" to "feature:recent"
                )
                val d = createTrackedDialog().setTitle("Features").setItems(opts.map { it.first }.toTypedArray()) { _, w -> saveAndClose(opts[w].second) }.create()
                dialogs.registerChildDialog(d); d.show()
            }
        })
        root.addView(Button(activity).apply {
            text = "Folders"
            isAllCaps = false
            setOnClickListener {
                val scanned = config.scanAllDeviceMediaFolders("all", false)
                val opts = mutableListOf(
                    "All (Audio & Video)" to "folder:__ALL_MEDIA__",
                    "All Audio" to "folder:__ALL_AUDIO__",
                    "All Video" to "folder:__ALL_VIDEO__"
                ) + scanned.map { it.name to "folder:${it.path}" }
                val d = createTrackedDialog().setTitle("Folders").setItems(opts.map { it.first }.toTypedArray()) { _, w -> saveAndClose(opts[w].second) }.create()
                dialogs.registerChildDialog(d); d.show()
            }
        })
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    fun showThemeSelectorPage() {
        currentSettingsSubPage = "theme"
        onSetBottomBarVisible?.invoke(false)
        onSetSubHeadingVisible?.invoke(false)
        onSetTitleAndSubHeading?.invoke("Theme", "")
        onSetGoBackText?.invoke("Navigate up")
        val cur = config.getAppTheme()
        val opts = listOf("System" to "system", "Light" to "light", "Dark" to "dark")
        val rows = opts.map { (l, m) ->
            SettingsRowItem("theme_$m", if (m == cur) "$l selected" else l, mode = m)
        }
        currentDisplayedRows.clear()
        currentDisplayedRows.addAll(rows)
        onBindListItems?.invoke(rows.map { it.label })
    }
}
