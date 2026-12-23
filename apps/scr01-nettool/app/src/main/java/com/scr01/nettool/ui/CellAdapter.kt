package com.scr01.nettool.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.scr01.nettool.R
import com.scr01.nettool.databinding.ItemCellRowBinding
import com.scr01.nettool.signal.CellUiModel
import com.scr01.nettool.signal.RfFrequencyResolver
import com.scr01.nettool.signal.SignalQuality
import kotlin.math.roundToInt

class CellAdapter : ListAdapter<CellUiModel, CellAdapter.CellViewHolder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CellViewHolder {
        val binding = ItemCellRowBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return CellViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CellViewHolder, position: Int) {
        holder.bind(getItem(position), isLast = position == itemCount - 1)
    }

    class CellViewHolder(
        private val binding: ItemCellRowBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(cell: CellUiModel, isLast: Boolean) {
            val ctx = binding.root.context

            // Row 1: Tech · Band (left) + quiet role | 4-bar meter + dBm (right)
            val techPrefix = when (cell.rat) {
                "NR" -> "5G NR"
                "LTE" -> "4G LTE"
                "WCDMA" -> "3G"
                "TD-SCDMA" -> "3G TD"
                "GSM" -> "2G GSM"
                else -> cell.rat
            }
            binding.tvCellTitle.text = if (cell.bandLabel != "--") {
                "$techPrefix · ${cell.bandLabel}"
            } else {
                techPrefix
            }
            val titleColorRes = if (cell.isPrimary || cell.isSecondary) {
                R.color.oneui_accent
            } else {
                R.color.oneui_text_primary
            }
            binding.tvCellTitle.setTextColor(ContextCompat.getColor(ctx, titleColorRes))

            binding.tvCellRole.text = when {
                cell.rat == "NR" && cell.isPrimary -> "SA · ${ctx.getString(R.string.role_primary_short)}"
                cell.rat == "NR" && cell.isSecondary -> "NSA · ${ctx.getString(R.string.role_secondary_short)}"
                cell.isPrimary -> ctx.getString(R.string.role_primary_short)
                cell.isSecondary -> ctx.getString(R.string.role_secondary_short)
                else -> ctx.getString(R.string.role_neighbor)
            }

            val primaryPower = cell.rsrp ?: cell.rssi?.toDouble()
            val qColor = ContextCompat.getColor(ctx, qualityColorRes(cell.quality))
            binding.tvCellRsrp.text = primaryPower?.let { "${it.roundToInt()}\u00A0dBm" } ?: "--"
            binding.tvCellRsrp.setTextColor(qColor)
            binding.cellSignalBars.setSignal(RfFrequencyResolver.signalBars(primaryPower), qColor)

            // Row 2: Frequency · BW Duplex (left) | Channel (right)
            val bwDuplex = listOfNotNull(cell.bandwidthMhz, cell.duplexMode).joinToString(" ")
            val freqParts = buildList {
                RfFrequencyResolver.formatFrequencyMhz(cell.frequencyMhz)?.let { add(it.replace(" ", "\u00A0")) }
                if (bwDuplex.isNotEmpty()) add(bwDuplex)
            }
            binding.tvCellFreq.text = freqParts.joinToString(" · ").ifEmpty { "--" }

            val channelText = cell.arfcn?.let { ch ->
                val chLabel = when (cell.rat) {
                    "NR" -> "ARFCN"
                    "LTE" -> "EARFCN"
                    "WCDMA" -> "UARFCN"
                    else -> "CH"
                }
                "$chLabel\u00A0$ch"
            }
            binding.tvCellChannel.visibility = if (channelText != null) View.VISIBLE else View.GONE
            binding.tvCellChannel.text = channelText.orEmpty()

            // Row 3: Aligned flat RF columns (no nested boxes)
            val primaryTextColor = ContextCompat.getColor(ctx, R.color.oneui_text_primary)
            val m1Label = when (cell.rat) {
                "NR" -> "SS-RSRP"
                "WCDMA", "TD-SCDMA" -> "RSCP"
                "GSM", "CDMA" -> "RSSI"
                else -> "RSRP"
            }
            val m2Label = when (cell.rat) {
                "NR" -> "SS-RSRQ"
                "WCDMA", "CDMA" -> "Ec/Io"
                else -> "RSRQ"
            }
            val m3Label = if (cell.rat == "NR") "SS-SINR" else "SINR"

            binding.tvM1Label.text = m1Label
            binding.tvM1Val.text = primaryPower?.let { "${it.roundToInt()}" } ?: "--"
            binding.tvM1Val.setTextColor(if (primaryPower != null) qColor else primaryTextColor)

            binding.tvM2Label.text = m2Label
            binding.tvM2Val.text = cell.rsrq?.let { "${it.roundToInt()}" } ?: "--"
            binding.tvM2Val.setTextColor(
                if (cell.rsrq != null) ContextCompat.getColor(ctx, qualityColorRes(cell.rsrqQuality)) else primaryTextColor
            )

            binding.tvM3Label.text = m3Label
            binding.tvM3Val.text = cell.sinr?.let { "${it.roundToInt()}" } ?: "--"
            binding.tvM3Val.setTextColor(
                if (cell.sinr != null) ContextCompat.getColor(ctx, qualityColorRes(cell.sinrQuality)) else primaryTextColor
            )

            when {
                cell.rat == "NR" && cell.csiRsrp != null -> {
                    binding.colM4.visibility = View.VISIBLE
                    binding.tvM4Label.text = "CSI-RSRP"
                    binding.tvM4Val.text = "${cell.csiRsrp}"
                }
                cell.rssi != null && cell.rat != "GSM" && cell.rat != "CDMA" -> {
                    binding.colM4.visibility = View.VISIBLE
                    binding.tvM4Label.text = "RSSI"
                    binding.tvM4Val.text = "${cell.rssi}"
                }
                else -> {
                    binding.colM4.visibility = View.GONE
                }
            }

            // Row 4: Left/Right structured technical IDs
            val leftIds = buildList {
                cell.pci?.let {
                    val label = when (cell.rat) {
                        "WCDMA" -> "PSC"
                        "GSM" -> "BSIC"
                        else -> "PCI"
                    }
                    add("$label\u00A0$it")
                }
                if (cell.enbId != null && cell.sectorId != null) {
                    add("eNB\u00A0${cell.enbId}-${cell.sectorId}")
                }
            }.joinToString(" · ")

            val rightIds = buildList {
                cell.tacLac?.let {
                    val areaLabel = if (cell.rat == "LTE" || cell.rat == "NR") "TAC" else "LAC"
                    add("$areaLabel\u00A0$it")
                }
                cell.cqi?.let { add("CQI\u00A0$it") }
            }.joinToString(" · ")

            val showIdsRow = leftIds.isNotEmpty() || rightIds.isNotEmpty()
            binding.rowIds.visibility = if (showIdsRow) View.VISIBLE else View.GONE
            binding.tvIdsLeft.text = leftIds
            binding.tvIdsRight.text = rightIds

            val extraParts = buildList {
                cell.fullCellId?.let {
                    val idLabel = when (cell.rat) {
                        "LTE" -> "ECI"
                        "NR" -> "NCI"
                        else -> "CID"
                    }
                    add("$idLabel\u00A0$it")
                }
                cell.ta?.let { ta ->
                    val dist = RfFrequencyResolver.formatDistance(cell.estimatedDistanceMeters)
                    if (dist != null) add("TA\u00A0$ta\u00A0($dist)") else add("TA\u00A0$ta")
                }
                cell.vendorSummary?.let { add(it) }
            }.joinToString(" · ")
            binding.tvIdsExtra.visibility = if (extraParts.isNotEmpty()) View.VISIBLE else View.GONE
            binding.tvIdsExtra.text = extraParts

            binding.rowDivider.visibility = if (isLast) View.GONE else View.VISIBLE
        }

        private fun qualityColorRes(quality: SignalQuality): Int = when (quality) {
            SignalQuality.EXCELLENT -> R.color.signal_excellent
            SignalQuality.GOOD -> R.color.signal_good
            SignalQuality.FAIR -> R.color.signal_fair
            SignalQuality.POOR -> R.color.signal_poor
            SignalQuality.UNKNOWN -> R.color.oneui_text_primary
        }
    }

    private object Diff : DiffUtil.ItemCallback<CellUiModel>() {
        override fun areItemsTheSame(oldItem: CellUiModel, newItem: CellUiModel): Boolean =
            oldItem.rat == newItem.rat &&
                oldItem.connectionRole == newItem.connectionRole &&
                oldItem.pci == newItem.pci &&
                oldItem.arfcn == newItem.arfcn

        override fun areContentsTheSame(oldItem: CellUiModel, newItem: CellUiModel): Boolean =
            oldItem == newItem
    }
}
