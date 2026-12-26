package com.mobiletracer.engine.packet

import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv6Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.VlanId
import kotlinx.serialization.Serializable

@Serializable
enum class OsiLayer(val number: Int, val label: String) {
    LAYER_1_PHYSICAL(1, "Layer 1 - Physical"),
    LAYER_2_DATA_LINK(2, "Layer 2 - Data Link"),
    LAYER_3_NETWORK(3, "Layer 3 - Network"),
    LAYER_4_TRANSPORT(4, "Layer 4 - Transport"),
    LAYER_5_SESSION(5, "Layer 5 - Session"),
    LAYER_6_PRESENTATION(6, "Layer 6 - Presentation"),
    LAYER_7_APPLICATION(7, "Layer 7 - Application")
}

@Serializable
data class OsiLayerDetail(
    val layer: OsiLayer,
    val protocol: String,
    val summary: String,
    val fields: Map<String, String>
)

@Serializable
enum class EtherType(val code: Int, val displayName: String) {
    IPV4(0x0800, "IPv4 (0x0800)"),
    ARP(0x0806, "ARP (0x0806)"),
    DOT1Q(0x8100, "802.1Q (0x8100)"),
    IPV6(0x86DD, "IPv6 (0x86DD)"),
    LACP(0x8809, "Slow Protocols / LACP (0x8809)"),
    LLDP(0x88CC, "LLDP (0x88CC)"),
    STP_BPDU(0x0026, "IEEE 802.1D STP BPDU"),
    CISCO_CDP(0x2000, "Cisco CDP (0x2000)"),
    CISCO_VTP(0x2003, "Cisco VTP (0x2003)"),
    CISCO_DTP(0x2004, "Cisco DTP (0x2004)"),
    CISCO_PAGP(0x0104, "Cisco PAgP (0x0104)");
}

@Serializable
data class Dot1QTag(
    val vlanId: VlanId,
    val priorityCodePoint: Int = 0,
    val dropEligibleIndicator: Boolean = false
) {
    init {
        require(priorityCodePoint in 0..7) { "802.1Q PCP must be in 0..7" }
    }
}

/**
 * Payload carried inside an Ethernet II frame.
 */
@Serializable
sealed interface L2Payload {
    val etherType: EtherType
    val sizeBytes: Int
    val protocolTag: String
    fun toOsiDetails(): List<OsiLayerDetail>
}

@Serializable
enum class ArpOperation(val code: Int, val displayName: String) {
    REQUEST(1, "ARP Request (1)"),
    REPLY(2, "ARP Reply (2)")
}

/**
 * RFC 826 Address Resolution Protocol packet over Ethernet / IPv4.
 */
@Serializable
data class ArpPacket(
    val operation: ArpOperation,
    val senderMac: MacAddress,
    val senderIp: Ipv4Address,
    val targetMac: MacAddress,
    val targetIp: Ipv4Address
) : L2Payload {
    override val etherType: EtherType get() = EtherType.ARP
    override val sizeBytes: Int get() = 28
    override val protocolTag: String get() = "ARP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_2_DATA_LINK,
            protocol = "ARP",
            summary = when (operation) {
                ArpOperation.REQUEST -> "Who has $targetIp? Tell $senderIp"
                ArpOperation.REPLY -> "$senderIp is at ${senderMac.toCiscoString()}"
            },
            fields = mapOf(
                "Hardware Type" to "Ethernet (1)",
                "Protocol Type" to "IPv4 (0x0800)",
                "Operation" to operation.displayName,
                "Sender MAC" to senderMac.toCiscoString(),
                "Sender IP" to senderIp.toDottedDecimal(),
                "Target MAC" to targetMac.toCiscoString(),
                "Target IP" to targetIp.toDottedDecimal()
            )
        )
    )
}

@Serializable
enum class IpProtocol(val number: Int, val displayName: String) {
    ICMP(1, "ICMP (1)"),
    TCP(6, "TCP (6)"),
    UDP(17, "UDP (17)"),
    GRE(47, "GRE (47)"),
    ESP(50, "ESP (50)"),
    EIGRP(88, "EIGRP (88)"),
    OSPF(89, "OSPF (89)"),
    VRRP(112, "VRRP (112)")
}

/**
 * Payload carried inside an IPv4 packet.
 */
@Serializable
sealed interface L3Payload {
    val ipProtocol: IpProtocol
    val sizeBytes: Int
    val protocolTag: String
    fun toOsiDetails(): List<OsiLayerDetail>
}

@Serializable
enum class IcmpType(val typeCode: Int, val displayName: String) {
    ECHO_REPLY(0, "Echo Reply (0)"),
    DESTINATION_UNREACHABLE(3, "Destination Unreachable (3)"),
    ECHO_REQUEST(8, "Echo Request (8)"),
    TIME_EXCEEDED(11, "Time Exceeded (11)")
}

