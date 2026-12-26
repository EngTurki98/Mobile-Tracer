package com.mobiletracer.engine.device

import com.mobiletracer.engine.l3.DhcpServerEngine
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.packet.AaaPayload
import com.mobiletracer.engine.packet.DhcpMessageType
import com.mobiletracer.engine.packet.DhcpPayload
import com.mobiletracer.engine.packet.DnsPayload
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.UdpPacket
import com.mobiletracer.engine.sim.SimulationEngine

/**
 * Dedicated Network Server hosting authentic wire-driven services:
 * - **DNS Server** (UDP port 53): resolves A-records from [dnsRecords]
 * - **DHCP Server** (UDP port 67): handles both local broadcast and relayed (`giaddr`) DORA leases
 * - **AAA Server** (TACACS+ TCP 49 / RADIUS UDP 1812): authenticates users with shared-secret verification
 * - **HTTP / HTTPS** service state and **Syslog** collector
 */
class ServerDevice(
    id: DeviceId,
    hostname: String = id.value,
    macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x0050_56L),
    initialIp: Ipv4InterfaceAddress? = null,
    initialGateway: Ipv4Address? = null,
    canvasX: Float = 0f,
    canvasY: Float = 0f
) : PcDevice(
    id = id,
    hostname = hostname,
    macGenerator = macGenerator,
    initialIp = initialIp,
    initialGateway = initialGateway,
    deviceType = DeviceType.SERVER,
    canvasX = canvasX,
    canvasY = canvasY
) {
    var dnsEnabled: Boolean = true
    var dhcpEnabled: Boolean = true
    var httpEnabled: Boolean = true
    var aaaEnabled: Boolean = true

    val dnsRecords: MutableMap<String, Ipv4Address> = linkedMapOf()
    val dhcpEngine: DhcpServerEngine = DhcpServerEngine()
    val syslogMessages: MutableList<String> = mutableListOf()

    // AAA (TACACS+ / RADIUS) server configuration & audit counters
    val aaaUsers: MutableMap<String, String> = linkedMapOf()
    var tacacsKey: String? = null
    var radiusKey: String? = null
    var aaaAuthAttempts: Long = 0L
    var aaaAuthAccepted: Long = 0L
    var aaaAuthRejected: Long = 0L

    fun addDnsRecord(hostname: String, ip: Ipv4Address) {
        dnsRecords[hostname.lowercase()] = ip
    }

    fun addDnsRecord(hostname: String, ip: String) {
        addDnsRecord(hostname, Ipv4Address.parse(ip))
    }

    fun addAaaUser(username: String, password: String) {
        aaaUsers[username] = password
    }

    /**
     * Authenticates a TACACS+ or RADIUS request from a network access server (router/switch),
     * verifying server power/link status, shared secret, and user credentials.
     */
    fun verifyAaaCredentials(
        protocol: String,
        sharedSecret: String,
        username: String,
        password: String
    ): Pair<Boolean, String> {
        if (!poweredOn || !nic.isUpUp || !aaaEnabled) {
            return false to "AAA server unreachable"
        }
        aaaAuthAttempts++
        val expectedKey = when (protocol.lowercase()) {
            "tacacs+" -> tacacsKey
            "radius" -> radiusKey
            else -> null
        }
        if (expectedKey == null || expectedKey != sharedSecret) {
            aaaAuthRejected++
            return false to "AAA ${protocol.uppercase()} shared secret mismatch"
        }
        val storedPw = aaaUsers[username]
        return if (storedPw != null && storedPw == password) {
            aaaAuthAccepted++
            true to "AAA ${protocol.uppercase()} Access-Accept for '$username'"
        } else {
            aaaAuthRejected++
            false to "AAA ${protocol.uppercase()} Access-Reject for '$username'"
        }
    }

    override fun handleIncomingUdp(
        engine: SimulationEngine,
        localCfg: Ipv4InterfaceAddress,
        ipv4: Ipv4Packet,
        udp: UdpPacket
    ) {
        when (val app = udp.appPayload) {
            is DnsPayload -> {
                if (!app.isResponse && dnsEnabled && udp.dstPort == 53) {
                    val resolved = dnsRecords[app.hostname.lowercase()]
                    val replyDns = DnsPayload(
                        queryId = app.queryId,
                        isResponse = true,
                        hostname = app.hostname,
                        resolvedIp = resolved
                    )
                    val replyUdp = UdpPacket(srcPort = 53, dstPort = udp.srcPort, appPayload = replyDns)
                    val nextHop = resolveNextHop(localCfg, ipv4.srcIp) ?: return
                    val replyIpv4 = Ipv4Packet(
                        srcIp = localCfg.address,
                        dstIp = ipv4.srcIp,
                        ttl = 128,
                        identification = ipIdentificationCounter.getAndIncrement(),
                        payload = replyUdp
                    )
                    arpProcess.sendIpv4Packet(engine, nicName, localCfg.address, nic.macAddress, nextHop, replyIpv4)
                    return
                }
            }
            is AaaPayload -> {
                if (!app.isResponse && aaaEnabled) {
                    val (ok, detail) = if (app.password.isNotEmpty()) {
                        verifyAaaCredentials(app.protocol, app.sharedSecret, app.username, app.password)
                    } else {
                        true to "AAA audit packet received"
                    }
                    val replyAaa = app.copy(isResponse = true, accessAccept = ok, detail = detail, password = "")
                    val replyUdp = UdpPacket(srcPort = udp.dstPort, dstPort = udp.srcPort, appPayload = replyAaa)
                    val nextHop = resolveNextHop(localCfg, ipv4.srcIp) ?: return
                    val replyIpv4 = Ipv4Packet(
                        srcIp = localCfg.address,
                        dstIp = ipv4.srcIp,
                        ttl = 128,
                        identification = ipIdentificationCounter.getAndIncrement(),
                        payload = replyUdp
                    )
                    arpProcess.sendIpv4Packet(engine, nicName, localCfg.address, nic.macAddress, nextHop, replyIpv4)
                    return
                }
            }
            is DhcpPayload -> {
                val isClientMsg = app.messageType == DhcpMessageType.DISCOVER || app.messageType == DhcpMessageType.REQUEST
                if (isClientMsg && dhcpEnabled && udp.dstPort == 67 && dhcpEngine.pools.isNotEmpty()) {
                    val reply = dhcpEngine.handleServerMessage(app, localCfg.address, engine.currentTimeMs) ?: return
                    val replyUdp = UdpPacket(srcPort = 67, dstPort = 68, appPayload = reply)
                    if (!app.relayAgentIp.isUnspecified) {
                        val nextHop = resolveNextHop(localCfg, app.relayAgentIp) ?: return
                        val replyIpv4 = Ipv4Packet(
                            srcIp = localCfg.address,
                            dstIp = app.relayAgentIp,
                            ttl = 128,
                            identification = ipIdentificationCounter.getAndIncrement(),
                            payload = replyUdp
                        )
                        arpProcess.sendIpv4Packet(engine, nicName, localCfg.address, nic.macAddress, nextHop, replyIpv4)
                    } else {
                        val replyIpv4 = Ipv4Packet(
                            srcIp = localCfg.address,
                            dstIp = Ipv4Address.LIMITED_BROADCAST,
                            ttl = 64,
                            identification = ipIdentificationCounter.getAndIncrement(),
                            payload = replyUdp
                        )
                        val frame = EthernetFrame(nic.macAddress, MacAddress.BROADCAST, replyIpv4)
                        transmitFrame(nicName, frame, "Server DHCP ${reply.messageType} -> ${reply.offeredOrRequestedIp}")
                    }
                    return
                }
            }
            else -> Unit
        }
        super.handleIncomingUdp(engine, localCfg, ipv4, udp)
    }
}
