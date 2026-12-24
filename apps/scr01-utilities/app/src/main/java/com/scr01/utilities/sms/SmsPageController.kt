package com.scr01.utilities.sms

import android.app.Activity
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.scr01.utilities.R
import com.scr01.utilities.databinding.ItemSmsThreadBinding
import com.scr01.utilities.databinding.PageSmsBinding
import com.scr01.utilities.hardware.HardwareParsers
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SmsPageController(
    private val context: Context,
    private val binding: PageSmsBinding,
    private val scope: LifecycleCoroutineScope,
    private val onSelectionModeChanged: (Boolean) -> Unit = {}
) {
    private val repo = SmsRepository(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val selectedThreadIds = linkedSetOf<Long>()
    private var currentThreads: List<SmsThread> = emptyList()
    private var pinnedThreadIds: Set<Long> = emptySet()
    private var observing = false
    private var wasInSelectionMode = false
    private var futureDatesRepaired = false
    private val decel = DecelerateInterpolator()

    private val refreshRunnable = Runnable {
        scope.launch { loadThreads(binding.etSmsSearch.text?.toString().orEmpty()) }
    }

    private val smsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            mainHandler.removeCallbacks(refreshRunnable)
            mainHandler.postDelayed(refreshRunnable, 200L)
        }
    }

    private val adapter = ThreadAdapter(
        onClick = { thread ->
            if (isInSelectionMode()) {
                toggleSelection(thread.threadId)
            } else {
                SmsThreadActivity.launch(context, thread.threadId, thread.address)
            }
        },
        onLongClick = { thread ->
            binding.rvSmsThreads.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            toggleSelection(thread.threadId)
        }
    )

    init {
        binding.rvSmsThreads.layoutManager = LinearLayoutManager(context)
        binding.rvSmsThreads.adapter = adapter
        binding.fabSmsCompose.setOnClickListener { SmsThreadActivity.launch(context) }

        binding.btnSmsSearchClear.setOnClickListener {
            binding.etSmsSearch.setText("")
        }

        binding.etSmsSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                binding.btnSmsSearchClear.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                scope.launch { loadThreads(q) }
            }
        })

        binding.tvSmsMarkAllRead.setOnClickListener {
            if (!repo.isDefaultSmsApp()) {
                Toast.makeText(context, R.string.sms_not_default_warn, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            scope.launch {
                repo.markAllRead()
                SmsNotificationHelper.cancelAllSms(context)
                Toast.makeText(context, R.string.sms_marked_all_read_toast, Toast.LENGTH_SHORT).show()
                loadThreads(binding.etSmsSearch.text?.toString().orEmpty())
            }
        }

        setupSelectionBar()
    }

    private fun setupSelectionBar() {
        TooltipCompat.setTooltipText(binding.btnSmsSelClose, context.getString(R.string.action_close))
        TooltipCompat.setTooltipText(binding.btnSmsSelDelete, context.getString(R.string.action_delete))
        TooltipCompat.setTooltipText(binding.btnSmsSelMore, context.getString(R.string.cd_more))

        binding.btnSmsSelClose.setOnClickListener { clearSelection() }

        val toggleAll = View.OnClickListener {
            val allIds = currentThreads.map { it.threadId }
            if (allIds.isNotEmpty() && selectedThreadIds.containsAll(allIds)) {
                clearSelection()
            } else {
                selectedThreadIds.clear()
                selectedThreadIds.addAll(allIds)
                updateSelectionUi()
                adapter.notifyDataSetChanged()
            }
        }
        binding.btnSmsSelAll.setOnClickListener(toggleAll)
        binding.tvSmsSelCount.setOnClickListener(toggleAll)

        binding.btnSmsSelPin.setOnClickListener {
            if (selectedThreadIds.isEmpty()) return@setOnClickListener
            val allPinned = selectedThreadIds.all { it in pinnedThreadIds }
            repo.setPinned(selectedThreadIds, pinned = !allPinned)
            pinnedThreadIds = repo.loadPinnedThreadIds()
            clearSelection()
            scope.launch { loadThreads(binding.etSmsSearch.text?.toString().orEmpty()) }
        }

        binding.btnSmsSelDelete.setOnClickListener {
            if (selectedThreadIds.isEmpty()) return@setOnClickListener
            if (!repo.isDefaultSmsApp()) {
                Toast.makeText(context, R.string.sms_not_default_warn, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val targets = currentThreads.filter { it.threadId in selectedThreadIds }
            AlertDialog.Builder(context)
                .setTitle(R.string.action_delete)
                .setMessage(context.getString(R.string.sms_delete_threads_confirm, targets.size))
                .setPositiveButton(R.string.action_delete) { _, _ ->
                    scope.launch {
                        repo.deleteThreads(targets.map { it.threadId })
                        targets.forEach { SmsNotificationHelper.cancelForThread(context, it.threadId, it.address) }
                        clearSelection()
                        loadThreads(binding.etSmsSearch.text?.toString().orEmpty())
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }

        binding.btnSmsSelMore.setOnClickListener { anchor ->
            val popup = PopupMenu(context, anchor)
            popup.menuInflater.inflate(R.menu.menu_sms_inbox_selection, popup.menu)
            popup.menu.findItem(R.id.menu_sel_copy_sender).isVisible = selectedThreadIds.size == 1
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.menu_sel_mark_read -> {
                        if (!repo.isDefaultSmsApp()) {
                            Toast.makeText(context, R.string.sms_not_default_warn, Toast.LENGTH_LONG).show()
                            return@setOnMenuItemClickListener true
                        }
                        val targets = currentThreads.filter { it.threadId in selectedThreadIds }
                        scope.launch {
                            targets.forEach { t ->
                                repo.markThreadRead(t.threadId)
                                SmsNotificationHelper.cancelForThread(context, t.threadId, t.address)
                            }
                            clearSelection()
                            loadThreads(binding.etSmsSearch.text?.toString().orEmpty())
                        }
                        true
                    }
                    R.id.menu_sel_mark_unread -> {
                        if (!repo.isDefaultSmsApp()) {
                            Toast.makeText(context, R.string.sms_not_default_warn, Toast.LENGTH_LONG).show()
                            return@setOnMenuItemClickListener true
                        }
                        val ids = selectedThreadIds.toList()
                        scope.launch {
                            ids.forEach { repo.markThreadUnread(it) }
                            clearSelection()
                            loadThreads(binding.etSmsSearch.text?.toString().orEmpty())
                        }
                        true
                    }
                    R.id.menu_sel_copy_sender -> {
                        val single = currentThreads.firstOrNull { it.threadId in selectedThreadIds }
                        if (single != null) {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("SMS Sender", single.address))
                            Toast.makeText(
                                context,
                                context.getString(R.string.sms_number_copied_toast, single.address),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        clearSelection()
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }
    }

    fun isInSelectionMode(): Boolean = selectedThreadIds.isNotEmpty()

    fun clearSelection() {
        if (selectedThreadIds.isEmpty()) return
        selectedThreadIds.clear()
        updateSelectionUi()
        adapter.notifyDataSetChanged()
    }

    private fun toggleSelection(threadId: Long) {
        if (selectedThreadIds.contains(threadId)) {
            selectedThreadIds.remove(threadId)
        } else {
            selectedThreadIds.add(threadId)
        }
        updateSelectionUi()
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionUi() {
        val selCount = selectedThreadIds.size
        val total = currentThreads.size
        val inSelection = selCount > 0
        onSelectionModeChanged(inSelection)
        if (inSelection) {
            binding.layoutSmsSearchBar.visibility = View.GONE
            binding.tvSmsMarkAllRead.visibility = View.GONE
            binding.barSmsSelection.visibility = View.VISIBLE
            if (!wasInSelectionMode) {
                binding.barSmsSelection.alpha = 0f
                binding.barSmsSelection.translationY = -10f
                binding.barSmsSelection.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(160L)
                    .setInterpolator(decel)
                    .start()
                binding.fabSmsCompose.animate().cancel()
                binding.fabSmsCompose.animate()
                    .alpha(0f)
                    .scaleX(0.75f)
                    .scaleY(0.75f)
                    .setDuration(140L)
                    .withEndAction { if (isInSelectionMode()) binding.fabSmsCompose.visibility = View.GONE }
                    .start()
            }

            binding.tvSmsSelCount.text = "$selCount / $total"
            val accent = ContextCompat.getColor(context, R.color.oneui_accent)
            val normal = ContextCompat.getColor(context, R.color.oneui_text_primary)

            val allSelected = total > 0 && currentThreads.all { it.threadId in selectedThreadIds }
            ImageViewCompat.setImageTintList(binding.btnSmsSelAll, ColorStateList.valueOf(if (allSelected) accent else normal))
            val allDesc = context.getString(if (allSelected) R.string.sms_deselect_all else R.string.sms_select_all)
            binding.btnSmsSelAll.contentDescription = allDesc
            TooltipCompat.setTooltipText(binding.btnSmsSelAll, allDesc)

            val allPinned = selectedThreadIds.all { it in pinnedThreadIds }
            ImageViewCompat.setImageTintList(binding.btnSmsSelPin, ColorStateList.valueOf(if (allPinned) accent else normal))
            val pinDesc = context.getString(if (allPinned) R.string.sms_action_unpin else R.string.sms_action_pin)
            binding.btnSmsSelPin.contentDescription = pinDesc
            TooltipCompat.setTooltipText(binding.btnSmsSelPin, pinDesc)
        } else {
            binding.barSmsSelection.visibility = View.GONE
            binding.layoutSmsSearchBar.visibility = View.VISIBLE
            if (wasInSelectionMode) {
                binding.fabSmsCompose.animate().cancel()
                binding.fabSmsCompose.visibility = View.VISIBLE
                binding.fabSmsCompose.alpha = 0f
                binding.fabSmsCompose.scaleX = 0.75f
                binding.fabSmsCompose.scaleY = 0.75f
                binding.fabSmsCompose.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(160L)
                    .setInterpolator(decel)
                    .start()
            } else {
                binding.fabSmsCompose.visibility = View.VISIBLE
            }
            updateMarkAllReadPill()
        }
        wasInSelectionMode = inSelection
    }

    private fun updateMarkAllReadPill() {
        val totalUnread = currentThreads.sumOf { it.unreadCount }
        if (!isInSelectionMode() && totalUnread > 0) {
            binding.tvSmsMarkAllRead.visibility = View.VISIBLE
            binding.tvSmsMarkAllRead.text = context.getString(R.string.sms_mark_all_read, totalUnread)
        } else {
            binding.tvSmsMarkAllRead.visibility = View.GONE
        }
    }

    fun startObserving() {
        if (observing) return
        runCatching {
            context.contentResolver.registerContentObserver(Uri.parse("content://sms"), true, smsObserver)
            observing = true
        }
    }

    fun stopObserving() {
        mainHandler.removeCallbacks(refreshRunnable)
        if (!observing) return
        runCatching {
            context.contentResolver.unregisterContentObserver(smsObserver)
        }
        observing = false
    }

    private fun requestSmsRole() {
        if (repo.isDefaultSmsApp()) {
            Toast.makeText(context, R.string.sms_role_already_default, Toast.LENGTH_SHORT).show()
            return
        }
        if (RootBridge.isConnected()) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    RootBridge.exec(StructuredCommands.CMD_SET_SMS_ROLE, timeoutMs = 8_000)
                }
                delay(800L)
                refresh()
                if (repo.isDefaultSmsApp()) {
                    Toast.makeText(context, R.string.sms_role_switched_ok, Toast.LENGTH_LONG).show()
                } else {
                    val err = res?.stderr?.ifBlank { null }
                    if (err != null) {
                        Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                    }
                    fallbackRoleManager()
                }
            }
            return
        }
        fallbackRoleManager()
    }

    private fun fallbackRoleManager() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = context.getSystemService(RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS) && !rm.isRoleHeld(RoleManager.ROLE_SMS)) {
                    val roleIntent = rm.createRequestRoleIntent(RoleManager.ROLE_SMS)
                    if (context is Activity) {
                        @Suppress("DEPRECATION")
                        context.startActivityForResult(roleIntent, REQ_SMS_ROLE)
                    } else {
                        context.startActivity(roleIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    return
                }
            }
            Toast.makeText(context, R.string.sms_role_already_default, Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, it.message ?: "Role request failed", Toast.LENGTH_LONG).show()
        }
    }

    suspend fun refresh() {
        loadThreads(binding.etSmsSearch.text?.toString().orEmpty())
    }

    fun showSmsImsDialog() {
        scope.launch {
            val data = withContext(Dispatchers.IO) {
                val capable = RootBridge.exec(
                    StructuredCommands.CMD_CMD_OVERLAY_LOOKUP,
                    arrayOf("android", "android:bool/config_sms_capable"),
                    4000
                )?.stdout?.trim().orEmpty().ifBlank { "--" }

                val roleOut = RootBridge.exec(StructuredCommands.CMD_DUMPSYS_ROLE, timeoutMs = 5000)?.stdout.orEmpty()
                val roleHolder = if (roleOut.isNotBlank()) HardwareParsers.parseSmsRoleHolder(roleOut) else "--"
                val imsIp = readRmnet1Ip()
                val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                val simOp = runCatching { tm.simOperatorName }.getOrDefault("").ifBlank { "--" }
                val simNum = runCatching { tm.simOperator }.getOrDefault("").ifBlank { "--" }
                Quad(capable, roleHolder, imsIp, "$simOp ($simNum)")
            }

            val isDefault = repo.isDefaultSmsApp()
            val roleLabel = if (isDefault) context.getString(R.string.sms_role_badge_ok) else data.role
            val body = context.getString(
                R.string.sms_ims_dialog_body,
                roleLabel,
                data.sim,
                data.imsIp ?: "DOWN",
                data.capable
            )

            val builder = AlertDialog.Builder(context)
                .setTitle(R.string.sms_health_title)
                .setMessage(body)
                .setPositiveButton(R.string.action_close, null)
                .setNeutralButton(R.string.sms_btn_view_log) { _, _ -> showSmsModuleLog() }
            if (!isDefault) {
                builder.setNegativeButton(R.string.sms_btn_set_default) { _, _ -> requestSmsRole() }
            }
            builder.show()
        }
    }

    private suspend fun loadThreads(query: String) {
        if (!futureDatesRepaired) {
            futureDatesRepaired = true
            repo.repairFutureDates()
        }
        pinnedThreadIds = repo.loadPinnedThreadIds()
        val raw = repo.loadThreads(query)
        currentThreads = raw.sortedWith(
            compareByDescending<SmsThread> { it.threadId in pinnedThreadIds }
                .thenByDescending { it.dateMs }
        )
        // Drop any selected IDs that no longer exist
        val validIds = currentThreads.mapTo(mutableSetOf()) { it.threadId }
        selectedThreadIds.retainAll(validIds)

        adapter.submit(currentThreads, selectedThreadIds, pinnedThreadIds)
        binding.tvSmsEmpty.visibility = if (currentThreads.isEmpty()) View.VISIBLE else View.GONE
        updateSelectionUi()
    }

    private fun showSmsModuleLog() {
        scope.launch {
            val log = withContext(Dispatchers.IO) {
                val raw = RootBridge.readSysNode("/data/adb/scr01_sms_receive_state/run.log")
                if (raw.isBlank()) context.getString(R.string.sms_log_empty)
                else raw.lineSequence().toList().takeLast(60).joinToString("\n")
            }
            AlertDialog.Builder(context)
                .setTitle("scr01_sms_receive / run.log")
                .setMessage(log)
                .setPositiveButton(R.string.action_close, null)
                .show()
        }
    }

    private fun readRmnet1Ip(): String? = runCatching {
        val iface = NetworkInterface.getByName("rmnet1") ?: return@runCatching null
        if (!iface.isUp) return@runCatching null
        iface.inetAddresses.toList()
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    }.getOrNull()

    private class ThreadAdapter(
        private val onClick: (SmsThread) -> Unit,
        private val onLongClick: (SmsThread) -> Unit
    ) : RecyclerView.Adapter<ThreadAdapter.VH>() {
        private val items = mutableListOf<SmsThread>()
        private var selectedIds: Set<Long> = emptySet()
        private var pinnedIds: Set<Long> = emptySet()
        private val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US)

        fun submit(list: List<SmsThread>, selected: Set<Long>, pinned: Set<Long>) {
            items.clear()
            items.addAll(list)
            selectedIds = selected
            pinnedIds = pinned
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemSmsThreadBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = items.size
        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position], position == items.lastIndex)

        inner class VH(private val b: ItemSmsThreadBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(t: SmsThread, isLast: Boolean) {
                val ctx = b.root.context
                val addr = t.address.ifBlank { ctx.getString(R.string.sms_unknown_sender) }
                val isSelected = t.threadId in selectedIds
                val isPinned = t.threadId in pinnedIds
                val isUnread = t.unreadCount > 0

                if (isSelected) {
                    b.rowSmsThread.setBackgroundResource(R.drawable.bg_selected_item)
                    b.tvSmsAvatar.setBackgroundResource(R.drawable.bg_fab_circle)
                    b.tvSmsAvatar.setTextColor(Color.WHITE)
                    b.tvSmsAvatar.text = "✓"
                } else {
                    val tv = TypedValue()
                    ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                    b.rowSmsThread.setBackgroundResource(tv.resourceId)
                    b.tvSmsAvatar.setBackgroundResource(R.drawable.bg_avatar_circle)
                    b.tvSmsAvatar.setTextColor(ContextCompat.getColor(ctx, R.color.oneui_master_text_on))
                    b.tvSmsAvatar.text = addr.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "#"
                }

                b.tvSmsSender.text = addr
                b.tvSmsSender.setTypeface(null, if (isUnread) Typeface.BOLD else Typeface.NORMAL)
                b.tvSmsPinBadge.visibility = if (isPinned) View.VISIBLE else View.GONE

                b.tvSmsDate.text = fmt.format(Date(t.dateMs))
                b.tvSmsDate.setTextColor(
                    ContextCompat.getColor(ctx, if (isUnread) R.color.oneui_accent else R.color.oneui_text_secondary)
                )

                b.tvSmsSnippet.text = t.snippet
                b.tvSmsSnippet.setTypeface(null, if (isUnread) Typeface.BOLD else Typeface.NORMAL)
                b.tvSmsSnippet.setTextColor(
                    ContextCompat.getColor(ctx, if (isUnread) R.color.oneui_text_primary else R.color.oneui_text_secondary)
                )

                if (isUnread) {
                    b.tvSmsUnreadBadge.visibility = View.VISIBLE
                    b.tvSmsUnreadBadge.text = t.unreadCount.coerceAtMost(99).toString()
                } else {
                    b.tvSmsUnreadBadge.visibility = View.GONE
                }
                b.smsRowDivider.visibility = if (isLast) View.GONE else View.VISIBLE
                b.rowSmsThread.setOnClickListener { onClick(t) }
                b.rowSmsThread.setOnLongClickListener { onLongClick(t); true }
            }
        }
    }

    private data class Quad(val capable: String, val role: String, val imsIp: String?, val sim: String)

    companion object {
        private const val REQ_SMS_ROLE = 5101
    }
}
