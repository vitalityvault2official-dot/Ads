package com.example.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

data class BlockedQueryEvent(
    val domain: String,
    val timestampMs: Long
)

object VpnStateRepository {
    private const val MAX_RECENT_EVENTS = 25

    private val _isVpnRunning = MutableStateFlow(false)
    val isVpnRunning: StateFlow<Boolean> = _isVpnRunning.asStateFlow()

    private val blockedCounter = AtomicLong(0L)
    private val _blockedCount = MutableStateFlow(0L)
    val blockedCount: StateFlow<Long> = _blockedCount.asStateFlow()

    private val _activeAppCount = MutableStateFlow(0)
    val activeAppCount: StateFlow<Int> = _activeAppCount.asStateFlow()

    private val _blocklistRuleCount = MutableStateFlow(0)
    val blocklistRuleCount: StateFlow<Int> = _blocklistRuleCount.asStateFlow()

    private val _recentBlockedEvents = MutableStateFlow<List<BlockedQueryEvent>>(emptyList())
    val recentBlockedEvents: StateFlow<List<BlockedQueryEvent>> = _recentBlockedEvents.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun initBlockedCount(persistedCount: Long) {
        blockedCounter.set(persistedCount)
        _blockedCount.value = persistedCount
    }

    fun setVpnRunning(running: Boolean, activeApps: Int = 0) {
        _isVpnRunning.value = running
        _activeAppCount.value = if (running) activeApps else 0
        if (!running) {
            _recentBlockedEvents.value = emptyList()
        }
    }

    fun setBlocklistRuleCount(count: Int) {
        _blocklistRuleCount.value = count
    }

    fun recordBlockedDomain(domain: String): Long {
        val updatedCount = blockedCounter.incrementAndGet()
        _blockedCount.value = updatedCount
        val event = BlockedQueryEvent(domain = domain, timestampMs = System.currentTimeMillis())
        _recentBlockedEvents.update { current ->
            (listOf(event) + current).take(MAX_RECENT_EVENTS)
        }
        return updatedCount
    }

    fun resetBlockedCount() {
        blockedCounter.set(0L)
        _blockedCount.value = 0L
        _recentBlockedEvents.value = emptyList()
    }

    fun setErrorMessage(message: String?) {
        _errorMessage.value = message
    }
}
