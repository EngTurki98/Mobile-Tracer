package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.EigrpPacket
import com.mobiletracer.engine.packet.EigrpPacketType
import com.mobiletracer.engine.packet.EigrpRouteEntry
import com.mobiletracer.engine.physical.NetworkInterface

data class EigrpNetworkStatement(
    val network: Ipv4Address,
    val wildcard: Ipv4Address
) {
    fun matches(ip: Ipv4Address): Boolean {
        val careBits = wildcard.rawValue.inv() and 0xFFFF_FFFFL
        return (ip.rawValue and careBits) == (network.rawValue and careBits)
    }
}

data class EigrpNeighbor(
    val neighborIp: Ipv4Address,
    val routerId: Ipv4Address,
    val interfaceName: InterfaceName,
    var holdTimeSec: Int = 15,
    var lastHeardMs: Long = 0L
)

data class EigrpTopologyPath(
    val network: Ipv4Address,
    val prefixLength: Int,
    val nextHopIp: Ipv4Address,
    val egressInterface: InterfaceName,
    val reportedDistance: Long,
    val feasibleDistance: Long,
    val minBandwidthKbps: Long,
    val totalDelayTensUsec: Long,
    val isExternal: Boolean = false,
    val routeTag: Int = 0
)

/**
 * Genuine Cisco EIGRP (Classic & Named) engine implementing the DUAL algorithm:
 * - Composite metric `256 * (10^7 / minBW_kbps + sumDelay_tens_usec)`
 * - Feasible Distance (FD), Reported Distance (RD), Successor, and Feasible Successor (`RD < FD`)
 * - Unequal-cost load balancing via `variance <1-128>`
 * - Split-horizon loop prevention, passive interfaces, and interface manual summarization
 */
