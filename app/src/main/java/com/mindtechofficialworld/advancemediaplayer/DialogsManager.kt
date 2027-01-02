package com.mindtechofficialworld.advancemediaplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

data class PendingDeleteItem(val path: String, val isFolder: Boolean)

class PendingDeleteBatch(
    val items: List<PendingDeleteItem>,
    val onRestored: () -> Unit
)

class DialogsManager(
    private val activity: Activity,
    private val config: ConfigManager,
    private val player: PlayerController
) {
    private val handler = Handler(Looper.getMainLooper())
    val activeChildDialogs = mutableListOf<android.app.Dialog>()

    var layoutUndoDeleteBar: View? = null
    var tvUndoDeleteMsg: TextView? = null
    var btnUndoDeleteAction: Button? = null

    private var pendingDeleteBatch: PendingDeleteBatch? = null
    private var pendingDeleteRunnable: Runnable? = null

    // Hooks to MainActivity
    var currentTabProvider: () -> String = { "home" }
    var currentPlaylistFilterProvider: () -> String = { "all" }
    var setCurrentPlaylistFilter: ((String) -> Unit)? = null
    var isFileInFavorites: (String) -> Boolean = { false }
    var updateFavoriteButtonUI: (() -> Unit)? = null
    var refreshCurrentActiveListView: (() -> Unit)? = null
    var refreshPlaylistTracksView: (() -> Unit)? = null
    var applyFolderSorting: ((String) -> Unit)? = null
    var applyFileSorting: ((String) -> Unit)? = null
    var applyFolderPickerSorting: ((String) -> Unit)? = null
    var refreshPickerView: (() -> Unit)? = null
    var startPlaylistPicker: ((String, Boolean) -> Unit)? = null
    var openDedicatedPlayer: ((TrackQueueItem, Boolean) -> Unit)? = null
    var closeDedicatedPlayer: ((Boolean) -> Unit)? = null
    var showEditorPlaceholder: (() -> Unit)? = null
    var onSaveOnlineBookmarkToDevice: ((BookmarkItem) -> Unit)? = null

    var isPlayingFromBookmarksProvider: () -> Boolean = { false }
    var activePlayingBookmarkProvider: () -> BookmarkItem? = { null }
    var activeBookmarkTypeProvider: () -> String = { "" }
    var clearActiveBookmarkState: (() -> Unit)? = null
    var onFolderTreePickerRequested: ((List<String>, Boolean, () -> Unit) -> Unit)? = null

    fun registerChildDialog(d: android.app.Dialog) {
        activeChildDialogs.add(d)
        d.setOnDismissListener { activeChildDialogs.remove(d) }
    }

    fun isAnyChildDialogShowing(): Boolean = activeChildDialogs.any { runCatching { it.isShowing }.getOrDefault(false) }

    fun getReadableFileSize(size: Long): String {
        if (size <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var s = size.toDouble()
        var idx = 0
        while (s >= 1024.0 && idx < units.lastIndex) {
            s /= 1024.0
            idx++
        }
        return if (idx == 0) "$size B" else String.format(Locale.US, "%.2f %s", s, units[idx])
    }

    fun scanMediaPaths(paths: List<String>) {
        if (paths.isEmpty()) return
        runCatching {
            MediaScannerConnection.scanFile(activity, paths.toTypedArray(), null, null)
        }
    }

    private fun deleteDirectoryRecursive(dir: File): Boolean {
        if (!dir.exists()) return true
        if (dir.isDirectory) {
            dir.listFiles()?.forEach { deleteDirectoryRecursive(it) }
        }
        return dir.delete()
    }

    // --- Delayed Delete with 5s Undo ---
    fun commitPendingDeleteNow() {
        pendingDeleteRunnable?.let { handler.removeCallbacks(it) }
        pendingDeleteRunnable = null
        layoutUndoDeleteBar?.visibility = View.GONE
        val batch = pendingDeleteBatch ?: return
        pendingDeleteBatch = null

        val pathsToScan = mutableListOf<String>()
        for (item in batch.items) {
            config.pendingDeletePaths.remove(item.path)
            val f = File(item.path)
            if (f.exists()) {
                if (item.isFolder) deleteDirectoryRecursive(f) else f.delete()
            }
            config.updatePathAcrossStorage(item.path, null, item.isFolder)
            pathsToScan.add(item.path)
        }
        config.clearFolderScanCache()
        scanMediaPaths(pathsToScan)
    }

    fun undoPendingDelete() {
        pendingDeleteRunnable?.let { handler.removeCallbacks(it) }
        pendingDeleteRunnable = null
        layoutUndoDeleteBar?.visibility = View.GONE
        val batch = pendingDeleteBatch ?: return
        pendingDeleteBatch = null
        for (item in batch.items) {
            config.pendingDeletePaths.remove(item.path)
        }
        config.clearFolderScanCache()
        batch.onRestored()
    }

    fun scheduleDelayedDelete(
        itemsToDelete: List<PendingDeleteItem>,
        onImmediateHide: () -> Unit,
        onRestoredCallback: () -> Unit
    ) {
        if (pendingDeleteBatch != null) commitPendingDeleteNow()
        for (item in itemsToDelete) {
            config.pendingDeletePaths[item.path] = true
        }
        config.clearFolderScanCache()
        pendingDeleteBatch = PendingDeleteBatch(itemsToDelete, onRestoredCallback)
        onImmediateHide()

        tvUndoDeleteMsg?.text = "Delete successful"
        layoutUndoDeleteBar?.visibility = View.VISIBLE
        val r = Runnable { commitPendingDeleteNow() }
        pendingDeleteRunnable = r
        handler.postDelayed(r, 5000L)
    }

    // --- Share ---
    fun shareSingleFile(filePath: String) {
        val f = File(filePath)
        if (!f.exists()) return
        runCatching {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", f)
            val mime = if (config.getMediaTypeByExt(f.name) == "video") "video/*" else "audio/*"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Share"))
        }
    }

    fun shareMultipleFiles(filePaths: List<String>) {
        if (filePaths.isEmpty()) return
        if (filePaths.size == 1) {
            shareSingleFile(filePaths[0])
            return
        }
        runCatching {
            val uris = ArrayList<Uri>()
            for (p in filePaths) {
                val f = File(p)
                if (f.exists()) {
                    uris.add(FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", f))
                }
            }
            if (uris.isEmpty()) return
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Share (${uris.size} files)"))
        }
    }

    fun shareFolderFiles(folderPath: String) {
        val dir = File(folderPath)
        if (!dir.exists() || !dir.isDirectory) return
        val files = dir.listFiles()?.filter { it.isFile }?.map { it.absolutePath } ?: emptyList()
        if (files.isEmpty()) return
        shareMultipleFiles(files)
    }

    // --- Confirm Delete, Rename, Details ---
    fun showConfirmDeleteDialog(messageText: String, onConfirm: () -> Unit) {
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Confirm Delete")
            .setMessage(messageText)
            .setPositiveButton("Yes") { _, _ -> onConfirm() }
            .setNegativeButton("No", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showRenameDialog(oldPath: String, isFolder: Boolean, onRenamed: (String) -> Unit) {
        val oldFile = File(oldPath)
        if (!oldFile.exists()) return
        val ext = if (!isFolder && oldFile.name.contains('.')) ".${oldFile.name.substringAfterLast('.')}" else ""
        val initialName = if (isFolder) oldFile.name else oldFile.nameWithoutExtension

        val et = EditText(activity).apply {
            setText(initialName)
            setSelection(initialName.length)
        }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Rename")
            .setView(et)
            .setPositiveButton("Rename") { _, _ ->
                val raw = et.text.toString().trim()
                if (raw.isEmpty()) return@setPositiveButton
                val newName = if (isFolder || ext.isEmpty() || raw.endsWith(ext, ignoreCase = true)) raw else "$raw$ext"
                val newFile = File(oldFile.parentFile, newName)
                if (newFile.exists()) {
                    player.safeSpeak("Name already exists")
                    return@setPositiveButton
                }
                if (oldFile.renameTo(newFile)) {
                    val newPath = newFile.absolutePath
                    config.updatePathAcrossStorage(oldPath, newPath, isFolder)
                    scanMediaPaths(listOf(oldPath, newPath))
                    if (player.currentSoundFilePath == oldPath) {
                        player.currentSoundFilePath = newPath
                        player.idSongName?.text = newFile.name
                        player.updateHomeMiniPlayerUI()
                    }
                    onRenamed(newPath)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showFileDetailsDialog(filePath: String) {
        val f = File(filePath)
        if (!f.exists()) return
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val rows = listOf(
            "Name: ${f.name}",
            "Size: ${getReadableFileSize(f.length())}",
            "Last modification: ${sdf.format(Date(f.lastModified()))}",
            "Location: ${f.absolutePath}"
        )
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
        }
        for (r in rows) {
            box.addView(TextView(activity).apply {
                text = r
                isFocusable = true
                setPadding(0, 8, 0, 8)
                textSize = 14f
            })
        }
        val scroll = ScrollView(activity).apply { addView(box) }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("File Details")
            .setView(scroll)
            .setPositiveButton("OK", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showFolderDetailsDialog(folderPath: String) {
        val dir = File(folderPath)
        if (!dir.exists() || !dir.isDirectory) return
        val files = dir.listFiles()?.filter { it.isFile } ?: emptyList()
        val totalSize = files.sumOf { it.length() }
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val rows = listOf(
            "Folder Name: ${dir.name}",
            "Total Files: ${files.size}",
            "Total Size: ${getReadableFileSize(totalSize)}",
            "Last modification: ${sdf.format(Date(dir.lastModified()))}",
            "Location: ${dir.absolutePath}"
        )
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
        }
        for (r in rows) {
            box.addView(TextView(activity).apply {
                text = r
                isFocusable = true
                setPadding(0, 8, 0, 8)
                textSize = 14f
            })
        }
        val scroll = ScrollView(activity).apply { addView(box) }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Folder Details")
            .setView(scroll)
            .setPositiveButton("OK", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    // --- Copy / Move ---
    private fun getUniqueDestFile(destDir: File, baseName: String): File {
        var target = File(destDir, baseName)
        if (!target.exists()) return target
        val dot = baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""
        var i = 1
        while (target.exists()) {
            target = File(destDir, "$stem ($i)$ext")
            i++
        }
        return target
    }

    private fun copySingleFileBuffered(src: File, dst: File): Boolean {
        return runCatching {
            FileInputStream(src).use { input ->
                FileOutputStream(dst).use { output ->
                    val buf = ByteArray(32768)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                    }
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun copyRecursive(src: File, dstDir: File): Boolean {
        if (src.isDirectory) {
            val subDst = getUniqueDestFile(dstDir, src.name)
            if (!subDst.mkdirs() && !subDst.exists()) return false
            src.listFiles()?.forEach { child ->
                if (!copyRecursive(child, subDst)) return false
            }
            return true
        } else {
            val target = getUniqueDestFile(dstDir, src.name)
            return copySingleFileBuffered(src, target)
        }
    }

    fun executeCopyOrMoveToFolder(sourcePaths: List<String>, destDirPath: String, isMove: Boolean, onDone: () -> Unit) {
        val destDir = File(destDirPath)
        if (!destDir.exists() || !destDir.isDirectory) return
        val toScan = mutableListOf<String>()
        for (srcPath in sourcePaths) {
            val src = File(srcPath)
            if (!src.exists()) continue
            val isFolder = src.isDirectory
            if (isFolder && (destDirPath == srcPath || destDirPath.startsWith("$srcPath/"))) continue
            if (isMove && src.parent == destDirPath) continue

            val target = getUniqueDestFile(destDir, src.name)
            var ok = false
            if (isMove) {
                if (src.absolutePath == target.absolutePath) continue
                ok = src.renameTo(target) && !src.exists() && target.exists()
                if (!ok) {
                    val copied = if (isFolder) copyRecursive(src, destDir) else (copySingleFileBuffered(src, target) && target.exists() && target.length() == src.length())
                    if (copied) {
                        var deleted = deleteDirectoryRecursive(src)
                        if (src.exists() && !isFolder) {
                            runCatching {
                                activity.contentResolver.delete(
                                    MediaStore.Files.getContentUri("external"),
                                    "${MediaStore.MediaColumns.DATA}=?",
                                    arrayOf(srcPath)
                                )
                            }
                            deleted = src.delete() || !src.exists()
                        }
                        ok = deleted && !src.exists()
                    }
                }
                if (ok) {
                    config.updatePathAcrossStorage(srcPath, target.absolutePath, isFolder)
                    if (player.currentSoundFilePath == srcPath) {
                        player.currentSoundFilePath = target.absolutePath
                        player.idSongName?.text = target.name
                        player.updateHomeMiniPlayerUI()
                    }
                }
            } else {
                ok = if (isFolder) copyRecursive(src, destDir) else copySingleFileBuffered(src, target)
            }
            if (ok) {
                toScan.add(srcPath)
                toScan.add(target.absolutePath)
            }
        }
        config.clearFolderScanCache()
        scanMediaPaths(toScan)
        onDone()
    }

    private fun openLocalFolderBrowserForCopyMove(sourcePaths: List<String>, isMove: Boolean, onDone: () -> Unit) {
        val rootPath = Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"
        var currentDir = File(rootPath)
        var sortMode = "a_to_z"
        var query = ""
        val displayedDirs = mutableListOf<File>()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(16, 16, 16, 16)
        }
        val tvHeading = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        val topRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnNavUp = Button(activity).apply { text = "Navigate up"; isAllCaps = false }
        val etSearch = EditText(activity).apply {
            hint = "Search folders..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSort = Button(activity).apply { text = "Sort By"; isAllCaps = false }
        topRow.addView(btnNavUp)
        topRow.addView(etSearch)
        topRow.addView(btnSort)

        val listView = ListView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val botRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCancel = Button(activity).apply {
            text = "Cancel"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnConfirm = Button(activity).apply {
            text = if (isMove) "Move here" else "Copy here"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        botRow.addView(btnCancel)
        botRow.addView(btnConfirm)

        root.addView(tvHeading)
        root.addView(topRow)
        root.addView(listView)
        root.addView(botRow)

        fun refresh() {
            val dirName = if (currentDir.absolutePath == rootPath) "Internal Storage" else currentDir.name
            tvHeading.text = "${if (isMove) "Move to..." else "Copy to..."} ($dirName)"
            var subDirs = currentDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()
            if (query.isNotEmpty()) {
                subDirs = subDirs.filter { it.name.lowercase().contains(query.lowercase()) }
            }
            subDirs = when (sortMode) {
                "z_to_a" -> subDirs.sortedByDescending { it.name.lowercase() }
                "newest" -> subDirs.sortedByDescending { it.lastModified() }
                "oldest" -> subDirs.sortedBy { it.lastModified() }
                else -> subDirs.sortedBy { it.name.lowercase() }
            }
            displayedDirs.clear()
            displayedDirs.addAll(subDirs)
            val labels = if (subDirs.isEmpty()) listOf("No subfolders") else subDirs.map { it.name }
            listView.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, labels)
        }

        val dlg = AlertDialog.Builder(activity).setView(root).create()
        registerChildDialog(dlg)

        btnNavUp.setOnClickListener {
            if (currentDir.absolutePath == rootPath) dlg.dismiss()
            else {
                currentDir = currentDir.parentFile ?: File(rootPath)
                refresh()
            }
        }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                query = s?.toString() ?: ""
                refresh()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        btnSort.setOnClickListener {
            val opts = listOf("A to Z" to "a_to_z", "Z to A" to "z_to_a", "Newest first" to "newest", "Oldest first" to "oldest")
            val labels = opts.map { (l, m) -> if (m == sortMode) "$l selected" else l }.toTypedArray()
            val sDlg = AlertDialog.Builder(activity)
                .setTitle("Sort By")
                .setItems(labels) { _, which ->
                    sortMode = opts[which].second
                    refresh()
                }
                .create()
            registerChildDialog(sDlg)
            sDlg.show()
        }
        listView.setOnItemClickListener { _, _, pos, _ ->
            if (pos in displayedDirs.indices) {
                currentDir = displayedDirs[pos]
                etSearch.setText("")
                query = ""
                refresh()
            }
        }
        btnCancel.setOnClickListener { dlg.dismiss() }
        btnConfirm.setOnClickListener {
            dlg.dismiss()
            executeCopyOrMoveToFolder(sourcePaths, currentDir.absolutePath, isMove, onDone)
        }

        refresh()
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    fun showCopyMovePickerDialog(sourcePaths: List<String>, isMove: Boolean, onDone: () -> Unit) {
        val dlg = AlertDialog.Builder(activity)
            .setTitle(if (isMove) "Move" else "Copy")
            .setItems(arrayOf("File Picker", "Local")) { _, which ->
                if (which == 0) {
                    onFolderTreePickerRequested?.invoke(sourcePaths, isMove, onDone)
                } else {
                    openLocalFolderBrowserForCopyMove(sourcePaths, isMove, onDone)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    // --- Context Menus ---
    fun showFolderLongPressDialog(folderPath: String, folderName: String, onRefresh: () -> Unit) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
        }
        val dlg = AlertDialog.Builder(activity)
            .setView(ScrollView(activity).apply { addView(box) })
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)

        fun addBtn(label: String, action: () -> Unit) {
            box.addView(Button(activity).apply {
                text = label
                isAllCaps = false
                setOnClickListener { dlg.dismiss(); action() }
            })
        }

        addBtn("Share") { shareFolderFiles(folderPath) }
        addBtn("Copy to") { showCopyMovePickerDialog(listOf(folderPath), false, onRefresh) }
        addBtn("Move to") { showCopyMovePickerDialog(listOf(folderPath), true, onRefresh) }
        addBtn("Rename") { showRenameDialog(folderPath, true) { onRefresh() } }
        addBtn("Folder Details") { showFolderDetailsDialog(folderPath) }
        addBtn(if (config.isItemPinned(folderPath)) "Remove from Home tab" else "Pin to Home tab") {
            config.togglePinItem(folderPath, true)
            onRefresh()
        }
        addBtn("Delete") {
            showConfirmDeleteDialog("Are you sure you want to delete \"$folderName\"?") {
                val playingInFolder = player.currentSoundFilePath?.startsWith("$folderPath/") == true
                scheduleDelayedDelete(
                    listOf(PendingDeleteItem(folderPath, true)),
                    onImmediateHide = {
                        if (playingInFolder) player.stopCurrentPlayback()
                        onRefresh()
                    },
                    onRestoredCallback = { onRefresh() }
                )
            }
        }
        dlg.show()
    }

    fun showFileLongPressDialog(filePath: String, contextMode: String, onRefresh: () -> Unit) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
        }
        val dlg = AlertDialog.Builder(activity)
            .setView(ScrollView(activity).apply { addView(box) })
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)

        fun addBtn(label: String, action: () -> Unit) {
            box.addView(Button(activity).apply {
                text = label
                isAllCaps = false
                setOnClickListener { dlg.dismiss(); action() }
            })
        }

        val f = File(filePath)
        val isDir = f.isDirectory
        if (contextMode == "recent") {
            addBtn("Remove from Recent History") {
                config.removeRecentTrack(filePath)
                onRefresh()
            }
        }
        if (!isDir && config.getMediaTypeByExt(f.name) == "video") {
            addBtn("Play from Start") {
                config.saveTrackPosition(filePath, 0)
                openDedicatedPlayer?.invoke(TrackQueueItem(f.name, filePath, contextMode), false)
            }
        }
        addBtn("Share") { shareSingleFile(filePath) }
        addBtn("Copy to") { showCopyMovePickerDialog(listOf(filePath), false, onRefresh) }
        addBtn("Move to") { showCopyMovePickerDialog(listOf(filePath), true, onRefresh) }
        addBtn("Rename") { showRenameDialog(filePath, isDir) { onRefresh() } }
        addBtn("Open with") { player.openFileWithExternalApp(filePath) }
        if (!isDir) {
            addBtn("Editor") { showEditorPlaceholder?.invoke() }
        }
        addBtn("File Details") { showFileDetailsDialog(filePath) }
        addBtn("Delete") {
            showConfirmDeleteDialog("Are you sure you want to delete \"${f.name}\"?") {
                val isPlayingTarget = player.currentSoundFilePath == filePath
                scheduleDelayedDelete(
                    listOf(PendingDeleteItem(filePath, isDir)),
                    onImmediateHide = {
                        if (isPlayingTarget) player.stopCurrentPlayback()
                        onRefresh()
                    },
                    onRestoredCallback = { onRefresh() }
                )
            }
        }
        val favs = config.loadFavoritesList()
        val isFav = favs.contains(filePath)
        addBtn(if (isFav) "Remove from favorites" else "Add to favorites") {
            if (isFav) favs.removeAll { it == filePath } else favs.add(0, filePath)
            config.saveFavoritesList(favs)
            updateFavoriteButtonUI?.invoke()
            onRefresh()
        }
        addBtn("Add to Playlist") { showAddToPlaylistDialog(listOf(filePath)) }
        addBtn(if (config.isItemPinned(filePath)) "Remove from Home tab" else "Pin to Home tab") {
            config.togglePinItem(filePath, false)
            onRefresh()
        }
        dlg.show()
    }

    // --- Sort, Speed/Pitch, Sleep Timer, More Options ---
    fun showSortDialog() {
        val tab = currentTabProvider()
        val isHomeAllFolders = tab == "home" && !player.isInsideFolderProvider() && config.isHomeShowAllFolders()
        val homeFilter = if (isHomeAllFolders) config.getHomeFoldersFilter() else ""
        val isFolderContext = ((tab == "audio" || tab == "video") && !player.isInsideFolderProvider()) ||
            (isHomeAllFolders && (homeFilter == "all_folders" || homeFilter == "audio_folders" || homeFilter == "video_folders"))
        val currentMode = if (isFolderContext) config.folderSortMode else config.fileSortMode
        val opts = listOf(
            "A to Z" to "a_to_z",
            "Z to A" to "z_to_a",
            "Newest first" to "newest",
            "Oldest first" to "oldest",
            "Largest size" to "largest",
            "Smallest size" to "smallest"
        )
        val labels = opts.map { (l, m) -> if (m == currentMode) "$l selected" else l }.toTypedArray()
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Sort By")
            .setItems(labels) { _, which ->
                val mode = opts[which].second
                when {
                    tab == "playlist_picker" -> {
                        applyFolderPickerSorting?.invoke(mode)
                        refreshPickerView?.invoke()
                    }
                    isFolderContext -> applyFolderSorting?.invoke(mode)
                    else -> applyFileSorting?.invoke(mode)
                }
            }
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showSpeedSelectorDialog() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 20, 30, 20)
        }
        val tvSpd = TextView(activity).apply {
            text = String.format(Locale.US, "Speed: %.2fx", player.playbackSpeed)
            textSize = 16f
        }
        val sbSpd = SeekBar(activity).apply {
            max = 275
            progress = ((player.playbackSpeed - 0.25f) * 100f).toInt().coerceIn(0, 275)
            contentDescription = "Speed slider"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = 0.25f + p / 100f
                    tvSpd.text = String.format(Locale.US, "Speed: %.2fx", v)
                    if (fromUser) player.applyPlaybackSpeed(v)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val tvPtc = TextView(activity).apply {
            text = String.format(Locale.US, "Pitch: %.2fx", player.playbackPitch)
            textSize = 16f
        }
        val sbPtc = SeekBar(activity).apply {
            max = 275
            progress = ((player.playbackPitch - 0.25f) * 100f).toInt().coerceIn(0, 275)
            contentDescription = "Pitch slider"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = 0.25f + p / 100f
                    tvPtc.text = String.format(Locale.US, "Pitch: %.2fx", v)
                    if (fromUser) {
                        player.playbackPitch = v
                        player.currentSoundFilePath?.let { config.saveTrackPitch(it, v) }
                        player.dsp.applyRateToActiveTarget()
                        player.updateSpeedAndPitchButtonText()
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        root.addView(tvSpd)
        root.addView(sbSpd)
        root.addView(tvPtc)
        root.addView(sbPtc)

        val spdPresets = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
        val spdBtns = mutableListOf<Button>()
        fun refreshSpdBtns() {
            spdPresets.forEachIndexed { i, spv ->
                val base = if (spv == 1.0f) "1.0x (Normal)" else "${spv}x"
                spdBtns[i].text = if (abs(player.playbackSpeed - spv) < 0.02f) "$base selected" else base
            }
        }
        root.addView(TextView(activity).apply { text = "Speed Presets"; setPadding(0, 14, 0, 6) })
        for (spv in spdPresets) {
            val b = Button(activity).apply {
                isAllCaps = false
                setOnClickListener {
                    player.applyPlaybackSpeed(spv)
                    sbSpd.progress = ((spv - 0.25f) * 100f).toInt().coerceIn(0, 275)
                    refreshSpdBtns()
                }
            }
            spdBtns.add(b)
            root.addView(b)
        }
        refreshSpdBtns()

        val ptcPresets = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
        val ptcBtns = mutableListOf<Button>()
        fun refreshPtcBtns() {
            ptcPresets.forEachIndexed { i, pv ->
                val base = if (pv == 1.0f) "1.0x (Normal Pitch)" else "${pv}x"
                ptcBtns[i].text = if (abs(player.playbackPitch - pv) < 0.02f) "$base selected" else base
            }
        }
        root.addView(TextView(activity).apply { text = "Pitch Presets"; setPadding(0, 14, 0, 6) })
        for (pv in ptcPresets) {
            val b = Button(activity).apply {
                isAllCaps = false
                setOnClickListener {
                    player.playbackPitch = pv
                    player.currentSoundFilePath?.let { config.saveTrackPitch(it, pv) }
                    player.dsp.applyRateToActiveTarget()
                    player.updateSpeedAndPitchButtonText()
                    sbPtc.progress = ((pv - 0.25f) * 100f).toInt().coerceIn(0, 275)
                    refreshPtcBtns()
                }
            }
            ptcBtns.add(b)
            root.addView(b)
        }
        refreshPtcBtns()

        val dlg = AlertDialog.Builder(activity)
            .setTitle("Playback Speed & Pitch")
            .setView(ScrollView(activity).apply { addView(root) })
            .setPositiveButton("OK", null)
            .setNegativeButton("Reset") { _, _ ->
                player.playbackPitch = 1.0f
                player.currentSoundFilePath?.let { config.saveTrackPitch(it, 1.0f) }
                player.applyPlaybackSpeed(1.0f)
            }
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showSleepTimerDialog() {
        val opts = listOf(
            "Off" to 0, "5 minutes" to 5, "10 minutes" to 10,
            "15 minutes" to 15, "30 minutes" to 30, "45 minutes" to 45, "60 minutes" to 60
        )
        val labels = opts.map { it.first }.toTypedArray()
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Sleep Timer (Current Track)")
            .setItems(labels) { _, which ->
                player.setCurrentTrackSleepTimer(opts[which].second)
            }
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showMoreOptionsDialog() {
        val curPath = player.currentSoundFilePath ?: return
        val isFromBm = isPlayingFromBookmarksProvider()
        val bmRef = activePlayingBookmarkProvider()
        val isAdvanceBm = isFromBm && bmRef != null && activeBookmarkTypeProvider() == "advance"

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
        }
        val dlg = AlertDialog.Builder(activity)
            .setView(ScrollView(activity).apply { addView(box) })
            .create()
        registerChildDialog(dlg)

        fun addBtn(label: String, action: () -> Unit) {
            box.addView(Button(activity).apply {
                text = label
                isAllCaps = false
                setOnClickListener { dlg.dismiss(); action() }
            })
        }

        addBtn(if (player.isBackgroundAllowedNow()) "Background Play: ON" else "Background Play: OFF") {
            player.togglePlayerBackgroundPlay()
        }
        addBtn("Playback Queue (${player.playbackQueueItems.size})") { showPlaybackQueueDialog() }
        addBtn("Add Note / Chapter") {
            showAddNoteDialog(curPath, player.currentPosition.toLong())
        }
        addBtn("View Notes / Chapters") {
            showNotesForTrackDialog(curPath, player.currentPosition.toLong()) { ms ->
                player.seekToPosition(ms.toInt())
            }
        }
        addBtn(if (player.isRepeatActivated) "Repeat: ON" else "Repeat: OFF") { player.toggleRepeatMode() }
        addBtn(if (player.isShuffleActivated) "Shuffle: ON" else "Shuffle: OFF") { player.toggleShuffleMode() }

        if (!isAdvanceBm) {
            addBtn("Add to Playlist") { showAddToPlaylistDialog(listOf(curPath)) }
            addBtn(if (config.isItemPinned(curPath)) "Remove from Home tab" else "Pin to Home tab") {
                config.togglePinItem(curPath, false)
            }
            addBtn("Open with") { player.openFileWithExternalApp(curPath) }
            addBtn("Edit") { showEditorPlaceholder?.invoke() }
            addBtn("Copy to") { showCopyMovePickerDialog(listOf(curPath), false) {} }
            addBtn("Move to") { showCopyMovePickerDialog(listOf(curPath), true) {} }
            addBtn("Rename") { showRenameDialog(curPath, false) {} }
            addBtn("Delete") {
                showConfirmDeleteDialog("Are you sure you want to delete \"${File(curPath).name}\"?") {
                    scheduleDelayedDelete(
                        listOf(PendingDeleteItem(curPath, false)),
                        onImmediateHide = {
                            if (player.playbackQueueItems.size > 1) player.playNextTrack()
                            else {
                                player.stopCurrentPlayback()
                                closeDedicatedPlayer?.invoke(false)
                            }
                        },
                        onRestoredCallback = { refreshCurrentActiveListView?.invoke() }
                    )
                }
            }
        } else {
            addBtn("Edit") { showEditorPlaceholder?.invoke() }
        }

        if (isFromBm && bmRef != null) {
            addBtn("Remove Bookmark") {
                config.removeBookmarkById(bmRef.id)
                clearActiveBookmarkState?.invoke()
                if (isAdvanceBm) {
                    player.stopCurrentPlayback()
                    closeDedicatedPlayer?.invoke(false)
                }
            }
            addBtn("Save to Device") { saveBookmarkFileToDevice(bmRef) }
        }

        addBtn("File Details") { showFileDetailsDialog(curPath) }
        addBtn("Share") { shareSingleFile(curPath) }
        val slp = player.currentTrackSleepMinutes
        addBtn(if (slp > 0) "Sleep Timer: $slp minutes" else "Sleep Timer: Off") { showSleepTimerDialog() }
        addBtn(if (player.isAutoPlayAllowedNow()) "Auto Play: ON" else "Auto Play: OFF") {
            val next = player.toggleSessionAutoPlay()
            player.safeSpeak(if (next) "Auto Play ON" else "Auto Play OFF")
        }

        dlg.show()
    }

    // --- Playlists & Filters ---
    fun promptCreatePlaylistName(onCreatedCallback: ((String) -> Unit)? = null) {
        val et = EditText(activity).apply { hint = "Enter playlist name..." }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Create Playlist")
            .setView(et)
            .setPositiveButton("Next") { _, _ ->
                val pName = et.text.toString().trim()
                if (pName.isEmpty()) return@setPositiveButton
                if (onCreatedCallback != null) onCreatedCallback(pName)
                else startPlaylistPicker?.invoke(pName, false)
            }
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showAddToPlaylistDialog(targetPaths: List<String>) {
        if (targetPaths.isEmpty()) return
        val playlists = config.loadAllPlaylists()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
        }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Add to Playlist")
            .setView(ScrollView(activity).apply { addView(box) })
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)

        box.addView(Button(activity).apply {
            text = "+ Create New Playlist"
            isAllCaps = false
            setOnClickListener {
                dlg.dismiss()
                promptCreatePlaylistName { newName ->
                    val all = config.loadAllPlaylists()
                    all.add(0, PlaylistData(newName, targetPaths.toMutableList()))
                    config.saveAllPlaylists(all)
                    player.safeSpeak("Added to $newName")
                }
            }
        })

        for (pl in playlists) {
            val allIn = targetPaths.all { pl.files.contains(it) }
            box.addView(Button(activity).apply {
                text = if (allIn) "${pl.name} (${pl.files.size} tracks) - Added" else "${pl.name} (${pl.files.size} tracks)"
                isAllCaps = false
                setOnClickListener {
                    dlg.dismiss()
                    if (allIn) {
                        pl.files.removeAll { targetPaths.contains(it) }
                        player.safeSpeak("Removed from ${pl.name}")
                    } else {
                        for (p in targetPaths) if (!pl.files.contains(p)) pl.files.add(p)
                        player.safeSpeak("Added to ${pl.name}")
                    }
                    config.saveAllPlaylists(playlists)
                    if (currentTabProvider() == "playlist_view") refreshPlaylistTracksView?.invoke()
                }
            })
        }
        dlg.show()
    }

    fun showSelectFilterDialog() {
        val cur = currentPlaylistFilterProvider()
        val opts = listOf("All" to "all", "Audio Only" to "audio", "Video Only" to "video")
        val labels = opts.map { (l, m) -> if (m == cur) "$l selected" else l }.toTypedArray()
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Select Filter")
            .setItems(labels) { _, which ->
                setCurrentPlaylistFilter?.invoke(opts[which].second)
                refreshPlaylistTracksView?.invoke()
            }
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showSingleSeekIntervalDialog(kind: String) {
        val isRewind = kind == "rewind"
        val (curVal, curUnit) = if (isRewind) config.getRewindConfig() else config.getForwardConfig()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 20, 30, 20)
        }
        val unitSpinner = Spinner(activity)
        unitSpinner.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("Seconds", "Minutes"))
        unitSpinner.setSelection(if (curUnit == "minutes") 1 else 0)

        val secPresets = listOf(5, 10, 15, 20, 25, 30, 45, 60)
        val minPresets = listOf(1, 2, 3, 5, 10, 15, 30, 60)
        val presetSpinner = Spinner(activity)
        val etCustom = EditText(activity).apply {
            hint = "Enter value"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(curVal.toString())
            visibility = View.GONE
        }

        fun updatePresets(isMin: Boolean) {
            val list = (if (isMin) minPresets else secPresets).map { it.toString() } + "Custom"
            presetSpinner.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, list)
            val idx = (if (isMin) minPresets else secPresets).indexOf(curVal)
            if (idx >= 0) {
                presetSpinner.setSelection(idx)
                etCustom.visibility = View.GONE
            } else {
                presetSpinner.setSelection(list.lastIndex)
                etCustom.visibility = View.VISIBLE
            }
        }
        updatePresets(curUnit == "minutes")

        unitSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                updatePresets(pos == 1)
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        presetSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val isCustom = presetSpinner.selectedItem?.toString() == "Custom"
                etCustom.visibility = if (isCustom) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }

        root.addView(unitSpinner)
        root.addView(presetSpinner)
        root.addView(etCustom)

        val dlg = AlertDialog.Builder(activity)
            .setTitle(if (isRewind) "Rewind Interval" else "Forward Interval")
            .setView(root)
            .setPositiveButton("Save") { _, _ ->
                val unit = if (unitSpinner.selectedItemPosition == 1) "minutes" else "seconds"
                val selStr = presetSpinner.selectedItem?.toString() ?: "10"
                val v = if (selStr == "Custom") (etCustom.text.toString().toIntOrNull() ?: 10) else (selStr.toIntOrNull() ?: 10)
                val finalV = v.coerceAtLeast(1)
                if (isRewind) config.saveRewindConfig(finalV, unit) else config.saveForwardConfig(finalV, unit)
                player.updateSeekButtonsLabels()
            }
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    // --- Bookmark Clip Trimming & Device Export ---
    fun clipMediaSegmentToFile(
        srcPath: String,
        dstPath: String,
        startMs: Long,
        endMs: Long,
        streamHeaders: Map<String, String>? = null
    ): Boolean {
        if (endMs <= startMs) return false
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            if (streamHeaders != null && srcPath.startsWith("http")) {
                extractor.setDataSource(srcPath, streamHeaders)
            } else {
                extractor.setDataSource(srcPath)
            }
            muxer = MediaMuxer(dstPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackIndexMap = mutableMapOf<Int, Int>()
            var maxBufSize = 256 * 1024
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/") || mime.startsWith("video/")) {
                    extractor.selectTrack(i)
                    trackIndexMap[i] = muxer.addTrack(fmt)
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxBufSize = maxOf(maxBufSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            }
            if (trackIndexMap.isEmpty()) return false
            muxer.start()
            extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buffer = ByteBuffer.allocate(maxBufSize)
            val info = MediaCodec.BufferInfo()
            val startUs = startMs * 1000L
            val endUs = endMs * 1000L
            while (true) {
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                val pts = extractor.sampleTime
                if (pts > endUs) break
                if (pts >= startUs) {
                    val trackIdx = extractor.sampleTrackIndex
                    val dstIdx = trackIndexMap[trackIdx]
                    if (dstIdx != null) {
                        info.offset = 0
                        info.size = sampleSize
                        info.presentationTimeUs = pts - startUs
                        info.flags = extractor.sampleFlags
                        muxer.writeSampleData(dstIdx, buffer, info)
                    }
                }
                extractor.advance()
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { muxer?.stop(); muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    fun createBookmarkTrimmedClip(
        srcPathOrUrl: String,
        baseName: String,
        startMs: Long,
        endMs: Long,
        isAudioOnly: Boolean,
        streamHeaders: Map<String, String>? = null
    ): String? {
        val dir = config.getBookmarksStorageDir()
        val ext = if (isAudioOnly) "m4a" else "mp4"
        val cleanName = baseName.replace(Regex("[^a-zA-Z0-9_\\- ]"), "_").trim().ifEmpty { "bookmark" }
        val dstFile = File(dir, "${cleanName}_${System.currentTimeMillis()}.$ext")
        if (clipMediaSegmentToFile(srcPathOrUrl, dstFile.absolutePath, startMs, endMs, streamHeaders)) {
            return dstFile.absolutePath
        }
        if (srcPathOrUrl.startsWith("http")) {
            val tmp = File(activity.cacheDir, "tmp_bm_${System.currentTimeMillis()}.mp4")
            val downloaded = runCatching {
                val conn = (URL(srcPathOrUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 20_000
                    streamHeaders?.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                conn.inputStream.use { inp ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(16384)
                        var total = 0L
                        var n: Int
                        while (inp.read(buf).also { n = it } != -1) {
                            total += n
                            if (total > 60L * 1024L * 1024L) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                tmp.exists() && tmp.length() > 1024
            }.getOrDefault(false)
            if (downloaded) {
                val ok = clipMediaSegmentToFile(tmp.absolutePath, dstFile.absolutePath, startMs, endMs, null)
                tmp.delete()
                if (ok) return dstFile.absolutePath
            }
            tmp.delete()
        }
        return null
    }

    fun createBookmarkMergedClip(
        segments: List<BookmarkSegment>,
        baseName: String,
        isAudioOnly: Boolean
    ): String? {
        if (segments.isEmpty()) return null
        if (segments.size == 1) {
            val s = segments[0]
            return createBookmarkTrimmedClip(s.filePath, baseName, s.startMs, s.endMs, isAudioOnly)
        }
        val dir = config.getBookmarksStorageDir()
        val ext = if (isAudioOnly) "m4a" else "mp4"
        val cleanName = baseName.replace(Regex("[^a-zA-Z0-9_\\- ]"), "_").trim().ifEmpty { "bookmark" }
        val distinctFiles = segments.map { it.filePath }.distinct()
        if (distinctFiles.size > 1) {
            val m4aFile = File(dir, "${cleanName}_${System.currentTimeMillis()}.m4a")
            return if (transcodeAudioSegmentsToM4a(segments, m4aFile)) m4aFile.absolutePath else null
        }
        val dstFile = File(dir, "${cleanName}_${System.currentTimeMillis()}.$ext")
        return runCatching {
            val firstEx = MediaExtractor().apply { setDataSource(segments[0].filePath) }
            val muxer = MediaMuxer(dstFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxAudioIdx = -1
            var muxVideoIdx = -1
            var maxBuf = 256 * 1024
            for (i in 0 until firstEx.trackCount) {
                val fmt = firstEx.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/") && muxAudioIdx == -1) {
                    muxAudioIdx = muxer.addTrack(fmt)
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxBuf = maxOf(maxBuf, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                } else if (!isAudioOnly && mime.startsWith("video/") && muxVideoIdx == -1) {
                    muxVideoIdx = muxer.addTrack(fmt)
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxBuf = maxOf(maxBuf, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                }
            }
            firstEx.release()
            if (muxAudioIdx == -1 && muxVideoIdx == -1) {
                muxer.release(); return null
            }
            muxer.start()
            val buf = ByteBuffer.allocate(maxBuf)
            val info = MediaCodec.BufferInfo()
            var timelineOffsetUs = 0L

            for (seg in segments) {
                if (!File(seg.filePath).exists() || seg.endMs <= seg.startMs) continue
                val ex = MediaExtractor().apply { setDataSource(seg.filePath) }
                val segMap = mutableMapOf<Int, Int>()
                for (i in 0 until ex.trackCount) {
                    val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/") && muxAudioIdx != -1 && !segMap.containsValue(muxAudioIdx)) {
                        ex.selectTrack(i); segMap[i] = muxAudioIdx
                    } else if (!isAudioOnly && mime.startsWith("video/") && muxVideoIdx != -1 && !segMap.containsValue(muxVideoIdx)) {
                        ex.selectTrack(i); segMap[i] = muxVideoIdx
                    }
                }
                if (segMap.isEmpty()) { ex.release(); continue }
                ex.seekTo(seg.startMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                var maxWrittenPtsUs = 0L
                val trackDone = mutableSetOf<Int>()
                while (trackDone.size < segMap.size) {
                    val sz = ex.readSampleData(buf, 0)
                    if (sz < 0) break
                    val tIdx = ex.sampleTrackIndex
                    val pts = ex.sampleTime
                    if (pts > seg.endMs * 1000L) {
                        trackDone.add(tIdx)
                        ex.advance()
                        continue
                    }
                    val mIdx = segMap[tIdx]
                    if (mIdx != null && pts >= seg.startMs * 1000L) {
                        val relPts = (pts - seg.startMs * 1000L).coerceAtLeast(0L)
                        info.offset = 0
                        info.size = sz
                        info.presentationTimeUs = timelineOffsetUs + relPts
                        info.flags = ex.sampleFlags
                        muxer.writeSampleData(mIdx, buf, info)
                        if (relPts > maxWrittenPtsUs) maxWrittenPtsUs = relPts
                    }
                    ex.advance()
                }
                timelineOffsetUs += maxWrittenPtsUs + 20_000L
                ex.release()
            }
            muxer.stop(); muxer.release()
            if (dstFile.exists() && dstFile.length() > 1024L) dstFile.absolutePath else null
        }.getOrNull()
    }

    private fun transcodeAudioSegmentsToM4a(segments: List<BookmarkSegment>, dstFile: File): Boolean {
        return runCatching {
            val targetSr = 44100
            val targetCh = 2
            val encFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, targetSr, targetCh).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            val muxer = MediaMuxer(dstFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxTrackIdx = -1
            var muxStarted = false
            val encInfo = MediaCodec.BufferInfo()
            var totalSamplesWritten = 0L

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) {
                    val inIdx = encoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        encoder.queueInputBuffer(inIdx, 0, 0, (totalSamplesWritten * 1_000_000L) / targetSr, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    }
                }
                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(encInfo, if (endOfStream) 10_000 else 0)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxStarted) {
                            muxTrackIdx = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxStarted = true
                        }
                    } else if (outIdx >= 0) {
                        val outBuf = encoder.getOutputBuffer(outIdx)
                        if (outBuf != null && encInfo.size > 0 && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxStarted) {
                            outBuf.position(encInfo.offset)
                            outBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxTrackIdx, outBuf, encInfo)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    } else {
                        break
                    }
                }
            }

            val pcmCarry = java.io.ByteArrayOutputStream()
            fun feedPcmBytes(bytes: ByteArray, len: Int) {
                pcmCarry.write(bytes, 0, len)
                var all = pcmCarry.toByteArray()
                var offset = 0
                val chunkSize = 4096
                while (offset + chunkSize <= all.size) {
                    val inIdx = encoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = encoder.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        inBuf.put(all, offset, chunkSize)
                        val ptsUs = (totalSamplesWritten * 1_000_000L) / targetSr
                        encoder.queueInputBuffer(inIdx, 0, chunkSize, ptsUs, 0)
                        totalSamplesWritten += (chunkSize / (2 * targetCh))
                        offset += chunkSize
                    }
                    drainEncoder(false)
                }
                pcmCarry.reset()
                if (offset < all.size) pcmCarry.write(all, offset, all.size - offset)
            }

            for (seg in segments) {
                if (!File(seg.filePath).exists() || seg.endMs <= seg.startMs) continue
                val ex = MediaExtractor().apply { setDataSource(seg.filePath) }
                var aTrack = -1
                var aFmt: MediaFormat? = null
                for (i in 0 until ex.trackCount) {
                    val fmt = ex.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) { aTrack = i; aFmt = fmt; break }
                }
                if (aTrack == -1 || aFmt == null) { ex.release(); continue }
                ex.selectTrack(aTrack)
                ex.seekTo(seg.startMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val mime = aFmt.getString(MediaFormat.KEY_MIME)!!
                val decoder = MediaCodec.createDecoderByType(mime).apply {
                    configure(aFmt, null, null, 0)
                    start()
                }
                var srcSr = if (aFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) aFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else targetSr
                var srcCh = if (aFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) aFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else targetCh
                val decInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)!!
                            val sz = ex.readSampleData(inBuf, 0)
                            val pts = ex.sampleTime
                            if (sz < 0 || pts > seg.endMs * 1000L) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(inIdx, 0, sz, pts, 0)
                                ex.advance()
                            }
                        }
                    }
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 10_000)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val nf = decoder.outputFormat
                        if (nf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcSr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) srcCh = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else if (outIdx >= 0) {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && decInfo.size > 0 && decInfo.presentationTimeUs >= seg.startMs * 1000L) {
                            val raw = ByteArray(decInfo.size)
                            outBuf.position(decInfo.offset)
                            outBuf.get(raw)
                            val converted = resamplePcm16(raw, srcSr, srcCh, targetSr, targetCh)
                            feedPcmBytes(converted, converted.size)
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                }
                decoder.stop(); decoder.release()
                ex.release()
            }
            val rem = pcmCarry.toByteArray()
            if (rem.isNotEmpty()) {
                val inIdx = encoder.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val inBuf = encoder.getInputBuffer(inIdx)!!
                    inBuf.clear(); inBuf.put(rem)
                    encoder.queueInputBuffer(inIdx, 0, rem.size, (totalSamplesWritten * 1_000_000L) / targetSr, 0)
                    totalSamplesWritten += (rem.size / (2 * targetCh))
                }
            }
            drainEncoder(true)
            encoder.stop(); encoder.release()
            if (muxStarted) { muxer.stop(); muxer.release() } else muxer.release()
            dstFile.exists() && dstFile.length() > 1024L
        }.getOrDefault(false)
    }

    private fun resamplePcm16(src: ByteArray, srcSr: Int, srcCh: Int, dstSr: Int, dstCh: Int): ByteArray {
        val srcFrames = src.size / (2 * srcCh.coerceAtLeast(1))
        if (srcFrames <= 0) return ByteArray(0)
        if (srcSr == dstSr && srcCh == dstCh) return src
        val dstFrames = ((srcFrames.toLong() * dstSr) / srcSr.coerceAtLeast(8000)).toInt().coerceAtLeast(1)
        val out = ByteArray(dstFrames * 2 * dstCh)
        for (i in 0 until dstFrames) {
            val srcPos = (i.toDouble() * srcFrames) / dstFrames
            val idx = srcPos.toInt().coerceIn(0, srcFrames - 1)
            val base = idx * 2 * srcCh
            val l = ((src[base + 1].toInt() shl 8) or (src[base].toInt() and 0xFF)).toShort()
            val r = if (srcCh >= 2 && base + 3 < src.size) {
                ((src[base + 3].toInt() shl 8) or (src[base + 2].toInt() and 0xFF)).toShort()
            } else l
            val outBase = i * 4
            out[outBase] = (l.toInt() and 0xFF).toByte()
            out[outBase + 1] = ((l.toInt() shr 8) and 0xFF).toByte()
            out[outBase + 2] = (r.toInt() and 0xFF).toByte()
            out[outBase + 3] = ((r.toInt() shr 8) and 0xFF).toByte()
        }
        return out
    }

    fun saveBookmarkFileToDevice(bm: BookmarkItem) {
        if (bm.filePath.startsWith("http") && bm.clipPath.isEmpty()) {
            onSaveOnlineBookmarkToDevice?.invoke(bm)
            return
        }
        val dstDir = config.getDefaultBookmarkSaveDir()
        Thread {
            val src = if (bm.clipPath.isNotEmpty() && File(bm.clipPath).exists()) File(bm.clipPath) else File(bm.filePath)
            if (!src.exists()) {
                handler.post { player.safeSpeak("Source file not found") }
                return@Thread
            }
            val dst = getUniqueDestFile(dstDir, src.name)
            val ok = if (bm.clipPath.isEmpty() && bm.endMs > bm.startMs + 200L) {
                clipMediaSegmentToFile(src.absolutePath, dst.absolutePath, bm.startMs, bm.endMs, null)
            } else {
                copySingleFileBuffered(src, dst)
            }
            handler.post {
                if (ok) {
                    scanMediaPaths(listOf(dst.absolutePath))
                    player.safeSpeak("Saved to Download/AdvanceMediaPlayer")
                } else {
                    player.safeSpeak("Save failed")
                }
            }
        }.start()
    }

    fun shareInstalledApk() {
        runCatching {
            val appInfo = activity.packageManager.getApplicationInfo(activity.packageName, 0)
            val apkSrc = File(appInfo.sourceDir)
            @Suppress("DEPRECATION")
            val verName = runCatching { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName }.getOrNull()?.takeIf { it.isNotBlank() } ?: "release"
            val shareDir = File(activity.cacheDir, "shared_apk").apply { mkdirs() }
            val outApk = File(shareDir, "AdvanceMediaPlayer-v$verName.apk")
            if (!outApk.exists() || outApk.length() != apkSrc.length()) {
                apkSrc.copyTo(outApk, overwrite = true)
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", outApk)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Advance Media Player")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Share App"))
        }.onFailure {
            player.safeSpeak("Unable to share app")
        }
    }

    fun showAddNoteDialog(filePath: String?, atMs: Long, onSaved: (() -> Unit)? = null) {
        if (filePath.isNullOrBlank()) {
            player.safeSpeak("No active media")
            return
        }
        val safeMs = atMs.coerceAtLeast(0L)
        val timeLabel = player.formatTime(safeMs.toInt())
        val input = EditText(activity).apply {
            hint = "Enter note or chapter title"
            setSingleLine(false)
            maxLines = 3
        }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Add Note at $timeLabel")
            .setView(input)
            .setPositiveButton("Save Note") { _, _ ->
                val txt = input.text?.toString()?.trim()?.replace("|::|", " ")?.ifEmpty { "Note at $timeLabel" }
                    ?: "Note at $timeLabel"
                config.addTimestampNote(txt, filePath, safeMs)
                player.safeSpeak("Note saved at $timeLabel")
                onSaved?.invoke()
            }
            .setNegativeButton("Cancel", null)
            .create()
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showNotesForTrackDialog(filePath: String?, curPosMs: Long, onJumpToMs: (Long) -> Unit) {
        if (filePath.isNullOrBlank()) {
            player.safeSpeak("No active media")
            return
        }
        val d = activity.resources.displayMetrics.density
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
        }
        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        lateinit var dlg: android.app.Dialog
        val btnClose = Button(activity).apply {
            text = "Close"; isAllCaps = false; textSize = 12f
            setOnClickListener { dlg.dismiss() }
        }
        val tvTitle = TextView(activity).apply {
            text = "Notes & Chapters"
            setTextColor(Color.WHITE); textSize = 16f
            setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnAddNow = Button(activity).apply {
            text = "Add Note"; isAllCaps = false; textSize = 12f
        }
        topRow.addView(btnClose); topRow.addView(tvTitle); topRow.addView(btnAddNow)
        root.addView(topRow)

        val listView = ListView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            dividerHeight = 2
        }
        val emptyTv = TextView(activity).apply {
            text = "No notes saved for this track yet."
            setTextColor(Color.LTGRAY); textSize = 15f
            gravity = android.view.Gravity.CENTER
            setPadding(16, 40, 16, 40)
            visibility = View.GONE
        }
        root.addView(emptyTv)
        root.addView(listView)

        val notesList = mutableListOf<BookmarkItem>()
        lateinit var adapter: android.widget.BaseAdapter
        fun reloadNotes() {
            notesList.clear()
            notesList.addAll(config.getNotesForFile(filePath))
            tvTitle.text = "Notes (${notesList.size})"
            emptyTv.visibility = if (notesList.isEmpty()) View.VISIBLE else View.GONE
            listView.visibility = if (notesList.isEmpty()) View.GONE else View.VISIBLE
            adapter.notifyDataSetChanged()
        }

        adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = notesList.size
            override fun getItem(p: Int) = notesList[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                val note = notesList[p]
                val tStr = player.formatTime(note.startMs.toInt())
                val row = (cv as? LinearLayout) ?: LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding((8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt())
                    setBackgroundColor(Color.parseColor("#181A20"))
                    val tv = TextView(activity).apply {
                        id = android.R.id.text1
                        setTextColor(Color.WHITE)
                        textSize = 15f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val optBtn = Button(activity).apply {
                        id = android.R.id.button1
                        text = "Options"; isAllCaps = false; textSize = 11f
                        minWidth = 0; minimumWidth = 0
                        isFocusable = false
                    }
                    addView(tv); addView(optBtn)
                }
                row.findViewById<TextView>(android.R.id.text1).text = "[$tStr] ${note.name}"
                row.findViewById<Button>(android.R.id.button1).setOnClickListener {
                    val acts = arrayOf("Jump to $tStr", "Edit Note", "Remove Note")
                    val actDlg = AlertDialog.Builder(activity)
                        .setTitle(note.name)
                        .setItems(acts) { _, which ->
                            when (which) {
                                0 -> { onJumpToMs(note.startMs); dlg.dismiss() }
                                1 -> {
                                    val et = EditText(activity).apply { setText(note.name) }
                                    val edDlg = AlertDialog.Builder(activity)
                                        .setTitle("Edit Note ($tStr)")
                                        .setView(et)
                                        .setPositiveButton("Save") { _, _ ->
                                            val nv = et.text?.toString()?.trim()?.replace("|::|", " ")
                                            if (!nv.isNullOrEmpty()) {
                                                config.updateBookmarkNote(note.id, nv)
                                                reloadNotes()
                                            }
                                        }
                                        .setNegativeButton("Cancel", null)
                                        .create()
                                    registerChildDialog(edDlg)
                                    edDlg.show()
                                }
                                2 -> {
                                    config.removeBookmarkById(note.id)
                                    reloadNotes()
                                }
                            }
                        }.create()
                    registerChildDialog(actDlg)
                    actDlg.show()
                }
                return row
            }
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, pos, _ ->
            if (pos in notesList.indices) {
                onJumpToMs(notesList[pos].startMs)
                dlg.dismiss()
            }
        }
        btnAddNow.setOnClickListener {
            showAddNoteDialog(filePath, curPosMs) { reloadNotes() }
        }
        reloadNotes()
        dlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        registerChildDialog(dlg)
        dlg.show()
    }

    fun showPlaybackQueueDialog() {
        player.ensurePlaybackQueueLoaded()
        val d = activity.resources.displayMetrics.density
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
        }
        lateinit var dlg: android.app.Dialog
        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val btnClose = Button(activity).apply {
            text = "Navigate up"; isAllCaps = false; textSize = 12f
            setOnClickListener { config.playClickSound(it); dlg.dismiss() }
        }
        val tvTitle = TextView(activity).apply {
            text = "Playback Queue (${player.playbackQueueItems.size})"
            setTextColor(Color.WHITE); textSize = 16f
            setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnAddFolder = Button(activity).apply {
            text = "Add from Folder"; isAllCaps = false; textSize = 12f
        }
        topRow.addView(btnClose); topRow.addView(tvTitle); topRow.addView(btnAddFolder)
        root.addView(topRow)

        val listView = ListView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            dividerHeight = 2
        }
        root.addView(listView)

        lateinit var adapter: android.widget.BaseAdapter
        fun syncQueueUi() {
            player.rebuildPlaybackQueueCache(player.cachedQueueFolderPath)
            tvTitle.text = "Playback Queue (${player.playbackQueueItems.size})"
            adapter.notifyDataSetChanged()
        }

        fun showQueueItemActions(idx: Int) {
            if (idx !in player.playbackQueueItems.indices) return
            val qItem = player.playbackQueueItems[idx]
            val opts = mutableListOf("Play Now")
            if (idx > 0) opts.add("Move Up")
            if (idx < player.playbackQueueItems.lastIndex) opts.add("Move Down")
            if (idx > 0) opts.add("Move to Top")
            if (idx < player.playbackQueueItems.lastIndex) opts.add("Move to Bottom")
            opts.add("Remove from Queue")
            val actDlg = AlertDialog.Builder(activity)
                .setTitle(qItem.displayName)
                .setItems(opts.toTypedArray()) { _, which ->
                    config.playClickSound()
                    val chosen = opts[which]
                    val curPath = player.currentSoundFilePath
                    when (chosen) {
                        "Play Now" -> {
                            player.playSound(qItem.filePath, null)
                            syncQueueUi()
                            dlg.dismiss()
                        }
                        "Move Up" -> if (idx > 0) {
                            val item = player.playbackQueueItems.removeAt(idx)
                            player.playbackQueueItems.add(idx - 1, item)
                            if (curPath != null) player.currentSoundIndex = player.playbackQueueItems.indexOfFirst { it.filePath == curPath }
                            syncQueueUi()
                        }
                        "Move Down" -> if (idx < player.playbackQueueItems.lastIndex) {
                            val item = player.playbackQueueItems.removeAt(idx)
                            player.playbackQueueItems.add(idx + 1, item)
                            if (curPath != null) player.currentSoundIndex = player.playbackQueueItems.indexOfFirst { it.filePath == curPath }
                            syncQueueUi()
                        }
                        "Move to Top" -> if (idx > 0) {
                            val item = player.playbackQueueItems.removeAt(idx)
                            player.playbackQueueItems.add(0, item)
                            if (curPath != null) player.currentSoundIndex = player.playbackQueueItems.indexOfFirst { it.filePath == curPath }
                            syncQueueUi()
                        }
                        "Move to Bottom" -> if (idx < player.playbackQueueItems.lastIndex) {
                            val item = player.playbackQueueItems.removeAt(idx)
                            player.playbackQueueItems.add(item)
                            if (curPath != null) player.currentSoundIndex = player.playbackQueueItems.indexOfFirst { it.filePath == curPath }
                            syncQueueUi()
                        }
                        "Remove from Queue" -> {
                            player.playbackQueueItems.removeAt(idx)
                            if (curPath != null) player.currentSoundIndex = player.playbackQueueItems.indexOfFirst { it.filePath == curPath }
                            syncQueueUi()
                        }
                    }
                }.create()
            registerChildDialog(actDlg)
            actDlg.show()
        }

        adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = player.playbackQueueItems.size
            override fun getItem(p: Int) = player.playbackQueueItems[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                val item = player.playbackQueueItems[p]
                val isPlayingThis = item.filePath == player.currentSoundFilePath
                val row = (cv as? LinearLayout) ?: LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding((8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt())
                    setBackgroundColor(Color.parseColor("#181A20"))
                    val tv = TextView(activity).apply {
                        id = android.R.id.text1
                        setTextColor(Color.WHITE)
                        textSize = 14f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val btnAct = Button(activity).apply {
                        id = android.R.id.button1
                        text = "Move / Actions"; isAllCaps = false; textSize = 11f
                        minWidth = 0; minimumWidth = 0
                        isFocusable = false
                    }
                    addView(tv); addView(btnAct)
                }
                val prefix = if (isPlayingThis) "[Playing] " else "${p + 1}. "
                row.findViewById<TextView>(android.R.id.text1).apply {
                    text = "$prefix${item.displayName}"
                    setTextColor(if (isPlayingThis) Color.parseColor("#80CBC4") else Color.WHITE)
                }
                row.findViewById<Button>(android.R.id.button1).setOnClickListener {
                    config.playClickSound(it)
                    showQueueItemActions(p)
                }
                return row
            }
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, view, pos, _ ->
            config.playClickSound(view)
            if (pos in player.playbackQueueItems.indices) {
                player.playSound(player.playbackQueueItems[pos].filePath, null)
                syncQueueUi()
                dlg.dismiss()
            }
        }
        listView.setOnItemLongClickListener { _, _, pos, _ ->
            showQueueItemActions(pos)
            true
        }

        btnAddFolder.setOnClickListener {
            config.playClickSound(it)
            val mediaFilter = when {
                player.isCurrentTrackVideo -> "video"
                player.currentSoundFilePath != null -> "audio"
                else -> "all"
            }
            val hidden = config.loadHiddenFoldersMap()
            val folders = config.scanAllDeviceMediaFolders(mediaFilter, false)
                .filter { !hidden.contains(it.path) && !config.isPathPendingDelete(it.path) }
            if (folders.isEmpty()) {
                player.safeSpeak(if (mediaFilter == "video") "No video folders found" else "No folders found")
                return@setOnClickListener
            }
            val fLabels = folders.map { "${it.name} (${it.count})" }.toTypedArray()
            val pickerTitle = when (mediaFilter) {
                "video" -> "Select Video Folder"
                "audio" -> "Select Audio Folder"
                else -> "Select Folder"
            }
            val fDlg = AlertDialog.Builder(activity)
                .setTitle(pickerTitle)
                .setItems(fLabels) { _, fi ->
                    config.playClickSound()
                    val chosenFld = folders[fi]
                    val tracks = player.scanFolderMedia(chosenFld.path).filter { tr ->
                        mediaFilter == "all" || config.getMediaTypeByExt(tr.displayName) == mediaFilter
                    }.sortedBy { it.displayName.lowercase() }
                    if (tracks.isEmpty()) {
                        player.safeSpeak("No matching files in folder")
                        return@setItems
                    }
                    val selectedPaths = linkedSetOf<String>()
                    val tRoot = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(Color.BLACK)
                        setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
                    }
                    lateinit var tDlg: android.app.Dialog
                    val tTop = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                    }
                    tTop.addView(Button(activity).apply {
                        text = "Navigate up"; isAllCaps = false; textSize = 12f
                        setOnClickListener { config.playClickSound(it); tDlg.dismiss() }
                    })
                    tTop.addView(TextView(activity).apply {
                        text = "${chosenFld.name} (${tracks.size})"
                        setTextColor(Color.WHITE); textSize = 15f; setPadding(12, 0, 12, 0)
                        isSingleLine = true
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    tRoot.addView(tTop)

                    val btnSelAll = Button(activity).apply {
                        text = "Select All"; isAllCaps = false; textSize = 13f
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            setMargins(0, (6 * d).toInt(), 0, (4 * d).toInt())
                        }
                    }
                    tRoot.addView(btnSelAll)

                    val tList = ListView(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                        dividerHeight = 2
                    }
                    tRoot.addView(tList)

                    val tBot = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(0, (8 * d).toInt(), 0, 0)
                    }
                    val tvSelCount = TextView(activity).apply {
                        text = "Selected: 0"
                        setTextColor(Color.WHITE); textSize = 14f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val btnAddSel = Button(activity).apply {
                        text = "Add (0)"; isAllCaps = false; textSize = 13f
                    }
                    tBot.addView(tvSelCount); tBot.addView(btnAddSel)
                    tRoot.addView(tBot)

                    lateinit var tAdp: android.widget.BaseAdapter
                    fun refreshPickerState() {
                        val allSelected = tracks.isNotEmpty() && selectedPaths.size == tracks.size
                        btnSelAll.text = if (allSelected) "Deselect All" else "Select All"
                        tvSelCount.text = "Selected: ${selectedPaths.size}"
                        btnAddSel.text = "Add (${selectedPaths.size})"
                        tAdp.notifyDataSetChanged()
                    }
                    btnSelAll.setOnClickListener {
                        config.playClickSound(it)
                        if (selectedPaths.size == tracks.size) {
                            selectedPaths.clear()
                        } else {
                            selectedPaths.clear()
                            tracks.forEach { tr -> selectedPaths.add(tr.filePath) }
                        }
                        refreshPickerState()
                    }
                    btnAddSel.setOnClickListener {
                        config.playClickSound(it)
                        if (selectedPaths.isEmpty()) {
                            player.safeSpeak("Please select at least one file")
                            return@setOnClickListener
                        }
                        var added = 0
                        for (tr in tracks) {
                            if (selectedPaths.contains(tr.filePath) && player.playbackQueueItems.none { q -> q.filePath == tr.filePath }) {
                                player.playbackQueueItems.add(tr)
                                added++
                            }
                        }
                        syncQueueUi()
                        player.safeSpeak("Added $added tracks to queue")
                        tDlg.dismiss()
                    }

                    tAdp = object : android.widget.BaseAdapter() {
                        override fun getCount() = tracks.size
                        override fun getItem(p: Int) = tracks[p]
                        override fun getItemId(p: Int) = p.toLong()
                        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                            val tr = tracks[p]
                            val isSel = selectedPaths.contains(tr.filePath)
                            val inQ = player.playbackQueueItems.any { it.filePath == tr.filePath }
                            val prefix = buildString {
                                if (isSel) append("[Selected] ")
                                if (inQ) append("[In Queue] ")
                            }
                            return (cv as? TextView ?: TextView(activity).apply {
                                textSize = 14f; setPadding(14, 18, 14, 18)
                            }).apply {
                                text = "$prefix${tr.displayName}"
                                setTextColor(if (isSel) Color.parseColor("#80CBC4") else Color.WHITE)
                            }
                        }
                    }
                    tList.adapter = tAdp
                    tList.setOnItemClickListener { _, view, ti, _ ->
                        config.playClickSound(view)
                        val tr = tracks[ti]
                        if (selectedPaths.contains(tr.filePath)) selectedPaths.remove(tr.filePath)
                        else selectedPaths.add(tr.filePath)
                        refreshPickerState()
                    }
                    refreshPickerState()
                    tDlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
                        setContentView(tRoot, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                    registerChildDialog(tDlg)
                    tDlg.show()
                }.create()
            registerChildDialog(fDlg)
            fDlg.show()
        }

        dlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        registerChildDialog(dlg)
        dlg.show()
    }
}
