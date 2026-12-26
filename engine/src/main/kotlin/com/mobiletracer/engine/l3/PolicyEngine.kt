package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.Ipv4Packet
import kotlinx.serialization.Serializable

@Serializable
data class PrefixListEntry(
    val sequence: Int,
    val action: AclAction,
    val network: Ipv4Address,
    val prefixLength: Int,
    val ge: Int? = null,
    val le: Int? = null
) {
    fun matches(candidateNet: Ipv4Address, candidateLen: Int): Boolean {
        val baseMask = SubnetMask.fromPrefixLength(prefixLength)
        if ((candidateNet.rawValue and baseMask.rawValue) != (network.rawValue and baseMask.rawValue)) {
            return false
        }
        val minLen = ge ?: prefixLength
        val maxLen = le ?: if (ge != null) 32 else prefixLength
        return candidateLen in minLen..maxLen
    }

    fun formatLine(): String {
        val act = action.name.lowercase()
        val geStr = ge?.let { " ge $it" } ?: ""
        val leStr = le?.let { " le $it" } ?: ""
        return "   seq $sequence $act $network/$prefixLength$geStr$leStr"
    }
}

data class PrefixList(
    val name: String,
    val entries: MutableList<PrefixListEntry> = mutableListOf()
) {
    fun nextSequence(): Int = ((entries.maxOfOrNull { it.sequence } ?: 0) / 5 + 1) * 5

    fun evaluate(network: Ipv4Address, prefixLength: Int): AclAction {
        for (e in entries.sortedBy { it.sequence }) {
            if (e.matches(network, prefixLength)) return e.action
        }
        return AclAction.DENY
    }
}

data class RouteMapClause(
    val sequence: Int,
    val action: AclAction,
    val matchAclNames: MutableList<String> = mutableListOf(),
    val matchPrefixLists: MutableList<String> = mutableListOf(),
    val matchTags: MutableList<Int> = mutableListOf(),
    var setLocalPreference: Int? = null,
    var setWeight: Int? = null,
    var setMetric: Long? = null,
    var setMetricType: Int? = null, // 1 = OSPF E1, 2 = OSPF E2
    val setAsPathPrepend: MutableList<Int> = mutableListOf(),
    var setTag: Int? = null,
    var setIpNextHop: Ipv4Address? = null,
    var matchCount: Long = 0L
)

data class RouteMap(
    val name: String,
    val clauses: MutableMap<Int, RouteMapClause> = linkedMapOf()
) {
    fun getOrCreateClause(seq: Int, action: AclAction): RouteMapClause =
        clauses.getOrPut(seq) { RouteMapClause(sequence = seq, action = action) }
}

data class RoutePolicyDecision(
    val permitted: Boolean,
    val setLocalPreference: Int? = null,
    val setWeight: Int? = null,
    val setMetric: Long? = null,
    val setMetricType: Int? = null,
    val setAsPathPrepend: List<Int> = emptyList(),
    val setTag: Int? = null,
    val setIpNextHop: Ipv4Address? = null
)

data class DistributeListRule(
    val protocol: String, // "ospf", "eigrp", "bgp"
    val direction: String, // "in", "out"
    val aclName: String? = null,
    val prefixListName: String? = null
)

/**
 * CCNP Routing Policy & Policy-Based Routing (PBR) engine:
 * - Prefix-Lists (`ip prefix-list ... ge ... le ...`)
 * - Distribute-Lists (`distribute-list ... in|out`)
 * - Route-Maps (`match ip address`, `match prefix-list`, `match tag`, `set local-preference/weight/metric/as-path prepend/tag/ip next-hop`)
 * - Policy-Based Routing (`ip policy route-map <name>` on ingress interfaces)
 */
class PolicyEngine {
    val prefixLists: MutableMap<String, PrefixList> = linkedMapOf()
    val routeMaps: MutableMap<String, RouteMap> = linkedMapOf()
    val distributeLists: MutableList<DistributeListRule> = mutableListOf()
    val interfacePbrMaps: MutableMap<InterfaceName, String> = linkedMapOf()

    fun getOrCreatePrefixList(name: String): PrefixList =
        prefixLists.getOrPut(name) { PrefixList(name) }

    fun getOrCreateRouteMap(name: String): RouteMap =
        routeMaps.getOrPut(name) { RouteMap(name) }

    /**
     * Evaluates a routing prefix + tag against a named [RouteMap] (used by BGP and Redistribution).
     */
    fun evaluateRouteMapForPrefix(
        mapName: String,
        network: Ipv4Address,
        prefixLength: Int,
        routeTag: Int,
        aclEngine: AclEngine
    ): RoutePolicyDecision {
        val rm = routeMaps[mapName] ?: return RoutePolicyDecision(permitted = true)
        for (clause in rm.clauses.values.sortedBy { it.sequence }) {
            val matched = clauseMatchesPrefix(clause, network, prefixLength, routeTag, aclEngine)
            if (matched) {
                clause.matchCount++
                return if (clause.action == AclAction.PERMIT) {
                    RoutePolicyDecision(
                        permitted = true,
                        setLocalPreference = clause.setLocalPreference,
                        setWeight = clause.setWeight,
                        setMetric = clause.setMetric,
                        setMetricType = clause.setMetricType,
                        setAsPathPrepend = clause.setAsPathPrepend.toList(),
                        setTag = clause.setTag,
                        setIpNextHop = clause.setIpNextHop
                    )
                } else {
                    RoutePolicyDecision(permitted = false)
                }
            }
        }
        // Implicit deny at end of Cisco route-map
        return RoutePolicyDecision(permitted = false)
    }

