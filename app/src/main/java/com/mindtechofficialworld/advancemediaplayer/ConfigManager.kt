package com.mindtechofficialworld.advancemediaplayer

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class MediaFolderItem(
    val name: String,
    val path: String,
    var count: Int,
    var latestTime: Long,
    var totalSize: Long
)

data class MediaFileItem(
    val displayName: String,
    val filePath: String,
    val dateAdded: Long = 0L,
    val size: Long = 0L,
    val isVideo: Boolean = false
)

data class PlaylistData(
    var name: String,
    val files: MutableList<String> = mutableListOf()
)

data class PinnedItem(
    val path: String,
    val name: String,
    val isFolder: Boolean
)

data class ExtensionSpec(
    val ext: String,
    val mediaType: String
)

class ConfigManager(private val context: Context) {

    val sp: SharedPreferences =
        context.getSharedPreferences("AdvanceMediaPlayerSettings", Context.MODE_PRIVATE)

    val pendingDeletePaths = mutableSetOf<String>()
    private val cachedFolderScan = mutableMapOf<String, List<MediaFolderItem>>()

    val allAudioExtList = listOf(
        "mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr", "wma",
        "mid", "midi", "ac3", "aiff", "mka"
    )
    val allVideoExtList = listOf(
        "mp4", "mkv", "3gp", "webm", "avi", "mov", "flv", "m4v", "ts",
        "wmv", "mpg", "mpeg"
    )
    private val audioExtSet = allAudioExtList.toSet()
    private val videoExtSet = allVideoExtList.toSet()

    private val defaultGestureActions = mapOf(
        "swipe_up" to "next",
        "swipe_down" to "previous",
        "swipe_left" to "rewind",
        "swipe_right" to "forward",
        "shake" to "play_pause"
    )

    fun isPathPendingDelete(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        if (pendingDeletePaths.contains(path)) return true
        for (delPath in pendingDeletePaths) {
            if (path.startsWith("$delPath/")) return true
        }
        return false
    }

    fun clearFolderScanCache() {
        cachedFolderScan.clear()
    }

    // ---- Sort modes ----
    fun getSavedFolderSort(): String = sp.getString("folder_sort", "newest") ?: "newest"
    fun saveFolderSort(value: String) { sp.edit().putString("folder_sort", value).apply() }

    fun getSavedFileSort(): String = sp.getString("file_sort", "newest") ?: "newest"
    fun saveFileSort(value: String) { sp.edit().putString("file_sort", value).apply() }

    // ---- Playback settings ----
    fun getPlaybackStartMode(): String = sp.getString("playback_start_mode", "beginning") ?: "beginning"
    fun savePlaybackStartMode(mode: String) { sp.edit().putString("playback_start_mode", mode).apply() }

    fun getOrientationMode(): String = sp.getString("video_orientation_mode", "auto") ?: "auto"
    fun saveOrientationMode(mode: String) { sp.edit().putString("video_orientation_mode", mode).apply() }

    fun getAutoHideControlsSec(): Int = sp.getInt("video_auto_hide_sec", 5)
    fun saveAutoHideControlsSec(sec: Int) { sp.edit().putInt("video_auto_hide_sec", sec).apply() }

    fun isVideoKeepScreenOnEnabled(): Boolean = sp.getBoolean("video_keep_screen_on", true)
    fun setVideoKeepScreenOnEnabled(v: Boolean) { sp.edit().putBoolean("video_keep_screen_on", v).apply() }

    fun isVideoMuteOnStartEnabled(): Boolean = sp.getBoolean("video_mute_on_start", false)
    fun setVideoMuteOnStartEnabled(v: Boolean) { sp.edit().putBoolean("video_mute_on_start", v).apply() }

    fun isFadeInOutEnabled(): Boolean = sp.getBoolean("fade_in_out_enabled", true)
    fun setFadeInOutEnabled(v: Boolean) { sp.edit().putBoolean("fade_in_out_enabled", v).apply() }

    fun getSlideSeekMode(): String = sp.getString("slide_seek_mode", "unlimited") ?: "unlimited"
    fun saveSlideSeekMode(mode: String) {
        sp.edit().putString("slide_seek_mode", mode).putBoolean("slide_seek_enabled", mode != "off").apply()
    }

