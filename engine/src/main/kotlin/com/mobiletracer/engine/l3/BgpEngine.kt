package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.BgpMessageType
import com.mobiletracer.engine.packet.BgpOrigin
import com.mobiletracer.engine.packet.BgpPacket
import com.mobiletracer.engine.packet.BgpPathAnnouncement
import com.mobiletracer.engine.physical.NetworkInterface
import kotlinx.serialization.Serializable

@Serializable
enum class BgpFsmState(val label: String) {
    IDLE("Idle"),
    CONNECT("Connect"),
    ACTIVE("Active"),
    OPENSENT("OpenSent"),
    OPENCONFIRM("OpenConfirm"),
    ESTABLISHED("Established")
}

data class BgpPeerGroupConfig(
    val name: String,
    var remoteAs: Int? = null,
    var updateSource: InterfaceName? = null,
    var nextHopSelf: Boolean = false,
    var routeReflectorClient: Boolean = false,
    var routeMapIn: String? = null,
    var routeMapOut: String? = null,
    var weight: Int? = null
)

data class BgpNeighborConfig(
    val peerIp: Ipv4Address,
    var remoteAs: Int = 0,
    var peerGroupName: String? = null,
    var updateSource: InterfaceName? = null,
    var nextHopSelf: Boolean = false,
    var routeReflectorClient: Boolean = false,
    var ebgpMultihop: Int = 1,
    var routeMapIn: String? = null,
    var routeMapOut: String? = null,
    var weight: Int = 0,
    var state: BgpFsmState = BgpFsmState.IDLE,
    var peerRouterId: Ipv4Address? = null,
    var prefixesReceived: Int = 0,
    var msgSent: Long = 0L,
    var msgReceived: Long = 0L
)

data class BgpLocRibPath(
    val network: Ipv4Address,
    val prefixLength: Int,
    val nextHop: Ipv4Address,
    val learnedFromPeerIp: Ipv4Address?, // null if locally originated
    val neighborRouterId: Ipv4Address,
    val isEbgp: Boolean,
    val isLocallyOriginated: Boolean,
    val learnedFromRrClient: Boolean = false,
    val weight: Int = 0,
    val localPreference: Int = 100,
    val asPath: List<Int> = emptyList(),
    val origin: BgpOrigin = BgpOrigin.IGP,
    val med: Long = 0L,
    val originatorId: Ipv4Address? = null,
    val clusterList: List<Ipv4Address> = emptyList(),
    val routeTag: Int = 0
)

/**
 * Genuine RFC 4271 / CCNP Enterprise BGP-4 Engine supporting:
 * - Full Neighbor FSM (`Idle -> Connect -> Active -> OpenSent -> OpenConfirm -> Established`)
 * - Authentic 8-step Cisco Best-Path Selection (Weight -> Local Preference -> Locally Originated ->
 *   AS_PATH length -> Origin -> MED -> eBGP over iBGP -> Lowest Router-ID)
 * - iBGP Split-Horizon & Route Reflector (`route-reflector-client` with Originator-ID & Cluster-List loop prevention)
 * - `next-hop-self`, `update-source`, `peer-group`, inbound/outbound `route-map` attribute tuning, and AS_PATH loop detection
 */
