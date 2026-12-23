package com.example.dns

import android.content.res.AssetManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

class BlocklistManager {

    @Volatile
    private var blockedDomains: HashSet<String> = HashSet()

    val ruleCount: Int
        get() = blockedDomains.size

    fun loadFromAssets(assetManager: AssetManager, fileName: String = "blocklist.txt"): Int {
        val loaded = HashSet<String>(1024)
        assetManager.open(fileName).use { input ->
            BufferedReader(InputStreamReader(input)).useLines { lines ->
                parseLinesInto(lines, loaded)
            }
        }
        blockedDomains = loaded
        return loaded.size
    }

    fun loadFromLines(lines: Sequence<String>): Int {
        val loaded = HashSet<String>(256)
        parseLinesInto(lines, loaded)
        blockedDomains = loaded
        return loaded.size
    }

    fun isBlocked(domain: String): Boolean {
        val normalized = normalizeDomain(domain)
        if (normalized.isEmpty()) return false

        val snapshot = blockedDomains
        if (snapshot.isEmpty()) return false

        if (snapshot.contains(normalized)) return true

        var dotIndex = normalized.indexOf('.')
        while (dotIndex != -1 && dotIndex + 1 < normalized.length) {
            val parent = normalized.substring(dotIndex + 1)
            if (snapshot.contains(parent)) {
                return true
            }
            dotIndex = normalized.indexOf('.', dotIndex + 1)
        }
        return false
    }

    private fun parseLinesInto(lines: Sequence<String>, target: HashSet<String>) {
        lines.forEach { rawLine ->
            val cleaned = cleanRuleLine(rawLine)
            if (cleaned.isNotEmpty() && cleaned.contains('.')) {
                target.add(cleaned)
            }
        }
    }

    private fun cleanRuleLine(raw: String): String {
        var line = raw.substringBefore('#').trim()
        if (line.isEmpty()) return ""

        // Strip common hosts file prefixes if present
        if (line.startsWith("0.0.0.0 ") || line.startsWith("127.0.0.1 ")) {
            line = line.substringAfter(' ').trim()
        }
        // Strip AdBlock-style ||domain^ syntax if present
        if (line.startsWith("||")) {
            line = line.removePrefix("||")
        }
        line = line.substringBefore('^').substringBefore('$')
        return normalizeDomain(line)
    }

    private fun normalizeDomain(domain: String): String {
        return domain.trim().trimEnd('.').lowercase(Locale.US)
    }
}
