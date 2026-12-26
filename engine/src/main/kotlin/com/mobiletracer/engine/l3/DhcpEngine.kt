package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.DhcpMessageType
import com.mobiletracer.engine.packet.DhcpPayload
import kotlinx.serialization.Serializable

@Serializable
data class DhcpPoolConfig(
    val name: String,
    var network: Ipv4Address? = null,
    var mask: SubnetMask? = null,
    var defaultRouter: Ipv4Address? = null,
    var dnsServer: Ipv4Address? = null,
    var domainName: String? = null
) {
    fun containsIp(ip: Ipv4Address): Boolean {
        val net = network ?: return false
        val m = mask ?: return false
        return ip.isSameSubnet(net, m)
    }
}

@Serializable
data class DhcpExcludedRange(
    val startIp: Ipv4Address,
    val endIp: Ipv4Address
) {
    fun contains(ip: Ipv4Address): Boolean = ip.rawValue in startIp.rawValue..endIp.rawValue
}

@Serializable
data class DhcpBinding(
    val ipAddress: Ipv4Address,
    val clientMac: MacAddress,
    val poolName: String,
    val leasedAtMs: Long
)

/**
 * Genuine RFC 2131 DHCP Server (DORA: Discover -> Offer -> Request -> Ack) and Relay (`ip helper-address`).
 */
class DhcpServerEngine {
    val pools: MutableMap<String, DhcpPoolConfig> = linkedMapOf()
    val excludedRanges: MutableList<DhcpExcludedRange> = mutableListOf()
    val bindings: MutableMap<MacAddress, DhcpBinding> = linkedMapOf()
    val helperAddresses: MutableMap<InterfaceName, MutableList<Ipv4Address>> = linkedMapOf()

    fun getOrCreatePool(name: String): DhcpPoolConfig =
        pools.getOrPut(name) { DhcpPoolConfig(name) }

    fun addExcludedRange(start: Ipv4Address, end: Ipv4Address = start) {
        val low = if (start <= end) start else end
        val high = if (start <= end) end else start
        excludedRanges.add(DhcpExcludedRange(low, high))
    }

    /**
     * Handles an incoming DHCP DISCOVER or REQUEST directed to this server (either directly on-link
     * or relayed via `giaddr`). Returns the response [DhcpPayload] (`OFFER` or `ACK`), or `null` if no pool matches.
     */
    fun handleServerMessage(
        incoming: DhcpPayload,
        serverInterfaceIp: Ipv4Address,
        nowMs: Long
    ): DhcpPayload? {
        val selectorIp = if (!incoming.relayAgentIp.isUnspecified) incoming.relayAgentIp else serverInterfaceIp
        val pool = pools.values.firstOrNull { it.containsIp(selectorIp) } ?: return null
        val net = pool.network ?: return null
        val mask = pool.mask ?: return null

        return when (incoming.messageType) {
            DhcpMessageType.DISCOVER -> {
                val offeredIp = bindings[incoming.clientMac]
                    ?.takeIf { pool.containsIp(it.ipAddress) }
                    ?.ipAddress
                    ?: allocateNextAvailableIp(net, mask, serverInterfaceIp, pool.defaultRouter)
                    ?: return null
                DhcpPayload(
                    messageType = DhcpMessageType.OFFER,
                    transactionId = incoming.transactionId,
                    clientMac = incoming.clientMac,
                    offeredOrRequestedIp = offeredIp,
                    subnetMask = mask.toDottedDecimal(),
                    gatewayIp = pool.defaultRouter,
                    dnsServerIp = pool.dnsServer,
                    serverIp = serverInterfaceIp,
                    relayAgentIp = incoming.relayAgentIp
                )
            }
            DhcpMessageType.REQUEST -> {
                val chosenIp = if (!incoming.offeredOrRequestedIp.isUnspecified && pool.containsIp(incoming.offeredOrRequestedIp)) {
                    incoming.offeredOrRequestedIp
                } else {
                    allocateNextAvailableIp(net, mask, serverInterfaceIp, pool.defaultRouter) ?: return null
                }
                bindings[incoming.clientMac] = DhcpBinding(
                    ipAddress = chosenIp,
                    clientMac = incoming.clientMac,
                    poolName = pool.name,
                    leasedAtMs = nowMs
                )
                DhcpPayload(
                    messageType = DhcpMessageType.ACK,
                    transactionId = incoming.transactionId,
                    clientMac = incoming.clientMac,
                    offeredOrRequestedIp = chosenIp,
                    subnetMask = mask.toDottedDecimal(),
                    gatewayIp = pool.defaultRouter,
                    dnsServerIp = pool.dnsServer,
                    serverIp = serverInterfaceIp,
                    relayAgentIp = incoming.relayAgentIp
                )
            }
            DhcpMessageType.RELEASE -> {
                bindings.remove(incoming.clientMac)
                null
            }
            else -> null
        }
    }

    private fun allocateNextAvailableIp(
        network: Ipv4Address,
        mask: SubnetMask,
        serverIp: Ipv4Address,
        gatewayIp: Ipv4Address?
    ): Ipv4Address? {
        val base = network.networkAddress(mask).rawValue
        val bcast = network.broadcastAddress(mask).rawValue
        val leasedIps = bindings.values.map { it.ipAddress }.toSet()

        var candidate = base + 1L
        while (candidate < bcast) {
            val ip = Ipv4Address(candidate)
            val excluded = excludedRanges.any { it.contains(ip) }
            if (!excluded && ip != serverIp && ip != gatewayIp && ip !in leasedIps) {
                return ip
            }
            candidate++
        }
        return null
    }

    fun formatShowBindings(): String = buildString {
        appendLine("IP address          Client-ID/              Lease expiration        Type")
        appendLine("                    Hardware address")
        for (b in bindings.values.sortedBy { it.ipAddress }) {
            appendLine("${b.ipAddress.toDottedDecimal().padEnd(19)} ${b.clientMac.toCiscoString().padEnd(23)} Automatic               Active")
        }
    }.trimEnd()

    fun clear() {
        pools.clear()
        excludedRanges.clear()
        bindings.clear()
        helperAddresses.clear()
    }
}
