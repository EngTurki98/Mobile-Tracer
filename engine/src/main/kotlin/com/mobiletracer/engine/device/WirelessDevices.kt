package com.mobiletracer.engine.device

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.MediaRole
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable

@Serializable
enum class WirelessSecurityMode {
    OPEN,
    WPA2_PSK,
    WPA3_SAE
}

@Serializable
data class WlanProfile(
    val wlanId: Int,
    val ssid: String,
    val securityMode: WirelessSecurityMode = WirelessSecurityMode.WPA2_PSK,
    val passphrase: String = "",
    val vlanId: VlanId = VlanId.DEFAULT,
    val channel: Int = 6,
    val bandGhz: String = "2.4GHz"
)

data class WirelessAssociation(
    val clientDeviceId: DeviceId,
    val clientMac: MacAddress,
    val ssid: String,
    val wlanId: Int
)

/**
 * Cisco Aironet Wireless Access Point supporting both:
 * - **Standalone Autonomous Mode** (local [wlanProfiles])
 * - **Lightweight AP (LWAP) Mode** joined to a [WlcDevice] via CAPWAP tunnel
 *
 * Authenticates wireless clients strictly by SSID + security mode/passphrase and transparently
 * bridges Ethernet frames between associated wireless [PcDevice] clients and its wired uplink ([uplink]).
 */
class AccessPointDevice(
    id: DeviceId,
    hostname: String = id.value,
    macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x001E_F7L),
    var isLightweightMode: Boolean = false,
    canvasX: Float = 0f,
    canvasY: Float = 0f
) : NetworkDevice(
    id = id,
    hostname = hostname,
    deviceType = DeviceType.ACCESS_POINT,
    canvasX = canvasX,
    canvasY = canvasY
) {
    val uplinkName: InterfaceName = InterfaceName(InterfaceType.GIGABIT_ETHERNET, "0")

    val uplink: NetworkInterface = NetworkInterface(
        deviceId = id,
        name = uplinkName,
        macAddress = macGenerator.next(),
        maxSpeed = LinkSpeed.MBPS_1000,
        mediaRole = MediaRole.MDI,
        initialAdminState = AdminState.UP,
        autoMdixEnabled = true
    ).also { registerInterface(it) }

    var managementIp: Ipv4InterfaceAddress?
        get() = uplink.ipAddress
        set(value) {
            uplink.ipAddress = value
        }

    var joinedWlcId: DeviceId? = null
    var capwapTunnelUp: Boolean = false

    val wlanProfiles: MutableMap<String, WlanProfile> = linkedMapOf()
    val associatedClients: MutableMap<DeviceId, WirelessAssociation> = linkedMapOf()
    private val clientDeviceRefs: MutableMap<DeviceId, PcDevice> = linkedMapOf()

    fun configureStandaloneWlan(profile: WlanProfile) {
        wlanProfiles[profile.ssid] = profile
    }

    /**
     * Authenticates and associates a wireless [PcDevice] client against an active [WlanProfile].
     * Enforces SSID existence and WPA2-PSK / WPA3-SAE passphrase verification.
     */
    fun associateClient(
        client: PcDevice,
        ssid: String,
        passphrase: String = ""
    ): Pair<Boolean, String> {
        if (!poweredOn) return false to "Access Point is powered off"
        if (isLightweightMode && !capwapTunnelUp) {
            return false to "Lightweight AP has not joined a WLC over CAPWAP"
        }
        val profile = wlanProfiles[ssid]
            ?: return false to "SSID '$ssid' is not broadcast by $hostname"

        if (profile.securityMode != WirelessSecurityMode.OPEN && passphrase != profile.passphrase) {
            return false to "802.11 ${profile.securityMode.name} authentication failed: invalid passphrase"
        }

        associatedClients[client.id] = WirelessAssociation(
            clientDeviceId = client.id,
            clientMac = client.nic.macAddress,
            ssid = ssid,
            wlanId = profile.wlanId
        )
        clientDeviceRefs[client.id] = client
        client.associatedAp = this
        client.nic.lineStatus = com.mobiletracer.engine.physical.LineStatus.UP
        client.nic.protocolStatus = com.mobiletracer.engine.physical.ProtocolStatus.UP
        return true to "Associated ${client.hostname} to SSID '$ssid' (${profile.securityMode.name})"
    }

    fun disassociateClient(clientId: DeviceId) {
        associatedClients.remove(clientId)
        clientDeviceRefs.remove(clientId)?.let { client ->
            if (client.associatedAp == this) {
                client.associatedAp = null
                if (client.nic.connectedLinkId == null) {
                    client.nic.lineStatus = com.mobiletracer.engine.physical.LineStatus.DOWN
                    client.nic.protocolStatus = com.mobiletracer.engine.physical.ProtocolStatus.DOWN
                }
            }
        }
    }

    /**
     * Bridges an outbound Ethernet frame from an associated wireless client out the AP's wired uplink
     * (and to peer wireless clients on the same BSS for broadcast/unicast).
     */
    fun bridgeFromWirelessClient(client: PcDevice, frame: EthernetFrame): Boolean {
        val sim = engine ?: return false
        if (!poweredOn || client.id !in associatedClients) return false

        sim.recordTrace(
            deviceId = id,
            interfaceName = uplinkName,
            linkId = uplink.connectedLinkId,
            action = PacketTraceAction.FORWARDED,
            layer = OsiLayer.LAYER_2_DATA_LINK,
            summary = "AP bridged wireless frame from ${client.hostname} -> wired ${uplinkName.shortName}",
            frame = frame
        )

        // Deliver to other wireless clients on the same AP if broadcast/matching unicast
        for ((peerId, assoc) in associatedClients) {
            if (peerId == client.id) continue
            if (frame.dstMac.isBroadcast || frame.dstMac.isMulticast || frame.dstMac == assoc.clientMac) {
                val peer = clientDeviceRefs[peerId] ?: continue
                sim.scheduleTimer(peerId, "wifi-rx-${sim.currentTimeMs}-${peerId.value}", 1L) {
                    peer.receiveFrame(peer.nicName, frame, sim)
                }
            }
        }

        // Forward onto the wired Ethernet uplink toward the switch/router
        return if (uplink.isUpUp) {
            transmitFrame(uplinkName, frame, "AP wireless->wired bridge (${frame.protocolTag})")
        } else {
            false
        }
    }

    override fun receiveFrame(
        ingressInterface: InterfaceName,
        frame: EthernetFrame,
        engine: SimulationEngine
    ) {
        if (!poweredOn || !uplink.isUpUp || !frame.fcsValid) return
        uplink.counters.rxFrames++
        uplink.counters.rxBytes += frame.wireSizeBytes

        // Bridge incoming wired frames down to matching associated wireless clients
        for ((clientId, assoc) in associatedClients) {
            if (frame.dstMac.isBroadcast || frame.dstMac.isMulticast || frame.dstMac == assoc.clientMac) {
                val client = clientDeviceRefs[clientId] ?: continue
                engine.recordTrace(
                    deviceId = id,
                    interfaceName = uplinkName,
                    linkId = uplink.connectedLinkId,
                    action = PacketTraceAction.FORWARDED,
                    layer = OsiLayer.LAYER_2_DATA_LINK,
                    summary = "AP bridged wired ${frame.protocolTag} -> wireless ${client.hostname}",
                    frame = frame
                )
                engine.scheduleTimer(clientId, "wifi-dl-${engine.currentTimeMs}-${clientId.value}", 1L) {
                    client.receiveFrame(client.nicName, frame, engine)
                }
            }
        }
    }

    override fun onPowerOff() {
        associatedClients.clear()
        clientDeviceRefs.clear()
        capwapTunnelUp = false
    }
}

