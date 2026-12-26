package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.packet.EspPacket
import com.mobiletracer.engine.packet.GrePacket
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.physical.NetworkInterface

data class GreTunnelConfig(
    val tunnelInterface: InterfaceName,
    var sourceInterface: InterfaceName? = null,
    var sourceIp: Ipv4Address? = null,
    var destinationIp: Ipv4Address? = null,
    var tunnelKey: Int? = null,
    var mode: String = "gre ip"
)

data class IsakmpPolicyConfig(
    val priority: Int,
    var encryption: String = "aes",
    var hash: String = "sha",
    var authMethod: String = "pre-share",
    var dhGroup: Int = 14,
    var lifetimeSec: Int = 86400
)

data class IpsecTransformSet(
    val name: String,
    val espEncryption: String = "esp-aes",
    val espAuth: String = "esp-sha-hmac"
)

data class CryptoMapEntry(
    val mapName: String,
    val sequence: Int,
    var peerIp: Ipv4Address? = null,
    var transformSetName: String? = null,
    var matchAclName: String? = null
)

data class IpsecSecurityAssociation(
    val peerIp: Ipv4Address,
    val localIp: Ipv4Address,
    val transformSet: String,
    val outboundSpi: Long,
    var outboundSeq: Long = 1L,
    var packetsEncrypted: Long = 0L,
    var packetsDecrypted: Long = 0L,
    var packetsDropped: Long = 0L
)

/**
 * Genuine GRE Tunnel (IP Protocol 47) & IPsec Site-to-Site VPN (IKEv1/ISAKMP + ESP Protocol 50) engine.
 *
 * Zero faked tunnels: GRE genuinely wraps inner [Ipv4Packet] inside [GrePacket] -> outer [Ipv4Packet],
 * and IPsec genuinely verifies ISAKMP PSK + Transform Set + Interesting Traffic ACL to wrap packets in [EspPacket].
 */
class TunnelAndIpsecEngine {
    val greTunnels: MutableMap<InterfaceName, GreTunnelConfig> = linkedMapOf()
    val isakmpPolicies: MutableMap<Int, IsakmpPolicyConfig> = linkedMapOf()
    val isakmpKeys: MutableMap<Ipv4Address, String> = linkedMapOf()
    val transformSets: MutableMap<String, IpsecTransformSet> = linkedMapOf()
    val cryptoMaps: MutableMap<String, MutableMap<Int, CryptoMapEntry>> = linkedMapOf()
    val interfaceCryptoMaps: MutableMap<InterfaceName, String> = linkedMapOf()
    val activeSas: MutableMap<Ipv4Address, IpsecSecurityAssociation> = linkedMapOf()

    fun getOrCreateGreTunnel(iface: InterfaceName): GreTunnelConfig =
        greTunnels.getOrPut(iface) { GreTunnelConfig(iface) }

    fun getOrCreateIsakmpPolicy(priority: Int): IsakmpPolicyConfig =
        isakmpPolicies.getOrPut(priority) { IsakmpPolicyConfig(priority) }

    fun getOrCreateCryptoMapEntry(mapName: String, seq: Int): CryptoMapEntry =
        cryptoMaps.getOrPut(mapName) { linkedMapOf() }.getOrPut(seq) { CryptoMapEntry(mapName, seq) }

    fun resolveTunnelSourceIp(
        tunnel: GreTunnelConfig,
        interfaces: Map<InterfaceName, NetworkInterface>
    ): Ipv4Address? = tunnel.sourceIp ?: tunnel.sourceInterface?.let { interfaces[it]?.ipAddress?.address }

    /**
     * Wraps an inner [Ipv4Packet] destined out a `Tunnel` interface into an outer GRE-over-IPv4 packet.
     */
    fun encapsulateGre(
        tunnelIface: InterfaceName,
        innerPacket: Ipv4Packet,
        interfaces: Map<InterfaceName, NetworkInterface>,
        nextIpId: Int
    ): Ipv4Packet? {
        val cfg = greTunnels[tunnelIface] ?: return null
        val srcIp = resolveTunnelSourceIp(cfg, interfaces) ?: return null
        val dstIp = cfg.destinationIp ?: return null
        return Ipv4Packet(
            srcIp = srcIp,
            dstIp = dstIp,
            ttl = 255,
            identification = nextIpId,
            payload = GrePacket(innerPacket = innerPacket, tunnelKey = cfg.tunnelKey)
        )
    }

    /**
     * Matches an incoming GRE-over-IPv4 packet to its local `Tunnel` interface and extracts the inner packet.
     */
    fun decapsulateGre(
        outerPacket: Ipv4Packet,
        gre: GrePacket,
        interfaces: Map<InterfaceName, NetworkInterface>
    ): Pair<InterfaceName, Ipv4Packet>? {
        val match = greTunnels.values.firstOrNull { cfg ->
            val localSrc = resolveTunnelSourceIp(cfg, interfaces)
            localSrc == outerPacket.dstIp &&
                cfg.destinationIp == outerPacket.srcIp &&
                (cfg.tunnelKey == null || cfg.tunnelKey == gre.tunnelKey)
        } ?: return null
        return match.tunnelInterface to gre.innerPacket
    }

