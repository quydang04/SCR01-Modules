package com.scr01.nettool

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.telephony.TelephonyManager
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.scr01.nettool.databinding.ActivityMainBinding
import com.scr01.nettool.databinding.DialogAboutBinding
import com.scr01.nettool.databinding.DialogTagVendorBinding
import com.scr01.nettool.service.TtlUiState
import com.scr01.nettool.signal.CellVendorDb
import com.scr01.nettool.signal.RfFrequencyResolver
import com.scr01.nettool.signal.SignalQuality
import com.scr01.nettool.signal.SignalSnapshot
import com.scr01.nettool.signal.VendorEntry
import com.scr01.nettool.ttl.HotspotBackend
import com.scr01.nettool.ttl.TtlMode
import com.scr01.nettool.ttl.TtlPreferences
import com.scr01.nettool.ui.CellAdapter
import com.scr01.nettool.ui.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: TtlPreferences
    private val viewModel: MainViewModel by viewModels()
    private val cellAdapter = CellAdapter()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private var updatingTtlUi = false
    private var lastAppliedInputTtl: Int? = null

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        lifecycleScope.launch { viewModel.refreshSignal() }
    }

    private val importDbLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.onSuccess { text ->
            if (!text.isNullOrBlank()) {
                val res = viewModel.importVendorText(text, replace = false)
                Toast.makeText(
                    this,
                    getString(R.string.toast_vendor_imported, res.importedCount, res.skippedCount),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }.onFailure { err ->
            Toast.makeText(
                this,
                getString(R.string.toast_vendor_error, err.message ?: err.javaClass.simpleName),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val exportDbLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(viewModel.exportVendorJson())
            }
        }.onSuccess {
            Toast.makeText(this, getString(R.string.toast_vendor_exported), Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            Toast.makeText(
                this,
                getString(R.string.toast_vendor_error, err.message ?: err.javaClass.simpleName),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = TtlPreferences(this)
        applySavedTheme(prefs.getThemeMode())
        applySavedLanguage(prefs.getLanguageCode())
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupHeaderControls()
        setupBottomNav()
        setupSignalPage()
        setupTtlPage()
        handleOpenTabIntent(intent)
        observeState()
        startSignalPolling()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenTabIntent(intent)
    }

    private fun handleOpenTabIntent(intent: Intent?) {
        when (intent?.getStringExtra(EXTRA_OPEN_TAB)?.lowercase(Locale.US)) {
            TAB_VALUE_TTL -> {
                viewModel.selectTab(MainViewModel.TAB_TTL)
                viewModel.refreshAll()
            }
            TAB_VALUE_SIGNAL -> {
                viewModel.selectTab(MainViewModel.TAB_SIGNAL)
                lifecycleScope.launch { viewModel.refreshSignal() }
            }
        }
    }

    private fun setupHeaderControls() {
        binding.btnRefresh.setOnClickListener {
            viewModel.refreshAll()
        }

        binding.btnMore.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menuInflater.inflate(R.menu.menu_overflow, popup.menu)
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.menu_vendor_db -> {
                        showVendorDbDialog()
                        true
                    }
                    R.id.menu_language -> {
                        val next = if (currentLangIsVietnamese()) {
                            TtlPreferences.LANG_EN
                        } else {
                            TtlPreferences.LANG_VI
                        }
                        prefs.setLanguageCode(next)
                        applySavedLanguage(next)
                        true
                    }
                    R.id.menu_theme -> {
                        val next = when (prefs.getThemeMode()) {
                            TtlPreferences.THEME_SYSTEM -> TtlPreferences.THEME_DARK
                            TtlPreferences.THEME_DARK -> TtlPreferences.THEME_LIGHT
                            else -> TtlPreferences.THEME_SYSTEM
                        }
                        prefs.setThemeMode(next)
                        applySavedTheme(next)
                        val label = when (next) {
                            TtlPreferences.THEME_DARK -> getString(R.string.theme_dark)
                            TtlPreferences.THEME_LIGHT -> getString(R.string.theme_light)
                            else -> getString(R.string.theme_system)
                        }
                        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
                        true
                    }
                    R.id.menu_root_info -> {
                        showRootDialog()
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

    private fun showRootDialog() {
        val hasRoot = viewModel.ttlState.value.status.rootAvailable
        AlertDialog.Builder(this)
            .setTitle(R.string.root_dialog_title)
            .setMessage(if (hasRoot) R.string.root_dialog_ok_body else R.string.root_dialog_body)
            .setPositiveButton(R.string.action_ok, null)
            .show()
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
            when (item.itemId) {
                R.id.nav_signal -> {
                    viewModel.selectTab(MainViewModel.TAB_SIGNAL)
                    lifecycleScope.launch { viewModel.refreshSignal() }
                    true
                }
                R.id.nav_ttl -> {
                    viewModel.selectTab(MainViewModel.TAB_TTL)
                    true
                }
                else -> false
            }
        }
    }

    private fun setupSignalPage() {
        val sp = binding.signalPage
        sp.neighborsCard.rvCells.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = cellAdapter
            itemAnimator = null
        }

        sp.heroCard.btnGrantRoot.setOnClickListener {
            viewModel.autoGrantPermissionsViaRoot()
        }

        sp.heroCard.btnRequestPerm.setOnClickListener {
            val snap = viewModel.signalState.value
            if (snap != null && !snap.hasPermission) {
                permLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.READ_PHONE_STATE
                    )
                )
            } else {
                runCatching {
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
            }
        }

        sp.detailsCard.rowVendorDb.setOnClickListener {
            val snap = viewModel.signalState.value
            if (snap?.vendorMatch == null && snap?.primaryCell != null) {
                showTagCurrentCellDialog()
            } else {
                showVendorDbDialog()
            }
        }

        sp.detailsCard.rowCellmapper.setOnClickListener {
            val snap = viewModel.signalState.value
            val primary = snap?.primaryCell
            val searchId = primary?.enbId?.toString() ?: primary?.fullCellId
            if (!searchId.isNullOrBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Cell eNB", searchId))
                Toast.makeText(
                    this,
                    getString(R.string.toast_copied_enb_cellmapper, searchId),
                    Toast.LENGTH_LONG
                ).show()
            }
            val url = CellVendorDb.buildCellMapperUrl(snap?.plmn, primary?.rat)
                ?: "https://www.cellmapper.net/map"
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                startActivity(viewIntent)
            }.onFailure {
                Toast.makeText(this, url, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showVendorDbDialog() {
        val count = viewModel.getVendorDbCount()
        val items = mutableListOf(
            getString(R.string.vendor_action_tag),
            getString(R.string.vendor_action_import_file),
            getString(R.string.vendor_action_import_paste),
            getString(R.string.vendor_action_export),
            getString(R.string.vendor_action_format)
        )
        if (count > 0) {
            items.add(getString(R.string.vendor_action_clear))
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.vendor_db_title, count))
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> showTagCurrentCellDialog()
                    1 -> launchImportFile()
                    2 -> showPasteImportDialog()
                    3 -> launchExportFile()
                    4 -> AlertDialog.Builder(this)
                        .setTitle(R.string.vendor_action_format)
                        .setMessage(R.string.vendor_format_guide)
                        .setPositiveButton(R.string.action_ok, null)
                        .show()
                    5 -> confirmClearVendorDb(count)
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showTagCurrentCellDialog() {
        val snap = viewModel.signalState.value
        val primary = snap?.primaryCell
        val plmn = snap?.plmn
        if (primary == null || plmn.isNullOrBlank()) {
            Toast.makeText(this, getString(R.string.vendor_tag_no_cell), Toast.LENGTH_SHORT).show()
            return
        }

        val dbBinding = DialogTagVendorBinding.inflate(layoutInflater)
        val enbVal = primary.enbId?.toLong() ?: primary.fullCellId?.toLongOrNull()
        val tacVal = primary.tacLac
        val existing = snap.vendorMatch?.entry

        dbBinding.tvTagContext.text = buildList {
            add("PLMN $plmn")
            tacVal?.let { add("TAC $it") }
            enbVal?.let { add("eNB $it") }
        }.joinToString(" · ")

        if (enbVal == null) {
            dbBinding.rbScopeEnb.isEnabled = false
            dbBinding.rbScopeTac.isChecked = true
        }
        existing?.let {
            dbBinding.etVendor.setText(it.vendor)
            dbBinding.etRegion.setText(it.region)
            dbBinding.etNote.setText(it.note)
        }

        val chips = listOf(
            dbBinding.chipEricsson to "Ericsson",
            dbBinding.chipNokia to "Nokia",
            dbBinding.chipHuawei to "Huawei",
            dbBinding.chipZte to "ZTE",
            dbBinding.chipSamsung to "Samsung",
            dbBinding.chipVht to "VHT"
        )
        chips.forEach { (view, name) ->
            view.setOnClickListener {
                dbBinding.etVendor.setText(name)
                dbBinding.etVendor.setSelection(name.length)
            }
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.vendor_tag_title)
            .setView(dbBinding.root)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val vendor = dbBinding.etVendor.text?.toString()?.trim().orEmpty()
                if (vendor.isEmpty()) {
                    Toast.makeText(this, getString(R.string.toast_vendor_required), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val matchEnb = dbBinding.rbScopeEnb.isChecked && enbVal != null
                val entry = VendorEntry(
                    plmn = plmn,
                    tac = tacVal,
                    enb = if (matchEnb) enbVal else null,
                    vendor = vendor,
                    region = dbBinding.etRegion.text?.toString()?.trim().orEmpty(),
                    note = dbBinding.etNote.text?.toString()?.trim().orEmpty()
                )
                viewModel.saveVendorEntry(entry)
                Toast.makeText(this, getString(R.string.toast_vendor_saved, vendor), Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton(R.string.action_manage_db) { _, _ ->
                showVendorDbDialog()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun launchImportFile() {
        try {
            importDbLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
        } catch (_: ActivityNotFoundException) {
            showPasteImportDialog()
        }
    }

    private fun launchExportFile() {
        try {
            exportDbLauncher.launch("scr01_cell_vendors.json")
        } catch (_: ActivityNotFoundException) {
            AlertDialog.Builder(this)
                .setTitle(R.string.vendor_action_export)
                .setMessage(viewModel.exportVendorJson())
                .setPositiveButton(R.string.action_ok, null)
                .show()
        }
    }

    private fun showPasteImportDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            hint = "plmn,tac,enb,vendor,region,note"
            setPadding(40, 24, 40, 24)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.vendor_action_import_paste)
            .setView(input)
            .setPositiveButton(R.string.action_import) { _, _ ->
                val raw = input.text?.toString().orEmpty()
                val res = viewModel.importVendorText(raw, replace = false)
                Toast.makeText(
                    this,
                    getString(R.string.toast_vendor_imported, res.importedCount, res.skippedCount),
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun confirmClearVendorDb(count: Int) {
        AlertDialog.Builder(this)
            .setTitle(R.string.vendor_action_clear)
            .setMessage(getString(R.string.vendor_clear_confirm, count))
            .setPositiveButton(R.string.action_ok) { _, _ ->
                viewModel.clearVendorDb()
                Toast.makeText(this, getString(R.string.toast_vendor_cleared), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun setupTtlPage() {
        val tc = binding.ttlPage.controlsCard
        val to = binding.ttlPage.optionsCard

        tc.masterSwitchBar.setOnClickListener {
            tc.switchMaster.isChecked = !tc.switchMaster.isChecked
        }

        tc.switchMaster.setOnCheckedChangeListener { _, isChecked ->
            if (!updatingTtlUi) {
                viewModel.setMasterEnabled(isChecked)
            }
        }

        tc.btnPreset64.setOnClickListener {
            tc.etTtlValue.setText("64")
            viewModel.applyTtlValue(64)
        }
        tc.btnPreset65.setOnClickListener {
            tc.etTtlValue.setText("65")
            viewModel.applyTtlValue(65)
        }
        tc.btnPreset128.setOnClickListener {
            tc.etTtlValue.setText("128")
            viewModel.applyTtlValue(128)
        }

        tc.btnApplyTtl.setOnClickListener {
            val parsed = tc.etTtlValue.text?.toString()?.trim()?.toIntOrNull()
            if (parsed == null || parsed !in 1..255) {
                Toast.makeText(this, getString(R.string.hint_invalid_ttl), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            viewModel.applyTtlValue(parsed)
        }

        tc.rgTtlMode.setOnCheckedChangeListener { _, checkedId ->
            if (updatingTtlUi) return@setOnCheckedChangeListener
            val mode = when (checkedId) {
                R.id.rb_mode_sysctl -> TtlMode.SYSCTL_ONLY
                R.id.rb_mode_hotspot -> TtlMode.HOTSPOT_ONLY
                else -> TtlMode.AUTO
            }
            viewModel.updateTtlConfig { it.copy(mode = mode) }
        }

        to.switchIpv6.setOnCheckedChangeListener { _, checked ->
            if (!updatingTtlUi) {
                viewModel.updateTtlConfig { it.copy(applyIpv6 = checked) }
            }
        }
        to.switchBoot.setOnCheckedChangeListener { _, checked ->
            if (!updatingTtlUi) {
                viewModel.updateTtlConfig { it.copy(applyOnBoot = checked) }
            }
        }
        to.switchKeepalive.setOnCheckedChangeListener { _, checked ->
            if (!updatingTtlUi) {
                viewModel.updateTtlConfig { it.copy(keepAlive = checked) }
            }
        }
        to.switchOffload.setOnCheckedChangeListener { _, checked ->
            if (!updatingTtlUi) {
                viewModel.updateTtlConfig { it.copy(disableTetherOffload = checked) }
            }
        }

        to.rowRootStatus.setOnClickListener {
            showRootDialog()
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.selectedTab.collect { tab ->
                        val isSignal = tab == MainViewModel.TAB_SIGNAL
                        binding.signalPage.root.visibility = if (isSignal) View.VISIBLE else View.GONE
                        binding.ttlPage.root.visibility = if (isSignal) View.GONE else View.VISIBLE
                        val targetItemId = if (isSignal) R.id.nav_signal else R.id.nav_ttl
                        if (binding.bottomNav.selectedItemId != targetItemId) {
                            binding.bottomNav.selectedItemId = targetItemId
                        }
                    }
                }
                launch {
                    viewModel.signalState.collect { snap ->
                        if (snap != null) renderSignal(snap)
                    }
                }
                launch {
                    viewModel.ttlState.collect { state ->
                        renderTtl(state)
                    }
                }
            }
        }
    }

    private fun startSignalPolling() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    if (viewModel.selectedTab.value == MainViewModel.TAB_SIGNAL) {
                        viewModel.refreshSignal()
                    }
                    delay(2_000L)
                }
            }
        }
    }

    private fun renderSignal(snap: SignalSnapshot) {
        val hero = binding.signalPage.heroCard
        val allCellsCard = binding.signalPage.neighborsCard
        val det = binding.signalPage.detailsCard
        val chartCard = binding.signalPage.chartCard

        // Permission / Location banner
        val showWarning = !snap.hasPermission || !snap.locationEnabled
        hero.cardPermWarning.visibility = if (showWarning) View.VISIBLE else View.GONE
        if (showWarning) {
            hero.tvPermDesc.text = if (!snap.hasPermission) {
                getString(R.string.perm_banner_desc)
            } else {
                getString(R.string.loc_banner_desc)
            }
            hero.btnRequestPerm.text = if (!snap.hasPermission) {
                getString(R.string.action_request_perm)
            } else {
                getString(R.string.action_enable_location)
            }
        }

        // Hero summary (calm plain text, zero badges/pills)
        hero.tvOperator.text = if (snap.plmn != null) {
            "${snap.operatorName} (${snap.plmn})"
        } else {
            snap.operatorName
        }
        hero.tvRatBadge.text = if (snap.isRoaming) {
            "${snap.networkModeBadge} · ${getString(R.string.badge_roaming)}"
        } else {
            snap.networkModeBadge
        }

        val primary = snap.primaryCell
        if (primary != null) {
            val bwDuplex = listOfNotNull(primary.bandwidthMhz, primary.duplexMode).joinToString(" ")
            val bandLine = buildList {
                add("${primary.rat} ${primary.bandLabel}")
                RfFrequencyResolver.formatFrequencyMhz(primary.frequencyMhz)?.let { add(it.replace(" ", "\u00A0")) }
                if (bwDuplex.isNotEmpty()) add(bwDuplex)
            }.joinToString(" · ")
            hero.tvBandSummary.text = bandLine

            val qColor = qualityColor(primary.quality)
            hero.signalBars.setSignal(RfFrequencyResolver.signalBars(primary.rsrp), qColor)
            hero.tvQualityLabel.text = qualityLabel(primary.quality)
            hero.tvQualityLabel.setTextColor(qColor)

            val metaParts = buildList {
                if (snap.caBands.size > 1) {
                    add("CA\u00A0${snap.caBands.joinToString("+")}")
                }
                primary.arfcn?.let {
                    val chName = if (primary.rat == "NR") "ARFCN" else "EARFCN"
                    add("$chName\u00A0$it")
                }
            }
            hero.tvMetaLine.text = if (metaParts.isNotEmpty()) "· " + metaParts.joinToString(" · ") else ""

            hero.tvRsrp.text = primary.rsrp?.let { "${it.roundToInt()}" } ?: "--"
            hero.tvRsrp.setTextColor(qColor)
            hero.tvRsrq.text = primary.rsrq?.let { "${it.roundToInt()}" } ?: "--"
            hero.tvRsrq.setTextColor(qualityColor(primary.rsrqQuality))
            hero.tvSinr.text = primary.sinr?.let { "${it.roundToInt()}" } ?: "--"
            hero.tvSinr.setTextColor(qualityColor(primary.sinrQuality))
            hero.tvRssi.text = primary.rssi?.toString() ?: "--"
        } else {
            val neutral = ContextCompat.getColor(this, R.color.oneui_text_primary)
            val secondary = ContextCompat.getColor(this, R.color.oneui_text_secondary)
            hero.tvBandSummary.text = "--"
            hero.signalBars.setSignal(0, secondary)
            hero.tvQualityLabel.text = getString(R.string.quality_unknown)
            hero.tvQualityLabel.setTextColor(secondary)
            hero.tvMetaLine.text = ""
            hero.tvRsrp.text = "--"
            hero.tvRsrq.text = "--"
            hero.tvSinr.text = "--"
            hero.tvRssi.text = "--"
            hero.tvRsrp.setTextColor(neutral)
            hero.tvRsrq.setTextColor(neutral)
            hero.tvSinr.setTextColor(neutral)
        }

        hero.tvSignalUpdated.text = getString(R.string.label_updated, timeFormat.format(Date(snap.updatedAtMs)))

        // All Cells (4G + 5G SA/NSA + Neighbors) in full detail
        allCellsCard.tvNeighborsHeader.text = getString(R.string.section_all_cells, snap.allCells.size)
        allCellsCard.tvNeighborsEmpty.visibility = if (snap.allCells.isEmpty()) View.VISIBLE else View.GONE
        cellAdapter.submitList(snap.allCells)

        // Network Details table (clean One UI Settings style)
        det.tvDetNetMode.text = snap.networkModeBadge
        det.tvDetOperator.text = if (snap.plmn != null) "${snap.operatorName} (${snap.plmn})" else snap.operatorName
        det.tvDetSim.text = snap.simCarrierName ?: "--"
        det.tvDetBw.text = snap.totalBandwidthMhz ?: primary?.bandwidthMhz ?: "--"
        det.tvDetCellCounts.text = snap.cellCountSummary
        det.tvDetDataState.text = dataStateLabel(snap.dataStateCode)
        det.tvDetSpeed.text = "↓ ${RfFrequencyResolver.formatSpeed(snap.rxBytesPerSec)}  ↑ ${RfFrequencyResolver.formatSpeed(snap.txBytesPerSec)}"
        det.tvDetMobileIp.text = snap.mobileIp ?: "--"
        det.tvDetHotspotIp.text = snap.hotspotIp ?: "--"
        det.tvDetPubIpv4.text = snap.publicIpv4 ?: "--"
        det.tvDetPubIpv6.text = snap.publicIpv6 ?: "--"
        det.tvDetGeoip.text = snap.geoIpSummary ?: "--"
        val vendorMatch = snap.vendorMatch
        if (vendorMatch != null) {
            det.tvDetVendor.text = vendorMatch.formatSummary()
            det.tvDetVendor.setTextColor(ContextCompat.getColor(this, R.color.oneui_text_primary))
        } else {
            det.tvDetVendor.text = getString(R.string.vendor_not_in_db)
            det.tvDetVendor.setTextColor(ContextCompat.getColor(this, R.color.oneui_accent))
        }

        // Minimalist RSRP History chart
        val hist = snap.rsrpHistory
        chartCard.chartRsrp.setSamples(hist)
        if (hist.isNotEmpty()) {
            val minV = hist.minOrNull() ?: 0
            val maxV = hist.maxOrNull() ?: 0
            val avgV = hist.average().roundToInt()
            chartCard.tvChartStats.text = "Min $minV / Avg $avgV / Max $maxV dBm"
        } else {
            chartCard.tvChartStats.text = "--"
        }
    }

    private fun renderTtl(state: TtlUiState) {
        val cfg = state.config
        val st = state.status
        val tc = binding.ttlPage.controlsCard
        val to = binding.ttlPage.optionsCard

        updatingTtlUi = true
        try {
            tc.switchMaster.isChecked = cfg.enabled
            to.switchIpv6.isChecked = cfg.applyIpv6
            to.switchBoot.isChecked = cfg.applyOnBoot
            to.switchKeepalive.isChecked = cfg.keepAlive
            to.switchOffload.isChecked = cfg.disableTetherOffload

            val targetRadioId = when (cfg.mode) {
                TtlMode.SYSCTL_ONLY -> R.id.rb_mode_sysctl
                TtlMode.HOTSPOT_ONLY -> R.id.rb_mode_hotspot
                TtlMode.AUTO -> R.id.rb_mode_auto
            }
            if (tc.rgTtlMode.checkedRadioButtonId != targetRadioId) {
                tc.rgTtlMode.check(targetRadioId)
            }

            if (lastAppliedInputTtl != cfg.ttlValue && !tc.etTtlValue.hasFocus()) {
                tc.etTtlValue.setText(cfg.ttlValue.toString())
                lastAppliedInputTtl = cfg.ttlValue
            }
        } finally {
            updatingTtlUi = false
        }

        if (cfg.enabled) {
            tc.masterSwitchBar.setBackgroundResource(R.drawable.bg_oneui_master_bar_on)
            val onColor = ContextCompat.getColor(this, R.color.oneui_master_text_on)
            tc.tvMasterTitle.setTextColor(onColor)
            tc.tvMasterSub.setTextColor(onColor)
            tc.tvMasterSub.text = getString(R.string.ttl_master_sub_on, cfg.ttlValue)
        } else {
            tc.masterSwitchBar.setBackgroundResource(R.drawable.bg_oneui_master_bar_off)
            val offColor = ContextCompat.getColor(this, R.color.oneui_master_text_off)
            tc.tvMasterTitle.setTextColor(offColor)
            tc.tvMasterSub.setTextColor(ContextCompat.getColor(this, R.color.oneui_text_secondary))
            tc.tvMasterSub.text = getString(R.string.ttl_master_sub_off)
        }

        stylePresetChip(tc.btnPreset64, cfg.ttlValue == 64)
        stylePresetChip(tc.btnPreset65, cfg.ttlValue == 65)
        stylePresetChip(tc.btnPreset128, cfg.ttlValue == 128)

        to.tvStatusRoot.text = if (st.rootAvailable) getString(R.string.root_ok) else getString(R.string.root_missing)
        to.tvStatusRoot.setTextColor(
            ContextCompat.getColor(
                this,
                if (st.rootAvailable) R.color.signal_excellent else R.color.oneui_error_text
            )
        )
        to.tvStatusIp4.text = st.activeIpv4Sysctl?.toString() ?: "--"
        to.tvStatusIp6.text = st.activeIpv6Sysctl ?: "--"
        to.tvStatusBackend.text = when (st.hotspotBackendV4) {
            HotspotBackend.IPTABLES_NATIVE -> getString(R.string.backend_native)
            HotspotBackend.NFQUEUE_DAEMON -> getString(R.string.backend_nfqueue)
            HotspotBackend.NONE -> getString(R.string.backend_none)
        }
        to.tvStatusNfq.text = if (st.nfqRunning) {
            getString(R.string.state_running)
        } else {
            getString(R.string.state_stopped)
        }
        to.tvStatusOffload.text = if (st.tetherOffloadDisabled) {
            getString(R.string.state_disabled)
        } else {
            getString(R.string.state_default)
        }

        val err = state.lastError ?: st.lastError
        if (!err.isNullOrBlank()) {
            to.tvTtlError.visibility = View.VISIBLE
            to.tvTtlError.text = err
        } else {
            to.tvTtlError.visibility = View.GONE
        }
    }

    private fun stylePresetChip(view: TextView, active: Boolean) {
        if (active) {
            view.setBackgroundResource(R.drawable.bg_oneui_chip_active)
            view.setTextColor(ContextCompat.getColor(this, R.color.oneui_accent))
        } else {
            view.setBackgroundResource(R.drawable.bg_oneui_chip)
            view.setTextColor(ContextCompat.getColor(this, R.color.oneui_text_primary))
        }
    }

    private fun qualityColor(quality: SignalQuality): Int {
        val res = when (quality) {
            SignalQuality.EXCELLENT -> R.color.signal_excellent
            SignalQuality.GOOD -> R.color.signal_good
            SignalQuality.FAIR -> R.color.signal_fair
            SignalQuality.POOR -> R.color.signal_poor
            SignalQuality.UNKNOWN -> R.color.oneui_text_primary
        }
        return ContextCompat.getColor(this, res)
    }

    private fun qualityLabel(quality: SignalQuality): String = getString(
        when (quality) {
            SignalQuality.EXCELLENT -> R.string.quality_excellent
            SignalQuality.GOOD -> R.string.quality_good
            SignalQuality.FAIR -> R.string.quality_fair
            SignalQuality.POOR -> R.string.quality_poor
            SignalQuality.UNKNOWN -> R.string.quality_unknown
        }
    )

    private fun dataStateLabel(code: Int): String = getString(
        when (code) {
            TelephonyManager.DATA_CONNECTED -> R.string.data_connected
            TelephonyManager.DATA_CONNECTING -> R.string.data_connecting
            TelephonyManager.DATA_SUSPENDED -> R.string.data_suspended
            else -> R.string.data_disconnected
        }
    )

    private fun applySavedTheme(mode: String) {
        val nightMode = when (mode) {
            TtlPreferences.THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            TtlPreferences.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != nightMode) {
            AppCompatDelegate.setDefaultNightMode(nightMode)
        }
    }

    private fun applySavedLanguage(langCode: String) {
        val desired = when (langCode) {
            TtlPreferences.LANG_VI -> LocaleListCompat.forLanguageTags("vi")
            TtlPreferences.LANG_EN -> LocaleListCompat.forLanguageTags("en")
            else -> LocaleListCompat.getEmptyLocaleList()
        }
        if (AppCompatDelegate.getApplicationLocales() != desired) {
            AppCompatDelegate.setApplicationLocales(desired)
        }
    }

    private fun currentLangIsVietnamese(): Boolean {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        val lang = if (!appLocales.isEmpty) {
            appLocales[0]?.language
        } else {
            resources.configuration.locales[0]?.language
        }
        return lang == "vi"
    }

    companion object {
        const val EXTRA_OPEN_TAB = "open_tab"
        const val TAB_VALUE_SIGNAL = "signal"
        const val TAB_VALUE_TTL = "ttl"
        private const val GITHUB_REPO_URL = "https://github.com/quydang04/SCR01-Modules"
    }
}
