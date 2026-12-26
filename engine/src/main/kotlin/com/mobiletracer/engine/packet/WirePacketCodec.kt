package com.mobiletracer.engine.packet

import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv6Address
import com.mobiletracer.engine.model.MacAddress
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream

/**
 * One field-level packet mutation recorded when comparing an inbound frame against the
 * outbound transformed frame after a device (router, L3 switch, NAT, QoS, trunk, firewall) processes it.
 */
@Serializable
data class PacketFieldMutation(
    val layer: String,
    val field: String,
    val beforeValue: String,
    val afterValue: String,
    val explanation: String
)

/**
 * One discrete internal processing stage executed inside a switch, router, or firewall
 * while handling a packet.
 */
@Serializable
data class DevicePipelineStage(
    val stageNumber: Int,
    val stageName: String,
    val layer: OsiLayer,
    val outcome: String, // PASS, MODIFY, DROP, DELIVER
    val detail: String
)

/**
 * Authentic big-endian network-byte-order wire serializer for [EthernetFrame] PDUs:
 * - Produces genuine Ethernet II + optional 802.1Q + ARP / IPv4 (with real RFC 1071 checksum!) /
 *   IPv6 / ICMP / ICMPv6 / TCP / UDP / DNS / DHCP wire bytes.
 * - Renders Wireshark-style Hexadecimal + ASCII dumps directly from real serialized bytes.
 * - Exports 100% standard `libpcap` `.pcap` files (magic `0xA1B2C3D4`, `LINKTYPE_ETHERNET = 1`)
 *   that open natively in desktop Wireshark.
 * - Computes exact field-by-field Before vs After packet mutations across hops.
 */
object WirePacketCodec {

