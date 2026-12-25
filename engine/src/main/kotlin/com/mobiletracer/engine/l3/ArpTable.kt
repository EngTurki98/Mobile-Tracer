package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.packet.ArpOperation
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.sim.EventHandle
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable

@Serializable
enum class ArpEntryState {
    INCOMPLETE,
    RESOLVED
}

@Serializable
enum class ArpEntryType {
    DYNAMIC,
    STATIC
}

@Serializable
data class ArpEntry(
    val ipAddress: Ipv4Address,
    val macAddress: MacAddress?,
    val interfaceName: InterfaceName,
    val state: ArpEntryState,
    val type: ArpEntryType,
    val learnedAtMs: Long,
    val lastUpdatedMs: Long
)

/**
 * Real RFC 826 ARP table & resolution engine.
 *
 * When an IPv4 packet needs an L2 destination MAC for a next-hop IP that is not yet resolved:
 * 1. The packet is queued in [pendingPackets] under an [ArpEntryState.INCOMPLETE] entry.
 * 2. A broadcast [ArpPacket] ([ArpOperation.REQUEST]) is built and transmitted on the wire.
 * 3. Retry timers re-send the ARP request up to [maxRetries] times.
 * 4. When an [ArpOperation.REPLY] arrives, the entry becomes [ArpEntryState.RESOLVED] and all
 *    queued IPv4 packets are immediately encapsulated into unicast [EthernetFrame]s and sent.
 * 5. If retries are exhausted, queued packets are dropped and [onArpResolutionFailed] is invoked.
 */
