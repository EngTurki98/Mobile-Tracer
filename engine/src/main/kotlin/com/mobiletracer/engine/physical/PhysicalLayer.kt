package com.mobiletracer.engine.physical

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.LinkId
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.VlanId
import kotlinx.serialization.Serializable

@Serializable
enum class CableType(val displayName: String) {
    COPPER_STRAIGHT_THROUGH("Copper Straight-Through"),
    COPPER_CROSSOVER("Copper Cross-Over"),
    FIBER("Fiber Optic"),
    SERIAL_DCE_DTE("Serial DCE/DTE"),
    CONSOLE("Console Rollover"),
    AUTO("Automatically Choose Connection Type")
}

/**
 * Ethernet MDI/MDI-X physical transceiver role.
 * - End hosts & Routers are natively [MDI].
 * - Switches & Hubs are natively [MDIX].
 */
@Serializable
enum class MediaRole {
    MDI,
    MDIX
}

@Serializable
enum class LinkSpeed(val mbps: Int, val label: String) {
    AUTO(0, "auto"),
    MBPS_10(10, "10"),
    MBPS_100(100, "100"),
    MBPS_1000(1000, "1000"),
    MBPS_10000(10000, "10000")
}

@Serializable
enum class DuplexMode(val label: String) {
    AUTO("auto"),
    HALF("half"),
    FULL("full")
}

@Serializable
enum class AdminState {
    UP,
    ADMIN_DOWN
}

@Serializable
enum class LineStatus {
    UP,
    DOWN
}

@Serializable
enum class ProtocolStatus {
    UP,
    DOWN
}

@Serializable
enum class PortLedState {
    GREEN_UP,
    AMBER_TRANSITION,
    RED_DOWN,
    OFF
}

@Serializable
data class InterfaceCounters(
    var rxFrames: Long = 0L,
    var txFrames: Long = 0L,
    var rxBytes: Long = 0L,
    var txBytes: Long = 0L,
    var rxDrops: Long = 0L,
    var txDrops: Long = 0L,
    var crcErrors: Long = 0L
) {
    fun snapshot(): InterfaceCounters = copy()

    fun reset() {
        rxFrames = 0L
        txFrames = 0L
        rxBytes = 0L
        txBytes = 0L
        rxDrops = 0L
        txDrops = 0L
        crcErrors = 0L
    }
}

/**
 * Physical or logical network interface on a [com.mobiletracer.engine.device.NetworkDevice].
 */
class NetworkInterface(
    val deviceId: DeviceId,
    val name: InterfaceName,
    val macAddress: MacAddress,
    val maxSpeed: LinkSpeed,
    val mediaRole: MediaRole,
    initialAdminState: AdminState = AdminState.UP,
    autoMdixEnabled: Boolean = true,
    var accessVlan: VlanId = VlanId.DEFAULT
) {
    var description: String = ""
    var adminState: AdminState = initialAdminState
        internal set

    var configuredSpeed: LinkSpeed = LinkSpeed.AUTO
        internal set

    var configuredDuplex: DuplexMode = DuplexMode.AUTO
        internal set

    var autoMdixEnabled: Boolean = autoMdixEnabled
        internal set

    var operationalSpeed: LinkSpeed = maxSpeed
        internal set

    var operationalDuplex: DuplexMode = DuplexMode.FULL
        internal set

    var lineStatus: LineStatus = LineStatus.DOWN
        internal set

    var protocolStatus: ProtocolStatus = ProtocolStatus.DOWN
        internal set

    var ipAddress: Ipv4InterfaceAddress? = null

    var connectedLinkId: LinkId? = null
        internal set

    val counters: InterfaceCounters = InterfaceCounters()

    val isUpUp: Boolean
        get() = adminState == AdminState.UP &&
            lineStatus == LineStatus.UP &&
            protocolStatus == ProtocolStatus.UP

    /**
     * Exact Cisco IOS interface status string:
     * - `administratively down/down`
     * - `up/up`
     * - `up/down`
     * - `down/down`
     */
    val ciscoStatusString: String
        get() = when {
            adminState == AdminState.ADMIN_DOWN -> "administratively down/down"
            lineStatus == LineStatus.UP && protocolStatus == ProtocolStatus.UP -> "up/up"
            lineStatus == LineStatus.UP && protocolStatus == ProtocolStatus.DOWN -> "up/down"
            else -> "down/down"
        }

    val ledState: PortLedState
        get() = when {
            connectedLinkId == null -> PortLedState.OFF
            isUpUp -> PortLedState.GREEN_UP
            else -> PortLedState.RED_DOWN
        }

    /**
     * Returns the set of speeds this interface can negotiate on the wire.
     */
    fun supportedSpeeds(): Set<LinkSpeed> = when (configuredSpeed) {
        LinkSpeed.AUTO -> when (maxSpeed) {
            LinkSpeed.MBPS_10 -> setOf(LinkSpeed.MBPS_10)
            LinkSpeed.MBPS_100 -> setOf(LinkSpeed.MBPS_10, LinkSpeed.MBPS_100)
            LinkSpeed.MBPS_1000 -> setOf(LinkSpeed.MBPS_10, LinkSpeed.MBPS_100, LinkSpeed.MBPS_1000)
            LinkSpeed.MBPS_10000 -> setOf(
                LinkSpeed.MBPS_100,
                LinkSpeed.MBPS_1000,
                LinkSpeed.MBPS_10000
            )
            LinkSpeed.AUTO -> setOf(LinkSpeed.MBPS_100)
        }
        else -> {
            if (configuredSpeed.mbps <= maxSpeed.mbps) setOf(configuredSpeed) else emptySet()
        }
    }

    override fun toString(): String = "${deviceId.value}:${name.shortName} ($ciscoStatusString)"
}