    fun isAutoPlayEnabled(): Boolean = sp.getBoolean("auto_play_enabled", true)
    fun setAutoPlayEnabled(v: Boolean) { sp.edit().putBoolean("auto_play_enabled", v).apply() }

    fun isBgPlaySettingEnabled(): Boolean = sp.getBoolean("bg_play_enabled", false)
    fun setBgPlaySettingEnabled(v: Boolean) { sp.edit().putBoolean("bg_play_enabled", v).apply() }

    fun getFolderEndBehavior(): String = sp.getString("folder_end_behavior", "loop") ?: "loop"
    fun saveFolderEndBehavior(v: String) { sp.edit().putString("folder_end_behavior", v).apply() }

    fun isGestureControlsEnabled(): Boolean = sp.getBoolean("gesture_controls_enabled", true)
    fun setGestureControlsEnabled(v: Boolean) { sp.edit().putBoolean("gesture_controls_enabled", v).apply() }

    fun getGestureAction(gestureKey: String): String {
        val def = defaultGestureActions[gestureKey] ?: "none"
        return sp.getString("gesture_action_$gestureKey", def) ?: def
    }
    fun saveGestureAction(gestureKey: String, actionId: String) {
        sp.edit().putString("gesture_action_$gestureKey", actionId).apply()
    }

    fun isDoubleBackPlayerCloseEnabled(): Boolean = sp.getBoolean("double_back_player_close", false)
    fun setDoubleBackPlayerCloseEnabled(v: Boolean) { sp.edit().putBoolean("double_back_player_close", v).apply() }

    fun getDefaultStartupTab(): String = sp.getString("default_startup_tab", "home") ?: "home"
    fun saveDefaultStartupTab(mode: String) { sp.edit().putString("default_startup_tab", mode).apply() }

    fun getLastOpenedTab(): String = sp.getString("last_opened_tab", "home") ?: "home"
    fun saveLastOpenedTab(tab: String) { sp.edit().putString("last_opened_tab", tab).apply() }

    fun isAudioDuckingEnabled(): Boolean = sp.getBoolean("audio_ducking_enabled", true)
    fun setAudioDuckingEnabled(v: Boolean) { sp.edit().putBoolean("audio_ducking_enabled", v).apply() }

    fun isHeadphoneControlEnabled(): Boolean = sp.getBoolean("headphone_ctrl_enabled", true)
    fun setHeadphoneControlEnabled(v: Boolean) { sp.edit().putBoolean("headphone_ctrl_enabled", v).apply() }

    fun getDefaultSpeed(): Float = sp.getFloat("default_playback_speed", 1.0f)
    fun saveDefaultSpeed(spd: Float) { sp.edit().putFloat("default_playback_speed", spd).apply() }

    fun getGlobalSleepMinutes(): Int = sp.getInt("global_sleep_minutes", 0)
    fun saveGlobalSleepMinutes(mins: Int) { sp.edit().putInt("global_sleep_minutes", mins).apply() }

    fun getIgnoreShortAudioSec(): Int = sp.getInt("ignore_short_audio_sec", 0)
    fun saveIgnoreShortAudioSec(sec: Int) { sp.edit().putInt("ignore_short_audio_sec", sec).apply() }

    fun isSaveHistoryEnabled(): Boolean = sp.getBoolean("save_recent_history", true)
    fun setSaveHistoryEnabled(v: Boolean) { sp.edit().putBoolean("save_recent_history", v).apply() }

    fun getRecentHistoryLimit(): Int = sp.getInt("recent_history_limit", 20)
    fun saveRecentHistoryLimit(lim: Int) { sp.edit().putInt("recent_history_limit", lim).apply() }

    fun isSettingsEqEnabled(): Boolean = sp.getBoolean("settings_eq_enabled", false)
    fun setSettingsEqEnabled(v: Boolean) { sp.edit().putBoolean("settings_eq_enabled", v).apply() }

    fun isEqApplyAllEnabled(): Boolean = sp.getBoolean("eq_apply_all_enabled", false)
    fun setEqApplyAllEnabled(v: Boolean) { sp.edit().putBoolean("eq_apply_all_enabled", v).apply() }

