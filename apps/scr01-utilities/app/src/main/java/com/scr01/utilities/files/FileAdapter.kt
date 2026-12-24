package com.scr01.utilities.files

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.scr01.utilities.R
import com.scr01.utilities.databinding.ItemFileRowBinding
import com.scr01.utilities.hardware.HardwareParsers
import com.scr01.utilities.root.FileStatParcel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileAdapter(
    private val onClick: (FileStatParcel) -> Unit,
    private val onLongClick: (FileStatParcel) -> Unit,
    private val onMenuClick: (FileStatParcel) -> Unit
) : RecyclerView.Adapter<FileAdapter.VH>() {

    private val items = mutableListOf<FileStatParcel>()
    private var selectedPaths = emptySet<String>()
    private val dateFmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US)

    fun submit(list: List<FileStatParcel>, selected: Set<String>) {
        items.clear()
        items.addAll(list)
        selectedPaths = selected
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemFileRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], position == items.lastIndex)
    }

    inner class VH(private val b: ItemFileRowBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(entry: FileStatParcel, isLast: Boolean) {
            val ctx = b.root.context
            b.tvFileName.text = entry.name
            val sizeStr = if (entry.isDir) ctx.getString(R.string.files_type_dir) else HardwareParsers.formatBytes(entry.size)
            val dateStr = if (entry.mtimeSec > 0) dateFmt.format(Date(entry.mtimeSec * 1000L)) else ""
            val linkSuffix = if (entry.isSymlink && entry.symlinkTarget.isNotEmpty()) " → ${entry.symlinkTarget}" else ""
            b.tvFileMeta.text = "$sizeStr · ${entry.permissionsOctal()} · $dateStr$linkSuffix"

            val (iconRes, tintRes) = when {
                entry.isSymlink -> R.drawable.ic_symlink to R.color.signal_excellent
                entry.isDir -> R.drawable.ic_folder to R.color.oneui_accent
                ArchiveEngine.isSupportedArchive(entry.name) -> R.drawable.ic_archive to R.color.oneui_warning_text
                else -> R.drawable.ic_file to R.color.oneui_text_secondary
            }
            b.ivFileIcon.setImageResource(iconRes)
            b.ivFileIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, tintRes))

            val multi = selectedPaths.isNotEmpty()
            b.cbFileSelect.visibility = if (multi) View.VISIBLE else View.GONE
            b.btnFileMenu.visibility = if (multi) View.GONE else View.VISIBLE
            b.cbFileSelect.isChecked = entry.path in selectedPaths
            b.cbFileSelect.setOnClickListener { onLongClick(entry) }
            b.btnFileMenu.setOnClickListener { onMenuClick(entry) }
            b.fileRowDivider.visibility = if (isLast) View.GONE else View.VISIBLE

            b.root.setOnClickListener { onClick(entry) }
            b.root.setOnLongClickListener {
                onLongClick(entry)
                true
            }
        }
    }
}
