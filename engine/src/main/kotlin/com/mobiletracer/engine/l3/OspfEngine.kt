package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.OspfLinkAdvertisement
import com.mobiletracer.engine.packet.OspfPacket
import com.mobiletracer.engine.packet.OspfPacketType
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.NetworkInterface
import kotlinx.serialization.Serializable
import java.util.PriorityQueue

@Serializable
enum class OspfNeighborState(val label: String) {
    DOWN("DOWN"),
    INIT("INIT"),
    TWO_WAY("2WAY"),
    EXSTART("EXSTART"),
    EXCHANGE("EXCHANGE"),
    LOADING("LOADING"),
    FULL("FULL")
}

@Serializable
enum class OspfAreaType { NORMAL, STUB, TOTALLY_STUBBY, NSSA }

data class OspfNetworkStatement(
    val network: Ipv4Address,
    val wildcard: Ipv4Address,
    val areaId: Int
) {
    fun matches(ip: Ipv4Address): Boolean {
        val careBits = wildcard.rawValue.inv() and 0xFFFF_FFFFL
        return (ip.rawValue and careBits) == (network.rawValue and careBits)
    }
}

data class OspfInterfaceConfig(
    var customCost: Int? = null,
    var priority: Int = 1,
    var helloIntervalSec: Int = 10,
    var deadIntervalSec: Int = 40,
    var authKey: String? = null
)

data class OspfNeighbor(
    val routerId: Ipv4Address,
    val neighborIp: Ipv4Address,
    val interfaceName: InterfaceName,
    val areaId: Int,
    var priority: Int = 1,
    var state: OspfNeighborState = OspfNeighborState.DOWN,
    var role: String = "DROTHER", // DR, BDR, DROTHER
    var lastHeardMs: Long = 0L
)

/**
 * Genuine OSPFv2 routing engine with:
 * - Full Neighbor State Machine (`DOWN -> INIT -> 2WAY -> EXSTART -> EXCHANGE -> LOADING -> FULL`)
 * - DR / BDR election per broadcast segment
 * - Area LSDB synchronization via real [OspfPacket] (`HELLO`, `DBD`, `LSU`, `LSACK`)
 * - Dijkstra Shortest-Path First (SPF) computation installing optimal `O` / `O IA` / `O E2` routes
 * - Authentication key verification, passive interfaces, custom interface costs, and Stub/NSSA area flags
 */