/**
 * Result of Layer 1 physical link negotiation between two [NetworkInterface] endpoints.
 */
data class LinkNegotiationResult(
    val isPhysicalUp: Boolean,
    val negotiatedSpeed: LinkSpeed,
    val negotiatedDuplexA: DuplexMode,
    val negotiatedDuplexB: DuplexMode,
    val failureReason: String? = null
)

/**
 * Full-duplex (or half-duplex) virtual cable connecting two device interfaces.
 */
class VirtualLink(
    val id: LinkId,
    val endpointADeviceId: DeviceId,
    val endpointAInterface: InterfaceName,
    val endpointBDeviceId: DeviceId,
    val endpointBInterface: InterfaceName,
    val cableType: CableType,
    val propagationDelayMs: Long = 1L
) {
    init {
        require(propagationDelayMs >= 0L) { "propagationDelayMs must be non-negative" }
        require(
            !(endpointADeviceId == endpointBDeviceId && endpointAInterface == endpointBInterface)
        ) { "Cannot connect an interface to itself" }
    }

    var isUp: Boolean = false
        internal set

    var negotiatedSpeed: LinkSpeed = LinkSpeed.MBPS_100
        internal set

    var lastFailureReason: String? = null
        internal set

    fun connects(deviceId: DeviceId, interfaceName: InterfaceName): Boolean =
        (endpointADeviceId == deviceId && endpointAInterface == interfaceName) ||
            (endpointBDeviceId == deviceId && endpointBInterface == interfaceName)

    fun remoteEndpoint(
        sourceDeviceId: DeviceId,
        sourceInterface: InterfaceName
    ): Pair<DeviceId, InterfaceName> = when {
        endpointADeviceId == sourceDeviceId && endpointAInterface == sourceInterface ->
            endpointBDeviceId to endpointBInterface
        endpointBDeviceId == sourceDeviceId && endpointBInterface == sourceInterface ->
            endpointADeviceId to endpointAInterface
        else -> throw IllegalArgumentException(
            "Link ${id.value} does not terminate at ${sourceDeviceId.value}:${sourceInterface.canonical}"
        )
    }

    /**
     * Computes realistic wire delivery latency (propagation delay + serialization delay, minimum 1ms
     * when propagationDelayMs > 0 so discrete-event causality is always strictly forward).
     */
    fun computeTransmissionDelayMs(frameSizeBytes: Int): Long {
        val bps = negotiatedSpeed.mbps.coerceAtLeast(1) * 1_000_000L
        val bits = frameSizeBytes.toLong() * 8L
        val serializationMs = (bits * 1000L) / bps
        return propagationDelayMs + serializationMs
    }

    companion object {
        /**
         * Evaluates real IEEE 802.3 Layer 1 link bring-up conditions:
         * 1. Both devices powered on and both interfaces `no shutdown`.
         * 2. Cable media compatibility (Straight-Through vs Cross-Over, honoring Auto-MDIX).
         * 3. Speed auto-negotiation / fixed-speed match.
         * 4. Duplex negotiation (including real IEEE 802.3 parallel detection fallback to HALF
         *    when one side is auto and the other is forced FULL on 10/100 Ethernet).
         */
        fun negotiate(
            poweredA: Boolean,
            ifaceA: NetworkInterface,
            poweredB: Boolean,
            ifaceB: NetworkInterface,
            cableType: CableType
        ): LinkNegotiationResult {
            if (!poweredA || !poweredB) {
                return LinkNegotiationResult(
                    isPhysicalUp = false,
                    negotiatedSpeed = LinkSpeed.AUTO,
                    negotiatedDuplexA = DuplexMode.AUTO,
                    negotiatedDuplexB = DuplexMode.AUTO,
                    failureReason = "Peer device powered off"
                )
            }
            if (ifaceA.adminState == AdminState.ADMIN_DOWN || ifaceB.adminState == AdminState.ADMIN_DOWN) {
                return LinkNegotiationResult(
                    isPhysicalUp = false,
                    negotiatedSpeed = LinkSpeed.AUTO,
                    negotiatedDuplexA = DuplexMode.AUTO,
                    negotiatedDuplexB = DuplexMode.AUTO,
                    failureReason = "Interface administratively down"
                )
            }

            // Check copper straight-through vs crossover pinout when Auto-MDIX is not available
            val autoMdixActive = ifaceA.autoMdixEnabled || ifaceB.autoMdixEnabled
            val sameMediaRole = ifaceA.mediaRole == ifaceB.mediaRole
            val pinoutValid = when (cableType) {
                CableType.AUTO, CableType.FIBER, CableType.SERIAL_DCE_DTE, CableType.CONSOLE -> true
                CableType.COPPER_STRAIGHT_THROUGH -> !sameMediaRole || autoMdixActive
                CableType.COPPER_CROSSOVER -> sameMediaRole || autoMdixActive
            }
            if (!pinoutValid) {
                return LinkNegotiationResult(
                    isPhysicalUp = false,
                    negotiatedSpeed = LinkSpeed.AUTO,
                    negotiatedDuplexA = DuplexMode.AUTO,
                    negotiatedDuplexB = DuplexMode.AUTO,
                    failureReason = "Cable pinout mismatch (${cableType.displayName} between ${ifaceA.mediaRole} and ${ifaceB.mediaRole} with Auto-MDIX disabled)"
                )
            }

            // Speed negotiation
            val commonSpeeds = ifaceA.supportedSpeeds().intersect(ifaceB.supportedSpeeds())
            if (commonSpeeds.isEmpty()) {
                return LinkNegotiationResult(
                    isPhysicalUp = false,
                    negotiatedSpeed = LinkSpeed.AUTO,
                    negotiatedDuplexA = DuplexMode.AUTO,
                    negotiatedDuplexB = DuplexMode.AUTO,
                    failureReason = "Speed mismatch (${ifaceA.configuredSpeed.label} vs ${ifaceB.configuredSpeed.label})"
                )
            }
            val agreedSpeed = commonSpeeds.maxBy { it.mbps }

            // Duplex negotiation (IEEE 802.3 parallel detection rules)
            val (duplexA, duplexB) = when {
                ifaceA.configuredDuplex == DuplexMode.AUTO && ifaceB.configuredDuplex == DuplexMode.AUTO ->
                    DuplexMode.FULL to DuplexMode.FULL
                ifaceA.configuredDuplex != DuplexMode.AUTO && ifaceB.configuredDuplex != DuplexMode.AUTO ->
                    ifaceA.configuredDuplex to ifaceB.configuredDuplex
                ifaceA.configuredDuplex == DuplexMode.AUTO -> {
                    val autoSide = if (agreedSpeed.mbps >= 1000) DuplexMode.FULL else DuplexMode.HALF
                    autoSide to ifaceB.configuredDuplex
                }
                else -> {
                    val autoSide = if (agreedSpeed.mbps >= 1000) DuplexMode.FULL else DuplexMode.HALF
                    ifaceA.configuredDuplex to autoSide
                }
            }

            return LinkNegotiationResult(
                isPhysicalUp = true,
                negotiatedSpeed = agreedSpeed,
                negotiatedDuplexA = duplexA,
                negotiatedDuplexB = duplexB
            )
        }
    }
}
