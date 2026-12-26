package com.mobiletracer.engine.l2

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.VlanId
import kotlinx.serialization.Serializable

@Serializable
enum class MacEntryType {
    DYNAMIC,
    STATIC
}

@Serializable
data class MacTableKey(
    val vlanId: VlanId,
    val macAddress: MacAddress
)

@Serializable
data class MacTableEntry(
    val vlanId: VlanId,
    val macAddress: MacAddress,
    val port: InterfaceName,
    val type: MacEntryType,
    val learnedAtMs: Long,
    val lastSeenMs: Long
)

enum class MacLearnOutcome {
    LEARNED_NEW,
    REFRESHED,
    MOVED_PORT,
    IGNORED_NON_UNICAST,
    IGNORED_STATIC_CONFLICT
}

/**
 * Cisco-accurate per-VLAN CAM (Content Addressable Memory) MAC address table.
 * Supports dynamic learning, station moves, static entries, per-port/per-VLAN clearing,
 * and Cisco-standard 300-second aging eviction.
 */
class MacAddressTable(
    var agingTimeMs: Long = DEFAULT_AGING_TIME_MS
) {
    private val entries = LinkedHashMap<MacTableKey, MacTableEntry>()

    val size: Int get() = entries.size

    fun learn(
        vlanId: VlanId,
        macAddress: MacAddress,
        port: InterfaceName,
        nowMs: Long
    ): MacLearnOutcome {
        if (!macAddress.isUnicast || macAddress.isZero) {
            return MacLearnOutcome.IGNORED_NON_UNICAST
        }
        val key = MacTableKey(vlanId, macAddress)
        val existing = entries[key]
        if (existing != null && existing.type == MacEntryType.STATIC) {
            return MacLearnOutcome.IGNORED_STATIC_CONFLICT
        }
        val outcome = when {
            existing == null -> MacLearnOutcome.LEARNED_NEW
            existing.port != port -> MacLearnOutcome.MOVED_PORT
            else -> MacLearnOutcome.REFRESHED
        }
        entries[key] = MacTableEntry(
            vlanId = vlanId,
            macAddress = macAddress,
            port = port,
            type = MacEntryType.DYNAMIC,
            learnedAtMs = existing?.takeIf { it.port == port }?.learnedAtMs ?: nowMs,
            lastSeenMs = nowMs
        )
        return outcome
    }

    fun addStatic(
        vlanId: VlanId,
        macAddress: MacAddress,
        port: InterfaceName,
        nowMs: Long
    ) {
        require(macAddress.isUnicast && !macAddress.isZero) {
            "Static MAC entry must be a valid unicast address, got $macAddress"
        }
        val key = MacTableKey(vlanId, macAddress)
        entries[key] = MacTableEntry(
            vlanId = vlanId,
            macAddress = macAddress,
            port = port,
            type = MacEntryType.STATIC,
            learnedAtMs = nowMs,
            lastSeenMs = nowMs
        )
    }

    fun removeStatic(vlanId: VlanId, macAddress: MacAddress): Boolean {
        val key = MacTableKey(vlanId, macAddress)
        val existing = entries[key] ?: return false
        if (existing.type != MacEntryType.STATIC) return false
        entries.remove(key)
        return true
    }

    fun lookup(vlanId: VlanId, macAddress: MacAddress): MacTableEntry? =
        entries[MacTableKey(vlanId, macAddress)]

    /**
     * Evicts all [MacEntryType.DYNAMIC] entries whose inactivity duration is `>= agingTimeMs`.
     * Static entries never age out. Returns the list of evicted entries.
     */
    fun evictAgedEntries(nowMs: Long): List<MacTableEntry> {
        if (agingTimeMs <= 0L) return emptyList()
        val evicted = mutableListOf<MacTableEntry>()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.type == MacEntryType.DYNAMIC && (nowMs - entry.lastSeenMs) >= agingTimeMs) {
                evicted.add(entry)
                iterator.remove()
            }
        }
        return evicted
    }

    /**
     * Returns the earliest timestamp at which the next dynamic entry will expire, or `null` if none.
     */
    fun nextExpirationTimeMs(): Long? {
        if (agingTimeMs <= 0L) return null
        return entries.values
            .asSequence()
            .filter { it.type == MacEntryType.DYNAMIC }
            .map { it.lastSeenMs + agingTimeMs }
            .minOrNull()
    }

    fun clearDynamic() {
        entries.entries.removeIf { it.value.type == MacEntryType.DYNAMIC }
    }

    fun clearAll() {
        entries.clear()
    }

    fun clearDynamicForInterface(port: InterfaceName) {
        entries.entries.removeIf { it.value.type == MacEntryType.DYNAMIC && it.value.port == port }
    }

    fun clearDynamicForVlan(vlanId: VlanId) {
        entries.entries.removeIf { it.value.type == MacEntryType.DYNAMIC && it.value.vlanId == vlanId }
    }

    fun allEntries(): List<MacTableEntry> =
        entries.values.sortedWith(compareBy<MacTableEntry> { it.vlanId }.thenBy { it.macAddress })

    /**
     * Formats the MAC address table in authentic Cisco IOS `show mac address-table` layout.
     */
    fun formatCiscoTable(): String = buildString {
        appendLine("          Mac Address Table")
        appendLine("-------------------------------------------")
        appendLine()
        appendLine("Vlan    Mac Address       Type        Ports")
        appendLine("----    -----------       --------    -----")
        for (entry in allEntries()) {
            val vlanStr = entry.vlanId.value.toString().padStart(4)
            val macStr = entry.macAddress.toCiscoString().padEnd(14)
            val typeStr = entry.type.name.padEnd(11)
            appendLine("$vlanStr    $macStr    $typeStr ${entry.port.shortName}")
        }
    }

    companion object {
        const val DEFAULT_AGING_TIME_MS: Long = 300_000L // 300 seconds (Cisco default)
    }
}