class OspfEngine(
    private val deviceId: DeviceId,
    private val sendOspfPacket: (InterfaceName, Ipv4Address, OspfPacket) -> Unit,
    private val onRoutesRecomputed: (List<Ipv4RouteEntry>) -> Unit
) {
    var enabled: Boolean = false
    var processId: Int = 1
    var configuredRouterId: Ipv4Address? = null
    var referenceBandwidthMbps: Long = 100L

    val networks: MutableList<OspfNetworkStatement> = mutableListOf()
    val passiveInterfaces: MutableSet<InterfaceName> = linkedSetOf()
    val interfaceConfigs: MutableMap<InterfaceName, OspfInterfaceConfig> = linkedMapOf()
    val areaTypes: MutableMap<Int, OspfAreaType> = linkedMapOf()
    val virtualLinkPeers: MutableMap<Int, MutableSet<Ipv4Address>> = linkedMapOf()
    val redistributedExternalRoutes: MutableList<OspfLinkAdvertisement> = mutableListOf()

    /**
     * Active OSPF neighbors keyed by `(interfaceName, neighborRouterId)`.
     */
    val neighbors: MutableMap<Pair<InterfaceName, Ipv4Address>, OspfNeighbor> = linkedMapOf()

    /**
     * Link-State Database: `advertisingRouterId -> List<OspfLinkAdvertisement>`.
     */
    val lsdb: MutableMap<Ipv4Address, List<OspfLinkAdvertisement>> = linkedMapOf()

    fun interfaceConfig(iface: InterfaceName): OspfInterfaceConfig =
        interfaceConfigs.getOrPut(iface) { OspfInterfaceConfig() }

    fun effectiveRouterId(interfaces: Collection<NetworkInterface>): Ipv4Address {
        configuredRouterId?.let { return it }
        val loopbacks = interfaces
            .filter { it.name.type == com.mobiletracer.engine.model.InterfaceType.LOOPBACK && it.ipAddress != null }
            .mapNotNull { it.ipAddress?.address }
        if (loopbacks.isNotEmpty()) return loopbacks.max()
        return interfaces
            .filter { it.ipAddress != null }
            .mapNotNull { it.ipAddress?.address }
            .maxOrNull() ?: Ipv4Address.parse("1.1.1.1")
    }

    fun areaForInterface(iface: NetworkInterface): Int? {
        val ip = iface.ipAddress?.address ?: return null
        return networks.firstOrNull { it.matches(ip) }?.areaId
    }

    fun costForInterface(iface: NetworkInterface): Int {
        interfaceConfigs[iface.name]?.customCost?.let { return it }
        val speedMbps = iface.operationalSpeed.mbps.coerceAtLeast(1).toLong()
        return (referenceBandwidthMbps / speedMbps).toInt().coerceAtLeast(1)
    }

    var incomingRouteFilter: ((Ipv4Address, Int) -> Boolean)? = null

    /**
     * Sends OSPF Hellos on all active, non-passive interfaces matching an OSPF `network` statement
     * and refreshes the local Router LSA.
     */
    fun originateHellosAndRefreshLsa(interfaces: Collection<NetworkInterface>) {
        if (!enabled) return
        val rid = effectiveRouterId(interfaces)
        rebuildLocalLsa(rid, interfaces)
        runSpf(rid, interfaces)

        for (iface in interfaces) {
            if (!iface.isUpUp || iface.ipAddress == null) continue
            val areaId = areaForInterface(iface) ?: continue
            if (iface.name in passiveInterfaces) continue
            sendHelloOnInterface(rid, iface, areaId, interfaces)
        }
    }

    /**
     * Rebuilds the local LSA (including newly redistributed external routes or virtual-link ABR status)
     * and floods updated LSUs to all active FULL neighbors.
     */
    fun floodUpdatedLsdb(interfaces: Collection<NetworkInterface>) {
        if (!enabled) return
        val rid = effectiveRouterId(interfaces)
        rebuildLocalLsa(rid, interfaces)
        runSpf(rid, interfaces)
        floodLsdbToOtherNeighbors(rid, excludeInterface = null, allInterfaces = interfaces)
    }

    private fun sendHelloOnInterface(
        rid: Ipv4Address,
        iface: NetworkInterface,
        areaId: Int,
        interfaces: Collection<NetworkInterface>
    ) {
        val cfg = interfaceConfig(iface.name)
        val seen = neighbors.values
            .filter { it.interfaceName == iface.name && it.state != OspfNeighborState.DOWN }
            .map { it.routerId }
        val (dr, bdr) = electDrBdr(rid, iface, interfaces)
        val areaType = areaTypes[areaId] ?: OspfAreaType.NORMAL
        val hello = OspfPacket(
            type = OspfPacketType.HELLO,
            routerId = rid,
            areaId = areaId,
            helloIntervalSec = cfg.helloIntervalSec,
            deadIntervalSec = cfg.deadIntervalSec,
            priority = cfg.priority,
            designatedRouter = dr,
            backupDesignatedRouter = bdr,
            seenNeighbors = seen,
            authKey = cfg.authKey,
            isStubArea = areaType == OspfAreaType.STUB || areaType == OspfAreaType.TOTALLY_STUBBY,
            isNssaArea = areaType == OspfAreaType.NSSA
        )
        sendOspfPacket(iface.name, ALL_SPF_ROUTERS, hello)
    }

    /**
     * Processes a genuine incoming [OspfPacket] arriving on [ingressIface] from [senderIp].
     */
    fun handleIncomingPacket(
        ingressIface: NetworkInterface,
        senderIp: Ipv4Address,
        packet: OspfPacket,
        nowMs: Long,
        allInterfaces: Collection<NetworkInterface>
    ) {
        if (!enabled) return
        val localArea = areaForInterface(ingressIface) ?: return
        if (ingressIface.name in passiveInterfaces) return
        val rid = effectiveRouterId(allInterfaces)
        if (packet.routerId == rid) return

        // Verify area match, authentication key match, and Stub/NSSA area flag match (RFC 2328)
        if (packet.areaId != localArea) return
        val cfg = interfaceConfig(ingressIface.name)
        if (cfg.authKey != packet.authKey) return
        val localAreaType = areaTypes[localArea] ?: OspfAreaType.NORMAL
        val localIsStub = localAreaType == OspfAreaType.STUB || localAreaType == OspfAreaType.TOTALLY_STUBBY
        val localIsNssa = localAreaType == OspfAreaType.NSSA
        if (packet.type == OspfPacketType.HELLO && (localIsStub != packet.isStubArea || localIsNssa != packet.isNssaArea)) {
            return
        }

        val key = ingressIface.name to packet.routerId
        val nbr = neighbors.getOrPut(key) {
            OspfNeighbor(
                routerId = packet.routerId,
                neighborIp = senderIp,
                interfaceName = ingressIface.name,
                areaId = localArea,
                priority = packet.priority,
                state = OspfNeighborState.DOWN,
                lastHeardMs = nowMs
            )
        }
        nbr.priority = packet.priority
        nbr.lastHeardMs = nowMs

        when (packet.type) {
            OspfPacketType.HELLO -> {
                val seesUs = rid in packet.seenNeighbors
                val prevState = nbr.state
                if (!seesUs) {
                    if (nbr.state == OspfNeighborState.DOWN) {
                        nbr.state = OspfNeighborState.INIT
                    }
                    // Immediately reply with Hello listing neighbor's RID so peer moves to 2-WAY
                    sendHelloOnInterface(rid, ingressIface, localArea, allInterfaces)
                } else {
                    if (nbr.state == OspfNeighborState.DOWN || nbr.state == OspfNeighborState.INIT) {
                        nbr.state = OspfNeighborState.TWO_WAY
                        updateNeighborRoles(rid, ingressIface, allInterfaces)
                        // Begin database exchange: 2-WAY -> EXSTART -> send DBD
                        nbr.state = OspfNeighborState.EXSTART
                        rebuildLocalLsa(rid, allInterfaces)
                        sendHelloOnInterface(rid, ingressIface, localArea, allInterfaces)
                        sendOspfPacket(
                            ingressIface.name,
                            senderIp,
                            OspfPacket(
                                type = OspfPacketType.DBD,
                                routerId = rid,
                                areaId = localArea,
                                authKey = cfg.authKey,
                                lsas = buildFilteredLsdbForArea(localArea)
                            )
                        )
                    } else if (prevState != OspfNeighborState.FULL) {
                        updateNeighborRoles(rid, ingressIface, allInterfaces)
                    }
                }
            }

            OspfPacketType.DBD -> {
                if (nbr.state == OspfNeighborState.DOWN || nbr.state == OspfNeighborState.INIT) {
                    nbr.state = OspfNeighborState.TWO_WAY
                }
                nbr.state = OspfNeighborState.EXCHANGE
                val lsdbChanged = mergeIncomingLsas(packet.lsas, rid)
                nbr.state = OspfNeighborState.LOADING

                // Reply with our LSU carrying full LSDB so neighbor reaches FULL
                rebuildLocalLsa(rid, allInterfaces)
                sendOspfPacket(
                    ingressIface.name,
                    senderIp,
                    OspfPacket(
                        type = OspfPacketType.LSU,
                        routerId = rid,
                        areaId = localArea,
                        authKey = cfg.authKey,
                        lsas = buildFilteredLsdbForArea(localArea)
                    )
                )
                nbr.state = OspfNeighborState.FULL
                updateNeighborRoles(rid, ingressIface, allInterfaces)
                rebuildLocalLsa(rid, allInterfaces)
                runSpf(rid, allInterfaces)
                if (lsdbChanged) {
                    floodLsdbToOtherNeighbors(rid, ingressIface.name, allInterfaces)
                }
            }

            OspfPacketType.LSU -> {
                val lsdbChanged = mergeIncomingLsas(packet.lsas, rid)
                val wasNotFull = nbr.state != OspfNeighborState.FULL
                nbr.state = OspfNeighborState.FULL
                updateNeighborRoles(rid, ingressIface, allInterfaces)

                // Acknowledge LSU with LSACK
                sendOspfPacket(
                    ingressIface.name,
                    senderIp,
                    OspfPacket(
                        type = OspfPacketType.LSACK,
                        routerId = rid,
                        areaId = localArea,
                        authKey = cfg.authKey
                    )
                )

                rebuildLocalLsa(rid, allInterfaces)
                runSpf(rid, allInterfaces)
                if (lsdbChanged || wasNotFull) {
                    floodLsdbToOtherNeighbors(rid, ingressIface.name, allInterfaces)
                }
            }

            OspfPacketType.LSR -> {
                sendOspfPacket(
                    ingressIface.name,
                    senderIp,
                    OspfPacket(
                        type = OspfPacketType.LSU,
                        routerId = rid,
                        areaId = localArea,
                        authKey = cfg.authKey,
                        lsas = buildFilteredLsdbForArea(localArea)
                    )
                )
            }

            OspfPacketType.LSACK -> {
                if (nbr.state == OspfNeighborState.EXCHANGE || nbr.state == OspfNeighborState.LOADING) {
                    nbr.state = OspfNeighborState.FULL
                    updateNeighborRoles(rid, ingressIface, allInterfaces)
                    rebuildLocalLsa(rid, allInterfaces)
                    runSpf(rid, allInterfaces)
                }
            }
        }
    }

    fun onInterfaceDown(iface: InterfaceName, allInterfaces: Collection<NetworkInterface>) {
        if (!enabled) return
        val removed = neighbors.keys.filter { it.first == iface }
        removed.forEach { neighbors.remove(it) }
        val rid = effectiveRouterId(allInterfaces)
        rebuildLocalLsa(rid, allInterfaces)
        runSpf(rid, allInterfaces)
        if (removed.isNotEmpty()) {
            floodLsdbToOtherNeighbors(rid, excludeInterface = iface, allInterfaces = allInterfaces)
        }
    }

    private fun buildFilteredLsdbForArea(targetAreaId: Int): Map<Ipv4Address, List<OspfLinkAdvertisement>> {
        val areaType = areaTypes[targetAreaId] ?: OspfAreaType.NORMAL
        val abrActive = isAbr()
        val localAreas = networks.map { it.areaId }.toSet()
        val hasDiscontiguousNonZeroAreas = localAreas.size > 1 && 0 !in localAreas && !hasActiveVirtualLink()

        val result = linkedMapOf<Ipv4Address, List<OspfLinkAdvertisement>>()
        for ((advRid, links) in lsdb) {
            val filtered = mutableListOf<OspfLinkAdvertisement>()
            for (link in links) {
                // RFC 2328: A router connecting two non-backbone areas without Area 0 or a Virtual Link
                // MUST NOT advertise inter-area routes between non-zero areas!
                if (hasDiscontiguousNonZeroAreas && link.areaId != targetAreaId) {
                    continue
                }
                when (areaType) {
                    OspfAreaType.NORMAL -> filtered.add(link)
                    OspfAreaType.STUB -> {
                        if (!link.isExternal) filtered.add(link)
                    }
                    OspfAreaType.TOTALLY_STUBBY -> {
                        if (!link.isExternal && link.areaId == targetAreaId) filtered.add(link)
                    }
                    OspfAreaType.NSSA -> {
                        if (!link.isExternal || link.areaId == targetAreaId) filtered.add(link)
                    }
                }
            }
            // ABR injects default route 0.0.0.0/0 into Stub / Totally Stubby / NSSA areas
            if (areaType != OspfAreaType.NORMAL && abrActive && filtered.isNotEmpty()) {
                val hasDefault = filtered.any { it.networkIp == Ipv4Address.UNSPECIFIED && it.prefixLength == 0 }
                if (!hasDefault) {
                    filtered.add(
                        OspfLinkAdvertisement(
                            networkIp = Ipv4Address.UNSPECIFIED,
                            prefixLength = 0,
                            metricCost = 1,
                            isInterArea = true,
                            areaId = targetAreaId
                        )
                    )
                }
            }
            if (filtered.isNotEmpty()) {
                result[advRid] = filtered
            }
        }
        return result
    }

    fun hasActiveVirtualLink(): Boolean {
        for ((transitArea, peers) in virtualLinkPeers) {
            if (peers.isEmpty()) continue
            val areaPresent = networks.any { it.areaId == transitArea }
            if (areaPresent && peers.any { peerRid -> lsdb.containsKey(peerRid) || neighbors.values.any { it.routerId == peerRid } }) {
                return true
            }
        }
        return false
    }

    fun isAbr(): Boolean {
        val distinctAreas = networks.map { it.areaId }.distinct()
        return (distinctAreas.size > 1 && 0 in distinctAreas) || (distinctAreas.size > 1 && hasActiveVirtualLink())
    }

    private fun mergeIncomingLsas(
        incoming: Map<Ipv4Address, List<OspfLinkAdvertisement>>,
        localRid: Ipv4Address
    ): Boolean {
        var changed = false
        for ((advRid, links) in incoming) {
            if (advRid == localRid || links.isEmpty()) continue
            val existing = lsdb[advRid]
            if (existing != links) {
                lsdb[advRid] = links
                changed = true
            }
        }
        return changed
    }

    private fun floodLsdbToOtherNeighbors(
        rid: Ipv4Address,
        excludeInterface: InterfaceName?,
        allInterfaces: Collection<NetworkInterface>
    ) {
        val ifaceMap = allInterfaces.associateBy { it.name }
        for (nbr in neighbors.values) {
            if (nbr.interfaceName == excludeInterface) continue
            if (nbr.state != OspfNeighborState.FULL && nbr.state != OspfNeighborState.EXCHANGE) continue
            val iface = ifaceMap[nbr.interfaceName] ?: continue
            val cfg = interfaceConfig(iface.name)
            sendOspfPacket(
                nbr.interfaceName,
                nbr.neighborIp,
                OspfPacket(
                    type = OspfPacketType.LSU,
                    routerId = rid,
                    areaId = nbr.areaId,
                    authKey = cfg.authKey,
                    lsas = buildFilteredLsdbForArea(nbr.areaId)
                )
            )
        }
    }

    private fun rebuildLocalLsa(rid: Ipv4Address, interfaces: Collection<NetworkInterface>) {
        val ads = mutableListOf<OspfLinkAdvertisement>()
        for (iface in interfaces) {
            if (!iface.isUpUp) continue
            val ipCfg = iface.ipAddress ?: continue
            val areaId = areaForInterface(iface) ?: continue
            val cost = costForInterface(iface)

            // Stub/Connected prefix advertisement
            ads.add(
                OspfLinkAdvertisement(
                    networkIp = ipCfg.networkAddress,
                    prefixLength = ipCfg.prefixLength,
                    metricCost = cost,
                    areaId = areaId
                )
            )

            // Router-to-Router adjacency edges for FULL neighbors on this interface
            val ifaceNeighbors = neighbors.values.filter {
                it.interfaceName == iface.name &&
                    (it.state == OspfNeighborState.FULL || it.state == OspfNeighborState.EXCHANGE || it.state == OspfNeighborState.LOADING)
            }
            for (nbr in ifaceNeighbors) {
                ads.add(
                    OspfLinkAdvertisement(
                        networkIp = ipCfg.networkAddress,
                        prefixLength = ipCfg.prefixLength,
                        metricCost = cost,
                        neighborRouterId = nbr.routerId,
                        areaId = areaId
                    )
                )
            }
        }
        // Append any redistributed external routes (Type 5 / Type 7)
        ads.addAll(redistributedExternalRoutes)
        lsdb[rid] = ads
    }

    /**
     * Authentic Dijkstra Shortest-Path First (SPF) algorithm over [lsdb].
     */
    private fun runSpf(localRid: Ipv4Address, interfaces: Collection<NetworkInterface>) {
        data class SpfNode(
            val rid: Ipv4Address,
            val cost: Int,
            val firstHopNbrRid: Ipv4Address?
        ) : Comparable<SpfNode> {
            override fun compareTo(other: SpfNode): Int = cost.compareTo(other.cost)
        }

        val bestCost = hashMapOf(localRid to 0)
        val firstHop = hashMapOf<Ipv4Address, Ipv4Address>()
        val pq = PriorityQueue<SpfNode>()
        pq.add(SpfNode(localRid, 0, null))

        while (pq.isNotEmpty()) {
            val cur = pq.poll()
            if (cur.cost > (bestCost[cur.rid] ?: Int.MAX_VALUE)) continue
            val edges = lsdb[cur.rid].orEmpty()
            for (edge in edges) {
                val nbrRid = edge.neighborRouterId ?: continue
                val nextCost = cur.cost + edge.metricCost
                if (nextCost < (bestCost[nbrRid] ?: Int.MAX_VALUE)) {
                    bestCost[nbrRid] = nextCost
                    val hop = cur.firstHopNbrRid ?: nbrRid
                    firstHop[nbrRid] = hop
                    pq.add(SpfNode(nbrRid, nextCost, hop))
                }
            }
        }

        // Convert SPF tree into concrete IPv4 RIB entries
        val localConnectedPrefixes = interfaces
            .filter { it.isUpUp && it.ipAddress != null }
            .map { it.ipAddress!!.networkAddress to it.ipAddress!!.prefixLength }
            .toSet()

        val localAreas = networks.map { it.areaId }.toSet()
        val computed = mutableListOf<Ipv4RouteEntry>()

        for ((advRid, distToAdv) in bestCost) {
            if (advRid == localRid) continue
            val nextHopNbrRid = firstHop[advRid] ?: continue
            val directNbr = neighbors.values.firstOrNull { it.routerId == nextHopNbrRid } ?: continue

            for (lsa in lsdb[advRid].orEmpty()) {
                if (lsa.neighborRouterId != null) continue // Pure transit edge already accounted for
                val key = lsa.networkIp to lsa.prefixLength
                if (key in localConnectedPrefixes) continue

                val mask = SubnetMask.fromPrefixLength(lsa.prefixLength)
                val proto = when {
                    lsa.isExternal && lsa.externalMetricType == 1 -> RouteProtocol.OSPF_E1
                    lsa.isExternal -> RouteProtocol.OSPF_E2
                    lsa.isInterArea || (localAreas.isNotEmpty() && lsa.areaId !in localAreas) -> RouteProtocol.OSPF_IA
                    else -> RouteProtocol.OSPF
                }
                val totalMetric = if (proto == RouteProtocol.OSPF_E2) {
                    lsa.metricCost.toLong()
                } else {
                    (distToAdv + lsa.metricCost).toLong()
                }
                computed.add(
                    Ipv4RouteEntry(
                        network = lsa.networkIp.networkAddress(mask),
                        mask = mask,
                        protocol = proto,
                        adminDistance = proto.defaultAd,
                        metric = totalMetric,
                        nextHopIp = directNbr.neighborIp,
                        egressInterface = directNbr.interfaceName,
                        tag = lsa.routeTag
                    )
                )
            }
        }

        val filtered = incomingRouteFilter?.let { filter ->
            computed.filter { filter(it.network, it.prefixLength) }
        } ?: computed
        onRoutesRecomputed(filtered)
    }

    private fun electDrBdr(
        localRid: Ipv4Address,
        iface: NetworkInterface,
        allInterfaces: Collection<NetworkInterface>
    ): Pair<Ipv4Address, Ipv4Address> {
        val localPrio = interfaceConfig(iface.name).priority
        val localIp = iface.ipAddress?.address ?: localRid
        val candidates = mutableListOf<Triple<Int, Ipv4Address, Ipv4Address>>() // (prio, rid, ip)
        if (localPrio > 0) candidates.add(Triple(localPrio, localRid, localIp))
        for (n in neighbors.values.filter { it.interfaceName == iface.name && it.state != OspfNeighborState.DOWN }) {
            if (n.priority > 0) candidates.add(Triple(n.priority, n.routerId, n.neighborIp))
        }
        val sorted = candidates.sortedWith(
            compareByDescending<Triple<Int, Ipv4Address, Ipv4Address>> { it.first }
                .thenByDescending { it.second }
        )
        val dr = sorted.getOrNull(0)?.third ?: Ipv4Address.UNSPECIFIED
        val bdr = sorted.getOrNull(1)?.third ?: Ipv4Address.UNSPECIFIED
        return dr to bdr
    }

    private fun updateNeighborRoles(
        localRid: Ipv4Address,
        iface: NetworkInterface,
        allInterfaces: Collection<NetworkInterface>
    ) {
        val (dr, bdr) = electDrBdr(localRid, iface, allInterfaces)
        for (n in neighbors.values.filter { it.interfaceName == iface.name }) {
            n.role = when (n.neighborIp) {
                dr -> "DR"
                bdr -> "BDR"
                else -> "DROTHER"
            }
        }
    }

    fun formatShowNeighbors(): String = buildString {
        appendLine("Neighbor ID     Pri   State           Dead Time   Address         Interface")
        for (n in neighbors.values.sortedBy { it.routerId }) {
            val stateCol = "${n.state.label}/${n.role}".padEnd(15)
            appendLine(
                "${n.routerId.toDottedDecimal().padEnd(15)} ${n.priority.toString().padEnd(5)} $stateCol 00:00:38    ${n.neighborIp.toDottedDecimal().padEnd(15)} ${n.interfaceName.canonical}"
            )
        }
    }.trimEnd()

    fun formatShowDatabase(localRid: Ipv4Address): String = buildString {
        appendLine("            OSPF Router with ID ($localRid) (Process ID $processId)")
        appendLine()
        appendLine("                Router Link States (LSDB)")
        appendLine("Link ID         ADV Router      Links   Prefixes")
        for ((advRid, ads) in lsdb.entries.sortedBy { it.key }) {
            val prefixes = ads.filter { it.neighborRouterId == null }.joinToString(", ") { "${it.networkIp}/${it.prefixLength}" }
            appendLine("${advRid.toDottedDecimal().padEnd(15)} ${advRid.toDottedDecimal().padEnd(15)} ${ads.size.toString().padEnd(7)} $prefixes")
        }
    }.trimEnd()

    fun reset() {
        enabled = false
        configuredRouterId = null
        networks.clear()
        passiveInterfaces.clear()
        interfaceConfigs.clear()
        areaTypes.clear()
        virtualLinkPeers.clear()
        redistributedExternalRoutes.clear()
        neighbors.clear()
        lsdb.clear()
    }

    companion object {
        val ALL_SPF_ROUTERS: Ipv4Address = Ipv4Address.parse("224.0.0.5")
    }
}
