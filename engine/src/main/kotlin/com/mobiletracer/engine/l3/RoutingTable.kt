package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv6Address
import com.mobiletracer.engine.model.Ipv6Prefix
import com.mobiletracer.engine.model.SubnetMask
import kotlinx.serialization.Serializable

@Serializable
enum class RouteProtocol(val code: String, val defaultAd: Int) {
    CONNECTED("C", 0),
    LOCAL("L", 0),
    STATIC("S", 1),
    EIGRP_SUMMARY("D", 5),
    EBGP("B", 20),
    EIGRP("D", 90),
    OSPF("O", 110),
    OSPF_IA("O IA", 110),
    OSPF_E1("O E1", 110),
    OSPF_E2("O E2", 110),
    OSPF_N1("O N1", 110),
    OSPF_N2("O N2", 110),
    EIGRP_EX("D EX", 170),
    IBGP("B", 200)
}

@Serializable
data class Ipv4RouteEntry(
    val network: Ipv4Address,
    val mask: SubnetMask,
    val protocol: RouteProtocol,
    val adminDistance: Int = protocol.defaultAd,
    val metric: Long = 0L,
    val nextHopIp: Ipv4Address? = null,
    val egressInterface: InterfaceName? = null,
    val vrfName: String = "default",
    val tag: Int = 0
) {
    val prefixLength: Int get() = mask.prefixLength
    val isDefaultRoute: Boolean get() = network.rawValue == 0L && prefixLength == 0

    fun matches(dstIp: Ipv4Address): Boolean =
        (dstIp.rawValue and mask.rawValue) == (network.rawValue and mask.rawValue)
}

@Serializable
data class StaticIpv4RouteConfig(
    val network: Ipv4Address,
    val mask: SubnetMask,
    val nextHopIp: Ipv4Address? = null,
    val egressInterface: InterfaceName? = null,
    val adminDistance: Int = 1,
    val vrfName: String = "default",
    val tag: Int = 0
)

@Serializable
data class Ipv6RouteEntry(
    val prefix: Ipv6Prefix,
    val protocol: RouteProtocol,
    val adminDistance: Int = protocol.defaultAd,
    val metric: Long = 0L,
    val nextHop: Ipv6Address? = null,
    val egressInterface: InterfaceName? = null
) {
    fun matches(dst: Ipv6Address): Boolean = prefix.contains(dst)
}

/**
 * Cisco IOS IPv4 & IPv6 Routing Information Base (RIB) / FIB with:
 * - Strict Longest-Prefix Match (LPM)
 * - Cisco Administrative Distance precedence (supporting Floating Static Routes)
 * - Lowest Metric preference + ECMP / EIGRP unequal-cost load-balancing round-robin
 * - VRF-aware table partitioning (ready for Phase 7 VRF-Lite!)
 */
class RoutingTable {
    val staticIpv4Routes: MutableList<StaticIpv4RouteConfig> = mutableListOf()
    val dynamicIpv4Routes: MutableList<Ipv4RouteEntry> = mutableListOf()
    val staticIpv6Routes: MutableList<Ipv6RouteEntry> = mutableListOf()
    val dynamicIpv6Routes: MutableList<Ipv6RouteEntry> = mutableListOf()

    private var ecmpCounter: Int = 0

    fun addStaticIpv4(route: StaticIpv4RouteConfig) {
        staticIpv4Routes.removeIf {
            it.network == route.network &&
                it.mask == route.mask &&
                it.nextHopIp == route.nextHopIp &&
                it.egressInterface == route.egressInterface &&
                it.vrfName == route.vrfName
        }
        staticIpv4Routes.add(route)
    }

    fun removeStaticIpv4(network: Ipv4Address, mask: SubnetMask, nextHopIp: Ipv4Address? = null, vrfName: String = "default"): Boolean =
        staticIpv4Routes.removeIf {
            it.network == network &&
                it.mask == mask &&
                it.vrfName == vrfName &&
                (nextHopIp == null || it.nextHopIp == nextHopIp)
        }

