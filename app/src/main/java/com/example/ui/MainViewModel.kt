package com.example.ui

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.data.AdBlockPreferences
import com.example.data.InstalledAppInfo
import com.example.data.InstalledAppsRepository
import com.example.data.UpstreamDns
import com.example.dns.BlocklistManager
import com.example.vpn.AdBlockVpnService
import com.example.vpn.BlockedQueryEvent
import com.example.vpn.VpnStateRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class AppFilterMode {
    USER_APPS,
    SELECTED_ONLY,
    ALL_APPS
}

data class MainUiState(
    val isLoadingApps: Boolean = true,
    val visibleApps: List<InstalledAppInfo> = emptyList(),
    val totalUserAppsCount: Int = 0,
    val selectedPackages: Set<String> = emptySet(),
    val searchQuery: String = "",
    val filterMode: AppFilterMode = AppFilterMode.USER_APPS,
    val isVpnRunning: Boolean = false,
    val activeAppCount: Int = 0,
    val blockedCount: Long = 0L,
    val blocklistRuleCount: Int = 0,
    val upstreamDns: UpstreamDns = UpstreamDns.CLOUDFLARE,
    val useNxDomain: Boolean = false,
    val recentBlockedEvents: List<BlockedQueryEvent> = emptyList(),
    val errorMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences = AdBlockPreferences(application)
    private val appsRepository = InstalledAppsRepository(application)

    private val allApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val isLoadingApps = MutableStateFlow(true)
    private val selectedPackages = MutableStateFlow(preferences.getSelectedPackages())
    private val searchQuery = MutableStateFlow("")
    private val filterMode = MutableStateFlow(AppFilterMode.USER_APPS)
    private val upstreamDns = MutableStateFlow(preferences.getUpstreamDns())
    private val useNxDomain = MutableStateFlow(preferences.isNxDomainMode())

    private val filterParamsFlow = combine(
        allApps,
        selectedPackages,
        searchQuery,
        filterMode,
        isLoadingApps
    ) { apps, selected, query, mode, loading ->
        FilterParams(apps, selected, query, mode, loading)
    }

    private val vpnMetricsFlow = combine(
        VpnStateRepository.isVpnRunning,
        VpnStateRepository.activeAppCount,
        VpnStateRepository.blockedCount,
        VpnStateRepository.blocklistRuleCount,
        VpnStateRepository.recentBlockedEvents
    ) { running, activeApps, blocked, rules, events ->
        VpnMetrics(running, activeApps, blocked, rules, events)
    }

    private val settingsFlow = combine(
        upstreamDns,
        useNxDomain,
        VpnStateRepository.errorMessage
    ) { dns, nxDomain, err ->
        SettingsSnapshot(dns, nxDomain, err)
    }

    val uiState: StateFlow<MainUiState> = combine(
        filterParamsFlow,
        vpnMetricsFlow,
        settingsFlow
    ) { params, metrics, settings ->
        val trimmedQuery = params.query.trim().lowercase()
        val filtered = params.apps.filter { app ->
            val matchesTab = when (params.mode) {
                AppFilterMode.USER_APPS -> app.isUserApp
                AppFilterMode.SELECTED_ONLY -> params.selected.contains(app.packageName)
                AppFilterMode.ALL_APPS -> true
            }
            val matchesQuery = trimmedQuery.isEmpty() ||
                app.appName.lowercase().contains(trimmedQuery) ||
                app.packageName.lowercase().contains(trimmedQuery)
            matchesTab && matchesQuery
        }.sortedWith(
            compareByDescending<InstalledAppInfo> { params.selected.contains(it.packageName) }
                .thenBy { it.appName.lowercase() }
        )

        MainUiState(
            isLoadingApps = params.loading,
            visibleApps = filtered,
            totalUserAppsCount = params.apps.count { it.isUserApp },
            selectedPackages = params.selected,
            searchQuery = params.query,
            filterMode = params.mode,
            isVpnRunning = metrics.isRunning,
            activeAppCount = metrics.activeAppCount,
            blockedCount = metrics.blockedCount,
            blocklistRuleCount = metrics.ruleCount,
            upstreamDns = settings.upstreamDns,
            useNxDomain = settings.useNxDomain,
            recentBlockedEvents = metrics.recentEvents,
            errorMessage = settings.errorMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = MainUiState()
    )

    init {
        VpnStateRepository.initBlockedCount(preferences.getBlockedCount())
        loadBlocklistCount()
        refreshInstalledApps()
    }

    private fun loadBlocklistCount() {
        viewModelScope.launch(Dispatchers.IO) {
            if (VpnStateRepository.blocklistRuleCount.value == 0) {
                val manager = BlocklistManager()
                val count = runCatching {
                    manager.loadFromAssets(getApplication<Application>().assets)
                }.getOrDefault(0)
                VpnStateRepository.setBlocklistRuleCount(count)
            }
        }
    }

    fun refreshInstalledApps() {
        viewModelScope.launch {
            isLoadingApps.value = true
            val loaded = appsRepository.loadInstalledApps()
            allApps.value = loaded
            isLoadingApps.value = false
        }
    }

    suspend fun loadAppIcon(packageName: String): ImageBitmap? {
        return appsRepository.loadAppIcon(packageName)
    }

    fun onSearchQueryChanged(query: String) {
        searchQuery.value = query
    }

    fun onFilterModeChanged(mode: AppFilterMode) {
        filterMode.value = mode
    }

    fun onToggleApp(packageName: String, enabled: Boolean) {
        val updated = preferences.togglePackage(packageName, enabled)
        selectedPackages.value = updated
        VpnStateRepository.setErrorMessage(null)

        if (VpnStateRepository.isVpnRunning.value) {
            if (updated.isEmpty()) {
                AdBlockVpnService.stop(getApplication())
            } else {
                AdBlockVpnService.reloadIfRunning(getApplication())
            }
        }
    }

    fun onSelectAllVisible() {
        val currentVisible = uiState.value.visibleApps.map { it.packageName }
        if (currentVisible.isEmpty()) return
        val updated = selectedPackages.value.toMutableSet().apply { addAll(currentVisible) }
        preferences.setSelectedPackages(updated)
        selectedPackages.value = updated
        VpnStateRepository.setErrorMessage(null)
        AdBlockVpnService.reloadIfRunning(getApplication())
    }

    fun onClearAllSelected() {
        preferences.setSelectedPackages(emptySet())
        selectedPackages.value = emptySet()
        if (VpnStateRepository.isVpnRunning.value) {
            AdBlockVpnService.stop(getApplication())
        }
    }

    fun onUpstreamDnsSelected(dns: UpstreamDns) {
        preferences.setUpstreamDns(dns)
        upstreamDns.value = dns
    }

    fun onNxDomainToggled(enabled: Boolean) {
        preferences.setNxDomainMode(enabled)
        useNxDomain.value = enabled
    }

    fun onResetBlockedCounter() {
        preferences.setBlockedCount(0L)
        VpnStateRepository.resetBlockedCount()
    }

    fun onStartVpnRequested(): Boolean {
        if (selectedPackages.value.isEmpty()) {
            VpnStateRepository.setErrorMessage(
                getApplication<Application>().getString(R.string.error_no_apps_selected)
            )
            return false
        }
        VpnStateRepository.setErrorMessage(null)
        return true
    }

    fun startVpnService() {
        AdBlockVpnService.start(getApplication())
    }

    fun stopVpnService() {
        AdBlockVpnService.stop(getApplication())
    }

    fun onVpnPermissionDenied() {
        VpnStateRepository.setErrorMessage(
            getApplication<Application>().getString(R.string.error_vpn_permission_denied)
        )
    }

    fun dismissError() {
        VpnStateRepository.setErrorMessage(null)
    }

    private data class FilterParams(
        val apps: List<InstalledAppInfo>,
        val selected: Set<String>,
        val query: String,
        val mode: AppFilterMode,
        val loading: Boolean
    )

    private data class VpnMetrics(
        val isRunning: Boolean,
        val activeAppCount: Int,
        val blockedCount: Long,
        val ruleCount: Int,
        val recentEvents: List<BlockedQueryEvent>
    )

    private data class SettingsSnapshot(
        val upstreamDns: UpstreamDns,
        val useNxDomain: Boolean,
        val errorMessage: String?
    )
}
