package com.scr01.utilities.sms

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.scr01.utilities.R
import com.scr01.utilities.databinding.ActivitySmsThreadBinding
import com.scr01.utilities.databinding.ItemSmsBubbleBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class SmsThreadActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySmsThreadBinding
    private val repo by lazy { SmsRepository(this) }
    private val adapter = MessageAdapter()
    private val decel = DecelerateInterpolator()
    private var threadId: Long = -1L
    private var address: String = ""
    private var currentMessages: List<SmsMessageItem> = emptyList()
    private val selectedMsgIds = linkedSetOf<Long>()
    private var closingAsUnread = false
    private var wasInSelectionMode = false
    private var sendEnabledState = false
    private var scrollBottomVisible = false
    private var initialLoadDone = false
    private var lastKnownMaxMsgId = -1L
    private var reloadJob: Job? = null
    private var sendingInFlight = false
    private var isActivityResumed = false
    private var observerRegistered = false

    private val smsObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (closingAsUnread) return
            if (threadId > 0L) {
                reload()
            } else if (address.isNotEmpty()) {
                lifecycleScope.launch {
                    val found = repo.findThreadIdByAddress(address)
                    if (found > 0L) {
                        threadId = found
                        binding.btnThreadMore.visibility = View.VISIBLE
                        reload()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySmsThreadBinding.inflate(layoutInflater)
        setContentView(binding.root)

        threadId = intent.getLongExtra(EXTRA_THREAD_ID, -1L)
        address = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()

        // Handle SENDTO sms:/smsto: intents
        if (address.isEmpty() && intent.data != null) {
            address = intent.data?.schemeSpecificPart?.substringBefore('?').orEmpty()
        }

        if (address.isEmpty()) {
            binding.tvThreadTitle.text = getString(R.string.sms_new_title)
            binding.tvThreadAvatar.visibility = View.GONE
            binding.etThreadTo.visibility = View.VISIBLE
            binding.btnThreadMore.visibility = View.GONE
        } else {
            updateHeaderForAddress(address)
            binding.btnThreadMore.visibility = View.VISIBLE
            binding.tvThreadTitle.setOnClickListener { copySenderAddress() }
            binding.tvThreadAvatar.setOnClickListener { copySenderAddress() }
        }

        val lm = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.rvMessages.layoutManager = lm
        binding.rvMessages.adapter = adapter
        binding.rvMessages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val total = adapter.itemCount
                val lastVisible = lm.findLastVisibleItemPosition()
                val shouldShow = total > 4 && lastVisible >= 0 && lastVisible < total - 3
                setScrollBottomVisible(shouldShow)
            }
        })

        binding.btnScrollBottom.setOnClickListener {
            val count = adapter.itemCount
            if (count > 0) binding.rvMessages.smoothScrollToPosition(count - 1)
        }

        binding.btnThreadBack.setOnClickListener { finish() }
        binding.btnThreadMore.setOnClickListener { anchor -> showThreadOverflowMenu(anchor) }

        setupSelectionBar()
        setupComposer()
    }

    private fun updateHeaderForAddress(addr: String) {
        binding.tvThreadTitle.text = addr
        binding.tvThreadAvatar.visibility = View.VISIBLE
        binding.tvThreadAvatar.text = addr.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "#"
    }

    private fun setScrollBottomVisible(show: Boolean) {
        if (scrollBottomVisible == show) return
        scrollBottomVisible = show
        val v = binding.btnScrollBottom
        v.animate().cancel()
        if (show) {
            v.visibility = View.VISIBLE
            v.alpha = 0f
            v.scaleX = 0.7f
            v.scaleY = 0.7f
            v.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(160L)
                .setInterpolator(decel)
                .start()
        } else {
            v.animate()
                .alpha(0f)
                .scaleX(0.7f)
                .scaleY(0.7f)
                .setDuration(140L)
                .withEndAction { if (!scrollBottomVisible) v.visibility = View.GONE }
                .start()
        }
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        activeThreadId = threadId
        activeAddress = address
        if (!observerRegistered) {
            runCatching {
                contentResolver.registerContentObserver(Uri.parse("content://sms"), true, smsObserver)
                observerRegistered = true
            }
        }
        SmsNotificationHelper.cancelForThread(this, threadId, address)
        reload()
    }

    override fun onPause() {
        isActivityResumed = false
        reloadJob?.cancel()
        if (observerRegistered) {
            runCatching { contentResolver.unregisterContentObserver(smsObserver) }
            observerRegistered = false
        }
        if (activeThreadId == threadId && activeAddress == address) {
            activeThreadId = -1L
            activeAddress = ""
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (observerRegistered) {
            runCatching { contentResolver.unregisterContentObserver(smsObserver) }
            observerRegistered = false
        }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (selectedMsgIds.isNotEmpty()) {
            clearSelection()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun setupSelectionBar() {
        TooltipCompat.setTooltipText(binding.btnMsgSelClose, getString(R.string.action_close))
        TooltipCompat.setTooltipText(binding.btnMsgSelCopy, getString(R.string.sms_action_copy_short))
        TooltipCompat.setTooltipText(binding.btnMsgSelRetry, getString(R.string.sms_retry_send))
        TooltipCompat.setTooltipText(binding.btnMsgSelDelete, getString(R.string.action_delete))
        ImageViewCompat.setImageTintList(
            binding.btnMsgSelRetry,
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.oneui_accent))
        )

        binding.btnMsgSelClose.setOnClickListener { clearSelection() }

        val toggleAll = View.OnClickListener {
            val allIds = currentMessages.map { it.id }
            if (allIds.isNotEmpty() && selectedMsgIds.containsAll(allIds)) {
                clearSelection()
            } else {
                selectedMsgIds.clear()
                selectedMsgIds.addAll(allIds)
                updateSelectionUi()
                adapter.notifyDataSetChanged()
            }
        }
        binding.btnMsgSelAll.setOnClickListener(toggleAll)
        binding.tvMsgSelCount.setOnClickListener(toggleAll)

        binding.btnMsgSelCopy.setOnClickListener {
            val selectedTexts = currentMessages
                .filter { it.id in selectedMsgIds }
                .joinToString("\n") { it.body }
            if (selectedTexts.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("SMS", selectedTexts))
                Toast.makeText(this, R.string.sms_copied_toast, Toast.LENGTH_SHORT).show()
            }
            clearSelection()
        }

        binding.btnMsgSelRetry.setOnClickListener {
            val failed = currentMessages.firstOrNull {
                it.id in selectedMsgIds && it.isOutgoing && it.type == Telephony.Sms.MESSAGE_TYPE_FAILED
            } ?: return@setOnClickListener
            retrySendMessage(failed)
            clearSelection()
        }

        binding.btnMsgSelDelete.setOnClickListener {
            if (selectedMsgIds.isEmpty()) return@setOnClickListener
            if (!repo.isDefaultSmsApp()) {
                Toast.makeText(this, R.string.sms_not_default_warn, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val ids = selectedMsgIds.toList()
            AlertDialog.Builder(this)
                .setTitle(R.string.action_delete)
                .setMessage(getString(R.string.sms_delete_msgs_confirm, ids.size))
                .setPositiveButton(R.string.action_delete) { _, _ ->
                    lifecycleScope.launch {
                        repo.deleteMessages(ids)
                        clearSelection()
                        reload()
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun setupComposer() {
        binding.etSmsInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString().orEmpty()
                val hasContent = text.isNotBlank()
                if (hasContent != sendEnabledState) {
                    sendEnabledState = hasContent
                    binding.btnSmsSend.isEnabled = hasContent
                    binding.btnSmsSend.animate().cancel()
                    binding.btnSmsSend.animate()
                        .alpha(if (hasContent) 1f else 0.35f)
                        .scaleX(if (hasContent) 1f else 0.88f)
                        .scaleY(if (hasContent) 1f else 0.88f)
                        .setDuration(160L)
                        .setInterpolator(decel)
                        .start()
                }

                if (text.length >= 40) {
                    val smsMgr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        getSystemService(SmsManager::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        SmsManager.getDefault()
                    }
                    val parts = runCatching { smsMgr.divideMessage(text) }.getOrNull()
                    val segments = parts?.size ?: 1
                    if (segments > 1 || text.length >= 60) {
                        val isGsm = text.all { it.code < 128 }
                        val limit = when {
                            isGsm && segments == 1 -> 160
                            isGsm -> segments * 153
                            segments == 1 -> 70
                            else -> segments * 67
                        }
                        binding.tvSmsCharCount.visibility = View.VISIBLE
                        binding.tvSmsCharCount.text = getString(R.string.sms_char_counter, text.length, limit, segments)
                    } else {
                        binding.tvSmsCharCount.visibility = View.GONE
                    }
                } else {
                    binding.tvSmsCharCount.visibility = View.GONE
                }
            }
        })

        binding.btnSmsSend.setOnClickListener {
            if (sendingInFlight) return@setOnClickListener
            val target = if (address.isNotEmpty()) address else binding.etThreadTo.text?.toString()?.trim().orEmpty()
            val body = binding.etSmsInput.text?.toString()?.trim().orEmpty()
            if (target.isEmpty() || body.isEmpty()) return@setOnClickListener

            // Tactile pulse animation on send button
            binding.btnSmsSend.animate().scaleX(0.86f).scaleY(0.86f).setDuration(70L).withEndAction {
                val targetScale = if (sendEnabledState) 1f else 0.88f
                binding.btnSmsSend.animate().scaleX(targetScale).scaleY(targetScale).setDuration(120L).start()
            }.start()

            sendingInFlight = true
            lifecycleScope.launch {
                try {
                    val res = repo.sendSms(target, body)
                    res.onSuccess { sent ->
                        binding.etSmsInput.setText("")
                        address = target
                        updateHeaderForAddress(target)
                        binding.etThreadTo.visibility = View.GONE
                        if (sent.threadId > 0L) {
                            threadId = sent.threadId
                        } else if (threadId <= 0L) {
                            delay(450L)
                            threadId = repo.findThreadIdByAddress(target)
                        }
                        activeThreadId = threadId
                        activeAddress = address
                        if (threadId > 0L || address.isNotEmpty()) binding.btnThreadMore.visibility = View.VISIBLE
                        reload(forceScrollToBottom = true)
                    }.onFailure {
                        Toast.makeText(
                            this@SmsThreadActivity,
                            getString(R.string.sms_send_failed, it.message ?: "unknown"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } finally {
                    sendingInFlight = false
                }
            }
        }
        // setOnClickListener auto-sets clickable; keep send disabled until non-blank text is entered
        binding.btnSmsSend.isEnabled = false
    }

    private fun toggleSelection(msgId: Long, haptic: Boolean = false) {
        if (haptic) {
            binding.rvMessages.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        if (selectedMsgIds.contains(msgId)) {
            selectedMsgIds.remove(msgId)
        } else {
            selectedMsgIds.add(msgId)
        }
        updateSelectionUi()
        adapter.notifyDataSetChanged()
    }

    private fun clearSelection() {
        if (selectedMsgIds.isEmpty()) return
        selectedMsgIds.clear()
        updateSelectionUi()
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionUi() {
        val count = selectedMsgIds.size
        val total = currentMessages.size
        val inSelection = count > 0
        if (inSelection) {
            binding.barThreadNormal.visibility = View.GONE
            binding.barThreadSelection.visibility = View.VISIBLE
            if (!wasInSelectionMode) {
                binding.barThreadSelection.alpha = 0f
                binding.barThreadSelection.translationY = -12f
                binding.barThreadSelection.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(160L)
                    .setInterpolator(decel)
                    .start()
            }
            binding.tvMsgSelCount.text = "$count / $total"
            val allSelected = total > 0 && currentMessages.all { it.id in selectedMsgIds }
            val accent = ContextCompat.getColor(this, R.color.oneui_accent)
            val normal = ContextCompat.getColor(this, R.color.oneui_text_primary)
            ImageViewCompat.setImageTintList(
                binding.btnMsgSelAll,
                ColorStateList.valueOf(if (allSelected) accent else normal)
            )
            val allDesc = getString(if (allSelected) R.string.sms_deselect_all else R.string.sms_select_all)
            binding.btnMsgSelAll.contentDescription = allDesc
            TooltipCompat.setTooltipText(binding.btnMsgSelAll, allDesc)

            val showRetry = count == 1 && currentMessages.any {
                it.id in selectedMsgIds && it.isOutgoing && it.type == Telephony.Sms.MESSAGE_TYPE_FAILED
            }
            binding.btnMsgSelRetry.visibility = if (showRetry) View.VISIBLE else View.GONE
        } else {
            binding.barThreadSelection.visibility = View.GONE
            binding.barThreadNormal.visibility = View.VISIBLE
            if (wasInSelectionMode) {
                binding.barThreadNormal.alpha = 0f
                binding.barThreadNormal.animate().alpha(1f).setDuration(140L).start()
            }
        }
        wasInSelectionMode = inSelection
    }

    private fun retrySendMessage(msg: SmsMessageItem) {
        lifecycleScope.launch {
            val res = repo.sendSms(address, msg.body)
            res.onSuccess {
                if (repo.isDefaultSmsApp() && msg.id > 0L) {
                    repo.deleteMessage(msg.id)
                }
                reload()
            }.onFailure {
                Toast.makeText(
                    this@SmsThreadActivity,
                    getString(R.string.sms_send_failed, it.message ?: "unknown"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun promptRetryFailed(msg: SmsMessageItem) {
        AlertDialog.Builder(this)
            .setTitle(R.string.sms_status_failed)
            .setMessage(msg.body)
            .setPositiveButton(R.string.sms_retry_send) { _, _ -> retrySendMessage(msg) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun copySenderAddress() {
        if (address.isEmpty()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("SMS Sender", address))
        Toast.makeText(this, getString(R.string.sms_number_copied_toast, address), Toast.LENGTH_SHORT).show()
    }

    private fun showThreadOverflowMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.menu_sms_thread, popup.menu)
        val hasThread = threadId > 0L
        val isPinned = hasThread && threadId in repo.loadPinnedThreadIds()
        popup.menu.findItem(R.id.menu_thread_select).isVisible = currentMessages.isNotEmpty()
        popup.menu.findItem(R.id.menu_thread_pin).apply {
            isVisible = hasThread
            setTitle(if (isPinned) R.string.sms_menu_unpin else R.string.sms_menu_pin)
        }
        popup.menu.findItem(R.id.menu_thread_mark_unread).isVisible = hasThread
        popup.menu.findItem(R.id.menu_thread_copy_sender).isVisible = address.isNotEmpty()
        popup.menu.findItem(R.id.menu_thread_delete).isVisible = hasThread

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.menu_thread_select -> {
                    val lastId = currentMessages.lastOrNull()?.id ?: return@setOnMenuItemClickListener true
                    selectedMsgIds.clear()
                    selectedMsgIds.add(lastId)
                    updateSelectionUi()
                    adapter.notifyDataSetChanged()
                    true
                }
                R.id.menu_thread_pin -> {
                    val nextPinned = !isPinned
                    repo.setPinned(listOf(threadId), pinned = nextPinned)
                    Toast.makeText(
                        this,
                        if (nextPinned) R.string.sms_pinned_toast else R.string.sms_unpinned_toast,
                        Toast.LENGTH_SHORT
                    ).show()
                    true
                }
                R.id.menu_thread_mark_unread -> {
                    if (!repo.isDefaultSmsApp()) {
                        Toast.makeText(this, R.string.sms_not_default_warn, Toast.LENGTH_LONG).show()
                        return@setOnMenuItemClickListener true
                    }
                    closingAsUnread = true
                    lifecycleScope.launch {
                        repo.markThreadUnread(threadId)
                        finish()
                    }
                    true
                }
                R.id.menu_thread_copy_sender -> {
                    copySenderAddress()
                    true
                }
                R.id.menu_thread_delete -> {
                    if (!repo.isDefaultSmsApp()) {
                        Toast.makeText(this, R.string.sms_not_default_warn, Toast.LENGTH_LONG).show()
                        return@setOnMenuItemClickListener true
                    }
                    AlertDialog.Builder(this)
                        .setTitle(R.string.action_delete)
                        .setMessage(R.string.sms_delete_thread_confirm)
                        .setPositiveButton(R.string.action_delete) { _, _ ->
                            lifecycleScope.launch {
                                repo.deleteThread(threadId)
                                SmsNotificationHelper.cancelForThread(this@SmsThreadActivity, threadId, address)
                                finish()
                            }
                        }
                        .setNegativeButton(R.string.action_cancel, null)
                        .show()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun reload(forceScrollToBottom: Boolean = false) {
        if (closingAsUnread || threadId <= 0L) return
        reloadJob?.cancel()
        reloadJob = lifecycleScope.launch {
            if (isActivityResumed) {
                repo.markThreadRead(threadId)
                SmsNotificationHelper.cancelForThread(this@SmsThreadActivity, threadId, address)
            }
            val prevCount = currentMessages.size
            val msgs = repo.loadMessages(threadId)
            currentMessages = msgs
            val validIds = msgs.mapTo(mutableSetOf()) { it.id }
            selectedMsgIds.retainAll(validIds)

            adapter.submit(msgs)
            updateSelectionUi()

            val newMax = msgs.maxOfOrNull { it.id } ?: -1L
            if (!initialLoadDone) {
                initialLoadDone = true
                if (msgs.isNotEmpty()) {
                    binding.rvMessages.scrollToPosition(msgs.lastIndex)
                }
            } else if (forceScrollToBottom || (msgs.size > prevCount && selectedMsgIds.isEmpty())) {
                if (msgs.size > prevCount && !forceScrollToBottom) {
                    binding.rvMessages.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                binding.rvMessages.post {
                    if (adapter.itemCount > 0) {
                        binding.rvMessages.smoothScrollToPosition(adapter.itemCount - 1)
                    }
                }
            }
            lastKnownMaxMsgId = maxOf(lastKnownMaxMsgId, newMax)
        }
    }

    private fun formatDayHeader(timestampMs: Long): String {
        val target = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val today = Calendar.getInstance()
        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        return when {
            sameDay(target, today) -> getString(R.string.sms_date_today)
            sameDay(target, yesterday) -> getString(R.string.sms_date_yesterday)
            else -> dayFmt.format(Date(timestampMs))
        }
    }

    private fun sameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private val dayFmt = SimpleDateFormat("dd/MM/yyyy", Locale.US)
    private val dayKeyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private inner class MessageAdapter : RecyclerView.Adapter<MessageAdapter.VH>() {
        private val items = mutableListOf<SmsMessageItem>()
        private val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US)
        private val animatedIds = mutableSetOf<Long>()

        fun submit(list: List<SmsMessageItem>) {
            val old = items.toList()
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = old.size
                override fun getNewListSize() = list.size
                override fun areItemsTheSame(o: Int, n: Int) = old[o].id == list[n].id
                override fun areContentsTheSame(o: Int, n: Int) = old[o] == list[n]
            })
            items.clear()
            items.addAll(list)
            diff.dispatchUpdatesTo(this)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(ItemSmsBubbleBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val prev = if (position > 0) items[position - 1] else null
            val curDay = dayKeyFmt.format(Date(item.dateMs))
            val prevDay = prev?.let { dayKeyFmt.format(Date(it.dateMs)) } ?: ""
            val grouped = prev != null &&
                curDay == prevDay &&
                prev.isOutgoing == item.isOutgoing &&
                (item.dateMs - prev.dateMs) in 0L..180_000L
            holder.bind(item, showDateHeader = curDay != prevDay, groupedWithPrev = grouped)
        }

        inner class VH(private val b: ItemSmsBubbleBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(msg: SmsMessageItem, showDateHeader: Boolean, groupedWithPrev: Boolean) {
                b.bubbleBox.animate().cancel()
                b.bubbleBox.alpha = 1f
                b.bubbleBox.translationY = 0f
                b.bubbleBox.scaleX = 1f
                b.bubbleBox.scaleY = 1f

                val topPad = when {
                    showDateHeader -> dp(2)
                    groupedWithPrev -> dp(2)
                    else -> dp(8)
                }
                b.bubbleRoot.setPadding(0, topPad, 0, dp(2))

                if (showDateHeader) {
                    b.tvDateHeader.visibility = View.VISIBLE
                    b.tvDateHeader.text = formatDayHeader(msg.dateMs)
                } else {
                    b.tvDateHeader.visibility = View.GONE
                }

                val isSelected = msg.id in selectedMsgIds
                if (isSelected) {
                    b.bubbleRoot.setBackgroundResource(R.drawable.bg_selected_item)
                } else {
                    b.bubbleRoot.setBackgroundColor(Color.TRANSPARENT)
                }

                val lp = b.bubbleBox.layoutParams as LinearLayout.LayoutParams
                lp.gravity = if (msg.isOutgoing) Gravity.END else Gravity.START
                b.bubbleBox.layoutParams = lp
                b.bubbleBox.setBackgroundResource(
                    if (msg.isOutgoing) R.drawable.bg_bubble_out else R.drawable.bg_bubble_in
                )
                b.tvBubbleBody.text = msg.body
                val statusSuffix = if (msg.isOutgoing) {
                    when {
                        msg.type == Telephony.Sms.MESSAGE_TYPE_FAILED -> " · " + getString(R.string.sms_status_failed)
                        msg.status == Telephony.Sms.STATUS_COMPLETE -> " · " + getString(R.string.sms_status_delivered)
                        msg.status == Telephony.Sms.STATUS_PENDING -> " · " + getString(R.string.sms_status_pending)
                        else -> " · " + getString(R.string.sms_status_sent)
                    }
                } else ""
                b.tvBubbleMeta.text = fmt.format(Date(msg.dateMs)) + statusSuffix

                val otp = if (!msg.isOutgoing) SmsRepository.extractOtp(msg.body) else null
                if (!otp.isNullOrEmpty()) {
                    b.chipBubbleOtp.visibility = View.VISIBLE
                    b.chipBubbleOtp.text = getString(R.string.sms_copy_otp, otp)
                    b.chipBubbleOtp.setOnClickListener {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("OTP", otp))
                        Toast.makeText(this@SmsThreadActivity, getString(R.string.sms_copy_otp_toast, otp), Toast.LENGTH_SHORT).show()
                    }
                } else {
                    b.chipBubbleOtp.visibility = View.GONE
                }

                if (lastKnownMaxMsgId > 0L && msg.id > lastKnownMaxMsgId && animatedIds.add(msg.id)) {
                    b.bubbleBox.alpha = 0f
                    b.bubbleBox.translationY = 24f
                    b.bubbleBox.scaleX = 0.96f
                    b.bubbleBox.scaleY = 0.96f
                    b.bubbleBox.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(220L)
                        .setInterpolator(decel)
                        .start()
                }

                val clickAction = View.OnClickListener {
                    if (selectedMsgIds.isNotEmpty()) {
                        toggleSelection(msg.id)
                    } else if (msg.isOutgoing && msg.type == Telephony.Sms.MESSAGE_TYPE_FAILED) {
                        promptRetryFailed(msg)
                    }
                }
                val longClickAction = View.OnLongClickListener {
                    toggleSelection(msg.id, haptic = true)
                    true
                }
                b.bubbleBox.setOnClickListener(clickAction)
                b.bubbleBox.setOnLongClickListener(longClickAction)
                b.tvBubbleBody.setOnClickListener(clickAction)
                b.tvBubbleBody.setOnLongClickListener(longClickAction)
                b.bubbleRoot.setOnClickListener { if (selectedMsgIds.isNotEmpty()) toggleSelection(msg.id) }
                b.bubbleRoot.setOnLongClickListener(longClickAction)
            }
        }
    }

    companion object {
        const val EXTRA_THREAD_ID = "thread_id"
        const val EXTRA_ADDRESS = "address"

        @Volatile var activeThreadId: Long = -1L
        @Volatile var activeAddress: String = ""

        fun isThreadOpen(threadId: Long, address: String): Boolean {
            if (threadId > 0L && activeThreadId == threadId) return true
            if (address.isNotBlank() && activeAddress.equals(address, ignoreCase = true)) return true
            return false
        }

        fun launch(context: Context, threadId: Long = -1L, address: String = "") {
            context.startActivity(
                Intent(context, SmsThreadActivity::class.java)
                    .putExtra(EXTRA_THREAD_ID, threadId)
                    .putExtra(EXTRA_ADDRESS, address)
            )
            if (context is Activity) {
                @Suppress("DEPRECATION")
                context.overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
            }
        }
    }
}