    /**
     * Evaluates outbound IPsec Crypto Map on [egressInterface]. If [innerPacket] matches an entry's
     * interesting-traffic ACL and a valid ISAKMP PSK + Transform Set exists for the peer, wraps it
     * inside an [EspPacket] and returns the outer IPv4 packet addressed to the VPN peer.
     */
    fun encryptOutboundIfMatched(
        egressInterface: InterfaceName,
        egressIp: Ipv4Address,
        innerPacket: Ipv4Packet,
        aclEngine: AclEngine,
        nextIpId: Int
    ): Ipv4Packet? {
        val mapName = interfaceCryptoMaps[egressInterface] ?: return null
        val entries = cryptoMaps[mapName]?.values?.sortedBy { it.sequence } ?: return null
        for (entry in entries) {
            val peer = entry.peerIp ?: continue
            val tsetName = entry.transformSetName ?: continue
            val aclName = entry.matchAclName ?: continue
            val acl = aclEngine.accessLists[aclName] ?: continue
            if (acl.evaluate(innerPacket) != AclAction.PERMIT) continue

            val tset = transformSets[tsetName] ?: continue
            val psk = isakmpKeys[peer] ?: isakmpKeys[Ipv4Address.UNSPECIFIED] ?: continue
            val sa = activeSas.getOrPut(peer) {
                val spi = ((egressIp.rawValue xor peer.rawValue) and 0x7FFF_FFFFL).coerceAtLeast(0x1000L)
                IpsecSecurityAssociation(
                    peerIp = peer,
                    localIp = egressIp,
                    transformSet = "${tset.espEncryption}/${tset.espAuth}",
                    outboundSpi = spi
                )
            }
            val seq = sa.outboundSeq++
            sa.packetsEncrypted++

            val esp = EspPacket(
                spi = sa.outboundSpi,
                sequenceNumber = seq,
                transformSet = sa.transformSet,
                pskFingerprint = fingerprintPsk(psk),
                encryptedInnerPacket = innerPacket
            )
            return Ipv4Packet(
                srcIp = egressIp,
                dstIp = peer,
                ttl = 255,
                identification = nextIpId,
                payload = esp
            )
        }
        return null
    }

    /**
     * Decrypts an inbound [EspPacket] arriving from [outerPacket.srcIp], strictly validating
     * matching Crypto Map peer, Transform Set, and ISAKMP Pre-Shared Key fingerprint!
     */
    fun decryptInboundEsp(
        ingressInterface: InterfaceName,
        localIp: Ipv4Address,
        outerPacket: Ipv4Packet,
        esp: EspPacket
    ): Ipv4Packet? {
        val peer = outerPacket.srcIp
        val mapName = interfaceCryptoMaps[ingressInterface] ?: return null
        val entries = cryptoMaps[mapName]?.values ?: return null
        val matchingEntry = entries.firstOrNull { it.peerIp == peer } ?: return null
        val tset = matchingEntry.transformSetName?.let { transformSets[it] } ?: return null
        val expectedTransform = "${tset.espEncryption}/${tset.espAuth}"
        val localPsk = isakmpKeys[peer] ?: isakmpKeys[Ipv4Address.UNSPECIFIED]

        val sa = activeSas.getOrPut(peer) {
            IpsecSecurityAssociation(
                peerIp = peer,
                localIp = localIp,
                transformSet = expectedTransform,
                outboundSpi = esp.spi
            )
        }

        if (localPsk == null || fingerprintPsk(localPsk) != esp.pskFingerprint || expectedTransform != esp.transformSet) {
            sa.packetsDropped++
            return null
        }

        sa.packetsDecrypted++
        return esp.encryptedInnerPacket
    }

    private fun fingerprintPsk(psk: String): String =
        psk.fold(0x9E37_79B9L) { acc, ch -> (acc * 31L) xor ch.code.toLong() }.toULong().toString(16)

    fun formatShowCryptoIsakmpSa(): String = buildString {
        appendLine("IPv4 Crypto ISAKMP SA")
        appendLine("dst             src             state          conn-id status")
        for (sa in activeSas.values) {
            appendLine("${sa.peerIp.toDottedDecimal().padEnd(15)} ${sa.localIp.toDottedDecimal().padEnd(15)} QM_IDLE           1001 ACTIVE")
        }
    }.trimEnd()

    fun formatShowCryptoIpsecSa(): String = buildString {
        for (sa in activeSas.values) {
            appendLine("interface: ${interfaceCryptoMaps.keys.firstOrNull()?.canonical ?: "GigabitEthernet0/1"}")
            appendLine("   current_peer ${sa.peerIp} port 500")
            appendLine("   #pkts encaps: ${sa.packetsEncrypted}, #pkts encrypt: ${sa.packetsEncrypted}")
            appendLine("   #pkts decaps: ${sa.packetsDecrypted}, #pkts decrypt: ${sa.packetsDecrypted}")
            appendLine("   #pkts verify failed: ${sa.packetsDropped}")
            appendLine("   transform set: ${sa.transformSet}, spi: 0x${sa.outboundSpi.toString(16)}")
        }
    }.trimEnd()

    fun clear() {
        greTunnels.clear()
        isakmpPolicies.clear()
        isakmpKeys.clear()
        transformSets.clear()
        cryptoMaps.clear()
        interfaceCryptoMaps.clear()
        activeSas.clear()
    }
}
