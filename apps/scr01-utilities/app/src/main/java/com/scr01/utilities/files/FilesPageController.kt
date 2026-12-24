package com.scr01.utilities.files

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.text.InputType
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.scr01.utilities.R
import com.scr01.utilities.databinding.PageFilesBinding
import com.scr01.utilities.hardware.HardwareParsers
import com.scr01.utilities.root.FileStatParcel
import com.scr01.utilities.root.PathSafetyGuard
import com.scr01.utilities.ui.OneUiInputBuilder
import kotlinx.coroutines.launch

class FilesPageController(
    private val context: Context,
    private val binding: PageFilesBinding,
    private val scope: LifecycleCoroutineScope
) {
    private enum class SortMode { NAME, SIZE, DATE }

    private val engine = RootFileEngine()
    private var currentPath = "/sdcard"
    private var allEntries = emptyList<FileStatParcel>()
    private val selected = linkedSetOf<String>()
    private var clipboardPaths = emptyList<String>()
    private var clipboardIsMove = false
    private var sortMode = SortMode.NAME

    private val adapter = FileAdapter(
        onClick = { entry ->
            if (selected.isNotEmpty()) toggleSelection(entry.path)
            else if (entry.isDir) navigate(entry.path)
            else showEntryMenu(entry)
        },
        onLongClick = { entry -> toggleSelection(entry.path) },
        onMenuClick = { entry -> showEntryMenu(entry) }
    )

    init {
        binding.rvFiles.layoutManager = LinearLayoutManager(context)
        binding.rvFiles.adapter = adapter

        binding.chipSdcard.setOnClickListener { navigate("/sdcard") }
        binding.chipDownload.setOnClickListener { navigate("/sdcard/Download") }
        binding.chipAdb.setOnClickListener { navigate("/data/adb") }
        binding.chipModules.setOnClickListener { navigate("/data/adb/modules") }
        binding.chipRoot.setOnClickListener { navigate("/") }

        binding.btnFilesUp.setOnClickListener {
            if (currentPath != "/") {
                val parent = currentPath.substringBeforeLast('/').ifEmpty { "/" }
                navigate(parent)
            }
        }
        binding.btnFilesSort.setOnClickListener { showSortDialog() }
        binding.btnFilesAdd.setOnClickListener { showCreateMenu() }

        binding.etFilesFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { applyFilter() }
        })

        binding.btnActCopy.setOnClickListener {
            clipboardPaths = selected.toList()
            clipboardIsMove = false
            selected.clear()
            Toast.makeText(context, context.getString(R.string.files_clipboard_copy, clipboardPaths.size), Toast.LENGTH_SHORT).show()
            updateActionBar()
            applyFilter()
        }
        binding.btnActMove.setOnClickListener {
            clipboardPaths = selected.toList()
            clipboardIsMove = true
            selected.clear()
            Toast.makeText(context, context.getString(R.string.files_clipboard_move, clipboardPaths.size), Toast.LENGTH_SHORT).show()
            updateActionBar()
            applyFilter()
        }
        binding.btnActZip.setOnClickListener { promptCompress(selected.toList()) }
        binding.btnActDelete.setOnClickListener { promptDelete(selected.toList()) }
        binding.btnActPaste.setOnClickListener { performPaste() }
        binding.btnActClear.setOnClickListener {
            selected.clear()
            clipboardPaths = emptyList()
            updateActionBar()
            applyFilter()
        }
    }

    fun refresh() {
        updateStorageCard()
        navigate(currentPath)
    }

    private fun updateStorageCard() {
        val avail = PathSafetyGuard.getDataAvailableBytes()
        val total = PathSafetyGuard.getDataTotalBytes()
        val pct = if (total > 0L) (((total - avail) * 100.0) / total).toInt().coerceIn(0, 100) else 0
        binding.tvFilesStorage.text = context.getString(
            R.string.files_storage_fmt,
            HardwareParsers.formatBytes(avail),
            HardwareParsers.formatBytes(total)
        )
        binding.pbFilesStorage.progress = pct
    }

    private fun showSortDialog() {
        val opts = arrayOf(
            context.getString(R.string.files_sort_name),
            context.getString(R.string.files_sort_size),
            context.getString(R.string.files_sort_date)
        )
        AlertDialog.Builder(context)
            .setTitle(R.string.files_sort_title)
            .setSingleChoiceItems(opts, sortMode.ordinal) { dlg, which ->
                sortMode = SortMode.values().getOrElse(which) { SortMode.NAME }
                applyFilter()
                dlg.dismiss()
            }
            .show()
    }

    private fun navigate(path: String) {
        updateStorageCard()
        currentPath = PathSafetyGuard.normalize(path).ifEmpty { "/" }
        binding.tvFilesPath.text = currentPath
        selected.clear()
        styleShortcutChips()
        updateActionBar()
        binding.pbFiles.visibility = View.VISIBLE
        scope.launch {
            val res = engine.listDirectory(currentPath)
            binding.pbFiles.visibility = View.GONE
            when (res) {
                is FileOpResult.Ok -> {
                    allEntries = res.value
                    applyFilter()
                }
                is FileOpResult.Err -> {
                    allEntries = emptyList()
                    applyFilter()
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun styleShortcutChips() {
        val map = mapOf(
            "/sdcard" to binding.chipSdcard,
            "/sdcard/Download" to binding.chipDownload,
            "/data/adb" to binding.chipAdb,
            "/data/adb/modules" to binding.chipModules,
            "/" to binding.chipRoot
        )
        map.forEach { (p, tv) ->
            val active = currentPath == p
            tv.setBackgroundResource(if (active) R.drawable.bg_oneui_chip_active else R.drawable.bg_oneui_chip)
            tv.setTextColor(ContextCompat.getColor(context, if (active) R.color.oneui_accent else R.color.oneui_text_primary))
        }
    }

    private fun applyFilter() {
        val q = binding.etFilesFilter.text?.toString()?.trim()?.lowercase().orEmpty()
        val filtered = if (q.isEmpty()) allEntries else allEntries.filter { it.name.lowercase().contains(q) }
        val sorted = when (sortMode) {
            SortMode.NAME -> filtered.sortedWith(compareBy<FileStatParcel> { !it.isDir }.thenBy { it.name.lowercase() })
            SortMode.SIZE -> filtered.sortedWith(compareBy<FileStatParcel> { !it.isDir }.thenByDescending { it.size }.thenBy { it.name.lowercase() })
            SortMode.DATE -> filtered.sortedWith(compareBy<FileStatParcel> { !it.isDir }.thenByDescending { it.mtimeSec }.thenBy { it.name.lowercase() })
        }
        adapter.submit(sorted, selected)
        binding.tvFilesEmpty.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun toggleSelection(path: String) {
        if (!selected.add(path)) selected.remove(path)
        updateActionBar()
        applyFilter()
    }

    private fun updateActionBar() {
        val hasSel = selected.isNotEmpty()
        val hasClip = clipboardPaths.isNotEmpty()
        binding.barFilesActions.visibility = if (hasSel || hasClip) View.VISIBLE else View.GONE
        binding.btnActCopy.visibility = if (hasSel) View.VISIBLE else View.GONE
        binding.btnActMove.visibility = if (hasSel) View.VISIBLE else View.GONE
        binding.btnActZip.visibility = if (hasSel) View.VISIBLE else View.GONE
        binding.btnActDelete.visibility = if (hasSel) View.VISIBLE else View.GONE
        binding.btnActPaste.visibility = if (!hasSel && hasClip) View.VISIBLE else View.GONE
        binding.tvFilesActionLabel.text = if (hasSel) {
            context.getString(R.string.files_selected_count, selected.size)
        } else if (hasClip) {
            if (clipboardIsMove) context.getString(R.string.files_clipboard_move, clipboardPaths.size)
            else context.getString(R.string.files_clipboard_copy, clipboardPaths.size)
        } else ""
    }

    private fun showEntryMenu(entry: FileStatParcel) {
        val items = mutableListOf<String>()
        if (entry.isDir) {
            items.add(context.getString(R.string.action_open))
        } else if (ArchiveEngine.isSupportedArchive(entry.name)) {
            items.add(context.getString(R.string.action_extract))
        } else {
            items.add(context.getString(R.string.action_open))
        }
        items.add(context.getString(R.string.action_copy))
        items.add(context.getString(R.string.action_move))
        items.add(context.getString(R.string.action_compress))
        items.add(context.getString(R.string.action_properties))
        items.add(context.getString(R.string.action_rename))
        items.add(context.getString(R.string.action_delete))

        AlertDialog.Builder(context)
            .setTitle(entry.name)
            .setItems(items.toTypedArray()) { _, idx ->
                when (items[idx]) {
                    context.getString(R.string.action_open) -> {
                        if (entry.isDir) navigate(entry.path)
                        else TextEditorActivity.launch(context, entry.path)
                    }
                    context.getString(R.string.action_extract) -> promptExtract(entry)
                    context.getString(R.string.action_copy) -> {
                        clipboardPaths = listOf(entry.path)
                        clipboardIsMove = false
                        updateActionBar()
                        Toast.makeText(context, context.getString(R.string.files_clipboard_copy, 1), Toast.LENGTH_SHORT).show()
                    }
                    context.getString(R.string.action_move) -> {
                        clipboardPaths = listOf(entry.path)
                        clipboardIsMove = true
                        updateActionBar()
                        Toast.makeText(context, context.getString(R.string.files_clipboard_move, 1), Toast.LENGTH_SHORT).show()
                    }
                    context.getString(R.string.action_compress) -> promptCompress(listOf(entry.path))
                    context.getString(R.string.action_properties) -> showProperties(entry)
                    context.getString(R.string.action_rename) -> promptRename(entry)
                    context.getString(R.string.action_delete) -> promptDelete(listOf(entry.path))
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun withSafetyCheck(paths: List<String>, onAllowed: () -> Unit) {
        if (paths.any { !PathSafetyGuard.isWritable(it) }) {
            Toast.makeText(context, R.string.files_blocked_path, Toast.LENGTH_LONG).show()
            return
        }
        if (paths.any { PathSafetyGuard.requiresExtraConfirm(it) }) {
            AlertDialog.Builder(context)
                .setTitle(R.string.files_extra_confirm_title)
                .setMessage(R.string.files_extra_confirm_body)
                .setPositiveButton(R.string.action_ok) { _, _ -> onAllowed() }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        } else {
            onAllowed()
        }
    }

    private fun showCreateMenu() {
        if (currentPath == "/" || !PathSafetyGuard.isWritable(currentPath)) {
            Toast.makeText(context, R.string.files_blocked_path, Toast.LENGTH_LONG).show()
            return
        }
        withSafetyCheck(listOf(currentPath)) {
            val opts = arrayOf(context.getString(R.string.action_new_folder), context.getString(R.string.action_new_file))
            AlertDialog.Builder(context)
                .setItems(opts) { _, which ->
                    val form = OneUiInputBuilder.createForm(context, currentPath)
                    val input = OneUiInputBuilder.addField(
                        form = form,
                        label = opts[which],
                        hint = context.getString(if (which == 0) R.string.files_hint_folder else R.string.files_hint_file)
                    )
                    AlertDialog.Builder(context)
                        .setTitle(opts[which])
                        .setView(form)
                        .setPositiveButton(R.string.action_ok) { _, _ ->
                            val name = input.text?.toString()?.trim().orEmpty()
                            if (name.isEmpty() || name.contains('/') || name == ".." || name == ".") return@setPositiveButton
                            val target = if (currentPath == "/") "/$name" else "$currentPath/$name"
                            scope.launch {
                                val res = if (which == 0) engine.mkdirs(target)
                                else engine.writeTextAtomic(target, "", 0b110_100_100, null, null)
                                showResult(res)
                                refresh()
                            }
                        }
                        .setNegativeButton(R.string.action_cancel, null)
                        .show()
                }
                .show()
        }
    }

    private fun promptRename(entry: FileStatParcel) {
        withSafetyCheck(listOf(entry.path)) {
            val form = OneUiInputBuilder.createForm(context, context.getString(R.string.dialog_current_rename, entry.name))
            val input = OneUiInputBuilder.addField(
                form = form,
                label = context.getString(R.string.action_rename),
                hint = entry.name,
                initialValue = entry.name
            )
            AlertDialog.Builder(context)
                .setTitle(R.string.action_rename)
                .setView(form)
                .setPositiveButton(R.string.action_save) { _, _ ->
                    val newName = input.text?.toString()?.trim().orEmpty()
                    if (newName.isEmpty() || newName.contains('/') || newName == "..") return@setPositiveButton
                    val parent = entry.path.substringBeforeLast('/').ifEmpty { "/" }
                    val dst = if (parent == "/") "/$newName" else "$parent/$newName"
                    scope.launch {
                        showResult(engine.rename(entry.path, dst))
                        refresh()
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun promptDelete(paths: List<String>) {
        withSafetyCheck(paths) {
            AlertDialog.Builder(context)
                .setTitle(R.string.files_delete_title)
                .setMessage(paths.joinToString("\n") { it.substringAfterLast('/') })
                .setPositiveButton(R.string.action_delete) { _, _ ->
                    scope.launch {
                        for (p in paths) {
                            val r = engine.delete(p)
                            if (r is FileOpResult.Err) {
                                showResult(r)
                                break
                            }
                        }
                        refresh()
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun performPaste() {
        val sources = clipboardPaths.toList()
        val dstDir = currentPath
        if (dstDir == "/" || !PathSafetyGuard.isWritable(dstDir)) {
            Toast.makeText(context, R.string.files_blocked_path, Toast.LENGTH_LONG).show()
            return
        }
        val targets = sources.map { if (dstDir == "/") "/${it.substringAfterLast('/')}" else "$dstDir/${it.substringAfterLast('/')}" }
        withSafetyCheck(targets + if (clipboardIsMove) sources else emptyList()) {
            binding.pbFiles.visibility = View.VISIBLE
            scope.launch {
                for (i in sources.indices) {
                    val src = sources[i]
                    val dst = targets[i]
                    val res = if (clipboardIsMove) engine.moveEntry(src, dst) else engine.copyEntry(src, dst)
                    if (res is FileOpResult.Err) {
                        showResult(res)
                        break
                    }
                }
                clipboardPaths = emptyList()
                binding.pbFiles.visibility = View.GONE
                refresh()
            }
        }
    }

    private fun showProperties(entry: FileStatParcel) {
        val detail = buildString {
            appendLine("${entry.path}")
            appendLine("${HardwareParsers.formatBytes(entry.size)} (${entry.size} B)")
            appendLine("chmod ${entry.permissionsOctal()} · UID:GID ${entry.uid}:${entry.gid}")
            if (entry.isSymlink) appendLine("Symlink → ${entry.symlinkTarget}")
        }
        AlertDialog.Builder(context)
            .setTitle("${context.getString(R.string.files_prop_title)}: ${entry.name}")
            .setMessage(detail)
            .setNeutralButton("chmod") { _, _ ->
                withSafetyCheck(listOf(entry.path)) {
                    AlertDialog.Builder(context)
                        .setTitle(R.string.files_chmod_title)
                        .setItems(arrayOf("0644", "0755", "0777")) { _, which ->
                            val mode = when (which) {
                                0 -> 0b110_100_100
                                1 -> 0b111_101_101
                                else -> 0b111_111_111
                            }
                            scope.launch {
                                showResult(engine.chmod(entry.path, mode))
                                refresh()
                            }
                        }
                        .show()
                }
            }
            .setPositiveButton(R.string.action_close, null)
            .show()
    }

    private fun promptExtract(entry: FileStatParcel) {
        val defaultOut = entry.path.substringBeforeLast('.') + "_extracted"
        withSafetyCheck(listOf(defaultOut)) {
            val form = OneUiInputBuilder.createForm(context, "→ ${defaultOut.substringAfterLast('/')}")
            val pwdInput = OneUiInputBuilder.addField(
                form = form,
                label = context.getString(R.string.files_extract_password_hint),
                hint = "••••••••",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            )
            AlertDialog.Builder(context)
                .setTitle(context.getString(R.string.action_extract))
                .setView(form)
                .setPositiveButton(R.string.action_extract) { _, _ ->
                    binding.pbFiles.visibility = View.VISIBLE
                    scope.launch {
                        val res = ArchiveEngine.extract(context, entry.path, defaultOut, pwdInput.text?.toString())
                        binding.pbFiles.visibility = View.GONE
                        when (res) {
                            is FileOpResult.Ok -> Toast.makeText(context, R.string.files_extract_done, Toast.LENGTH_SHORT).show()
                            is FileOpResult.Err -> showResult(res)
                        }
                        refresh()
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun promptCompress(sources: List<String>) {
        if (sources.isEmpty()) return
        val smartDefault = sources.first().substringAfterLast('/').substringBeforeLast('.').ifEmpty { "archive" } + ".zip"
        val form = OneUiInputBuilder.createForm(context, currentPath)
        val input = OneUiInputBuilder.addField(
            form = form,
            label = context.getString(R.string.files_compress_label),
            hint = smartDefault,
            initialValue = smartDefault
        )
        AlertDialog.Builder(context)
            .setTitle(R.string.action_compress)
            .setView(form)
            .setPositiveButton(R.string.action_compress) { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty().ifEmpty { smartDefault }
                val outPath = if (currentPath == "/") "/$name" else "$currentPath/$name"
                withSafetyCheck(listOf(outPath)) {
                    binding.pbFiles.visibility = View.VISIBLE
                    scope.launch {
                        val res = ArchiveEngine.compress(context, outPath, sources)
                        binding.pbFiles.visibility = View.GONE
                        when (res) {
                            is FileOpResult.Ok -> Toast.makeText(context, R.string.files_compress_done, Toast.LENGTH_SHORT).show()
                            is FileOpResult.Err -> showResult(res)
                        }
                        selected.clear()
                        refresh()
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showResult(res: FileOpResult<*>) {
        if (res is FileOpResult.Err) {
            val msg = when {
                res.blocked && res.message.contains("Zip Slip") -> context.getString(R.string.files_zip_slip_blocked)
                res.blocked -> context.getString(R.string.files_blocked_path)
                res.lowSpace -> context.getString(R.string.files_low_space)
                else -> context.getString(R.string.files_error, res.message)
            }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
}