@Serializable
data class Ipv4HeaderSummary(
    val srcIp: Ipv4Address,
    val dstIp: Ipv4Address,
    val protocol: IpProtocol,
    val identification: Int
)

/**
 * RFC 792 Internet Control Message Protocol packet.
 */
@Serializable
data class IcmpPacket(
    val type: IcmpType,
    val code: Int = 0,
    val identifier: Int = 0,
    val sequence: Int = 0,
    val payloadBytes: Int = 32,
    val embeddedHeader: Ipv4HeaderSummary? = null
) : L3Payload {
    init {
        require(payloadBytes >= 0) { "ICMP payloadBytes must be non-negative" }
    }

    override val ipProtocol: IpProtocol get() = IpProtocol.ICMP
    override val sizeBytes: Int get() = 8 + payloadBytes
    override val protocolTag: String get() = "ICMP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_3_NETWORK,
            protocol = "ICMP",
            summary = "${type.displayName} id=$identifier seq=$sequence",
            fields = buildMap {
                put("Type", type.displayName)
                put("Code", code.toString())
                put("Identifier", identifier.toString())
                put("Sequence", sequence.toString())
                put("Data Length", "$payloadBytes bytes")
                if (embeddedHeader != null) {
                    put("Original Src IP", embeddedHeader.srcIp.toDottedDecimal())
                    put("Original Dst IP", embeddedHeader.dstIp.toDottedDecimal())
                }
            }
        )
    )
}

@Serializable
data class TcpPacket(
    val srcPort: Int,
    val dstPort: Int,
    val seqNum: Long = 1L,
    val ackNum: Long = 0L,
    val syn: Boolean = false,
    val ack: Boolean = false,
    val fin: Boolean = false,
    val rst: Boolean = false,
    val appProtocol: String = "TCP",
    val appSummary: String = ""
) : L3Payload {
    override val ipProtocol: IpProtocol get() = IpProtocol.TCP
    override val sizeBytes: Int get() = 20 + appSummary.length
    override val protocolTag: String get() = appProtocol

    override fun toOsiDetails(): List<OsiLayerDetail> {
        val flags = buildList {
            if (syn) add("SYN")
            if (ack) add("ACK")
            if (fin) add("FIN")
            if (rst) add("RST")
        }.joinToString(",")
        return listOf(
            OsiLayerDetail(
                layer = OsiLayer.LAYER_4_TRANSPORT,
                protocol = "TCP",
                summary = "$srcPort -> $dstPort [$flags] $appSummary".trim(),
                fields = mapOf(
                    "Source Port" to srcPort.toString(),
                    "Destination Port" to dstPort.toString(),
                    "Flags" to flags.ifEmpty { "NONE" },
                    "Seq / Ack" to "$seqNum / $ackNum"
                )
            )
        )
    }
}

@Serializable
sealed interface UdpAppPayload {
    val protocolTag: String
    val sizeBytes: Int
    fun toOsiDetail(): OsiLayerDetail
}

@Serializable
enum class DhcpMessageType {
    DISCOVER, OFFER, REQUEST, ACK, NAK, RELEASE
}

@Serializable
data class DhcpPayload(
    val messageType: DhcpMessageType,
    val transactionId: Int,
    val clientMac: MacAddress,
    val offeredOrRequestedIp: Ipv4Address = Ipv4Address.UNSPECIFIED,
    val subnetMask: String? = null,
    val gatewayIp: Ipv4Address? = null,
    val dnsServerIp: Ipv4Address? = null,
    val serverIp: Ipv4Address = Ipv4Address.UNSPECIFIED,
    val relayAgentIp: Ipv4Address = Ipv4Address.UNSPECIFIED
) : UdpAppPayload {
    override val protocolTag: String get() = "DHCP"
    override val sizeBytes: Int get() = 300
    override fun toOsiDetail(): OsiLayerDetail = OsiLayerDetail(
        layer = OsiLayer.LAYER_7_APPLICATION,
        protocol = "DHCP",
        summary = "DHCP $messageType xid=$transactionId ip=$offeredOrRequestedIp giaddr=$relayAgentIp",
        fields = buildMap {
            put("Message Type", messageType.name)
            put("Client MAC", clientMac.toCiscoString())
            put("Your/Req IP", offeredOrRequestedIp.toDottedDecimal())
            if (subnetMask != null) put("Subnet Mask", subnetMask)
            if (gatewayIp != null) put("Default Router", gatewayIp.toDottedDecimal())
            if (dnsServerIp != null) put("DNS Server", dnsServerIp.toDottedDecimal())
            if (!relayAgentIp.isUnspecified) put("Relay GIADDR", relayAgentIp.toDottedDecimal())
        }
    )
}