    fun replaceDynamicRoutesFor(protocolFilter: (RouteProtocol) -> Boolean, newRoutes: List<Ipv4RouteEntry>) {
        dynamicIpv4Routes.removeIf { protocolFilter(it.protocol) }
        dynamicIpv4Routes.addAll(newRoutes)
    }

    fun addStaticIpv6(route: Ipv6RouteEntry) {
        staticIpv6Routes.removeIf { it.prefix == route.prefix && it.nextHop == route.nextHop && it.egressInterface == route.egressInterface }
        staticIpv6Routes.add(route)
    }

    /**
     * Builds the active best-path IPv4 RIB combining connected routes, active static/floating routes,
     * and dynamic routes (OSPF, EIGRP, BGP) using exact Cisco AD + metric selection.
     */
    fun buildActiveIpv4Rib(
        connectedRoutes: List<Ipv4RouteEntry>,
        vrfName: String = "default"
    ): List<Ipv4RouteEntry> {
        val candidates = mutableListOf<Ipv4RouteEntry>()
        candidates.addAll(connectedRoutes.filter { it.vrfName == vrfName })

        // Only install static routes whose egress interface is up or whose next-hop is reachable via a connected route
        val upConnectedIfaces = connectedRoutes.filter { it.vrfName == vrfName }.mapNotNull { it.egressInterface }.toSet()
        for (st in staticIpv4Routes.filter { it.vrfName == vrfName }) {
            val resolvedIface = when {
                st.egressInterface != null -> if (st.egressInterface in upConnectedIfaces) st.egressInterface else null
                st.nextHopIp != null -> connectedRoutes.firstOrNull { it.vrfName == vrfName && it.matches(st.nextHopIp) }?.egressInterface
                else -> null
            }
            if (resolvedIface != null) {
                candidates.add(
                    Ipv4RouteEntry(
                        network = st.network.networkAddress(st.mask),
                        mask = st.mask,
                        protocol = RouteProtocol.STATIC,
                        adminDistance = st.adminDistance,
                        metric = 0L,
                        nextHopIp = st.nextHopIp,
                        egressInterface = resolvedIface,
                        vrfName = vrfName,
                        tag = st.tag
                    )
                )
            }
        }

        candidates.addAll(dynamicIpv4Routes.filter { it.vrfName == vrfName })

        // Group by (network, prefixLength), keep lowest AD, then lowest metric (preserving ECMP / variance ties)
        val grouped = candidates.groupBy { it.network.networkAddress(it.mask) to it.prefixLength }
        val active = mutableListOf<Ipv4RouteEntry>()
        for ((_, list) in grouped) {
            val bestAd = list.minOf { it.adminDistance }
            val bestAdRoutes = list.filter { it.adminDistance == bestAd }
            // EIGRP variance routes may carry different metrics intentionally installed by EigrpEngine;
            // for other protocols keep only minimum metric (ECMP)
            val isEigrpVarianceSet = bestAdRoutes.all { it.protocol == RouteProtocol.EIGRP } && bestAdRoutes.size > 1
            if (isEigrpVarianceSet) {
                active.addAll(bestAdRoutes)
            } else {
                val bestMetric = bestAdRoutes.minOf { it.metric }
                active.addAll(bestAdRoutes.filter { it.metric == bestMetric })
            }
        }
        return active.sortedWith(compareBy<Ipv4RouteEntry> { it.network }.thenBy { it.prefixLength })
    }

    /**
     * Performs Longest-Prefix Match (LPM) FIB lookup for [dstIp].
     */
    fun lookupIpv4(
        dstIp: Ipv4Address,
        connectedRoutes: List<Ipv4RouteEntry>,
        vrfName: String = "default"
    ): Ipv4RouteEntry? {
        val rib = buildActiveIpv4Rib(connectedRoutes, vrfName)
        val matching = rib.filter { it.matches(dstIp) }
        if (matching.isEmpty()) return null
        val longest = matching.maxOf { it.prefixLength }
        val bestSet = matching.filter { it.prefixLength == longest }
        if (bestSet.size == 1) return bestSet.first()
        val chosen = bestSet[Math.floorMod(ecmpCounter++, bestSet.size)]
        return chosen
    }