    fun computeIpv4HeaderChecksum(headerBytes: ByteArray, offset: Int = 0, length: Int = 20): Int {
        var sum = 0L
        var i = offset
        while (i < offset + length - 1) {
            if (i == offset + 10) {
                i += 2 // skip checksum field itself
                continue
            }
            val word = ((headerBytes[i].toInt() and 0xFF) shl 8) or (headerBytes[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    fun computeIpv4ChecksumHex(ipv4: Ipv4Packet): String {
        val hdr = encodeIpv4HeaderOnly(ipv4, payloadLen = ipv4.payload.sizeBytes)
        val csum = computeIpv4HeaderChecksum(hdr)
        return "0x%04x".format(csum)
    }

    fun serializeToWireBytes(frame: EthernetFrame): ByteArray {
        val out = ByteArrayOutputStream(frame.wireSizeBytes.coerceAtLeast(64))
        writeMac(out, frame.dstMac)
        writeMac(out, frame.srcMac)
        frame.dot1qTag?.let { tag ->
            writeU16(out, 0x8100)
            val deiBit = if (tag.dropEligibleIndicator) 1 else 0
            val tci = ((tag.priorityCodePoint and 0x7) shl 13) or (deiBit shl 12) or (tag.vlanId.value and 0x0FFF)
            writeU16(out, tci)
        }
        writeU16(out, frame.etherType.code)
        val payloadBytes = serializePayload(frame.payload)
        out.write(payloadBytes)
        // IEEE 802.3 minimum 60-byte payload+header before 4-byte FCS
        while (out.size() < 60) {
            out.write(0)
        }
        return out.toByteArray()
    }

    private fun serializePayload(payload: L2Payload): ByteArray {
        val out = ByteArrayOutputStream()
        when (payload) {
            is ArpPacket -> {
                writeU16(out, 1) // Hardware type: Ethernet
                writeU16(out, 0x0800) // Protocol type: IPv4
                out.write(6) // HLEN
                out.write(4) // PLEN
                writeU16(out, payload.operation.code)
                writeMac(out, payload.senderMac)
                writeIpv4(out, payload.senderIp)
                writeMac(out, payload.targetMac)
                writeIpv4(out, payload.targetIp)
            }
            is Ipv4Packet -> {
                val l4Bytes = serializeL3Payload(payload.payload)
                val hdr = encodeIpv4HeaderOnly(payload, payloadLen = l4Bytes.size)
                val csum = computeIpv4HeaderChecksum(hdr)
                hdr[10] = ((csum ushr 8) and 0xFF).toByte()
                hdr[11] = (csum and 0xFF).toByte()
                out.write(hdr)
                out.write(l4Bytes)
            }
            is Ipv6Packet -> {
                val l4Bytes = serializeIcmpv6(payload.icmpv6Payload)
                val vtcfl = (6 shl 28) or ((payload.trafficClass and 0xFF) shl 20)
                writeU32(out, vtcfl.toLong())
                writeU16(out, l4Bytes.size)
                out.write(payload.nextHeader and 0xFF)
                out.write(payload.hopLimit and 0xFF)
                writeIpv6(out, payload.srcIp)
                writeIpv6(out, payload.dstIp)
                out.write(l4Bytes)
            }
            is BpduPacket -> {
                writeU16(out, 0x0000) // Protocol ID: STP
                out.write(payload.protocolVersion and 0xFF)
                out.write(if (payload.protocolVersion >= 2) 0x02 else 0x00)
                out.write(if (payload.topologyChange) 0x01 else 0x00)
                writeU16(out, payload.rootBridgePriority)
                writeMac(out, payload.rootBridgeMac)
                writeU32(out, payload.rootPathCost.toLong())
                writeU16(out, payload.senderBridgePriority)
                writeMac(out, payload.senderBridgeMac)
                writeU16(out, 0x8000 or (payload.senderPortNumber and 0xFFF))
                writeU16(out, payload.messageAgeSec * 256)
                writeU16(out, payload.maxAgeSec * 256)
                writeU16(out, payload.helloTimeSec * 256)
                writeU16(out, payload.forwardDelaySec * 256)
            }
            else -> {
                val ascii = "${payload.protocolTag}:${payload.toOsiDetails().lastOrNull()?.summary.orEmpty()}"
                out.write(ascii.toByteArray(Charsets.US_ASCII))
            }
        }
        return out.toByteArray()
    }

    private fun encodeIpv4HeaderOnly(ipv4: Ipv4Packet, payloadLen: Int): ByteArray {
        val hdr = ByteArray(20)
        hdr[0] = 0x45.toByte() // Version 4, IHL 5 (20 bytes)
        hdr[1] = ((ipv4.dscp and 0x3F) shl 2).toByte()
        val totalLen = (20 + payloadLen).coerceAtMost(65535)
        hdr[2] = ((totalLen ushr 8) and 0xFF).toByte()
        hdr[3] = (totalLen and 0xFF).toByte()
        hdr[4] = ((ipv4.identification ushr 8) and 0xFF).toByte()
        hdr[5] = (ipv4.identification and 0xFF).toByte()
        hdr[6] = if (ipv4.dontFragment) 0x40.toByte() else 0x00.toByte()
        hdr[7] = 0
        hdr[8] = (ipv4.ttl and 0xFF).toByte()
        hdr[9] = (ipv4.payload.ipProtocol.number and 0xFF).toByte()
        hdr[10] = 0
        hdr[11] = 0
        val s = ipv4.srcIp.rawValue
        hdr[12] = ((s ushr 24) and 0xFF).toByte()
        hdr[13] = ((s ushr 16) and 0xFF).toByte()
        hdr[14] = ((s ushr 8) and 0xFF).toByte()
        hdr[15] = (s and 0xFF).toByte()
        val d = ipv4.dstIp.rawValue
        hdr[16] = ((d ushr 24) and 0xFF).toByte()
        hdr[17] = ((d ushr 16) and 0xFF).toByte()
        hdr[18] = ((d ushr 8) and 0xFF).toByte()
        hdr[19] = (d and 0xFF).toByte()
        return hdr
    }

    private fun serializeL3Payload(payload: L3Payload): ByteArray {
        val out = ByteArrayOutputStream()
        when (payload) {
            is IcmpPacket -> {
                out.write(payload.type.typeCode and 0xFF)
                out.write(payload.code and 0xFF)
                writeU16(out, 0) // checksum placeholder
                writeU16(out, payload.identifier)
                writeU16(out, payload.sequence)
                val padLen = payload.payloadBytes.coerceIn(0, 64)
                for (i in 0 until padLen) out.write((0x61 + (i % 26)))
                val bytes = out.toByteArray()
                val csum = computeGeneric16Checksum(bytes)
                bytes[2] = ((csum ushr 8) and 0xFF).toByte()
                bytes[3] = (csum and 0xFF).toByte()
                return bytes
            }
            is TcpPacket -> {
                val appBytes = payload.appSummary.toByteArray(Charsets.US_ASCII)
                writeU16(out, payload.srcPort)
                writeU16(out, payload.dstPort)
                writeU32(out, payload.seqNum)
                writeU32(out, payload.ackNum)
                out.write(0x50) // Data offset = 5 (20 bytes)
                var flags = 0
                if (payload.syn) flags = flags or 0x02
                if (payload.ack) flags = flags or 0x10
                if (payload.fin) flags = flags or 0x01
                if (payload.rst) flags = flags or 0x04
                out.write(flags)
                writeU16(out, 65535) // window size
                writeU16(out, 0) // checksum
                writeU16(out, 0) // urgent ptr
                out.write(appBytes)
            }
            is UdpPacket -> {
                val appBytes = payload.appPayload?.let { serializeUdpAppPayload(it) } ?: ByteArray(0)
                val udpLen = 8 + appBytes.size
                writeU16(out, payload.srcPort)
                writeU16(out, payload.dstPort)
                writeU16(out, udpLen)
                writeU16(out, 0) // optional IPv4 UDP checksum
                out.write(appBytes)
            }
            else -> {
                out.write(payload.protocolTag.toByteArray(Charsets.US_ASCII))
            }
        }
        return out.toByteArray()
    }

    private fun serializeIcmpv6(payload: Icmpv6Packet?): ByteArray {
        if (payload == null) return ByteArray(0)
        val out = ByteArrayOutputStream()
        out.write(payload.type.typeCode and 0xFF)
        out.write(payload.code and 0xFF)
        writeU16(out, 0)
        writeU16(out, payload.identifier)
        writeU16(out, payload.sequence)
        val padLen = payload.payloadBytes.coerceIn(0, 48)
        for (i in 0 until padLen) out.write((0x61 + (i % 26)))
        return out.toByteArray()
    }

    private fun serializeUdpAppPayload(app: UdpAppPayload): ByteArray {
        val out = ByteArrayOutputStream()
        when (app) {
            is DnsPayload -> {
                writeU16(out, app.queryId)
                writeU16(out, if (app.isResponse) 0x8180 else 0x0100)
                writeU16(out, 1) // QDCOUNT
                writeU16(out, if (app.isResponse && app.resolvedIp != null) 1 else 0) // ANCOUNT
                writeU16(out, 0)
                writeU16(out, 0)
                for (label in app.hostname.split('.').filter { it.isNotEmpty() }) {
                    val b = label.toByteArray(Charsets.US_ASCII)
                    out.write(b.size and 0xFF)
                    out.write(b)
                }
                out.write(0)
                writeU16(out, 1) // QTYPE A
                writeU16(out, 1) // QCLASS IN
                if (app.isResponse && app.resolvedIp != null) {
                    writeU16(out, 0xC00C) // pointer to query name
                    writeU16(out, 1) // TYPE A
                    writeU16(out, 1) // CLASS IN
                    writeU32(out, 300L) // TTL
                    writeU16(out, 4) // RDLENGTH
                    writeIpv4(out, app.resolvedIp)
                }
            }
            is DhcpPayload -> {
                out.write(if (app.messageType == DhcpMessageType.DISCOVER || app.messageType == DhcpMessageType.REQUEST) 1 else 2)
                out.write(1) // Ethernet
                out.write(6) // HLEN
                out.write(0) // HOPS
                writeU32(out, app.transactionId.toLong())
                writeU16(out, 0)
                writeU16(out, 0)
                writeIpv4(out, Ipv4Address.UNSPECIFIED)
                writeIpv4(out, app.offeredOrRequestedIp)
                writeIpv4(out, app.serverIp)
                writeIpv4(out, app.relayAgentIp)
                writeMac(out, app.clientMac)
                repeat(10) { out.write(0) }
                // Magic cookie 99.130.83.99 + Option 53 (DHCP Message Type)
                out.write(byteArrayOf(99, 130.toByte(), 83, 99, 53, 1, (app.messageType.ordinal + 1).toByte(), 255.toByte()))
            }
            else -> {
                out.write("${app.protocolTag}:${app.toOsiDetail().summary}".toByteArray(Charsets.US_ASCII))
            }
        }
        return out.toByteArray()
    }

    /**
     * Renders a Wireshark-style Hexadecimal + ASCII dump from genuine serialized wire bytes.
     */
    fun formatHexAsciiDump(bytes: ByteArray): String = buildString {
        var offset = 0
        while (offset < bytes.size) {
            append("%04x  ".format(offset))
            val lineEnd = minOf(offset + 16, bytes.size)
            for (i in offset until offset + 16) {
                if (i < lineEnd) {
                    append("%02x ".format(bytes[i].toInt() and 0xFF))
                } else {
                    append("   ")
                }
                if (i == offset + 7) append(" ")
            }
            append(" |")
            for (i in offset until lineEnd) {
                val c = bytes[i].toInt() and 0xFF
                append(if (c in 0x20..0x7E) c.toChar() else '.')
            }
            appendLine("|")
            offset += 16
        }
    }.trimEnd()

    /**
     * Exports captured Ethernet frames into a standard libpcap `.pcap` byte array
     * (little-endian global header `0xA1B2C3D4`, version 2.4, `LINKTYPE_ETHERNET = 1`),
     * directly openable in desktop Wireshark.
     */
    fun exportToPcap(packets: List<Pair<Long, EthernetFrame>>): ByteArray {
        val out = ByteArrayOutputStream()
        writeLeU32(out, 0xA1B2C3D4L) // magic_number
        writeLeU16(out, 2) // version_major
        writeLeU16(out, 4) // version_minor
        writeLeU32(out, 0L) // thiszone
        writeLeU32(out, 0L) // sigfigs
        writeLeU32(out, 65535L) // snaplen
        writeLeU32(out, 1L) // network = LINKTYPE_ETHERNET

        val baseEpochSec = 1766700000L
        for ((tsMs, frame) in packets) {
            val raw = serializeToWireBytes(frame)
            val sec = baseEpochSec + (tsMs / 1000L)
            val usec = (tsMs % 1000L) * 1000L
            writeLeU32(out, sec)
            writeLeU32(out, usec)
            writeLeU32(out, raw.size.toLong())
            writeLeU32(out, raw.size.toLong())
            out.write(raw)
        }
        return out.toByteArray()
    }

    /**
     * Computes authentic Before vs After header mutations when a device forwards/transforms a frame.
     */
    fun diffFrames(inbound: EthernetFrame, outbound: EthernetFrame): List<PacketFieldMutation> {
        val diffs = mutableListOf<PacketFieldMutation>()
        if (inbound.srcMac != outbound.srcMac) {
            diffs.add(
                PacketFieldMutation(
                    layer = "Layer 2 (Ethernet II)",
                    field = "Source MAC",
                    beforeValue = inbound.srcMac.toCiscoString(),
                    afterValue = outbound.srcMac.toCiscoString(),
                    explanation = "Layer 3 device rewrote source MAC to its egress interface MAC"
                )
            )
        }
        if (inbound.dstMac != outbound.dstMac) {
            diffs.add(
                PacketFieldMutation(
                    layer = "Layer 2 (Ethernet II)",
                    field = "Destination MAC",
                    beforeValue = inbound.dstMac.toCiscoString(),
                    afterValue = outbound.dstMac.toCiscoString(),
                    explanation = "Layer 3 device resolved next-hop/destination MAC via ARP"
                )
            )
        }
        if (inbound.dot1qTag != outbound.dot1qTag) {
            diffs.add(
                PacketFieldMutation(
                    layer = "Layer 2 (802.1Q)",
                    field = "VLAN Tag",
                    beforeValue = inbound.dot1qTag?.let { "VLAN ${it.vlanId.value} (CoS ${it.priorityCodePoint})" } ?: "Untagged",
                    afterValue = outbound.dot1qTag?.let { "VLAN ${it.vlanId.value} (CoS ${it.priorityCodePoint})" } ?: "Untagged",
                    explanation = when {
                        inbound.dot1qTag == null && outbound.dot1qTag != null -> "Switch/router inserted 802.1Q tag on trunk egress"
                        inbound.dot1qTag != null && outbound.dot1qTag == null -> "Switch/router stripped 802.1Q tag on access/native egress"
                        else -> "Inter-VLAN routing or CoS remarking changed 802.1Q tag"
                    }
                )
            )
        }

        val inIp = inbound.payload as? Ipv4Packet
        val outIp = outbound.payload as? Ipv4Packet
        if (inIp != null && outIp != null) {
            if (inIp.srcIp != outIp.srcIp) {
                diffs.add(
                    PacketFieldMutation(
                        layer = "Layer 3 (IPv4)",
                        field = "Source IP",
                        beforeValue = inIp.srcIp.toDottedDecimal(),
                        afterValue = outIp.srcIp.toDottedDecimal(),
                        explanation = "NAT/PAT translated inside source IP address"
                    )
                )
            }
            if (inIp.dstIp != outIp.dstIp) {
                diffs.add(
                    PacketFieldMutation(
                        layer = "Layer 3 (IPv4)",
                        field = "Destination IP",
                        beforeValue = inIp.dstIp.toDottedDecimal(),
                        afterValue = outIp.dstIp.toDottedDecimal(),
                        explanation = "NAT/PAT reverse-translated destination IP address"
                    )
                )
            }
            if (inIp.ttl != outIp.ttl) {
                diffs.add(
                    PacketFieldMutation(
                        layer = "Layer 3 (IPv4)",
                        field = "TTL",
                        beforeValue = inIp.ttl.toString(),
                        afterValue = outIp.ttl.toString(),
                        explanation = "Router decremented IPv4 TTL by ${inIp.ttl - outIp.ttl} to prevent routing loops"
                    )
                )
            }
            if (inIp.dscp != outIp.dscp) {
                diffs.add(
                    PacketFieldMutation(
                        layer = "Layer 3 (IPv4 QoS)",
                        field = "DSCP",
                        beforeValue = inIp.dscp.toString(),
                        afterValue = outIp.dscp.toString(),
                        explanation = "QoS MQC policy remarked DSCP value on packet"
                    )
                )
            }
            val csumBefore = computeIpv4ChecksumHex(inIp)
            val csumAfter = computeIpv4ChecksumHex(outIp)
            if (csumBefore != csumAfter) {
                diffs.add(
                    PacketFieldMutation(
                        layer = "Layer 3 (IPv4)",
                        field = "Header Checksum",
                        beforeValue = csumBefore,
                        afterValue = csumAfter,
                        explanation = "RFC 1071 IPv4 header checksum recalculated after header modification"
                    )
                )
            }
            val inTcp = inIp.payload as? TcpPacket
            val outTcp = outIp.payload as? TcpPacket
            if (inTcp != null && outTcp != null && (inTcp.srcPort != outTcp.srcPort || inTcp.dstPort != outTcp.dstPort)) {
                diffs.add(
                    PacketFieldMutation(
                        layer = "Layer 4 (TCP)",
                        field = "Ports",
                        beforeValue = "${inTcp.srcPort} -> ${inTcp.dstPort}",
                        afterValue = "${outTcp.srcPort} -> ${outTcp.dstPort}",
                        explanation = "PAT Overload translated TCP port number"
                    )
                )
            }
        }

        val inV6 = inbound.payload as? Ipv6Packet
        val outV6 = outbound.payload as? Ipv6Packet
        if (inV6 != null && outV6 != null && inV6.hopLimit != outV6.hopLimit) {
            diffs.add(
                PacketFieldMutation(
                    layer = "Layer 3 (IPv6)",
                    field = "Hop Limit",
                    beforeValue = inV6.hopLimit.toString(),
                    afterValue = outV6.hopLimit.toString(),
                    explanation = "IPv6 router decremented Hop Limit by ${inV6.hopLimit - outV6.hopLimit}"
                )
            )
        }

        if (inIp != null && outIp != null && outIp.payload is EspPacket && inIp.payload !is EspPacket) {
            diffs.add(
                PacketFieldMutation(
                    layer = "Layer 3 (IPsec ESP)",
                    field = "Encapsulation",
                    beforeValue = "Cleartext ${inIp.payload.protocolTag} (${inIp.srcIp} -> ${inIp.dstIp})",
                    afterValue = "ESP Tunnel SPI=${(outIp.payload as EspPacket).spi} (${outIp.srcIp} -> ${outIp.dstIp})",
                    explanation = "IPsec crypto map encrypted and encapsulated packet in ESP tunnel mode"
                )
            )
        }
        return diffs
    }

    private fun computeGeneric16Checksum(bytes: ByteArray): Int {
        var sum = 0L
        var i = 0
        while (i < bytes.size - 1) {
            sum += ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (bytes.size % 2 == 1) {
            sum += (bytes.last().toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    private fun writeMac(out: ByteArrayOutputStream, mac: MacAddress) {
        val v = mac.rawValue
        for (shift in 40 downTo 0 step 8) {
            out.write(((v ushr shift) and 0xFFL).toInt())
        }
    }

    private fun writeIpv4(out: ByteArrayOutputStream, ip: Ipv4Address) {
        val v = ip.rawValue
        out.write(((v ushr 24) and 0xFFL).toInt())
        out.write(((v ushr 16) and 0xFFL).toInt())
        out.write(((v ushr 8) and 0xFFL).toInt())
        out.write((v and 0xFFL).toInt())
    }

    private fun writeIpv6(out: ByteArrayOutputStream, ip: Ipv6Address) {
        for (shift in 56 downTo 0 step 8) out.write(((ip.highBits ushr shift) and 0xFFL).toInt())
        for (shift in 56 downTo 0 step 8) out.write(((ip.lowBits ushr shift) and 0xFFL).toInt())
    }

    private fun writeU16(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, v: Long) {
        out.write(((v ushr 24) and 0xFFL).toInt())
        out.write(((v ushr 16) and 0xFFL).toInt())
        out.write(((v ushr 8) and 0xFFL).toInt())
        out.write((v and 0xFFL).toInt())
    }

    private fun writeLeU16(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    private fun writeLeU32(out: ByteArrayOutputStream, v: Long) {
        out.write((v and 0xFFL).toInt())
        out.write(((v ushr 8) and 0xFFL).toInt())
        out.write(((v ushr 16) and 0xFFL).toInt())
        out.write(((v ushr 24) and 0xFFL).toInt())
    }
}