@Serializable
data class DnsPayload(
    val queryId: Int,
    val isResponse: Boolean,
    val hostname: String,
    val resolvedIp: Ipv4Address? = null
) : UdpAppPayload {
    override val protocolTag: String get() = "DNS"
    override val sizeBytes: Int get() = 48 + hostname.length
    override fun toOsiDetail(): OsiLayerDetail = OsiLayerDetail(
        layer = OsiLayer.LAYER_7_APPLICATION,
        protocol = "DNS",
        summary = if (isResponse) "DNS Answer $hostname -> ${resolvedIp ?: "NXDOMAIN"}" else "DNS Query A $hostname",
        fields = mapOf(
            "Query ID" to queryId.toString(),
            "Type" to if (isResponse) "Response" else "Query (A)",
            "Name" to hostname,
            "Address" to (resolvedIp?.toDottedDecimal() ?: "None")
        )
    )
}

@Serializable
data class HsrpPayload(
    val version: Int,
    val groupId: Int,
    val priority: Int,
    val state: String,
    val virtualIp: Ipv4Address,
    val senderIp: Ipv4Address,
    val preempt: Boolean
) : UdpAppPayload {
    override val protocolTag: String get() = "HSRP"
    override val sizeBytes: Int get() = 20
    override fun toOsiDetail(): OsiLayerDetail = OsiLayerDetail(
        layer = OsiLayer.LAYER_7_APPLICATION,
        protocol = "HSRPv$version",
        summary = "HSRP grp=$groupId prio=$priority state=$state vip=$virtualIp",
        fields = mapOf(
            "Version" to version.toString(),
            "Group" to groupId.toString(),
            "Priority" to priority.toString(),
            "State" to state,
            "Virtual IP" to virtualIp.toDottedDecimal(),
            "Sender IP" to senderIp.toDottedDecimal()
        )
    )
}

@Serializable
data class UdpPacket(
    val srcPort: Int,
    val dstPort: Int,
    val appPayload: UdpAppPayload? = null,
    val rawDescription: String = ""
) : L3Payload {
    override val ipProtocol: IpProtocol get() = IpProtocol.UDP
    override val sizeBytes: Int get() = 8 + (appPayload?.sizeBytes ?: rawDescription.length)
    override val protocolTag: String get() = appPayload?.protocolTag ?: "UDP"

    override fun toOsiDetails(): List<OsiLayerDetail> = buildList {
        add(
            OsiLayerDetail(
                layer = OsiLayer.LAYER_4_TRANSPORT,
                protocol = "UDP",
                summary = "UDP $srcPort -> $dstPort (${protocolTag})",
                fields = mapOf(
                    "Source Port" to srcPort.toString(),
                    "Destination Port" to dstPort.toString(),
                    "Length" to "$sizeBytes bytes"
                )
            )
        )
        if (appPayload != null) add(appPayload.toOsiDetail())
    }
}

@Serializable
enum class OspfPacketType { HELLO, DBD, LSR, LSU, LSACK }

@Serializable
data class OspfLinkAdvertisement(
    val networkIp: Ipv4Address,
    val prefixLength: Int,
    val metricCost: Int,
    val neighborRouterId: Ipv4Address? = null,
    val isInterArea: Boolean = false,
    val isExternal: Boolean = false,
    val externalMetricType: Int = 2,
    val areaId: Int = 0,
    val routeTag: Int = 0
)

@Serializable
data class OspfPacket(
    val type: OspfPacketType,
    val routerId: Ipv4Address,
    val areaId: Int,
    val helloIntervalSec: Int = 10,
    val deadIntervalSec: Int = 40,
    val priority: Int = 1,
    val designatedRouter: Ipv4Address = Ipv4Address.UNSPECIFIED,
    val backupDesignatedRouter: Ipv4Address = Ipv4Address.UNSPECIFIED,
    val seenNeighbors: List<Ipv4Address> = emptyList(),
    val authKey: String? = null,
    val isStubArea: Boolean = false,
    val isNssaArea: Boolean = false,
    val lsas: Map<Ipv4Address, List<OspfLinkAdvertisement>> = emptyMap()
) : L3Payload {
    override val ipProtocol: IpProtocol get() = IpProtocol.OSPF
    override val sizeBytes: Int get() = 48 + lsas.size * 24
    override val protocolTag: String get() = "OSPF"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_3_NETWORK,
            protocol = "OSPFv2",
            summary = "OSPF ${type.name} RID=$routerId Area=$areaId (${lsas.size} LSAs)",
            fields = mapOf(
                "Message Type" to type.name,
                "Router ID" to routerId.toDottedDecimal(),
                "Area ID" to areaId.toString(),
                "Priority" to priority.toString(),
                "DR / BDR" to "$designatedRouter / $backupDesignatedRouter",
                "Seen Neighbors" to seenNeighbors.joinToString { it.toDottedDecimal() }
            )
        )
    )
}

@Serializable
enum class EigrpPacketType { HELLO, UPDATE, QUERY, REPLY, ACK }

