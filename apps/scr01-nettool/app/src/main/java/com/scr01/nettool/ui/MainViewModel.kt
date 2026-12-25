package com.scr01.nettool.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.scr01.nettool.service.TtlCoordinator
import com.scr01.nettool.service.TtlUiState
import com.scr01.nettool.signal.CellVendorStore
import com.scr01.nettool.signal.ImportResult
import com.scr01.nettool.signal.SignalRepository
import com.scr01.nettool.signal.SignalSnapshot
import com.scr01.nettool.signal.VendorEntry
import com.scr01.nettool.ttl.RootShell
import com.scr01.nettool.ttl.TtlConfig
import com.scr01.nettool.ttl.TtlPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val signalRepo = SignalRepository(appContext)
    private val vendorStore = CellVendorStore(appContext)
    private val prefs = TtlPreferences(appContext)

    private val _signalState = MutableStateFlow<SignalSnapshot?>(null)
    val signalState: StateFlow<SignalSnapshot?> = _signalState.asStateFlow()

    val ttlState: StateFlow<TtlUiState> = TtlCoordinator.state

    private val _selectedTab = MutableStateFlow(TAB_SIGNAL)
    val selectedTab: StateFlow<Int> = _selectedTab.asStateFlow()

    private val rsrpHistory = ArrayDeque<Int>(MAX_HISTORY)
    private var autoGrantAttempted = false

    init {
        TtlCoordinator.loadInitialConfig(appContext)
        refreshTtlAndAutoGrant()
    }

    fun selectTab(tabIndex: Int) {
        _selectedTab.value = if (tabIndex == TAB_TTL) TAB_TTL else TAB_SIGNAL
    }

    fun refreshTtlAndAutoGrant() {
        viewModelScope.launch {
            val status = TtlCoordinator.refreshStatus(appContext)
            if (!autoGrantAttempted && status.rootAvailable && !signalRepo.hasRequiredPermissions()) {
                autoGrantAttempted = true
                RootShell.grantSelfPermissions(appContext.packageName)
            }
            refreshSignal()
        }
    }

    suspend fun refreshSignal(forceRefreshIp: Boolean = false) {
        val rawSnap = signalRepo.readSnapshot(forceRefreshIp = forceRefreshIp)
        rawSnap.primaryCell?.rsrp?.let { rsrp ->
            if (rsrpHistory.size >= MAX_HISTORY) {
                rsrpHistory.removeFirst()
            }
            rsrpHistory.addLast(rsrp.roundToInt())
        }
        val dbCount = vendorStore.count()
        if (dbCount == 0) {
            _signalState.value = rawSnap.copy(
                rsrpHistory = rsrpHistory.toList(),
                vendorMatch = null,
                vendorDbCount = 0
            )
            return
        }
        val plmn = rawSnap.plmn
        val enrichedAll = rawSnap.allCells.map { cell ->
            val keyId = cell.enbId?.toLong() ?: cell.fullCellId?.toLongOrNull()
            val match = vendorStore.lookup(plmn, cell.tacLac, keyId)
            cell.copy(vendorSummary = match?.formatSummary())
        }
        val primaryKeyId = rawSnap.primaryCell?.enbId?.toLong() ?: rawSnap.primaryCell?.fullCellId?.toLongOrNull()
        val primaryMatch = vendorStore.lookup(plmn, rawSnap.primaryCell?.tacLac, primaryKeyId)
        val enrichedPrimary = rawSnap.primaryCell?.copy(vendorSummary = primaryMatch?.formatSummary())

        _signalState.value = rawSnap.copy(
            primaryCell = enrichedPrimary,
            allCells = enrichedAll,
            rsrpHistory = rsrpHistory.toList(),
            vendorMatch = primaryMatch,
            vendorDbCount = dbCount
        )
    }

    fun saveVendorEntry(entry: VendorEntry) {
        vendorStore.upsert(entry)
        viewModelScope.launch { refreshSignal() }
    }

    fun importVendorText(raw: String, replace: Boolean = false): ImportResult {
        val result = vendorStore.importText(raw, replace)
        viewModelScope.launch { refreshSignal() }
        return result
    }

    fun exportVendorJson(): String = vendorStore.exportJson()

    fun getVendorDbCount(): Int = vendorStore.count()

    fun clearVendorDb() {
        vendorStore.clear()
        viewModelScope.launch { refreshSignal() }
    }

    fun refreshAll() {
        viewModelScope.launch {
            TtlCoordinator.refreshStatus(appContext)
            refreshSignal(forceRefreshIp = true)
        }
    }

    fun autoGrantPermissionsViaRoot() {
        viewModelScope.launch {
            if (RootShell.hasRoot()) {
                RootShell.grantSelfPermissions(appContext.packageName)
                if (!signalRepo.isLocationEnabled()) {
                    RootShell.setLocationEnabled(true)
                }
            }
            refreshSignal()
        }
    }

    fun updateTtlConfig(transform: (TtlConfig) -> TtlConfig) {
        val current = prefs.loadConfig()
        val next = transform(current)
        if (next.enabled || current.enabled) {
            viewModelScope.launch {
                TtlCoordinator.applyConfig(appContext, next)
            }
        } else {
            prefs.saveConfig(next)
            TtlCoordinator.loadInitialConfig(appContext)
        }
    }

    fun setMasterEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val current = prefs.loadConfig()
            TtlCoordinator.applyConfig(appContext, current.copy(enabled = enabled))
        }
    }

    fun applyTtlValue(value: Int) {
        viewModelScope.launch {
            val current = prefs.loadConfig()
            val safe = value.coerceIn(1, 255)
            val next = current.copy(ttlValue = safe, enabled = true)
            TtlCoordinator.applyConfig(appContext, next)
        }
    }

    companion object {
        const val TAB_SIGNAL = 0
        const val TAB_TTL = 1
        private const val MAX_HISTORY = 60
    }
}
