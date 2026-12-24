package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.AdBlockPreferences
import com.example.dns.BlocklistManager
import com.example.dns.DnsPacketParser
import com.example.dns.DnsQueryInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong

class AdBlockVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val blocklistManager = BlocklistManager()
    private val writeLock = Any()
    private val lastNotificationUpdateMs = AtomicLong(0L)

    private lateinit var preferences: AdBlockPreferences
    private var tunInterface: ParcelFileDescriptor? = null
    private var packetLoopJob: Job? = null
    private var activeAllowedAppCount: Int = 0

    override fun onCreate() {
        super.onCreate()
        preferences = AdBlockPreferences(this)
        VpnStateRepository.initBlockedCount(preferences.getBlockedCount())
        createNotificationChannel()
        val rulesLoaded = runCatching { blocklistManager.loadFromAssets(assets) }.getOrDefault(0)
        VpnStateRepository.setBlocklistRuleCount(rulesLoaded)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> {
                if (VpnStateRepository.isVpnRunning.value) {
                    startOrRestartVpn()
                }
                return START_STICKY
            }
            else -> {
                startOrRestartVpn()
                return START_STICKY
            }
        }
    }

    private fun startOrRestartVpn() {
        val selectedPackages = preferences.getSelectedPackages()
        if (selectedPackages.isEmpty()) {
            VpnStateRepository.setErrorMessage(getString(R.string.error_no_apps_selected))
            stopVpn()
            return
        }

        val notification = buildNotification(selectedPackages.size, VpnStateRepository.blockedCount.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        // Tear down existing TUN if reloading
        packetLoopJob?.cancel()
        runCatching { tunInterface?.close() }
        tunInterface = null

        if (blocklistManager.ruleCount == 0) {
            val loaded = runCatching { blocklistManager.loadFromAssets(assets) }.getOrDefault(0)
            VpnStateRepository.setBlocklistRuleCount(loaded)
        }

        val builder = Builder()
            .setSession("ZeroShield Local DNS")
            .setMtu(1500)
            .addAddress(VPN_ADDRESS, 32)
            .addDnsServer(VPN_DNS_SERVER)
            .addRoute(VPN_DNS_SERVER, 32)

        var addedApps = 0
        for (pkg in selectedPackages) {
            if (pkg == packageName) continue
            try {
                builder.addAllowedApplication(pkg)
                addedApps++
            } catch (e: PackageManager.NameNotFoundException) {
                Log.w(TAG, "Skipping uninstalled package: $pkg")
            }
        }

        if (addedApps == 0) {
            VpnStateRepository.setErrorMessage(getString(R.string.error_no_apps_selected))
            stopVpn()
            return
        }

        val establishedTun = try {
            builder.establish()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to establish VPN interface", e)
            null
        }

        if (establishedTun == null) {
            VpnStateRepository.setErrorMessage(getString(R.string.error_vpn_permission_denied))
            stopVpn()
            return
        }

        tunInterface = establishedTun
        activeAllowedAppCount = addedApps
        VpnStateRepository.setErrorMessage(null)
        VpnStateRepository.setVpnRunning(true, addedApps)
        updateNotification(addedApps, VpnStateRepository.blockedCount.value, force = true)

        packetLoopJob = serviceScope.launch {
            runPacketLoop(establishedTun)
        }
    }

    private suspend fun runPacketLoop(tun: ParcelFileDescriptor) {
        val inputStream = FileInputStream(tun.fileDescriptor)
        val outputStream = FileOutputStream(tun.fileDescriptor)
        val packetBuffer = ByteArray(MAX_PACKET_SIZE)
        val dnsConcurrencyGate = Semaphore(MAX_CONCURRENT_DNS_QUERIES)

        try {
            while (serviceScope.isActive && !Thread.currentThread().isInterrupted) {
                val bytesRead = inputStream.read(packetBuffer)
                if (bytesRead <= 0) {
                    if (bytesRead < 0) break
                    continue
                }

                val query = DnsPacketParser.parseDnsQuery(packetBuffer, bytesRead) ?: continue
                val packetSnapshot = packetBuffer.copyOf(bytesRead)

                if (blocklistManager.isBlocked(query.domain)) {
                    val blockedPacket = DnsPacketParser.buildBlockedResponse(
                        requestPacket = packetSnapshot,
                        query = query,
                        useNxDomain = preferences.isNxDomainMode()
                    )
                    writeTunPacket(outputStream, blockedPacket)
                    val totalBlocked = VpnStateRepository.recordBlockedDomain(query.domain)
                    preferences.setBlockedCount(totalBlocked)
                    updateNotification(activeAllowedAppCount, totalBlocked, force = false)
                } else {
                    serviceScope.launch {
                        dnsConcurrencyGate.withPermit {
                            forwardDnsQuery(packetSnapshot, query, outputStream)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "TUN packet loop ended: ${e.message}")
        }
    }

    private fun forwardDnsQuery(
        requestPacket: ByteArray,
        query: DnsQueryInfo,
        outputStream: FileOutputStream
    ) {
        val upstreamIp = preferences.getUpstreamDns().ip
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket()
            if (!protect(socket)) {
                Log.w(TAG, "Failed to protect outbound DNS socket")
                return
            }
            socket.soTimeout = UPSTREAM_TIMEOUT_MS

            val upstreamAddress = InetAddress.getByName(upstreamIp)
            val queryPayload = requestPacket.copyOfRange(
                query.udpPayloadOffset,
                query.udpPayloadOffset + query.udpPayloadLength
            )
            val outPacket = DatagramPacket(
                queryPayload,
                queryPayload.size,
                upstreamAddress,
                DnsPacketParser.DNS_PORT
            )
            socket.send(outPacket)

            val responseBuf = ByteArray(MAX_DNS_RESPONSE_SIZE)
            val inPacket = DatagramPacket(responseBuf, responseBuf.size)
            socket.receive(inPacket)

            if (inPacket.length > 0) {
                val tunResponse = DnsPacketParser.buildForwardedResponse(
                    query = query,
                    upstreamDnsResponse = responseBuf,
                    responseLength = inPacket.length
                )
                writeTunPacket(outputStream, tunResponse)
            }
        } catch (e: Exception) {
            Log.d(TAG, "Upstream DNS forward failed for ${query.domain}: ${e.message}")
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun writeTunPacket(outputStream: FileOutputStream, packet: ByteArray) {
        synchronized(writeLock) {
            try {
                outputStream.write(packet)
                outputStream.flush()
            } catch (e: Exception) {
                Log.d(TAG, "TUN write skipped: ${e.message}")
            }
        }
    }

    private fun stopVpn() {
        packetLoopJob?.cancel()
        packetLoopJob = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        activeAllowedAppCount = 0
        VpnStateRepository.setVpnRunning(false, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        packetLoopJob?.cancel()
        runCatching { tunInterface?.close() }
        tunInterface = null
        VpnStateRepository.setVpnRunning(false, 0)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updateNotification(appCount: Int, blockedCount: Long, force: Boolean) {
        val now = System.currentTimeMillis()
        val prev = lastNotificationUpdateMs.get()
        if (!force && now - prev < NOTIFICATION_THROTTLE_MS) return
        if (!lastNotificationUpdateMs.compareAndSet(prev, now)) return

        val manager = androidx.core.content.ContextCompat.getSystemService(
            this,
            NotificationManager::class.java
        ) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(appCount, blockedCount))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = androidx.core.content.ContextCompat.getSystemService(
                this,
                NotificationManager::class.java
            ) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.vpn_notification_channel_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(appCount: Int, blockedCount: Long): Notification {
        val immutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE
        } else {
            0
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag
        )

        val stopIntent = Intent(this, AdBlockVpnService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_notification)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(getString(R.string.vpn_notification_text_format, appCount, blockedCount))
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                R.drawable.ic_shield_notification,
                getString(R.string.vpn_notification_action_stop),
                stopPendingIntent
            )
            .build()
    }

    companion object {
        private const val TAG = "ZeroShieldVPN"
        private const val CHANNEL_ID = "zeroshield_vpn_channel"
        private const val NOTIFICATION_ID = 4001
        private const val NOTIFICATION_THROTTLE_MS = 1200L

        private const val VPN_ADDRESS = "10.111.222.1"
        private const val VPN_DNS_SERVER = "10.111.222.2"
        private const val MAX_PACKET_SIZE = 4096
        private const val MAX_DNS_RESPONSE_SIZE = 2048
        private const val UPSTREAM_TIMEOUT_MS = 2500
        private const val MAX_CONCURRENT_DNS_QUERIES = 16

        const val ACTION_START = "com.example.vpn.ACTION_START"
        const val ACTION_STOP = "com.example.vpn.ACTION_STOP"
        const val ACTION_RELOAD = "com.example.vpn.ACTION_RELOAD"

        fun start(context: Context) {
            val intent = Intent(context, AdBlockVpnService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AdBlockVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun reloadIfRunning(context: Context) {
            if (VpnStateRepository.isVpnRunning.value) {
                val intent = Intent(context, AdBlockVpnService::class.java).apply {
                    action = ACTION_RELOAD
                }
                context.startService(intent)
            }
        }
    }
}