@Serializable
data class EigrpRouteEntry(
    val network: Ipv4Address,
    val prefixLength: Int,
    val reportedDistance: Long,
    val minBandwidthKbps: Long,
    val totalDelayTensUsec: Long,
    val isExternal: Boolean = false,
    val routeTag: Int = 0
)

@Serializable
data class EigrpPacket(
    val type: EigrpPacketType,
    val asn: Int,
    val routerId: Ipv4Address,
    val holdTimeSec: Int = 15,
    val routes: List<EigrpRouteEntry> = emptyList()
) : L3Payload {
    override val ipProtocol: IpProtocol get() = IpProtocol.EIGRP
    override val sizeBytes: Int get() = 40 + routes.size * 28
    override val protocolTag: String get() = "EIGRP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_3_NETWORK,
            protocol = "EIGRP",
            summary = "EIGRP AS $asn ${type.name} RID=$routerId (${routes.size} routes)",
            fields = mapOf(
                "Opcode" to type.name,
                "Autonomous System" to asn.toString(),
                "Router ID" to routerId.toDottedDecimal(),
                "Hold Time" to "${holdTimeSec}s",
                "Routes Advertised" to routes.size.toString()
            )
        )
    )
}

@Serializable
data class VrrpPacket(
    val groupId: Int,
    val priority: Int,
    val virtualIp: Ipv4Address,
    val senderIp: Ipv4Address
) : L3Payload {
    override val ipProtocol: IpProtocol get() = IpProtocol.VRRP
    override val sizeBytes: Int get() = 24
    override val protocolTag: String get() = "VRRP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_3_NETWORK,
            protocol = "VRRP",
            summary = "VRRP grp=$groupId prio=$priority vip=$virtualIp",
            fields = mapOf(
                "VRID" to groupId.toString(),
                "Priority" to priority.toString(),
                "Virtual IP" to virtualIp.toDottedDecimal(),
                "Master IP" to senderIp.toDottedDecimal()
            )
        )
    )
}

@Serializable
enum class BgpMessageType { OPEN, UPDATE, KEEPALIVE, NOTIFICATION }

@Serializable
enum class BgpOrigin(val symbol: String, val rank: Int) {
    IGP("i", 0),
    EGP("e", 1),
    INCOMPLETE("?", 2)
}

@Serializable
data class BgpPathAnnouncement(
    val network: Ipv4Address,
    val prefixLength: Int,
    val nextHop: Ipv4Address,
    val asPath: List<Int> = emptyList(),
    val localPreference: Int = 100,
    val med: Long = 0L,
    val origin: BgpOrigin = BgpOrigin.IGP,
    val originatorId: Ipv4Address? = null,
    val clusterList: List<Ipv4Address> = emptyList(),
    val routeTag: Int = 0
)

/**
 * RFC 4271 BGP-4 protocol message (carried over TCP port 179).
 */
@Serializable
data class BgpPacket(
    val type: BgpMessageType,
    val senderAsn: Int,
    val routerId: Ipv4Address,
    val holdTimeSec: Int = 180,
    val updates: List<BgpPathAnnouncement> = emptyList(),
    val withdrawnPrefixes: List<Pair<Ipv4Address, Int>> = emptyList(),
    val errorDetail: String = ""
) : L3Payload {
    override val ipProtocol: IpProtocol get() = IpProtocol.TCP
    override val sizeBytes: Int get() = 29 + updates.size * 32 + withdrawnPrefixes.size * 8
    override val protocolTag: String get() = "BGP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_4_TRANSPORT,
            protocol = "TCP",
            summary = "TCP BGP Port 179",
            fields = mapOf("Destination Port" to "179 (BGP)")
        ),
        OsiLayerDetail(
            layer = OsiLayer.LAYER_7_APPLICATION,
            protocol = "BGP-4",
            summary = "BGP ${type.name} AS=$senderAsn RID=$routerId (${updates.size} NLRI)",
            fields = buildMap {
                put("Message Type", type.name)
                put("My AS", senderAsn.toString())
                put("BGP Identifier", routerId.toDottedDecimal())
                put("Hold Time", "${holdTimeSec}s")
                if (updates.isNotEmpty()) put("Announced Prefixes", updates.joinToString { "${it.network}/${it.prefixLength}" })
                if (errorDetail.isNotEmpty()) put("Error", errorDetail)
            }
        )
    )
}

/**
 * RFC 2784 Generic Routing Encapsulation (GRE, IP Protocol 47) carrying an encapsulated inner [Ipv4Packet].
 */
