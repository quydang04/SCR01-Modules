package com.scr01.utilities.hardware

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import com.scr01.utilities.R
import com.scr01.utilities.databinding.PageHardwareBinding
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HardwarePageController(
    private val context: Context,
    private val binding: PageHardwareBinding,
    private val scope: LifecycleCoroutineScope
) {
    private val repo = HardwareRepository(context)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private var selectedTab = HardwareTab.OVERVIEW
    private var lastSnapshot: HardwareSnapshot? = null

    init {
        val chips = mapOf(
            HardwareTab.OVERVIEW to binding.chipOverview,
            HardwareTab.SOC_GPU to binding.chipSoc,
            HardwareTab.BATTERY_THERMAL to binding.chipBattery,
            HardwareTab.RAM_EMMC to binding.chipRam,
            HardwareTab.NETWORK_MODEM to binding.chipNetwork,
            HardwareTab.SYSTEM_IC to binding.chipSystem
        )
        chips.forEach { (tab, view) ->
            view.setOnClickListener {
                selectedTab = tab
                styleChips(chips)
                lastSnapshot?.let { if (it.cardsByTab.containsKey(tab)) render(it) }
                scope.launch { refresh(forceStatic = false) }
            }
        }
        binding.btnHwGrantPerm.setOnClickListener {
            scope.launch {
                withContext(Dispatchers.IO) {
                    RootBridge.exec(StructuredCommands.CMD_PM_GRANT_SELF, arrayOf(context.packageName), 6000)
                }
                refresh(forceStatic = false)
            }
        }
    }

    fun isStaticTabActive(): Boolean = selectedTab == HardwareTab.SYSTEM_IC

    suspend fun refresh(forceStatic: Boolean) {
        if (forceStatic) repo.invalidateStaticCache()
        val snap = repo.readSnapshot(onlyTab = selectedTab, forceGeoRefresh = forceStatic)
        lastSnapshot = snap
        render(snap)
    }

    private fun styleChips(chips: Map<HardwareTab, TextView>) {
        chips.forEach { (tab, view) ->
            if (tab == selectedTab) {
                view.setBackgroundResource(R.drawable.bg_oneui_chip_active)
                view.setTextColor(ContextCompat.getColor(context, R.color.oneui_accent))
            } else {
                view.setBackgroundResource(R.drawable.bg_oneui_chip)
                view.setTextColor(ContextCompat.getColor(context, R.color.oneui_text_primary))
            }
        }
    }

    private fun render(snap: HardwareSnapshot) {
        binding.cardHwPerm.visibility = if (!snap.hasCellPermissions && selectedTab == HardwareTab.NETWORK_MODEM) {
            View.VISIBLE
        } else {
            View.GONE
        }
        binding.tvHwUpdated.text = context.getString(R.string.hw_updated, timeFmt.format(Date(snap.updatedAtMs)))

        val container = binding.hwCardsContainer
        container.removeAllViews()
        val cards = snap.cardsByTab[selectedTab].orEmpty()
        val dp = context.resources.displayMetrics.density
        val textPrimary = ContextCompat.getColor(context, R.color.oneui_text_primary)
        val textSecondary = ContextCompat.getColor(context, R.color.oneui_text_secondary)
        val dividerColor = ContextCompat.getColor(context, R.color.oneui_divider)

        cards.forEach { card ->
            val header = TextView(context).apply {
                text = card.title
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (6 * dp).toInt())
            }
            container.addView(header)

            val cardBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_oneui_card)
                setPadding((18 * dp).toInt(), (4 * dp).toInt(), (18 * dp).toInt(), (4 * dp).toInt())
            }
            card.rows.forEachIndexed { idx, row ->
                val rowLayout = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = (38 * dp).toInt()
                    setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                }
                val tvLabel = TextView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.42f)
                    text = row.label
                    setTextColor(textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                }
                val tvValue = TextView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.58f)
                    gravity = Gravity.END
                    text = row.value
                    setTextColor(row.highlightColorRes?.let { ContextCompat.getColor(context, it) } ?: textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    fontFeatureSettings = "tnum"
                }
                rowLayout.addView(tvLabel)
                rowLayout.addView(tvValue)
                cardBox.addView(rowLayout)

                if (idx < card.rows.lastIndex) {
                    val div = View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (1 * dp).toInt().coerceAtLeast(1)
                        )
                        setBackgroundColor(dividerColor)
                    }
                    cardBox.addView(div)
                }
            }
            container.addView(cardBox)
        }
    }
}