    // ---- Seek intervals ----
    fun getRewindConfig(): Pair<Int, String> {
        val v = sp.getInt("rewind_val", 10)
        val u = sp.getString("rewind_unit", "seconds") ?: "seconds"
        return v to u
    }
    fun saveRewindConfig(v: Int, unit: String) {
        sp.edit().putInt("rewind_val", v).putString("rewind_unit", unit).apply()
    }
    fun getRewindIntervalMs(): Long {
        val (v, u) = getRewindConfig()
        return if (u == "minutes") v * 60_000L else v * 1_000L
    }

    fun getForwardConfig(): Pair<Int, String> {
        val v = sp.getInt("forward_val", 10)
        val u = sp.getString("forward_unit", "seconds") ?: "seconds"
        return v to u
    }
    fun saveForwardConfig(v: Int, unit: String) {
        sp.edit().putInt("forward_val", v).putString("forward_unit", unit).apply()
    }
    fun getForwardIntervalMs(): Long {
        val (v, u) = getForwardConfig()
        return if (u == "minutes") v * 60_000L else v * 1_000L
    }

    // ---- Per-track position, speed, pitch ----
    fun saveTrackPosition(path: String?, posMs: Int) {
        if (path.isNullOrEmpty()) return
        sp.edit().putInt("pos_${path.hashCode()}", posMs).apply()
    }
    fun getSavedTrackPosition(path: String?): Int {
        if (path.isNullOrEmpty()) return 0
        return sp.getInt("pos_${path.hashCode()}", 0)
    }

    fun saveTrackSpeed(path: String?, spd: Float) {
        if (path.isNullOrEmpty()) return
        sp.edit().putFloat("spd_${path.hashCode()}", spd).apply()
    }
    fun getSavedTrackSpeed(path: String?): Float {
        if (path.isNullOrEmpty()) return getDefaultSpeed()
        return sp.getFloat("spd_${path.hashCode()}", getDefaultSpeed())
    }

    fun saveTrackPitch(path: String?, ptc: Float) {
        if (path.isNullOrEmpty()) return
        sp.edit().putFloat("ptc_${path.hashCode()}", ptc).apply()
    }
    fun getSavedTrackPitch(path: String?): Float {
        if (path.isNullOrEmpty()) return 1.0f
        return sp.getFloat("ptc_${path.hashCode()}", 1.0f)
    }

    // ---- Extensions ----
    fun getDisabledExtensionsMap(): MutableSet<String> {
        val str = sp.getString("disabled_media_exts", "") ?: ""
        val set = mutableSetOf<String>()
        for (tok in str.split(",")) {
            val clean = tok.trim().lowercase()
            if (clean.isNotEmpty()) set.add(clean)
        }
        return set
    }
    fun saveDisabledExtensionsMap(set: Set<String>) {
        sp.edit().putString("disabled_media_exts", set.map { it.lowercase() }.sorted().joinToString(",")).apply()
        clearFolderScanCache()
    }
    fun getAllSupportedExtensions(): List<ExtensionSpec> {
        val out = mutableListOf<ExtensionSpec>()
        for (e in allAudioExtList) out.add(ExtensionSpec(e, "audio"))
        for (e in allVideoExtList) out.add(ExtensionSpec(e, "video"))
        return out
    }
    fun getMediaTypeByExt(fileName: String?): String? {
        if (fileName.isNullOrEmpty()) return null
        val dot = fileName.lastIndexOf('.')
        if (dot < 0 || dot == fileName.length - 1) return null
        val ext = fileName.substring(dot + 1).lowercase()
        if (getDisabledExtensionsMap().contains(ext)) return null
        if (audioExtSet.contains(ext)) return "audio"
        if (videoExtSet.contains(ext)) return "video"
        return null
    }

