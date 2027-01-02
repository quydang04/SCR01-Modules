package com.scr01.utilities

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.scr01.utilities.databinding.ActivityMainBinding
import com.scr01.utilities.databinding.DialogAboutBinding
import com.scr01.utilities.files.FilesPageController
import com.scr01.utilities.hardware.HardwarePageController
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.RootConnectionState
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.service.GuardForegroundService
import com.scr01.utilities.sms.SmsNotificationHelper
import com.scr01.utilities.sms.SmsPageController
import com.scr01.utilities.telegram.TelegramBotService
import com.scr01.utilities.tweaks.TweaksPageController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var hardwareCtrl: HardwarePageController
    private lateinit var smsCtrl: SmsPageController
    private lateinit var filesCtrl: FilesPageController
    private lateinit var tweaksCtrl: TweaksPageController

    private var activeTab = TAB_HARDWARE
    private var updatingNav = false
    private var autoGrantAttempted = false
    private var servicesSynced = false
    private val prefs by lazy { getSharedPreferences("scr01_utilities_prefs", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyTheme(prefs.getString(KEY_THEME, "SYSTEM") ?: "SYSTEM")
        applyLang(prefs.getString(KEY_LANG, "system") ?: "system")
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        hardwareCtrl = HardwarePageController(this, binding.hardwarePage, lifecycleScope)
        smsCtrl = SmsPageController(this, binding.smsPage, lifecycleScope) { inSelection ->
            binding.topBar?.visibility = if (inSelection) View.GONE else View.VISIBLE
        }
        filesCtrl = FilesPageController(this, binding.filesPage, lifecycleScope)
        tweaksCtrl = TweaksPageController(this, binding.tweaksPage, lifecycleScope)

        setupHeader()
        setupBottomNav()
        binding.btnRootRetry.setOnClickListener { RootBridge.retryNow() }

        handleOpenTabIntent(intent)
        SmsNotificationHelper.ensureChannel(this)
        RootBridge.init(applicationContext)
        observeRootState()
        startPolling()
    }

    override fun onStart() {
        super.onStart()
        smsCtrl.startObserving()
    }

    override fun onResume() {
        super.onResume()
        if (activeTab == TAB_SMS) {
            lifecycleScope.launch { smsCtrl.refresh() }
        }
    }

    override fun onStop() {
        smsCtrl.stopObserving()
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (activeTab == TAB_SMS && smsCtrl.isInSelectionMode()) {
            smsCtrl.clearSelection()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenTabIntent(intent)
    }

    private fun handleOpenTabIntent(intent: Intent?) {
        val target = when (intent?.getStringExtra(EXTRA_OPEN_TAB)?.lowercase(Locale.US)) {
            "sms" -> TAB_SMS
            "files" -> TAB_FILES
            "tweaks" -> TAB_TWEAKS
            "hardware" -> TAB_HARDWARE
            else -> activeTab
        }
        selectTab(target)
    }

    private fun setupHeader() {
        binding.btnRefresh.setOnClickListener {
            lifecycleScope.launch {
                when (activeTab) {
                    TAB_HARDWARE -> hardwareCtrl.refresh(forceStatic = true)
                    TAB_SMS -> smsCtrl.refresh()
                    TAB_FILES -> filesCtrl.refresh()
                    TAB_TWEAKS -> tweaksCtrl.refresh(forceGeo = true)
                }
            }
        }
        binding.btnMore.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menuInflater.inflate(R.menu.menu_overflow, popup.menu)
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.menu_language -> {
                        val cur = prefs.getString(KEY_LANG, "system")
                        val next = if (cur == "vi") "en" else "vi"
                        prefs.edit().putString(KEY_LANG, next).apply()
                        applyLang(next)
                        true
                    }
                    R.id.menu_theme -> {
                        val next = when (prefs.getString(KEY_THEME, "SYSTEM")) {
                            "SYSTEM" -> "DARK"
                            "DARK" -> "LIGHT"
                            else -> "SYSTEM"
                        }
                        prefs.edit().putString(KEY_THEME, next).apply()
                        applyTheme(next)
                        val msg = when (next) {
                            "DARK" -> R.string.theme_dark
                            "LIGHT" -> R.string.theme_light
                            else -> R.string.theme_system
                        }
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        true
                    }
                    R.id.menu_sms_ims -> {
                        smsCtrl.showSmsImsDialog()
                        true
                    }
                    R.id.menu_root_info -> {
                        val connected = RootBridge.isConnected()
                        AlertDialog.Builder(this)
                            .setTitle(R.string.menu_root_info)
                            .setMessage(if (connected) R.string.root_status_connected else R.string.root_status_missing)
                            .setPositiveButton(R.string.action_ok, null)
                            .show()
                        true
                    }
                    R.id.menu_about -> {
                        showAboutDialog()
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }
    }

    private fun showAboutDialog() {
        val aboutBinding = DialogAboutBinding.inflate(layoutInflater)
        aboutBinding.tvAboutVersion.text = getString(
            R.string.about_version_fmt,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        aboutBinding.tvAboutPackage.text = BuildConfig.APPLICATION_ID
        aboutBinding.rowAboutGithub.setOnClickListener { openGitHubRepo() }
        aboutBinding.rowAboutGithub.setOnLongClickListener {
            copyGitHubUrl()
            true
        }
        AlertDialog.Builder(this)
            .setView(aboutBinding.root)
            .setNeutralButton(R.string.about_action_github) { _, _ -> openGitHubRepo() }
            .setPositiveButton(R.string.action_close, null)
            .show()
    }

    private fun openGitHubRepo() {
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_REPO_URL))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            startActivity(viewIntent)
        }.onFailure {
            copyGitHubUrl()
        }
    }

    private fun copyGitHubUrl() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("GitHub", GITHUB_REPO_URL))
        Toast.makeText(this, getString(R.string.about_copied_github), Toast.LENGTH_SHORT).show()
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            if (updatingNav) return@setOnItemSelectedListener true
            when (item.itemId) {
                R.id.nav_hardware -> { selectTab(TAB_HARDWARE, syncBottomNav = false); true }
                R.id.nav_sms -> { selectTab(TAB_SMS, syncBottomNav = false); true }
                R.id.nav_files -> { selectTab(TAB_FILES, syncBottomNav = false); true }
                R.id.nav_tweaks -> { selectTab(TAB_TWEAKS, syncBottomNav = false); true }
                else -> false
            }
        }
    }

    private fun selectTab(tab: Int, syncBottomNav: Boolean = true) {
        if (activeTab == TAB_SMS && tab != TAB_SMS && smsCtrl.isInSelectionMode()) {
            smsCtrl.clearSelection()
        }
        activeTab = tab
        binding.hardwarePage.root.visibility = if (tab == TAB_HARDWARE) View.VISIBLE else View.GONE
        binding.smsPage.root.visibility = if (tab == TAB_SMS) View.VISIBLE else View.GONE
        binding.filesPage.root.visibility = if (tab == TAB_FILES) View.VISIBLE else View.GONE
        binding.tweaksPage.root.visibility = if (tab == TAB_TWEAKS) View.VISIBLE else View.GONE

        if (syncBottomNav) {
            val itemId = when (tab) {
                TAB_SMS -> R.id.nav_sms
                TAB_FILES -> R.id.nav_files
                TAB_TWEAKS -> R.id.nav_tweaks
                else -> R.id.nav_hardware
            }
            if (binding.bottomNav.selectedItemId != itemId) {
                updatingNav = true
                try {
                    binding.bottomNav.selectedItemId = itemId
                } finally {
                    updatingNav = false
                }
            }
        }
        lifecycleScope.launch {
            when (tab) {
                TAB_HARDWARE -> hardwareCtrl.refresh(forceStatic = false)
                TAB_SMS -> smsCtrl.refresh()
                TAB_FILES -> filesCtrl.refresh()
                TAB_TWEAKS -> tweaksCtrl.refresh()
            }
        }
    }

    private fun observeRootState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                RootBridge.state.collect { state ->
                    when (state) {
                        RootConnectionState.CONNECTED -> {
                            binding.cardRootBanner.visibility = View.GONE
                            if (!autoGrantAttempted) {
                                val required = listOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.READ_PHONE_STATE,
                                    Manifest.permission.READ_SMS,
                                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                                )
                                val missing = required.any {
                                    ContextCompat.checkSelfPermission(this@MainActivity, it) != PackageManager.PERMISSION_GRANTED
                                }
                                if (missing) {
                                    autoGrantAttempted = true
                                    withContext(Dispatchers.IO) {
                                        RootBridge.exec(StructuredCommands.CMD_PM_GRANT_SELF, arrayOf(packageName), 6000)
                                    }
                                }
                            }
                            if (!servicesSynced) {
                                servicesSynced = true
                                lifecycleScope.launch(Dispatchers.IO) {
                                    GuardForegroundService.ensureRunning(applicationContext)
                                    TelegramBotService.ensureRunning(applicationContext)
                                }
                            }
                            when (activeTab) {
                                TAB_HARDWARE -> hardwareCtrl.refresh(forceStatic = true)
                                TAB_SMS -> smsCtrl.refresh()
                                TAB_FILES -> filesCtrl.refresh()
                                TAB_TWEAKS -> tweaksCtrl.refresh()
                            }
                        }
                        RootConnectionState.RECONNECTING -> {
                            binding.cardRootBanner.visibility = View.VISIBLE
                            binding.tvRootBanner.setText(R.string.root_banner_reconnecting)
                        }
                        RootConnectionState.NO_ROOT_WAITING -> {
                            binding.cardRootBanner.visibility = View.VISIBLE
                            binding.tvRootBanner.setText(R.string.root_banner_waiting)
                        }
                        RootConnectionState.CHECKING, RootConnectionState.BINDING -> {
                            // Keep current visibility calm without flicker
                        }
                    }
                }
            }
        }
    }

    private fun startPolling() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    if (activeTab == TAB_HARDWARE && !hardwareCtrl.isStaticTabActive()) {
                        hardwareCtrl.refresh(forceStatic = false)
                    }
                    delay(2_500L)
                }
            }
        }
    }

    private fun applyTheme(mode: String) {
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                "DARK" -> AppCompatDelegate.MODE_NIGHT_YES
                "LIGHT" -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    private fun applyLang(code: String) {
        val locales = when (code) {
            "vi" -> LocaleListCompat.forLanguageTags("vi")
            "en" -> LocaleListCompat.forLanguageTags("en")
            else -> LocaleListCompat.getEmptyLocaleList()
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    companion object {
        const val EXTRA_OPEN_TAB = "open_tab"
        private const val TAB_HARDWARE = 0
        private const val TAB_SMS = 1
        private const val TAB_FILES = 2
        private const val TAB_TWEAKS = 3
        private const val KEY_THEME = "theme_mode"
        private const val KEY_LANG = "lang_code"
        private const val GITHUB_REPO_URL = "https://github.com/quydang04/SCR01-Modules"
    }
}