@Serializable
data class GrePacket(
    val innerPacket: Ipv4Packet,
    val protocolType: Int = 0x0800,
    val tunnelKey: Int? = null
) : L3Payload {
    override val ipProtocol: IpProtocol get() = IpProtocol.GRE
    override val sizeBytes: Int get() = 4 + (if (tunnelKey != null) 4 else 0) + innerPacket.sizeBytes
    override val protocolTag: String get() = "GRE"

    override fun toOsiDetails(): List<OsiLayerDetail> = buildList {
        add(
            OsiLayerDetail(
                layer = OsiLayer.LAYER_3_NETWORK,
                protocol = "GRE",
                summary = "GRE Encap -> ${innerPacket.srcIp} -> ${innerPacket.dstIp} (${innerPacket.protocolTag})",
                fields = buildMap {
                    put("Protocol Type", "0x${protocolType.toString(16).padStart(4, '0')} (IPv4)")
                    if (tunnelKey != null) put("Key", tunnelKey.toString())
                    put("Inner Src -> Dst", "${innerPacket.srcIp} -> ${innerPacket.dstIp}")
                }
            )
        )
        addAll(innerPacket.toOsiDetails())
    }
}

/**
 * RFC 4303 IPsec Encapsulating Security Payload (ESP, IP Protocol 50) carrying an encrypted inner [Ipv4Packet].
 */
@Serializable
data class EspPacket(
    val spi: Long,
    val sequenceNumber: Long,
    val transformSet: String,
    val pskFingerprint: String,
    val encryptedInnerPacket: Ipv4Packet
) : L3Payload {
    override val ipProtocol: IpProtocol get() = IpProtocol.ESP
    override val sizeBytes: Int get() = 24 + encryptedInnerPacket.sizeBytes
    override val protocolTag: String get() = "ESP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_3_NETWORK,
            protocol = "IPsec ESP",
            summary = "ESP SPI=0x${spi.toString(16)} Seq=$sequenceNumber ($transformSet)",
            fields = mapOf(
                "SPI" to "0x${spi.toString(16).padStart(8, '0')}",
                "Sequence Number" to sequenceNumber.toString(),
                "Transform Set" to transformSet,
                "Payload" to "Encrypted (${encryptedInnerPacket.sizeBytes} bytes)"
            )
        )
    )
}

/**
 * AAA (RADIUS UDP 1812 / TACACS+ TCP 49) authentication request/response payload.
 */
@Serializable
data class AaaPayload(
    val protocol: String, // "RADIUS" or "TACACS+"
    val requestId: Int,
    val isResponse: Boolean,
    val username: String,
    val password: String = "",
    val sharedSecret: String = "",
    val accessAccept: Boolean = false,
    val detail: String = ""
) : UdpAppPayload {
    override val protocolTag: String get() = protocol
    override val sizeBytes: Int get() = 48 + username.length
    override fun toOsiDetail(): OsiLayerDetail = OsiLayerDetail(
        layer = OsiLayer.LAYER_7_APPLICATION,
        protocol = protocol,
        summary = if (isResponse) {
            "$protocol ${if (accessAccept) "Access-Accept" else "Access-Reject"} ($username)"
        } else {
            "$protocol Access-Request ($username)"
        },
        fields = mapOf(
            "Protocol" to protocol,
            "Request ID" to requestId.toString(),
            "Username" to username,
            "Result" to if (isResponse) (if (accessAccept) "ACCEPT" else "REJECT") else "REQUEST"
        )
    )
}

@Serializable
data class RawL3Payload(
    override val ipProtocol: IpProtocol,
    val description: String,
    val dataLength: Int
) : L3Payload {
    override val sizeBytes: Int get() = dataLength
    override val protocolTag: String get() = ipProtocol.name

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_4_TRANSPORT,
            protocol = ipProtocol.name,
            summary = description,
            fields = mapOf("Length" to "$dataLength bytes")
        )
    )
}

/**
 * RFC 791 IPv4 packet.
 */
@Serializable
data class Ipv4Packet(
    val srcIp: Ipv4Address,
    val dstIp: Ipv4Address,
    val ttl: Int = 128,
    val dscp: Int = 0,
    val identification: Int = 1,
    val dontFragment: Boolean = false,
    val payload: L3Payload
) : L2Payload {
    init {
        require(ttl in 0..255) { "IPv4 TTL must be in 0..255, got $ttl" }
        require(dscp in 0..63) { "IPv4 DSCP must be in 0..63, got $dscp" }
    }

    val headerLengthBytes: Int get() = 20
    override val etherType: EtherType get() = EtherType.IPV4
    override val sizeBytes: Int get() = headerLengthBytes + payload.sizeBytes
    override val protocolTag: String get() = payload.protocolTag

    fun decrementTtl(): Ipv4Packet = copy(ttl = (ttl - 1).coerceAtLeast(0))

    fun toHeaderSummary(): Ipv4HeaderSummary = Ipv4HeaderSummary(
        srcIp = srcIp,
        dstIp = dstIp,
        protocol = payload.ipProtocol,
        identification = identification
    )

    override fun toOsiDetails(): List<OsiLayerDetail> = buildList {
        add(
            OsiLayerDetail(
                layer = OsiLayer.LAYER_3_NETWORK,
                protocol = "IPv4",
                summary = "$srcIp -> $dstIp (TTL=$ttl, Proto=${payload.ipProtocol.name})",
                fields = mapOf(
                    "Version" to "4",
                    "Header Length" to "$headerLengthBytes bytes",
                    "DSCP" to dscp.toString(),
                    "Total Length" to "$sizeBytes bytes",
                    "Identification" to "0x${identification.toString(16).padStart(4, '0')}",
                    "Flags" to if (dontFragment) "DF" else "None",
                    "TTL" to ttl.toString(),
                    "Protocol" to payload.ipProtocol.displayName,
                    "Source IP" to srcIp.toDottedDecimal(),
                    "Destination IP" to dstIp.toDottedDecimal()
                )
            )
        )
        addAll(payload.toOsiDetails())
    }
}