    // ---- Hidden Folders ----
    fun loadHiddenFoldersMap(): MutableSet<String> {
        val out = mutableSetOf<String>()
        val raw = sp.getString("hidden_folders_json", "") ?: ""
        if (raw.isNotEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val p = arr.optString(i, "")
                    if (p.isNotEmpty()) out.add(p)
                }
            } catch (_: Exception) {}
        }
        return out
    }
    fun saveHiddenFoldersMap(set: Set<String>) {
        val arr = JSONArray()
        for (p in set) arr.put(p)
        sp.edit().putString("hidden_folders_json", arr.toString()).apply()
    }

    // ---- Recent History & Playback Source ----
    fun loadRecentList(): MutableList<String> {
        val out = mutableListOf<String>()
        val raw = sp.getString("recent_tracks_json", "") ?: ""
        if (raw.isNotEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val p = arr.optString(i, "")
                    if (p.isNotEmpty() && File(p).exists() && !isPathPendingDelete(p)) {
                        out.add(p)
                    }
                }
            } catch (_: Exception) {}
        }
        return out
    }
    fun saveRecentList(list: List<String>) {
        val arr = JSONArray()
        for (p in list) arr.put(p)
        sp.edit().putString("recent_tracks_json", arr.toString()).apply()
    }
    fun addRecentTrack(path: String, srcType: String = "folder", srcFolder: String = "") {
        sp.edit()
            .putString("last_played_track", path)
            .putString("playback_source_type", srcType)
            .putString("playback_source_folder", srcFolder)
            .apply()
        if (!isSaveHistoryEnabled()) return
        val list = loadRecentList()
        list.remove(path)
        list.add(0, path)
        val lim = getRecentHistoryLimit()
        while (list.size > lim) list.removeAt(list.size - 1)
        saveRecentList(list)
    }
    fun removeRecentTrack(path: String) {
        val list = loadRecentList()
        list.remove(path)
        saveRecentList(list)
    }
    fun clearRecentHistory() {
        sp.edit().remove("recent_tracks_json").apply()
    }
    fun getLastPlayedTrack(): String? = sp.getString("last_played_track", null)
    fun getPlaybackSource(): Pair<String, String> {
        val t = sp.getString("playback_source_type", "folder") ?: "folder"
        val f = sp.getString("playback_source_folder", "") ?: ""
        return t to f
    }

    // ---- Favorites ----
    fun loadFavoritesList(): MutableList<String> {
        val out = mutableListOf<String>()
        val raw = sp.getString("favorites_json", "") ?: ""
        if (raw.isNotEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val p = arr.optString(i, "")
                    if (p.isNotEmpty() && File(p).exists() && !isPathPendingDelete(p)) {
                        out.add(p)
                    }
                }
            } catch (_: Exception) {}
        }
        return out
    }
    fun saveFavoritesList(list: List<String>) {
        val arr = JSONArray()
        for (p in list) arr.put(p)
        sp.edit().putString("favorites_json", arr.toString()).apply()
    }

    // ---- Playlists ----
    fun loadAllPlaylists(): MutableList<PlaylistData> {
        val out = mutableListOf<PlaylistData>()
        val raw = sp.getString("playlists_json", "") ?: ""
        if (raw.isNotEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name", "")
                    if (name.isEmpty()) continue
                    val files = mutableListOf<String>()
                    val fArr = obj.optJSONArray("files")
                    if (fArr != null) {
                        for (j in 0 until fArr.length()) {
                            val fp = fArr.optString(j, "")
                            if (fp.isNotEmpty() && File(fp).exists() && !isPathPendingDelete(fp)) {
                                files.add(fp)
                            }
                        }
                    }
                    out.add(PlaylistData(name, files))
                }
            } catch (_: Exception) {}
        }
        return out
    }
    fun saveAllPlaylists(list: List<PlaylistData>) {
        val arr = JSONArray()
        for (pl in list) {
            val obj = JSONObject()
            obj.put("name", pl.name)
            val fArr = JSONArray()
            for (fp in pl.files) fArr.put(fp)
            obj.put("files", fArr)
            arr.put(obj)
        }
        sp.edit().putString("playlists_json", arr.toString()).apply()
    }

    // ---- Pinned Items ----
    fun loadPinnedList(): MutableList<PinnedItem> {
        val out = mutableListOf<PinnedItem>()
        val raw = sp.getString("pinned_items_json", "") ?: ""
        if (raw.isNotEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val p = obj.optString("path", "")
                    if (p.isNotEmpty() && File(p).exists() && !isPathPendingDelete(p)) {
                        val isFld = obj.optBoolean("isFolder", File(p).isDirectory)
                        out.add(PinnedItem(p, File(p).name, isFld))
                    }
                }
            } catch (_: Exception) {}
        }
        return out
    }
    fun savePinnedList(list: List<PinnedItem>) {
        val arr = JSONArray()
        for (it in list) {
            val obj = JSONObject()
            obj.put("path", it.path)
            obj.put("isFolder", it.isFolder)
            arr.put(obj)
        }
        sp.edit().putString("pinned_items_json", arr.toString()).apply()
    }
    fun isItemPinned(path: String): Boolean = loadPinnedList().any { it.path == path }
    fun togglePinItem(path: String, isFolder: Boolean): Boolean {
        val list = loadPinnedList()
        val idx = list.indexOfFirst { it.path == path }
        return if (idx >= 0) {
            list.removeAt(idx)
            savePinnedList(list)
            false
        } else {
            list.add(0, PinnedItem(path, File(path).name, isFolder))
            savePinnedList(list)
            true
        }
    }

    // ---- Update path across all lists when renamed/moved ----
    fun updatePathAcrossStorage(oldPath: String, newPath: String, isFolder: Boolean) {
        fun remap(p: String): String {
            return if (p == oldPath) newPath
            else if (isFolder && p.startsWith("$oldPath/")) newPath + p.substring(oldPath.length)
            else p
        }
        saveRecentList(loadRecentList().map(::remap))
        saveFavoritesList(loadFavoritesList().map(::remap))
        val pls = loadAllPlaylists()
        for (pl in pls) {
            val mapped = pl.files.map(::remap)
            pl.files.clear()
            pl.files.addAll(mapped)
        }
        saveAllPlaylists(pls)
        val pins = loadPinnedList().map {
            val np = remap(it.path)
            PinnedItem(np, File(np).name, it.isFolder)
        }
        savePinnedList(pins)
        clearFolderScanCache()
    }

    // ---- Cache Auto-Cleanup ----
    fun getCacheAutoClearMode(): String = sp.getString("cache_auto_clear_mode", "never") ?: "never"
    fun saveCacheAutoClearMode(mode: String) { sp.edit().putString("cache_auto_clear_mode", mode).apply() }

    fun clearCacheNow(): Long {
        var freed = 0L
        try {
            val cacheDir = context.cacheDir
            cacheDir?.listFiles()?.forEach { f ->
                val nm = f.name
                if (nm == "pcm.raw" || nm.startsWith("gen_") || nm.startsWith("bgsound_") || nm.endsWith(".tmp")) {
                    freed += f.length()
                    f.delete()
                }
            }
        } catch (_: Exception) {}
        sp.edit().putLong("cache_last_cleared_ms", System.currentTimeMillis()).apply()
        return freed
    }

    fun runAutoCacheCleanup(trigger: String) {
        val mode = getCacheAutoClearMode()
        if (mode == "never") return
        if (mode == trigger) {
            clearCacheNow()
            return
        }
        val last = sp.getLong("cache_last_cleared_ms", 0L)
        val now = System.currentTimeMillis()
        val intervalMs = when (mode) {
            "1h" -> 3600_000L
            "24h" -> 24 * 3600_000L
            "2d" -> 48 * 3600_000L
            "7d" -> 7 * 24 * 3600_000L
            else -> return
        }
        if (now - last >= intervalMs) clearCacheNow()
    }

    // ---- Backup & Restore ----
    fun exportBackupData(): Boolean {
        return try {
            val obj = JSONObject()
            for ((k, v) in sp.all) {
                if (v != null) obj.put(k, v)
            }
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, "AdvanceMediaPlayer_Backup.json")
            outFile.writeText(obj.toString(2))
            Toast.makeText(context, "Backup exported to Downloads/AdvanceMediaPlayer_Backup.json", Toast.LENGTH_LONG).show()
            true
        } catch (e: Exception) {
            Toast.makeText(context, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    fun importBackupData(): Boolean {
        return try {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val inFile = File(dir, "AdvanceMediaPlayer_Backup.json")
            if (!inFile.exists()) {
                Toast.makeText(context, "Backup file not found in Downloads", Toast.LENGTH_SHORT).show()
                return false
            }
            val obj = JSONObject(inFile.readText())
            val ed = sp.edit()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                when (val v = obj.get(k)) {
                    is Boolean -> ed.putBoolean(k, v)
                    is Int -> ed.putInt(k, v)
                    is Long -> ed.putLong(k, v)
                    is Double -> ed.putFloat(k, v.toFloat())
                    is String -> ed.putString(k, v)
                }
            }
            ed.apply()
            clearFolderScanCache()
            Toast.makeText(context, "Backup imported successfully", Toast.LENGTH_SHORT).show()
            true
        } catch (e: Exception) {
            Toast.makeText(context, "Import failed: ${e.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    // ---- Device Media Folder Scanner (MediaStore + Fallback directory walk) ----
    fun scanAllDeviceMediaFolders(filterType: String = "all", forceRefresh: Boolean = false): List<MediaFolderItem> {
        val key = filterType.lowercase()
        if (!forceRefresh && cachedFolderScan.containsKey(key)) {
            return cachedFolderScan[key]!!.filter { !isPathPendingDelete(it.path) && File(it.path).exists() }
        }

        val folderMap = LinkedHashMap<String, MediaFolderItem>()
        val seenFiles = HashSet<String>()
        val ignoreSec = getIgnoreShortAudioSec()

        fun registerFile(path: String, size: Long, dateModSec: Long, durMs: Long) {
            if (seenFiles.contains(path) || isPathPendingDelete(path)) return
            val f = File(path)
            if (!f.exists() || !f.isFile) return
            val mType = getMediaTypeByExt(f.name) ?: return
            if (key == "audio" && mType != "audio") return
            if (key == "video" && mType != "video") return
            if (mType == "audio" && ignoreSec > 0 && durMs > 0 && durMs < ignoreSec * 1000L) return

            seenFiles.add(path)
            val parent = f.parent ?: return
            if (isPathPendingDelete(parent)) return
            val item = folderMap.getOrPut(parent) {
                MediaFolderItem(
                    name = File(parent).name.ifEmpty { parent },
                    path = parent,
                    count = 0,
                    latestTime = 0L,
                    totalSize = 0L
                )
            }
            item.count++
            item.totalSize += size
            if (dateModSec > item.latestTime) item.latestTime = dateModSec
        }

        val cr = context.contentResolver
        if (key == "all" || key == "audio") {
            try {
                val cols = arrayOf(
                    MediaStore.Audio.Media.DATA,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.DURATION
                )
                cr.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, null, null, null)?.use { c ->
                    val iData = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                    val iSize = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                    val iDate = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                    val iDur = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                    while (c.moveToNext()) {
                        val p = if (iData >= 0) c.getString(iData) else null
                        if (!p.isNullOrEmpty()) {
                            registerFile(
                                p,
                                if (iSize >= 0) c.getLong(iSize) else 0L,
                                if (iDate >= 0) c.getLong(iDate) else 0L,
                                if (iDur >= 0) c.getLong(iDur) else 0L
                            )
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        if (key == "all" || key == "video") {
            try {
                val cols = arrayOf(
                    MediaStore.Video.Media.DATA,
                    MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DATE_MODIFIED,
                    MediaStore.Video.Media.DURATION
                )
                cr.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cols, null, null, null)?.use { c ->
                    val iData = c.getColumnIndex(MediaStore.Video.Media.DATA)
                    val iSize = c.getColumnIndex(MediaStore.Video.Media.SIZE)
                    val iDate = c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                    val iDur = c.getColumnIndex(MediaStore.Video.Media.DURATION)
                    while (c.moveToNext()) {
                        val p = if (iData >= 0) c.getString(iData) else null
                        if (!p.isNullOrEmpty()) {
                            registerFile(
                                p,
                                if (iSize >= 0) c.getLong(iSize) else 0L,
                                if (iDate >= 0) c.getLong(iDate) else 0L,
                                if (iDur >= 0) c.getLong(iDur) else 0L
                            )
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        val rootsToCheck = listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
        )
        fun quickWalk(dir: File, depth: Int) {
            if (depth > 3 || !dir.exists() || !dir.isDirectory || dir.name.startsWith(".")) return
            val arr = dir.listFiles() ?: return
            for (f in arr) {
                if (f.isFile) {
                    registerFile(f.absolutePath, f.length(), f.lastModified() / 1000L, 0L)
                } else if (f.isDirectory && !f.name.startsWith(".") && f.name != "Android") {
                    quickWalk(f, depth + 1)
                }
            }
        }
        for (r in rootsToCheck) quickWalk(r, 0)

        val result = folderMap.values.toList()
        cachedFolderScan[key] = result
        return result
    }
}