    private fun clauseMatchesPrefix(
        clause: RouteMapClause,
        network: Ipv4Address,
        prefixLength: Int,
        routeTag: Int,
        aclEngine: AclEngine
    ): Boolean {
        if (clause.matchTags.isNotEmpty() && routeTag !in clause.matchTags) {
            return false
        }
        if (clause.matchPrefixLists.isNotEmpty()) {
            val anyPlMatch = clause.matchPrefixLists.any { plName ->
                prefixLists[plName]?.evaluate(network, prefixLength) == AclAction.PERMIT
            }
            if (!anyPlMatch) return false
        }
        if (clause.matchAclNames.isNotEmpty()) {
            val anyAclMatch = clause.matchAclNames.any { aclName ->
                aclEngine.accessLists[aclName]?.matchesSourceIp(network) == true
            }
            if (!anyAclMatch) return false
        }
        return true
    }

    /**
     * Checks any configured `distribute-list` rules for [protocol] and [direction].
     */
    fun permitsViaDistributeList(
        protocol: String,
        direction: String,
        network: Ipv4Address,
        prefixLength: Int,
        aclEngine: AclEngine
    ): Boolean {
        val rules = distributeLists.filter {
            it.protocol.equals(protocol, ignoreCase = true) && it.direction.equals(direction, ignoreCase = true)
        }
        if (rules.isEmpty()) return true
        return rules.all { rule ->
            when {
                rule.prefixListName != null -> prefixLists[rule.prefixListName]?.evaluate(network, prefixLength) == AclAction.PERMIT
                rule.aclName != null -> aclEngine.accessLists[rule.aclName]?.matchesSourceIp(network) == true
                else -> true
            }
        }
    }

    /**
     * Evaluates Policy-Based Routing (`ip policy route-map <name>`) on an ingress interface.
     * Returns the forced `set ip next-hop` if matched by a `permit` clause, or `null` to fall back
     * to normal destination-based RIB forwarding.
     */
    fun evaluatePbr(
        ingressInterface: InterfaceName,
        packet: Ipv4Packet,
        aclEngine: AclEngine
    ): Ipv4Address? {
        val mapName = interfacePbrMaps[ingressInterface] ?: return null
        val rm = routeMaps[mapName] ?: return null
        for (clause in rm.clauses.values.sortedBy { it.sequence }) {
            val matched = if (clause.matchAclNames.isEmpty()) {
                true
            } else {
                clause.matchAclNames.any { aclName ->
                    val acl = aclEngine.accessLists[aclName]
                    acl != null && acl.evaluate(packet) == AclAction.PERMIT
                }
            }
            if (matched) {
                clause.matchCount++
                return if (clause.action == AclAction.PERMIT) clause.setIpNextHop else null
            }
        }
        return null
    }

    fun formatShowRouteMap(): String = buildString {
        for (rm in routeMaps.values) {
            for (c in rm.clauses.values.sortedBy { it.sequence }) {
                appendLine("route-map ${rm.name}, ${c.action.name.lowercase()}, sequence ${c.sequence}")
                appendLine("  Match clauses:")
                if (c.matchAclNames.isNotEmpty()) appendLine("    ip address (access-lists): ${c.matchAclNames.joinToString(" ")}")
                if (c.matchPrefixLists.isNotEmpty()) appendLine("    ip address prefix-lists: ${c.matchPrefixLists.joinToString(" ")}")
                if (c.matchTags.isNotEmpty()) appendLine("    tag ${c.matchTags.joinToString(" ")}")
                appendLine("  Set clauses:")
                c.setLocalPreference?.let { appendLine("    local-preference $it") }
                c.setWeight?.let { appendLine("    weight $it") }
                c.setMetric?.let { appendLine("    metric $it") }
                if (c.setAsPathPrepend.isNotEmpty()) appendLine("    as-path prepend ${c.setAsPathPrepend.joinToString(" ")}")
                c.setTag?.let { appendLine("    tag $it") }
                c.setIpNextHop?.let { appendLine("    ip next-hop $it") }
                appendLine("  Policy routing matches: ${c.matchCount} packets")
            }
        }
    }.trimEnd()

    fun formatShowPrefixLists(): String = buildString {
        for (pl in prefixLists.values) {
            appendLine("ip prefix-list ${pl.name}: ${pl.entries.size} entries")
            for (e in pl.entries.sortedBy { it.sequence }) {
                appendLine(e.formatLine())
            }
        }
    }.trimEnd()

    fun clear() {
        prefixLists.clear()
        routeMaps.clear()
        distributeLists.clear()
        interfacePbrMaps.clear()
    }
}
