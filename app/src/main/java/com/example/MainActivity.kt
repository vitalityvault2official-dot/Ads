package com.example

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.MainViewModel
import com.example.ui.ZeroShieldScreen
import com.example.ui.theme.ZeroShieldTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            requestNotificationPermissionIfNeededThenStart()
        } else {
            viewModel.onVpnPermissionDenied()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Foreground service notification works even if user declines, start VPN either way
        viewModel.startVpnService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            ZeroShieldTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                ZeroShieldScreen(
                    uiState = uiState,
                    onToggleVpn = { handleVpnToggle(uiState.isVpnRunning) },
                    onToggleApp = viewModel::onToggleApp,
                    onSearchChanged = viewModel::onSearchQueryChanged,
                    onFilterModeChanged = viewModel::onFilterModeChanged,
                    onSelectAllVisible = viewModel::onSelectAllVisible,
                    onClearAllSelected = viewModel::onClearAllSelected,
                    onUpstreamDnsSelected = viewModel::onUpstreamDnsSelected,
                    onNxDomainToggled = viewModel::onNxDomainToggled,
                    onResetBlockedCounter = viewModel::onResetBlockedCounter,
                    onRefreshApps = viewModel::refreshInstalledApps,
                    onDismissError = viewModel::dismissError,
                    loadAppIcon = viewModel::loadAppIcon
                )
            }
        }
    }

    private fun handleVpnToggle(isCurrentlyRunning: Boolean) {
        if (isCurrentlyRunning) {
            viewModel.stopVpnService()
            return
        }

        if (!viewModel.onStartVpnRequested()) {
            return
        }

        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            requestNotificationPermissionIfNeededThenStart()
        }
    }

    private fun requestNotificationPermissionIfNeededThenStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        viewModel.startVpnService()
    }
}
