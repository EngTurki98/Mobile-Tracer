package com.mobiletracer.engine.packet

import com.mobiletracer.engine.model.Ipv4Address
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
    IPV6(0x86DD, "IPv6 (0x86DD)");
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
    EIGRP(88, "EIGRP (88)"),
    OSPF(89, "OSPF (89)")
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

/**
 * Raw Layer 2 payload (used for custom or future L2 control frames such as STP/CDP/LLDP).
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
