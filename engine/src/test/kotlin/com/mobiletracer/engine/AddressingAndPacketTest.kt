package com.mobiletracer.engine

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.ArpOperation
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.Dot1QTag
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IcmpType
import com.mobiletracer.engine.packet.Ipv4Packet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AddressingAndPacketTest {

    @Test
    fun `MAC address parses Cisco, colon, and hyphen notations and classifies unicast, multicast, broadcast`() {
        val cisco = MacAddress.parse("000c.29ab.cdef")
        val colon = MacAddress.parse("00:0C:29:AB:CD:EF")
        val hyphen = MacAddress.parse("00-0c-29-ab-cd-ef")

        assertEquals(cisco, colon)
        assertEquals(cisco, hyphen)
        assertEquals("000c.29ab.cdef", cisco.toCiscoString())
        assertEquals("00:0c:29:ab:cd:ef", cisco.toColonString())
        assertTrue(cisco.isUnicast)
        assertFalse(cisco.isMulticast)
        assertFalse(cisco.isBroadcast)

        val multicast = MacAddress.parse("01:00:5e:00:00:05")
        assertTrue(multicast.isMulticast)
        assertFalse(multicast.isUnicast)

        assertTrue(MacAddress.BROADCAST.isBroadcast)
        assertFalse(MacAddress.BROADCAST.isUnicast)
        assertEquals("ffff.ffff.ffff", MacAddress.BROADCAST.toCiscoString())
    }

    @Test
    fun `IPv4 subnet math calculates network, broadcast, wildcard, and rejects non-contiguous masks`() {
        val iface = Ipv4InterfaceAddress.parseCidr("192.168.10.67/26")
        assertEquals(Ipv4Address.parse("192.168.10.64"), iface.networkAddress)
        assertEquals(Ipv4Address.parse("192.168.10.127"), iface.broadcastAddress)
        assertEquals("255.255.255.192", iface.mask.toDottedDecimal())
        assertEquals("0.0.0.63", iface.mask.wildcardMask.toDottedDecimal())
        assertEquals(62L, iface.mask.usableHostCount)

        assertTrue(iface.contains(Ipv4Address.parse("192.168.10.126")))
        assertFalse(iface.contains(Ipv4Address.parse("192.168.10.128")))

        assertThrows(IllegalArgumentException::class.java) {
            SubnetMask.parse("255.0.255.0")
        }
    }

    @Test
    fun `Cisco InterfaceName normalizes abbreviations to canonical names`() {
        val fa = InterfaceName.parse("fa0/1")
        assertEquals(InterfaceType.FAST_ETHERNET, fa.type)
        assertEquals("FastEthernet0/1", fa.canonical)
        assertEquals("Fa0/1", fa.shortName)

        val gi = InterfaceName.parse("Gi0/0.10")
        assertEquals(InterfaceType.GIGABIT_ETHERNET, gi.type)
        assertEquals("GigabitEthernet0/0.10", gi.canonical)
        assertEquals("Gi0/0.10", gi.shortName)
    }

    @Test
    fun `Ethernet II frame enforces 64-byte minimum wire size and generates OSI layer details`() {
        val arp = ArpPacket(
            operation = ArpOperation.REQUEST,
            senderMac = MacAddress.parse("000c.2900.0001"),
            senderIp = Ipv4Address.parse("10.0.0.1"),
            targetMac = MacAddress.ZERO,
            targetIp = Ipv4Address.parse("10.0.0.2")
        )
        val untagged = EthernetFrame(
            srcMac = arp.senderMac,
            dstMac = MacAddress.BROADCAST,
            payload = arp
        )
        assertEquals(64, untagged.wireSizeBytes)

        val tagged = untagged.copy(dot1qTag = Dot1QTag(vlanId = VlanId(20), priorityCodePoint = 3))
        assertEquals(68, tagged.wireSizeBytes)

        val icmpFrame = EthernetFrame(
            srcMac = MacAddress.parse("000c.2900.0001"),
            dstMac = MacAddress.parse("000c.2900.0002"),
            payload = Ipv4Packet(
                srcIp = Ipv4Address.parse("10.0.0.1"),
                dstIp = Ipv4Address.parse("10.0.0.2"),
                ttl = 128,
                payload = IcmpPacket(type = IcmpType.ECHO_REQUEST, identifier = 1, sequence = 1, payloadBytes = 32)
            )
        )
        assertEquals(18 + 20 + 8 + 32, icmpFrame.wireSizeBytes)
        val details = icmpFrame.toOsiDetails()
        assertEquals(listOf("Ethernet II", "IPv4", "ICMP"), details.map { it.protocol })
    }
}
