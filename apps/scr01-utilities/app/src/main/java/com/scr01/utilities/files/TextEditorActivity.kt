package com.scr01.utilities.files

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.scr01.utilities.R
import com.scr01.utilities.databinding.ActivityTextEditorBinding
import com.scr01.utilities.root.PathSafetyGuard
import com.scr01.utilities.root.RootBridge
import kotlinx.coroutines.launch
import java.io.File

class TextEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTextEditorBinding
    private val engine = RootFileEngine()
    private var filePath: String = ""
    private var originalMode: Int? = null
    private var originalUid: Int? = null
    private var originalGid: Int? = null
    private var readOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTextEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        filePath = intent.getStringExtra(EXTRA_PATH).orEmpty()
        binding.tvEditorTitle.text = filePath.substringAfterLast('/')
        binding.btnEditorBack.setOnClickListener { finish() }
        RootBridge.init(applicationContext)

        if (filePath.isEmpty()) {
            finish()
            return
        }

        lifecycleScope.launch {
            val st = engine.stat(filePath)
            val size = st?.size ?: runCatching { File(filePath).length() }.getOrDefault(0L)
            originalMode = st?.mode?.and(0x0FFF)
            originalUid = st?.uid
            originalGid = st?.gid

            if (size > TWO_MB) {
                Toast.makeText(this@TextEditorActivity, R.string.files_editor_too_large, Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }

            val blocked = !PathSafetyGuard.isWritable(filePath)
            readOnly = size > ONE_MB || blocked
            binding.etEditorContent.isEnabled = !readOnly
            binding.btnEditorSave.visibility = if (readOnly) View.GONE else View.VISIBLE
            binding.tvEditorSub.text = when {
                blocked -> getString(R.string.files_blocked_path)
                size > ONE_MB -> getString(R.string.files_editor_readonly)
                else -> filePath
            }

            val readCap = if (size > ONE_MB) PREVIEW_CAP_BYTES else ONE_MB.toInt()
            when (val res = engine.readTextLimited(filePath, readCap)) {
                is FileOpResult.Ok -> binding.etEditorContent.setText(res.value)
                is FileOpResult.Err -> {
                    val msg = if (res.message == "BINARY") {
                        getString(R.string.files_editor_binary)
                    } else {
                        getString(R.string.files_error, res.message)
                    }
                    Toast.makeText(this@TextEditorActivity, msg, Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }

        binding.btnEditorSave.setOnClickListener {
            if (readOnly) return@setOnClickListener
            val text = binding.etEditorContent.text?.toString().orEmpty()
            lifecycleScope.launch {
                when (val res = engine.writeTextAtomic(filePath, text, originalMode, originalUid, originalGid)) {
                    is FileOpResult.Ok -> Toast.makeText(this@TextEditorActivity, R.string.files_saved, Toast.LENGTH_SHORT).show()
                    is FileOpResult.Err -> Toast.makeText(this@TextEditorActivity, getString(R.string.files_error, res.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    companion object {
        const val EXTRA_PATH = "path"
        private const val ONE_MB = 1024L * 1024L
        private const val TWO_MB = 2L * 1024L * 1024L
        private const val PREVIEW_CAP_BYTES = 128 * 1024

        fun launch(context: Context, path: String) {
            context.startActivity(Intent(context, TextEditorActivity::class.java).putExtra(EXTRA_PATH, path))
        }
    }
}