class EigrpEngine(
    private val sendEigrpPacket: (InterfaceName, Ipv4Address, EigrpPacket) -> Unit,
    private val onRoutesRecomputed: (List<Ipv4RouteEntry>) -> Unit
) {
    var enabled: Boolean = false
    var asn: Int = 100
    var namedInstance: String? = null
    var variance: Int = 1
    var autoSummary: Boolean = false

    val networks: MutableList<EigrpNetworkStatement> = mutableListOf()
    val passiveInterfaces: MutableSet<InterfaceName> = linkedSetOf()
    val interfaceDelaysTensUsec: MutableMap<InterfaceName, Long> = linkedMapOf()
    val interfaceSummaries: MutableMap<InterfaceName, MutableList<Pair<Ipv4Address, SubnetMask>>> = linkedMapOf()
    val redistributedExternalRoutes: MutableList<EigrpRouteEntry> = mutableListOf()

    val neighbors: MutableMap<Pair<InterfaceName, Ipv4Address>, EigrpNeighbor> = linkedMapOf()

    /**
     * DUAL Topology Table: `(network, prefixLength) -> List<EigrpTopologyPath>` learned from neighbors.
     */
    val topologyTable: MutableMap<Pair<Ipv4Address, Int>, MutableList<EigrpTopologyPath>> = linkedMapOf()

    fun isInterfaceEnabled(iface: NetworkInterface): Boolean {
        val ip = iface.ipAddress?.address ?: return false
        return networks.any { it.matches(ip) }
    }

    fun routerId(interfaces: Collection<NetworkInterface>): Ipv4Address =
        interfaces.mapNotNull { it.ipAddress?.address }.maxOrNull() ?: Ipv4Address.parse("1.1.1.1")

    fun interfaceBandwidthKbps(iface: NetworkInterface): Long =
        iface.operationalSpeed.mbps.coerceAtLeast(1).toLong() * 1_000L

    fun interfaceDelayTensUsec(iface: NetworkInterface): Long =
        interfaceDelaysTensUsec[iface.name] ?: when {
            iface.operationalSpeed.mbps >= 1000 -> 1L // 10 usec
            iface.operationalSpeed.mbps >= 100 -> 10L // 100 usec
            else -> 2000L // 20,000 usec (Serial default)
        }

    fun computeCompositeMetric(minBandwidthKbps: Long, totalDelayTensUsec: Long): Long {
        val bwTerm = 10_000_000L / minBandwidthKbps.coerceAtLeast(1L)
        return 256L * (bwTerm + totalDelayTensUsec)
    }

    fun originateHellosAndUpdates(interfaces: Collection<NetworkInterface>) {
        if (!enabled) return
        val rid = routerId(interfaces)
        for (iface in interfaces) {
            if (!iface.isUpUp || !isInterfaceEnabled(iface)) continue
            if (iface.name in passiveInterfaces) continue
            sendEigrpPacket(
                iface.name,
                EIGRP_MULTICAST,
                EigrpPacket(type = EigrpPacketType.HELLO, asn = asn, routerId = rid)
            )
            sendUpdateOutInterface(rid, iface, EIGRP_MULTICAST, interfaces)
        }
        recomputeDualAndInstallRoutes(interfaces)
    }

    fun handleIncomingPacket(
        ingressIface: NetworkInterface,
        senderIp: Ipv4Address,
        packet: EigrpPacket,
        nowMs: Long,
        allInterfaces: Collection<NetworkInterface>
    ) {
        if (!enabled || packet.asn != asn) return
        if (!isInterfaceEnabled(ingressIface) || ingressIface.name in passiveInterfaces) return
        val rid = routerId(allInterfaces)
        if (packet.routerId == rid) return

        val key = ingressIface.name to senderIp
        val isNewNeighbor = !neighbors.containsKey(key)
        neighbors[key] = EigrpNeighbor(
            neighborIp = senderIp,
            routerId = packet.routerId,
            interfaceName = ingressIface.name,
            holdTimeSec = packet.holdTimeSec,
            lastHeardMs = nowMs
        )

        when (packet.type) {
            EigrpPacketType.HELLO -> {
                if (isNewNeighbor) {
                    sendEigrpPacket(
                        ingressIface.name,
                        senderIp,
                        EigrpPacket(type = EigrpPacketType.HELLO, asn = asn, routerId = rid)
                    )
                    sendUpdateOutInterface(rid, ingressIface, senderIp, allInterfaces)
                }
            }
            EigrpPacketType.UPDATE -> {
                val localBw = interfaceBandwidthKbps(ingressIface)
                val localDelay = interfaceDelayTensUsec(ingressIface)
                var tableChanged = false

                val localConnected = allInterfaces
                    .filter { it.isUpUp && it.ipAddress != null }
                    .map { it.ipAddress!!.networkAddress to it.ipAddress!!.prefixLength }
                    .toSet()

                for (adv in packet.routes) {
                    val prefixKey = adv.network to adv.prefixLength
                    if (prefixKey in localConnected) continue

                    val minBw = minOf(adv.minBandwidthKbps.coerceAtLeast(1L), localBw)
                    val totalDelay = adv.totalDelayTensUsec + localDelay
                    val fd = computeCompositeMetric(minBw, totalDelay)
                    val newPath = EigrpTopologyPath(
                        network = adv.network,
                        prefixLength = adv.prefixLength,
                        nextHopIp = senderIp,
                        egressInterface = ingressIface.name,
                        reportedDistance = adv.reportedDistance,
                        feasibleDistance = fd,
                        minBandwidthKbps = minBw,
                        totalDelayTensUsec = totalDelay,
                        isExternal = adv.isExternal,
                        routeTag = adv.routeTag
                    )
                    val paths = topologyTable.getOrPut(prefixKey) { mutableListOf() }
                    val existingIdx = paths.indexOfFirst {
                        it.nextHopIp == senderIp && it.egressInterface == ingressIface.name
                    }
                    if (existingIdx >= 0) {
                        if (paths[existingIdx] != newPath) {
                            paths[existingIdx] = newPath
                            tableChanged = true
                        }
                    } else {
                        paths.add(newPath)
                        tableChanged = true
                    }
                }

                if (tableChanged) {
                    recomputeDualAndInstallRoutes(allInterfaces)
                    for (other in allInterfaces) {
                        if (other.name == ingressIface.name || !other.isUpUp || !isInterfaceEnabled(other)) continue
                        if (other.name in passiveInterfaces) continue
                        sendUpdateOutInterface(rid, other, EIGRP_MULTICAST, allInterfaces)
                    }
                }
            }
            else -> Unit
        }
    }

    fun onInterfaceDown(iface: InterfaceName, allInterfaces: Collection<NetworkInterface>) {
        if (!enabled) return
        neighbors.keys.removeIf { it.first == iface }
        for (paths in topologyTable.values) {
            paths.removeIf { it.egressInterface == iface }
        }
        topologyTable.entries.removeIf { it.value.isEmpty() }
        recomputeDualAndInstallRoutes(allInterfaces)
    }

    private fun sendUpdateOutInterface(
        rid: Ipv4Address,
        egress: NetworkInterface,
        dstIp: Ipv4Address,
        allInterfaces: Collection<NetworkInterface>
    ) {
        val routesToAdvertise = mutableListOf<EigrpRouteEntry>()
        val summaries = interfaceSummaries[egress.name].orEmpty()

        // 1. Advertise locally connected EIGRP-enabled networks (split horizon: skip egress's own subnet)
        for (iface in allInterfaces) {
            if (!iface.isUpUp || iface.name == egress.name || !isInterfaceEnabled(iface)) continue
            val ipCfg = iface.ipAddress ?: continue
            if (summaries.any { (sumNet, sumMask) -> ipCfg.address.isSameSubnet(sumNet, sumMask) }) continue
            val bw = interfaceBandwidthKbps(iface)
            val dly = interfaceDelayTensUsec(iface)
            routesToAdvertise.add(
                EigrpRouteEntry(
                    network = ipCfg.networkAddress,
                    prefixLength = ipCfg.prefixLength,
                    reportedDistance = computeCompositeMetric(bw, dly),
                    minBandwidthKbps = bw,
                    totalDelayTensUsec = dly
                )
            )
        }

        // 2. Advertise best DUAL successors learned from OTHER interfaces (Split Horizon!)
        for ((_, paths) in topologyTable) {
            val best = paths.minByOrNull { it.feasibleDistance } ?: continue
            if (best.egressInterface == egress.name) continue // Split horizon
            if (summaries.any { (sumNet, sumMask) -> best.network.isSameSubnet(sumNet, sumMask) }) continue
            routesToAdvertise.add(
                EigrpRouteEntry(
                    network = best.network,
                    prefixLength = best.prefixLength,
                    reportedDistance = best.feasibleDistance,
                    minBandwidthKbps = best.minBandwidthKbps,
                    totalDelayTensUsec = best.totalDelayTensUsec,
                    isExternal = best.isExternal,
                    routeTag = best.routeTag
                )
            )
        }

        // 3. Advertise any manual summary routes configured on egress interface
        for ((sumNet, sumMask) in summaries) {
            val bw = interfaceBandwidthKbps(egress)
            val dly = interfaceDelayTensUsec(egress)
            routesToAdvertise.add(
                EigrpRouteEntry(
                    network = sumNet.networkAddress(sumMask),
                    prefixLength = sumMask.prefixLength,
                    reportedDistance = computeCompositeMetric(bw, dly),
                    minBandwidthKbps = bw,
                    totalDelayTensUsec = dly
                )
            )
        }

        // 4. Advertise redistributed external routes
        routesToAdvertise.addAll(redistributedExternalRoutes)

        if (routesToAdvertise.isNotEmpty()) {
            sendEigrpPacket(
                egress.name,
                dstIp,
                EigrpPacket(type = EigrpPacketType.UPDATE, asn = asn, routerId = rid, routes = routesToAdvertise)
            )
        }
    }

    var incomingRouteFilter: ((Ipv4Address, Int) -> Boolean)? = null

    /**
     * Runs DUAL Successor / Feasible Successor selection and installs routes honoring `variance`.
     */
    fun recomputeDualAndInstallRoutes(allInterfaces: Collection<NetworkInterface>) {
        val installed = mutableListOf<Ipv4RouteEntry>()
        for ((prefixKey, paths) in topologyTable) {
            if (paths.isEmpty()) continue
            if (incomingRouteFilter?.invoke(prefixKey.first, prefixKey.second) == false) continue
            val sorted = paths.sortedBy { it.feasibleDistance }
            val successor = sorted.first()
            val bestFd = successor.feasibleDistance
            val maxAllowedFd = bestFd * variance.coerceAtLeast(1).toLong()

            // Successor always installed; Feasible Successors (RD < bestFD) installed if FD <= bestFD * variance
            val selected = sorted.filter { path ->
                path == successor ||
                    path.feasibleDistance == bestFd ||
                    (path.reportedDistance < bestFd && path.feasibleDistance <= maxAllowedFd)
            }
            val mask = SubnetMask.fromPrefixLength(prefixKey.second)
            for (p in selected) {
                val proto = if (p.isExternal) RouteProtocol.EIGRP_EX else RouteProtocol.EIGRP
                installed.add(
                    Ipv4RouteEntry(
                        network = p.network.networkAddress(mask),
                        mask = mask,
                        protocol = proto,
                        adminDistance = proto.defaultAd,
                        metric = p.feasibleDistance,
                        nextHopIp = p.nextHopIp,
                        egressInterface = p.egressInterface,
                        tag = p.routeTag
                    )
                )
            }
        }
        onRoutesRecomputed(installed)
    }

    fun feasibleSuccessorsFor(network: Ipv4Address, prefixLength: Int): List<EigrpTopologyPath> {
        val paths = topologyTable[network to prefixLength] ?: return emptyList()
        if (paths.size < 2) return emptyList()
        val bestFd = paths.minOf { it.feasibleDistance }
        return paths.filter { it.feasibleDistance > bestFd && it.reportedDistance < bestFd }
    }

    fun formatShowNeighbors(): String = buildString {
        appendLine("EIGRP-IPv4 Neighbors for AS($asn)")
        appendLine("H   Address                 Interface              Hold Uptime")
        neighbors.values.sortedBy { it.neighborIp }.forEachIndexed { idx, n ->
            appendLine("${idx.toString().padEnd(3)} ${n.neighborIp.toDottedDecimal().padEnd(23)} ${n.interfaceName.shortName.padEnd(22)} ${n.holdTimeSec}")
        }
    }.trimEnd()

    fun formatShowTopology(): String = buildString {
        appendLine("EIGRP-IPv4 Topology Table for AS($asn) (variance=$variance)")
        appendLine("Codes: P - Passive, A - Active, U - Update, Q - Query, R - Reply")
        appendLine()
        for ((key, paths) in topologyTable.entries.sortedBy { it.key.first }) {
            val sorted = paths.sortedBy { it.feasibleDistance }
            val bestFd = sorted.firstOrNull()?.feasibleDistance ?: continue
            val succCount = sorted.count { it.feasibleDistance == bestFd }
            appendLine("P ${key.first}/${key.second}, $succCount successors, FD is $bestFd")
            for (p in sorted) {
                val fsTag = if (p.feasibleDistance > bestFd && p.reportedDistance < bestFd) " [Feasible Successor]" else ""
                appendLine("        via ${p.nextHopIp} (${p.feasibleDistance}/${p.reportedDistance}), ${p.egressInterface.canonical}$fsTag")
            }
        }
    }.trimEnd()

    fun reset() {
        enabled = false
        namedInstance = null
        variance = 1
        autoSummary = false
        networks.clear()
        passiveInterfaces.clear()
        interfaceDelaysTensUsec.clear()
        interfaceSummaries.clear()
        redistributedExternalRoutes.clear()
        neighbors.clear()
        topologyTable.clear()
    }

    companion object {
        val EIGRP_MULTICAST: Ipv4Address = Ipv4Address.parse("224.0.0.10")
    }
}