class BgpEngine(
    private val sendBgpPacket: (dstPeerIp: Ipv4Address, srcOverrideIp: Ipv4Address?, packet: BgpPacket) -> Unit,
    private val resolveNextHopEgress: (Ipv4Address) -> Pair<Ipv4Address?, InterfaceName?>,
    private val onRoutesRecomputed: (List<Ipv4RouteEntry>) -> Unit
) {
    var enabled: Boolean = false
    var localAsn: Int = 65000
    var configuredRouterId: Ipv4Address? = null

    val peerGroups: MutableMap<String, BgpPeerGroupConfig> = linkedMapOf()
    val neighbors: MutableMap<Ipv4Address, BgpNeighborConfig> = linkedMapOf()
    val originatedNetworks: MutableSet<Pair<Ipv4Address, SubnetMask>> = linkedSetOf()
    val redistributedPaths: MutableList<BgpLocRibPath> = mutableListOf()

    /**
     * BGP Table (Loc-RIB candidates): `(network, prefixLength) -> MutableList<BgpLocRibPath>`.
     */
    val bgpTable: MutableMap<Pair<Ipv4Address, Int>, MutableList<BgpLocRibPath>> = linkedMapOf()

    /**
     * Currently selected best path per prefix after running the 8-step Cisco BGP Best-Path algorithm.
     */
    val bestPaths: MutableMap<Pair<Ipv4Address, Int>, BgpLocRibPath> = linkedMapOf()

    fun getOrCreatePeerGroup(name: String): BgpPeerGroupConfig =
        peerGroups.getOrPut(name) { BgpPeerGroupConfig(name) }

    fun getOrCreateNeighbor(peerIp: Ipv4Address): BgpNeighborConfig =
        neighbors.getOrPut(peerIp) { BgpNeighborConfig(peerIp) }

    fun effectiveRouterId(interfaces: Collection<NetworkInterface>): Ipv4Address {
        configuredRouterId?.let { return it }
        val loopbacks = interfaces
            .filter { it.name.type == com.mobiletracer.engine.model.InterfaceType.LOOPBACK && it.ipAddress != null }
            .mapNotNull { it.ipAddress?.address }
        if (loopbacks.isNotEmpty()) return loopbacks.max()
        return interfaces.mapNotNull { it.ipAddress?.address }.maxOrNull() ?: Ipv4Address.parse("1.1.1.1")
    }

    private fun effectiveRemoteAs(nbr: BgpNeighborConfig): Int =
        if (nbr.remoteAs > 0) nbr.remoteAs else (nbr.peerGroupName?.let { peerGroups[it]?.remoteAs } ?: 0)

    private fun effectiveNextHopSelf(nbr: BgpNeighborConfig): Boolean =
        nbr.nextHopSelf || (nbr.peerGroupName?.let { peerGroups[it]?.nextHopSelf } == true)

    private fun effectiveRrClient(nbr: BgpNeighborConfig): Boolean =
        nbr.routeReflectorClient || (nbr.peerGroupName?.let { peerGroups[it]?.routeReflectorClient } == true)

    private fun effectiveUpdateSource(nbr: BgpNeighborConfig): InterfaceName? =
        nbr.updateSource ?: nbr.peerGroupName?.let { peerGroups[it]?.updateSource }

    private fun effectiveRouteMapIn(nbr: BgpNeighborConfig): String? =
        nbr.routeMapIn ?: nbr.peerGroupName?.let { peerGroups[it]?.routeMapIn }

    private fun effectiveRouteMapOut(nbr: BgpNeighborConfig): String? =
        nbr.routeMapOut ?: nbr.peerGroupName?.let { peerGroups[it]?.routeMapOut }

    private fun effectiveWeight(nbr: BgpNeighborConfig): Int =
        if (nbr.weight > 0) nbr.weight else (nbr.peerGroupName?.let { peerGroups[it]?.weight } ?: 0)

    private fun sourceIpForPeer(nbr: BgpNeighborConfig, interfaces: Map<InterfaceName, NetworkInterface>): Ipv4Address? {
        effectiveUpdateSource(nbr)?.let { srcIf ->
            interfaces[srcIf]?.ipAddress?.address?.let { return it }
        }
        val (_, egressIf) = resolveNextHopEgress(nbr.peerIp)
        return egressIf?.let { interfaces[it]?.ipAddress?.address }
    }

    fun initiateSessionsAndAdvertise(
        interfaces: Map<InterfaceName, NetworkInterface>,
        policyEngine: PolicyEngine,
        aclEngine: AclEngine
    ) {
        if (!enabled) return
        val rid = effectiveRouterId(interfaces.values)
        rebuildLocalOriginPaths(rid, interfaces.values)
        recomputeBestPathsAndInstall(interfaces)

        for (nbr in neighbors.values) {
            if (effectiveRemoteAs(nbr) <= 0) continue
            val srcIp = sourceIpForPeer(nbr, interfaces)
            if (nbr.state == BgpFsmState.IDLE || nbr.state == BgpFsmState.ACTIVE || nbr.state == BgpFsmState.CONNECT) {
                nbr.state = BgpFsmState.OPENSENT
                nbr.msgSent++
                sendBgpPacket(
                    nbr.peerIp,
                    srcIp,
                    BgpPacket(type = BgpMessageType.OPEN, senderAsn = localAsn, routerId = rid)
                )
            } else if (nbr.state == BgpFsmState.ESTABLISHED) {
                advertiseBestPathsToNeighbor(nbr, rid, interfaces, policyEngine, aclEngine)
            }
        }
    }

    fun handleIncomingPacket(
        senderIp: Ipv4Address,
        packet: BgpPacket,
        interfaces: Map<InterfaceName, NetworkInterface>,
        policyEngine: PolicyEngine,
        aclEngine: AclEngine
    ) {
        if (!enabled) return
        val nbr = neighbors[senderIp] ?: return
        val expectedAs = effectiveRemoteAs(nbr)
        val rid = effectiveRouterId(interfaces.values)
        val srcIp = sourceIpForPeer(nbr, interfaces)
        nbr.msgReceived++

        when (packet.type) {
            BgpMessageType.OPEN -> {
                if (expectedAs > 0 && packet.senderAsn != expectedAs) {
                    nbr.state = BgpFsmState.ACTIVE
                    nbr.msgSent++
                    sendBgpPacket(
                        senderIp,
                        srcIp,
                        BgpPacket(BgpMessageType.NOTIFICATION, localAsn, rid, errorDetail = "Bad Peer AS ${packet.senderAsn}")
                    )
                    return
                }
                nbr.peerRouterId = packet.routerId
                val wasEstablished = nbr.state == BgpFsmState.ESTABLISHED
                if (nbr.state == BgpFsmState.IDLE || nbr.state == BgpFsmState.CONNECT || nbr.state == BgpFsmState.ACTIVE) {
                    nbr.state = BgpFsmState.OPENCONFIRM
                    nbr.msgSent++
                    sendBgpPacket(senderIp, srcIp, BgpPacket(BgpMessageType.OPEN, localAsn, rid))
                } else {
                    nbr.state = BgpFsmState.OPENCONFIRM
                }
                nbr.msgSent++
                sendBgpPacket(senderIp, srcIp, BgpPacket(BgpMessageType.KEEPALIVE, localAsn, rid))
                if (!wasEstablished) {
                    nbr.state = BgpFsmState.ESTABLISHED
                    rebuildLocalOriginPaths(rid, interfaces.values)
                    recomputeBestPathsAndInstall(interfaces)
                    advertiseBestPathsToNeighbor(nbr, rid, interfaces, policyEngine, aclEngine)
                }
            }

            BgpMessageType.KEEPALIVE -> {
                val wasEstablished = nbr.state == BgpFsmState.ESTABLISHED
                if (nbr.state == BgpFsmState.OPENSENT || nbr.state == BgpFsmState.OPENCONFIRM) {
                    nbr.state = BgpFsmState.ESTABLISHED
                }
                if (!wasEstablished && nbr.state == BgpFsmState.ESTABLISHED) {
                    rebuildLocalOriginPaths(rid, interfaces.values)
                    recomputeBestPathsAndInstall(interfaces)
                    advertiseBestPathsToNeighbor(nbr, rid, interfaces, policyEngine, aclEngine)
                }
            }

            BgpMessageType.UPDATE -> {
                if (nbr.state != BgpFsmState.ESTABLISHED) {
                    nbr.state = BgpFsmState.ESTABLISHED
                }
                val isEbgp = expectedAs != localAsn
                var changed = false

                for (withdrawn in packet.withdrawnPrefixes) {
                    val list = bgpTable[withdrawn] ?: continue
                    if (list.removeIf { it.learnedFromPeerIp == senderIp }) changed = true
                    if (list.isEmpty()) bgpTable.remove(withdrawn)
                }

                for (upd in packet.updates) {
                    // RFC 4271 AS_PATH loop prevention on eBGP
                    if (isEbgp && localAsn in upd.asPath) continue
                    // RFC 4456 Route Reflector loop prevention
                    if (upd.originatorId == rid || rid in upd.clusterList) continue

                    // Inbound distribute-list filter
                    if (!policyEngine.permitsViaDistributeList("bgp", "in", upd.network, upd.prefixLength, aclEngine)) {
                        continue
                    }

                    // Inbound route-map policy
                    var lp = if (isEbgp) 100 else upd.localPreference
                    var wt = effectiveWeight(nbr)
                    var med = upd.med
                    var nextHop = upd.nextHop
                    val asPath = upd.asPath.toMutableList()
                    var tag = upd.routeTag

                    val rmIn = effectiveRouteMapIn(nbr)
                    if (rmIn != null) {
                        val dec = policyEngine.evaluateRouteMapForPrefix(rmIn, upd.network, upd.prefixLength, tag, aclEngine)
                        if (!dec.permitted) continue
                        dec.setLocalPreference?.let { lp = it }
                        dec.setWeight?.let { wt = it }
                        dec.setMetric?.let { med = it }
                        dec.setIpNextHop?.let { nextHop = it }
                        dec.setTag?.let { tag = it }
                        if (dec.setAsPathPrepend.isNotEmpty()) {
                            asPath.addAll(0, dec.setAsPathPrepend)
                        }
                    }

                    val key = upd.network to upd.prefixLength
                    val path = BgpLocRibPath(
                        network = upd.network,
                        prefixLength = upd.prefixLength,
                        nextHop = nextHop,
                        learnedFromPeerIp = senderIp,
                        neighborRouterId = nbr.peerRouterId ?: packet.routerId,
                        isEbgp = isEbgp,
                        isLocallyOriginated = false,
                        learnedFromRrClient = effectiveRrClient(nbr),
                        weight = wt,
                        localPreference = lp,
                        asPath = asPath,
                        origin = upd.origin,
                        med = med,
                        originatorId = upd.originatorId,
                        clusterList = upd.clusterList,
                        routeTag = tag
                    )

                    val list = bgpTable.getOrPut(key) { mutableListOf() }
                    val existingIdx = list.indexOfFirst { it.learnedFromPeerIp == senderIp }
                    if (existingIdx >= 0) {
                        if (list[existingIdx] != path) {
                            list[existingIdx] = path
                            changed = true
                        }
                    } else {
                        list.add(path)
                        changed = true
                    }
                }

                nbr.prefixesReceived = bgpTable.values.sumOf { paths -> paths.count { it.learnedFromPeerIp == senderIp } }

                if (changed) {
                    val bestChanged = recomputeBestPathsAndInstall(interfaces)
                    if (bestChanged) {
                        for (other in neighbors.values) {
                            if (other.peerIp == senderIp || other.state != BgpFsmState.ESTABLISHED) continue
                            advertiseBestPathsToNeighbor(other, rid, interfaces, policyEngine, aclEngine)
                        }
                    }
                }
            }

            BgpMessageType.NOTIFICATION -> {
                nbr.state = BgpFsmState.IDLE
            }
        }
    }

    private fun advertiseBestPathsToNeighbor(
        nbr: BgpNeighborConfig,
        rid: Ipv4Address,
        interfaces: Map<InterfaceName, NetworkInterface>,
        policyEngine: PolicyEngine,
        aclEngine: AclEngine
    ) {
        val peerAs = effectiveRemoteAs(nbr)
        val isEbgpPeer = peerAs != localAsn
        val srcIp = sourceIpForPeer(nbr, interfaces) ?: rid
        val announcements = mutableListOf<BgpPathAnnouncement>()

        for ((_, best) in bestPaths) {
            if (best.learnedFromPeerIp == nbr.peerIp) continue // Split horizon back to sender

            // Authentic iBGP Split-Horizon & Route Reflector rules (RFC 4456)
            if (!isEbgpPeer && !best.isLocallyOriginated && !best.isEbgp) {
                val targetIsClient = effectiveRrClient(nbr)
                if (!best.learnedFromRrClient && !targetIsClient) {
                    continue // Non-client to Non-client iBGP reflection is forbidden!
                }
            }

            if (!policyEngine.permitsViaDistributeList("bgp", "out", best.network, best.prefixLength, aclEngine)) {
                continue
            }

            var outAsPath = if (isEbgpPeer) listOf(localAsn) + best.asPath else best.asPath
            var outNextHop = when {
                isEbgpPeer -> srcIp
                best.isLocallyOriginated -> srcIp
                effectiveNextHopSelf(nbr) -> srcIp
                else -> best.nextHop
            }
            var outLp = best.localPreference
            var outMed = best.med
            var outTag = best.routeTag

            val rmOut = effectiveRouteMapOut(nbr)
            if (rmOut != null) {
                val dec = policyEngine.evaluateRouteMapForPrefix(rmOut, best.network, best.prefixLength, outTag, aclEngine)
                if (!dec.permitted) continue
                dec.setLocalPreference?.let { outLp = it }
                dec.setMetric?.let { outMed = it }
                dec.setIpNextHop?.let { outNextHop = it }
                dec.setTag?.let { outTag = it }
                if (dec.setAsPathPrepend.isNotEmpty()) {
                    outAsPath = dec.setAsPathPrepend + outAsPath
                }
            }

            val isReflecting = !isEbgpPeer && !best.isLocallyOriginated && !best.isEbgp
            val origId = if (isReflecting) (best.originatorId ?: best.neighborRouterId) else best.originatorId
            val clusters = if (isReflecting) (best.clusterList + rid) else best.clusterList

            announcements.add(
                BgpPathAnnouncement(
                    network = best.network,
                    prefixLength = best.prefixLength,
                    nextHop = outNextHop,
                    asPath = outAsPath,
                    localPreference = outLp,
                    med = outMed,
                    origin = best.origin,
                    originatorId = origId,
                    clusterList = clusters,
                    routeTag = outTag
                )
            )
        }

        if (announcements.isNotEmpty()) {
            nbr.msgSent++
            sendBgpPacket(
                nbr.peerIp,
                srcIp,
                BgpPacket(type = BgpMessageType.UPDATE, senderAsn = localAsn, routerId = rid, updates = announcements)
            )
        }
    }

    private fun rebuildLocalOriginPaths(rid: Ipv4Address, interfaces: Collection<NetworkInterface>) {
        // Remove previous locally originated entries and rebuild from `network` + redistributed statements
        for (list in bgpTable.values) {
            list.removeIf { it.isLocallyOriginated }
        }
        for ((net, mask) in originatedNetworks) {
            val key = net.networkAddress(mask) to mask.prefixLength
            val list = bgpTable.getOrPut(key) { mutableListOf() }
            list.add(
                BgpLocRibPath(
                    network = key.first,
                    prefixLength = key.second,
                    nextHop = Ipv4Address.UNSPECIFIED,
                    learnedFromPeerIp = null,
                    neighborRouterId = rid,
                    isEbgp = false,
                    isLocallyOriginated = true,
                    weight = 32768,
                    localPreference = 100,
                    asPath = emptyList(),
                    origin = BgpOrigin.IGP
                )
            )
        }
        for (red in redistributedPaths) {
            val key = red.network to red.prefixLength
            bgpTable.getOrPut(key) { mutableListOf() }.add(red)
        }
        bgpTable.entries.removeIf { it.value.isEmpty() }
    }

    /**
     * Executes the authentic 8-step Cisco BGP Best-Path Selection algorithm and installs
     * winning eBGP (AD 20) / iBGP (AD 200) routes into the Router RIB.
     */
    fun recomputeBestPathsAndInstall(interfaces: Map<InterfaceName, NetworkInterface>): Boolean {
        val previousBest = bestPaths.toMap()
        bestPaths.clear()
        val ribRoutes = mutableListOf<Ipv4RouteEntry>()

        for ((key, paths) in bgpTable) {
            if (paths.isEmpty()) continue
            val winner = selectBestPath(paths)
            bestPaths[key] = winner

            if (!winner.isLocallyOriginated) {
                val (resolvedNextHop, egressIf) = resolveNextHopEgress(winner.nextHop)
                if (egressIf != null) {
                    val proto = if (winner.isEbgp) RouteProtocol.EBGP else RouteProtocol.IBGP
                    ribRoutes.add(
                        Ipv4RouteEntry(
                            network = winner.network,
                            mask = SubnetMask.fromPrefixLength(winner.prefixLength),
                            protocol = proto,
                            adminDistance = proto.defaultAd,
                            metric = winner.med,
                            nextHopIp = resolvedNextHop ?: winner.nextHop,
                            egressInterface = egressIf,
                            tag = winner.routeTag
                        )
                    )
                }
            }
        }

        onRoutesRecomputed(ribRoutes)
        return previousBest != bestPaths
    }

    /**
     * Cisco BGP Best-Path Selection Order:
     * 1. Highest Weight
     * 2. Highest Local Preference
     * 3. Locally Originated
     * 4. Shortest AS_PATH
     * 5. Lowest Origin (`IGP < EGP < Incomplete`)
     * 6. Lowest MED
     * 7. eBGP over iBGP
     * 8. Lowest Neighbor Router-ID
     */
    fun selectBestPath(paths: List<BgpLocRibPath>): BgpLocRibPath {
        return paths.minWith(
            compareByDescending<BgpLocRibPath> { it.weight }
                .thenByDescending { it.localPreference }
                .thenByDescending { it.isLocallyOriginated }
                .thenBy { it.asPath.size }
                .thenBy { it.origin.rank }
                .thenBy { it.med }
                .thenByDescending { it.isEbgp }
                .thenBy { it.neighborRouterId }
        )
    }

    fun formatShowIpBgp(localRid: Ipv4Address): String = buildString {
        appendLine("BGP table version is ${bestPaths.size + 1}, local router ID is $localRid")
        appendLine("Status codes: s suppressed, d damped, h history, * valid, > best, i - internal")
        appendLine("Origin codes: i - IGP, e - EGP, ? - incomplete")
        appendLine()
        appendLine("   Network          Next Hop            Metric LocPrf Weight Path")
        for ((key, paths) in bgpTable.entries.sortedBy { it.key.first }) {
            val best = bestPaths[key]
            for (p in paths) {
                val bestMark = if (p == best) ">" else " "
                val ibgpMark = if (!p.isEbgp && !p.isLocallyOriginated) "i" else " "
                val netStr = "${p.network}/${p.prefixLength}".padEnd(16)
                val nhStr = p.nextHop.toDottedDecimal().padEnd(19)
                val medStr = p.med.toString().padStart(6)
                val lpStr = p.localPreference.toString().padStart(6)
                val wtStr = p.weight.toString().padStart(6)
                val pathStr = (p.asPath.joinToString(" ") + " " + p.origin.symbol).trim()
                appendLine("*$bestMark$ibgpMark$netStr $nhStr $medStr $lpStr $wtStr $pathStr")
            }
        }
    }.trimEnd()

    fun formatShowIpBgpSummary(localRid: Ipv4Address): String = buildString {
        appendLine("BGP router identifier $localRid, local AS number $localAsn")
        appendLine("Neighbor        V           AS MsgRcvd MsgSent   State/PfxRcd")
        for (n in neighbors.values.sortedBy { it.peerIp }) {
            val stateOrPfx = if (n.state == BgpFsmState.ESTABLISHED) n.prefixesReceived.toString() else n.state.label
            appendLine(
                "${n.peerIp.toDottedDecimal().padEnd(15)} 4 ${effectiveRemoteAs(n).toString().padStart(12)} ${n.msgReceived.toString().padStart(7)} ${n.msgSent.toString().padStart(7)}   $stateOrPfx"
            )
        }
    }.trimEnd()

    fun reset() {
        enabled = false
        configuredRouterId = null
        peerGroups.clear()
        neighbors.clear()
        originatedNetworks.clear()
        redistributedPaths.clear()
        bgpTable.clear()
        bestPaths.clear()
    }
}