    fun lookupIpv6(dstIp: Ipv6Address, connectedIpv6: List<Ipv6RouteEntry>, depth: Int = 0): Ipv6RouteEntry? {
        if (depth > 4) return null
        val all = connectedIpv6 + staticIpv6Routes + dynamicIpv6Routes
        val matching = all.filter { it.matches(dstIp) }
        if (matching.isEmpty()) return null
        val longest = matching.maxOf { it.prefix.prefixLength }
        val bestLen = matching.filter { it.prefix.prefixLength == longest }
        val bestAd = bestLen.minOf { it.adminDistance }
        val best = bestLen.filter { it.adminDistance == bestAd }.minByOrNull { it.metric } ?: return null
        if (best.egressInterface != null || best.nextHop == null) return best
        val resolved = lookupIpv6(best.nextHop, connectedIpv6, depth + 1) ?: return best
        return best.copy(egressInterface = resolved.egressInterface)
    }

    fun formatShowIpRoute(connectedRoutes: List<Ipv4RouteEntry>, vrfName: String = "default"): String = buildString {
        val rib = buildActiveIpv4Rib(connectedRoutes, vrfName)
        appendLine("Codes: L - local, C - connected, S - static, O - OSPF, IA - OSPF inter area")
        appendLine("       E1 - OSPF external type 1, E2 - OSPF external type 2, D - EIGRP, EX - EIGRP external")
        appendLine("       B - BGP, * - candidate default")
        if (vrfName != "default") {
            appendLine("Routing Table: $vrfName")
        }
        val defaultEntry = rib.firstOrNull { it.isDefaultRoute }
        if (defaultEntry != null) {
            appendLine("Gateway of last resort is ${defaultEntry.nextHopIp ?: "0.0.0.0"} to network 0.0.0.0")
        } else {
            appendLine("Gateway of last resort is not set")
        }
        appendLine()
        for (r in rib) {
            val codeStr = if (r.isDefaultRoute) "${r.protocol.code}*" else r.protocol.code
            val prefixStr = "${r.network}/${r.prefixLength}"
            when {
                r.protocol == RouteProtocol.CONNECTED ->
                    appendLine("${codeStr.padEnd(5)} $prefixStr is directly connected, ${r.egressInterface?.canonical ?: ""}")
                r.nextHopIp != null ->
                    appendLine("${codeStr.padEnd(5)} $prefixStr [${r.adminDistance}/${r.metric}] via ${r.nextHopIp}, ${r.egressInterface?.canonical ?: ""}")
                else ->
                    appendLine("${codeStr.padEnd(5)} $prefixStr is directly connected, ${r.egressInterface?.canonical ?: ""}")
            }
        }
    }.trimEnd()

    fun formatShowIpv6Route(connectedIpv6: List<Ipv6RouteEntry>): String = buildString {
        appendLine("IPv6 Routing Table - ${connectedIpv6.size + staticIpv6Routes.size + dynamicIpv6Routes.size} entries")
        appendLine("Codes: C - Connected, S - Static, O - OSPF")
        for (r in (connectedIpv6 + staticIpv6Routes + dynamicIpv6Routes).sortedBy { it.prefix.prefixLength }) {
            val nh = r.nextHop?.toCompressedString() ?: "directly connected"
            appendLine("${r.protocol.code.padEnd(4)} ${r.prefix} [${r.adminDistance}/${r.metric}]")
            appendLine("     via $nh, ${r.egressInterface?.canonical ?: ""}")
        }
    }.trimEnd()

    fun clear() {
        staticIpv4Routes.clear()
        dynamicIpv4Routes.clear()
        staticIpv6Routes.clear()
        dynamicIpv6Routes.clear()
    }
}