@Serializable
enum class Icmpv6Type(val typeCode: Int, val displayName: String) {
    DESTINATION_UNREACHABLE(1, "Destination Unreachable (1)"),
    TIME_EXCEEDED(3, "Time Exceeded (3)"),
    ECHO_REQUEST(128, "Echo Request (128)"),
    ECHO_REPLY(129, "Echo Reply (129)"),
    NEIGHBOR_SOLICITATION(135, "Neighbor Solicitation (135)"),
    NEIGHBOR_ADVERTISEMENT(136, "Neighbor Advertisement (136)")
}

/**
 * RFC 4443 / RFC 4861 ICMPv6 & Neighbor Discovery packet.
 */
@Serializable
data class Icmpv6Packet(
    val type: Icmpv6Type,
    val code: Int = 0,
    val identifier: Int = 0,
    val sequence: Int = 0,
    val payloadBytes: Int = 32,
    val targetAddress: Ipv6Address? = null,
    val linkLayerMac: MacAddress? = null
) {
    val sizeBytes: Int get() = 8 + payloadBytes
    val protocolTag: String get() = "ICMPV6"

    fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_3_NETWORK,
            protocol = "ICMPv6",
            summary = "${type.displayName} id=$identifier seq=$sequence",
            fields = buildMap {
                put("Type", type.displayName)
                put("Code", code.toString())
                put("Identifier", identifier.toString())
                put("Sequence", sequence.toString())
                if (targetAddress != null) put("Target IPv6", targetAddress.toCompressedString())
                if (linkLayerMac != null) put("Link-Layer MAC", linkLayerMac.toCiscoString())
            }
        )
    )
}

/**
 * RFC 8200 IPv6 packet carried inside Ethernet II (`EtherType.IPV6` = 0x86DD).
 */
@Serializable
data class Ipv6Packet(
    val srcIp: Ipv6Address,
    val dstIp: Ipv6Address,
    val hopLimit: Int = 64,
    val trafficClass: Int = 0,
    val nextHeader: Int = 58, // 58 = ICMPv6
    val icmpv6Payload: Icmpv6Packet? = null
) : L2Payload {
    init {
        require(hopLimit in 0..255) { "IPv6 Hop Limit must be in 0..255, got $hopLimit" }
    }

    override val etherType: EtherType get() = EtherType.IPV6
    override val sizeBytes: Int get() = 40 + (icmpv6Payload?.sizeBytes ?: 0)
    override val protocolTag: String get() = icmpv6Payload?.protocolTag ?: "IPV6"

    fun decrementHopLimit(): Ipv6Packet = copy(hopLimit = (hopLimit - 1).coerceAtLeast(0))

    override fun toOsiDetails(): List<OsiLayerDetail> = buildList {
        add(
            OsiLayerDetail(
                layer = OsiLayer.LAYER_3_NETWORK,
                protocol = "IPv6",
                summary = "${srcIp.toCompressedString()} -> ${dstIp.toCompressedString()} (HopLimit=$hopLimit)",
                fields = mapOf(
                    "Version" to "6",
                    "Traffic Class" to trafficClass.toString(),
                    "Next Header" to if (nextHeader == 58) "ICMPv6 (58)" else nextHeader.toString(),
                    "Hop Limit" to hopLimit.toString(),
                    "Source IPv6" to srcIp.toCompressedString(),
                    "Destination IPv6" to dstIp.toCompressedString()
                )
            )
        )
        if (icmpv6Payload != null) addAll(icmpv6Payload.toOsiDetails())
    }
}

/**
 * IEEE 802.1D / 802.1w / 802.1s Spanning Tree Configuration / RSTP / MST BPDU.
 */