class ArpProcess(
    private val deviceId: DeviceId,
    var entryTimeoutMs: Long = DEFAULT_ARP_TIMEOUT_MS,
    var retryIntervalMs: Long = DEFAULT_ARP_RETRY_INTERVAL_MS,
    var maxRetries: Int = DEFAULT_ARP_MAX_RETRIES,
    private val transmitFrame: (InterfaceName, EthernetFrame, String) -> Boolean,
    private val onArpResolutionFailed: (Ipv4Address, List<Ipv4Packet>) -> Unit = { _, _ -> }
) {
    private data class PendingResolution(
        val interfaceName: InterfaceName,
        val senderIp: Ipv4Address,
        val senderMac: MacAddress,
        val queuedPackets: MutableList<Ipv4Packet> = mutableListOf(),
        var attemptsSent: Int = 0,
        var retryHandle: EventHandle? = null
    )

    private val cache = LinkedHashMap<Ipv4Address, ArpEntry>()
    private val pending = LinkedHashMap<Ipv4Address, PendingResolution>()

    fun lookup(ip: Ipv4Address, nowMs: Long): ArpEntry? {
        val entry = cache[ip] ?: return null
        if (entry.type == ArpEntryType.DYNAMIC &&
            entry.state == ArpEntryState.RESOLVED &&
            entryTimeoutMs > 0L &&
            (nowMs - entry.lastUpdatedMs) >= entryTimeoutMs
        ) {
            cache.remove(ip)
            return null
        }
        return entry
    }

    fun addStaticEntry(ip: Ipv4Address, mac: MacAddress, interfaceName: InterfaceName, nowMs: Long) {
        cache[ip] = ArpEntry(
            ipAddress = ip,
            macAddress = mac,
            interfaceName = interfaceName,
            state = ArpEntryState.RESOLVED,
            type = ArpEntryType.STATIC,
            learnedAtMs = nowMs,
            lastUpdatedMs = nowMs
        )
    }

    fun clearDynamic() {
        cache.entries.removeIf { it.value.type == ArpEntryType.DYNAMIC }
        pending.values.forEach { it.retryHandle?.cancel() }
        pending.clear()
    }

    fun allEntries(nowMs: Long): List<ArpEntry> {
        // Evict stale dynamic entries before returning snapshot
        if (entryTimeoutMs > 0L) {
            cache.entries.removeIf { (_, e) ->
                e.type == ArpEntryType.DYNAMIC &&
                    e.state == ArpEntryState.RESOLVED &&
                    (nowMs - e.lastUpdatedMs) >= entryTimeoutMs
            }
        }
        return cache.values.sortedBy { it.ipAddress }
    }

    /**
     * Resolves [nextHopIp] and transmits [ipv4Packet] immediately if cached,
     * or queues it and broadcasts a real ARP Request if not yet resolved.
     */
    fun sendIpv4Packet(
        engine: SimulationEngine,
        egressInterface: InterfaceName,
        senderIp: Ipv4Address,
        senderMac: MacAddress,
        nextHopIp: Ipv4Address,
        ipv4Packet: Ipv4Packet
    ) {
        val nowMs = engine.currentTimeMs
        val existing = lookup(nextHopIp, nowMs)
        if (existing != null && existing.state == ArpEntryState.RESOLVED && existing.macAddress != null) {
            val frame = EthernetFrame(
                srcMac = senderMac,
                dstMac = existing.macAddress,
                payload = ipv4Packet
            )
            transmitFrame(
                egressInterface,
                frame,
                "IPv4 ${ipv4Packet.srcIp} -> ${ipv4Packet.dstIp} via ${existing.macAddress.toCiscoString()}"
            )
            return
        }

        val currentPending = pending[nextHopIp]
        if (currentPending != null) {
            currentPending.queuedPackets.add(ipv4Packet)
            return
        }

        // Install INCOMPLETE entry and kick off real ARP Request
        cache[nextHopIp] = ArpEntry(
            ipAddress = nextHopIp,
            macAddress = null,
            interfaceName = egressInterface,
            state = ArpEntryState.INCOMPLETE,
            type = ArpEntryType.DYNAMIC,
            learnedAtMs = nowMs,
            lastUpdatedMs = nowMs
        )

        val resolution = PendingResolution(
            interfaceName = egressInterface,
            senderIp = senderIp,
            senderMac = senderMac,
            queuedPackets = mutableListOf(ipv4Packet),
            attemptsSent = 0
        )
        pending[nextHopIp] = resolution
        sendArpRequestAndScheduleRetry(engine, nextHopIp, resolution)
    }

    /**
     * Processes an incoming [ArpPacket] arriving on [ingressInterface].
     * Answers ARP requests targeting [localIp], and resolves any pending packets on ARP replies.
     */
    fun handleIncomingArp(
        engine: SimulationEngine,
        ingressInterface: InterfaceName,
        localIp: Ipv4Address?,
        localMac: MacAddress,
        arp: ArpPacket
    ) {
        val nowMs = engine.currentTimeMs

        // RFC 826: Update cache if we already have an entry for senderIp, or if the packet targets us
        val targetsUs = localIp != null && arp.targetIp == localIp
        val hadEntryOrPending = cache.containsKey(arp.senderIp) || pending.containsKey(arp.senderIp)

        if ((targetsUs || hadEntryOrPending) && arp.senderMac.isUnicast && !arp.senderIp.isUnspecified) {
            installResolvedEntry(
                ip = arp.senderIp,
                mac = arp.senderMac,
                interfaceName = ingressInterface,
                nowMs = nowMs
            )
        }

        when (arp.operation) {
            ArpOperation.REQUEST -> {
                if (localIp != null && arp.targetIp == localIp) {
                    val reply = ArpPacket(
                        operation = ArpOperation.REPLY,
                        senderMac = localMac,
                        senderIp = localIp,
                        targetMac = arp.senderMac,
                        targetIp = arp.senderIp
                    )
                    val frame = EthernetFrame(
                        srcMac = localMac,
                        dstMac = arp.senderMac,
                        payload = reply
                    )
                    transmitFrame(
                        ingressInterface,
                        frame,
                        "ARP Reply: $localIp is at ${localMac.toCiscoString()}"
                    )
                }
            }
            ArpOperation.REPLY -> {
                // Pending packets were already flushed inside installResolvedEntry
            }
        }
    }

    private fun installResolvedEntry(
        ip: Ipv4Address,
        mac: MacAddress,
        interfaceName: InterfaceName,
        nowMs: Long
    ) {
        val existing = cache[ip]
        if (existing?.type == ArpEntryType.STATIC) return

        cache[ip] = ArpEntry(
            ipAddress = ip,
            macAddress = mac,
            interfaceName = interfaceName,
            state = ArpEntryState.RESOLVED,
            type = ArpEntryType.DYNAMIC,
            learnedAtMs = existing?.learnedAtMs ?: nowMs,
            lastUpdatedMs = nowMs
        )

        val resolvedPending = pending.remove(ip) ?: return
        resolvedPending.retryHandle?.cancel()
        for (queuedPacket in resolvedPending.queuedPackets) {
            val frame = EthernetFrame(
                srcMac = resolvedPending.senderMac,
                dstMac = mac,
                payload = queuedPacket
            )
            transmitFrame(
                resolvedPending.interfaceName,
                frame,
                "Flushed queued IPv4 ${queuedPacket.srcIp} -> ${queuedPacket.dstIp} via ${mac.toCiscoString()}"
            )
        }
    }

    private fun sendArpRequestAndScheduleRetry(
        engine: SimulationEngine,
        targetIp: Ipv4Address,
        resolution: PendingResolution
    ) {
        resolution.attemptsSent++
        val request = ArpPacket(
            operation = ArpOperation.REQUEST,
            senderMac = resolution.senderMac,
            senderIp = resolution.senderIp,
            targetMac = MacAddress.ZERO,
            targetIp = targetIp
        )
        val frame = EthernetFrame(
            srcMac = resolution.senderMac,
            dstMac = MacAddress.BROADCAST,
            payload = request
        )
        transmitFrame(
            resolution.interfaceName,
            frame,
            "ARP Request (#${resolution.attemptsSent}): Who has $targetIp? Tell ${resolution.senderIp}"
        )

        resolution.retryHandle = engine.scheduleTimer(
            deviceId = deviceId,
            timerKey = "arp-retry-$targetIp",
            delayMs = retryIntervalMs
        ) {
            val active = pending[targetIp] ?: return@scheduleTimer
            if (active.attemptsSent >= maxRetries) {
                pending.remove(targetIp)
                if (cache[targetIp]?.state == ArpEntryState.INCOMPLETE) {
                    cache.remove(targetIp)
                }
                onArpResolutionFailed(targetIp, active.queuedPackets.toList())
            } else {
                sendArpRequestAndScheduleRetry(engine, targetIp, active)
            }
        }
    }

    fun formatArpTable(nowMs: Long): String = buildString {
        appendLine("Internet Address      Physical Address      Type        Interface")
        for (entry in allEntries(nowMs)) {
            val ipCol = entry.ipAddress.toDottedDecimal().padEnd(21)
            val macCol = (entry.macAddress?.toCiscoString() ?: "Incomplete").padEnd(21)
            val typeCol = entry.type.name.lowercase().padEnd(11)
            appendLine("$ipCol $macCol $typeCol ${entry.interfaceName.shortName}")
        }
    }

    companion object {
        const val DEFAULT_ARP_TIMEOUT_MS: Long = 14_400_000L // 4 hours (Cisco IOS default)
        const val DEFAULT_ARP_RETRY_INTERVAL_MS: Long = 1_000L
        const val DEFAULT_ARP_MAX_RETRIES: Int = 3
    }
}