/**
 * Cisco 3504 Wireless LAN Controller (WLC) managing centralized [WlanProfile]s and
 * CAPWAP Lightweight AP discovery/join & policy distribution.
 */
class WlcDevice(
    id: DeviceId,
    hostname: String = id.value,
    macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x0024_97L),
    initialManagementIp: Ipv4InterfaceAddress? = null,
    canvasX: Float = 0f,
    canvasY: Float = 0f
) : NetworkDevice(
    id = id,
    hostname = hostname,
    deviceType = DeviceType.WLC,
    canvasX = canvasX,
    canvasY = canvasY
) {
    val managementPortName: InterfaceName = InterfaceName.gigabitEthernet(0, 1)

    val managementPort: NetworkInterface = NetworkInterface(
        deviceId = id,
        name = managementPortName,
        macAddress = macGenerator.next(),
        maxSpeed = LinkSpeed.MBPS_1000,
        mediaRole = MediaRole.MDI,
        initialAdminState = AdminState.UP,
        autoMdixEnabled = true
    ).also {
        it.ipAddress = initialManagementIp
        registerInterface(it)
    }

    val wlans: MutableMap<Int, WlanProfile> = linkedMapOf()
    val joinedAps: MutableMap<DeviceId, AccessPointDevice> = linkedMapOf()

    fun addWlan(profile: WlanProfile) {
        wlans[profile.wlanId] = profile
        pushWlansToJoinedAps()
    }

    /**
     * Establishes a CAPWAP Control/Data tunnel with a Lightweight [AccessPointDevice]
     * and pushes all active WLC [WlanProfile]s to the AP.
     */
    fun joinLightweightAp(ap: AccessPointDevice): Pair<Boolean, String> {
        if (!poweredOn || !managementPort.isUpUp) {
            return false to "WLC $hostname management interface is down"
        }
        if (!ap.poweredOn || !ap.uplink.isUpUp) {
            return false to "AP ${ap.hostname} uplink is down"
        }
        ap.isLightweightMode = true
        ap.joinedWlcId = id
        ap.capwapTunnelUp = true
        joinedAps[ap.id] = ap
        pushWlansToJoinedAps()
        return true to "CAPWAP tunnel UP: ${ap.hostname} joined WLC $hostname (${wlans.size} WLANs pushed)"
    }

    fun pushWlansToJoinedAps() {
        for (ap in joinedAps.values) {
            if (!ap.poweredOn || !ap.capwapTunnelUp) continue
            ap.wlanProfiles.clear()
            for (profile in wlans.values) {
                ap.wlanProfiles[profile.ssid] = profile
            }
        }
    }

    override fun receiveFrame(
        ingressInterface: InterfaceName,
        frame: EthernetFrame,
        engine: SimulationEngine
    ) {
        val iface = _interfaces[ingressInterface] ?: return
        if (!poweredOn || !iface.isUpUp || !frame.fcsValid) return
        iface.counters.rxFrames++
        iface.counters.rxBytes += frame.wireSizeBytes
    }

    override fun onPowerOff() {
        for (ap in joinedAps.values) {
            ap.capwapTunnelUp = false
            ap.wlanProfiles.clear()
            ap.associatedClients.clear()
        }
        joinedAps.clear()
    }
}