@Serializable
data class BpduPacket(
    val protocolVersion: Int, // 0 = STP/PVST+, 2 = RSTP/Rapid-PVST+, 3 = MST
    val vlanId: VlanId = VlanId.DEFAULT,
    val mstInstance: Int = 0,
    val rootBridgePriority: Int,
    val rootBridgeMac: MacAddress,
    val rootPathCost: Int,
    val senderBridgePriority: Int,
    val senderBridgeMac: MacAddress,
    val senderPortNumber: Int,
    val proposal: Boolean = false,
    val agreement: Boolean = false,
    val topologyChange: Boolean = false,
    val messageAgeSec: Int = 0,
    val maxAgeSec: Int = 20,
    val helloTimeSec: Int = 2,
    val forwardDelaySec: Int = 15
) : L2Payload {
    override val etherType: EtherType get() = EtherType.STP_BPDU
    override val sizeBytes: Int get() = if (protocolVersion >= 2) 39 else 35
    override val protocolTag: String
        get() = when (protocolVersion) {
            2 -> "RSTP"
            3 -> "MSTP"
            else -> "STP"
        }

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_2_DATA_LINK,
            protocol = protocolTag,
            summary = "BPDU VLAN ${vlanId.value} Root=$rootBridgePriority:${rootBridgeMac.toCiscoString()} Cost=$rootPathCost",
            fields = mapOf(
                "Protocol Version" to protocolVersion.toString(),
                "VLAN / Instance" to "VLAN ${vlanId.value} (MST $mstInstance)",
                "Root Bridge ID" to "$rootBridgePriority.${rootBridgeMac.toCiscoString()}",
                "Root Path Cost" to rootPathCost.toString(),
                "Sender Bridge ID" to "$senderBridgePriority.${senderBridgeMac.toCiscoString()}",
                "Sender Port" to senderPortNumber.toString(),
                "Flags" to "P=$proposal A=$agreement TC=$topologyChange"
            )
        )
    )
}

/**
 * Cisco Dynamic Trunking Protocol (DTP) advertisement frame.
 */
@Serializable
data class DtpPacket(
    val domainName: String,
    val adminMode: String, // "ACCESS", "TRUNK", "DYNAMIC_AUTO", "DYNAMIC_DESIRABLE"
    val operationalTrunk: Boolean
) : L2Payload {
    override val etherType: EtherType get() = EtherType.CISCO_DTP
    override val sizeBytes: Int get() = 40
    override val protocolTag: String get() = "DTP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_2_DATA_LINK,
            protocol = "DTP",
            summary = "DTP mode=$adminMode trunk=$operationalTrunk domain='$domainName'",
            fields = mapOf(
                "Domain" to domainName,
                "Admin Mode" to adminMode,
                "Operational Trunk" to operationalTrunk.toString()
            )
        )
    )
}

/**
 * Cisco VLAN Trunking Protocol (VTP v1/v2/v3) advertisement frame.
 */
@Serializable
data class VtpPacket(
    val version: Int,
    val domainName: String,
    val revisionNumber: Int,
    val passwordHash: String?,
    val vlans: Map<Int, String> // vlanId -> vlanName
) : L2Payload {
    override val etherType: EtherType get() = EtherType.CISCO_VTP
    override val sizeBytes: Int get() = 77 + vlans.size * 16
    override val protocolTag: String get() = "VTP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_2_DATA_LINK,
            protocol = "VTP",
            summary = "VTP v$version domain='$domainName' rev=$revisionNumber (${vlans.size} VLANs)",
            fields = mapOf(
                "Version" to version.toString(),
                "Domain" to domainName,
                "Revision" to revisionNumber.toString(),
                "VLAN Count" to vlans.size.toString()
            )
        )
    )
}

/**
 * IEEE 802.3ad Link Aggregation Control Protocol (LACP) PDU.
 */
@Serializable
data class LacpPacket(
    val systemPriority: Int,
    val systemMac: MacAddress,
    val actorKey: Int,
    val actorPortNumber: Int,
    val activeMode: Boolean
) : L2Payload {
    override val etherType: EtherType get() = EtherType.LACP
    override val sizeBytes: Int get() = 110
    override val protocolTag: String get() = "LACP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_2_DATA_LINK,
            protocol = "LACP",
            summary = "LACP ${if (activeMode) "ACTIVE" else "PASSIVE"} key=$actorKey sys=${systemMac.toCiscoString()}",
            fields = mapOf(
                "System ID" to "$systemPriority.${systemMac.toCiscoString()}",
                "Actor Key" to actorKey.toString(),
                "Actor Port" to actorPortNumber.toString(),
                "Mode" to if (activeMode) "Active" else "Passive"
            )
        )
    )
}

/**
 * Cisco Port Aggregation Protocol (PAgP) PDU.
 */
