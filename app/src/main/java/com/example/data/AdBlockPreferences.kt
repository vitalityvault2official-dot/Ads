package com.example.data

import android.content.Context
import android.content.SharedPreferences

enum class UpstreamDns(val ip: String, val label: String) {
    CLOUDFLARE("1.1.1.1", "Cloudflare"),
    QUAD9("9.9.9.9", "Quad9");

    companion object {
        fun fromIp(ip: String?): UpstreamDns {
            return entries.firstOrNull { it.ip == ip } ?: CLOUDFLARE
        }
    }
}

class AdBlockPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSelectedPackages(): Set<String> {
        return prefs.getStringSet(KEY_SELECTED_PACKAGES, emptySet())?.toSet() ?: emptySet()
    }

    fun setSelectedPackages(packages: Set<String>) {
        prefs.edit().putStringSet(KEY_SELECTED_PACKAGES, packages.toSet()).apply()
    }

    fun togglePackage(packageName: String, enabled: Boolean): Set<String> {
        val updated = getSelectedPackages().toMutableSet()
        if (enabled) {
            updated.add(packageName)
        } else {
            updated.remove(packageName)
        }
        setSelectedPackages(updated)
        return updated
    }

    fun getBlockedCount(): Long {
        return prefs.getLong(KEY_BLOCKED_COUNT, 0L)
    }

    fun setBlockedCount(count: Long) {
        prefs.edit().putLong(KEY_BLOCKED_COUNT, count).apply()
    }

    fun getUpstreamDns(): UpstreamDns {
        return UpstreamDns.fromIp(prefs.getString(KEY_UPSTREAM_DNS, UpstreamDns.CLOUDFLARE.ip))
    }

    fun setUpstreamDns(dns: UpstreamDns) {
        prefs.edit().putString(KEY_UPSTREAM_DNS, dns.ip).apply()
    }

    fun isNxDomainMode(): Boolean {
        return prefs.getBoolean(KEY_USE_NXDOMAIN, false)
    }

    fun setNxDomainMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_NXDOMAIN, enabled).apply()
    }

    companion object {
        private const val PREFS_NAME = "zeroshield_prefs"
        private const val KEY_SELECTED_PACKAGES = "selected_packages"
        private const val KEY_BLOCKED_COUNT = "blocked_count"
        private const val KEY_UPSTREAM_DNS = "upstream_dns"
        private const val KEY_USE_NXDOMAIN = "use_nxdomain"
    }
}