@Serializable
data class PagpPacket(
    val deviceMac: MacAddress,
    val groupKey: Int,
    val desirableMode: Boolean
) : L2Payload {
    override val etherType: EtherType get() = EtherType.CISCO_PAGP
    override val sizeBytes: Int get() = 60
    override val protocolTag: String get() = "PAgP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_2_DATA_LINK,
            protocol = "PAgP",
            summary = "PAgP ${if (desirableMode) "DESIRABLE" else "AUTO"} group=$groupKey",
            fields = mapOf(
                "Device MAC" to deviceMac.toCiscoString(),
                "Group Key" to groupKey.toString(),
                "Mode" to if (desirableMode) "Desirable" else "Auto"
            )
        )
    )
}

/**
 * Cisco Discovery Protocol (CDP v2) frame.
 */
@Serializable
data class CdpPacket(
    val deviceHostname: String,
    val localPortName: String,
    val platform: String,
    val capabilities: String,
    val managementIp: Ipv4Address? = null,
    val nativeVlan: Int = 1,
    val holdTimeSec: Int = 180
) : L2Payload {
    override val etherType: EtherType get() = EtherType.CISCO_CDP
    override val sizeBytes: Int get() = 128
    override val protocolTag: String get() = "CDP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_2_DATA_LINK,
            protocol = "CDP",
            summary = "CDP $deviceHostname ($localPortName) $platform",
            fields = buildMap {
                put("Device ID", deviceHostname)
                put("Port ID", localPortName)
                put("Platform", platform)
                put("Capabilities", capabilities)
                if (managementIp != null) put("Management IP", managementIp.toDottedDecimal())
                put("Native VLAN", nativeVlan.toString())
                put("Holdtime", "${holdTimeSec}s")
            }
        )
    )
}

/**
 * IEEE 802.1AB Link Layer Discovery Protocol (LLDP) frame.
 */
@Serializable
data class LldpPacket(
    val systemName: String,
    val chassisMac: MacAddress,
    val portId: String,
    val systemDescription: String,
    val capabilities: String,
    val ttlSec: Int = 120
) : L2Payload {
    override val etherType: EtherType get() = EtherType.LLDP
    override val sizeBytes: Int get() = 112
    override val protocolTag: String get() = "LLDP"

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_2_DATA_LINK,
            protocol = "LLDP",
            summary = "LLDP $systemName ($portId)",
            fields = mapOf(
                "System Name" to systemName,
                "Chassis ID" to chassisMac.toCiscoString(),
                "Port ID" to portId,
                "Capabilities" to capabilities,
                "TTL" to "${ttlSec}s"
            )
        )
    )
}

/**
 * Raw Layer 2 payload (used for custom or future L2 control frames).
 */
@Serializable
data class RawL2Payload(
    override val etherType: EtherType,
    override val protocolTag: String,
    val description: String,
    val dataLength: Int
) : L2Payload {
    override val sizeBytes: Int get() = dataLength

    override fun toOsiDetails(): List<OsiLayerDetail> = listOf(
        OsiLayerDetail(
            layer = OsiLayer.LAYER_2_DATA_LINK,
            protocol = protocolTag,
            summary = description,
            fields = mapOf("Length" to "$dataLength bytes")
        )
    )
}

/**
 * IEEE 802.3 / Ethernet II frame transmitted across a virtual link.
 */
@Serializable
data class EthernetFrame(
    val srcMac: MacAddress,
    val dstMac: MacAddress,
    val payload: L2Payload,
    val dot1qTag: Dot1QTag? = null,
    val fcsValid: Boolean = true
) {
    val etherType: EtherType get() = payload.etherType

    /**
     * Wire length in bytes including 14-byte Ethernet II header, optional 4-byte 802.1Q tag,
     * payload (padded to minimum 46 bytes), and 4-byte FCS (minimum 64 bytes).
     */
    val wireSizeBytes: Int
        get() {
            val headerAndFcs = 18 + if (dot1qTag != null) 4 else 0
            val paddedPayload = maxOf(46, payload.sizeBytes)
            return headerAndFcs + paddedPayload
        }

    val protocolTag: String get() = payload.protocolTag

    fun toOsiDetails(): List<OsiLayerDetail> = buildList {
        add(
            OsiLayerDetail(
                layer = OsiLayer.LAYER_2_DATA_LINK,
                protocol = "Ethernet II",
                summary = "${srcMac.toCiscoString()} -> ${dstMac.toCiscoString()} (${etherType.name})",
                fields = buildMap {
                    put("Destination MAC", dstMac.toCiscoString())
                    put("Source MAC", srcMac.toCiscoString())
                    if (dot1qTag != null) {
                        put("802.1Q VLAN ID", dot1qTag.vlanId.value.toString())
                        put("802.1Q Priority", dot1qTag.priorityCodePoint.toString())
                    }
                    put("EtherType", etherType.displayName)
                    put("Frame Size", "$wireSizeBytes bytes")
                    put("FCS", if (fcsValid) "Valid" else "CRC Error")
                }
            )
        )
        addAll(payload.toOsiDetails())
    }
}
